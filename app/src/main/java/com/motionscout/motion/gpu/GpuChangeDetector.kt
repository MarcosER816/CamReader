package com.motionscout.motion.gpu

import com.motionscout.motion.ChangeDetector
import com.motionscout.motion.ChangeStage
import com.motionscout.motion.MotionConfig
import com.motionscout.motion.RawBlob
import com.motionscout.motion.StageTimer
import org.opencv.core.CvType
import org.opencv.core.Mat
import org.opencv.core.Scalar
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.hypot
import kotlin.math.max

/**
 * [ChangeDetector] on the GPU (D-037). Owns [gpu] and closes it in [close].: the same per-pixel steps as OpenGL ES 3.1 compute shaders, at the full analysis
 * resolution. The CPU only uploads the frame, reads back the final mask and finds its connected regions.
 *
 * The GPU reproduces the CPU arithmetic: the 3×3 Gaussian (OpenCV's bit-exact 1-2-1/16), Sobel and |·|/8 with
 * round-half-even, the 3×3 dilation, the warp with OpenCV's fixed-point bilinear weights (coordinates in 1/32 px, the
 * weights are then exact integers), the histogram median for the noise, the per-tile registration tolerance, and the
 * 8-bit threshold. The tile tolerance needs ΣD²/G² over the tile's edge pixels (G > 8s), but s is only known once the
 * whole histogram is in: so each tile keeps ΣD² and a count per G level, and ΣD²/G² for any s follows exactly from
 * those. Nothing comes back to the CPU before the end of the frame.
 *
 * Buffers are uint arrays holding 4 pixels each, so the width must be a multiple of 4.
 */
class GpuChangeDetector(private val cfg: MotionConfig, private val gpu: GlThread) : ChangeStage {
    private val ks = cfg.changePairs.flatMap { listOf(it.first, it.second) }.distinct().sorted()
    private val nk = ks.size
    private val kmax = ks.maxOrNull() ?: 0
    private val slots = kmax + 1
    private val tx = cfg.changeTilesX; private val ty = cfg.changeTilesY; private val tiles = tx * ty
    /** uints per baseline in the stats buffer: global histogram, then per tile a count and a ΣD² per G level. */
    private val statStride = 256 + 2 * tiles * 256
    override val hasPairs = cfg.changePairs.isNotEmpty()
    override val mask = Mat()
    override val info = LinkedHashMap<Int, Pair<Double, Double>>()
    /** Per baseline: ε per tile (px) of the last frame, row-major (for the GPU comparison tests). */
    internal val tileEps = LinkedHashMap<Int, FloatArray>()
    override val backend: String

    private var w = 0; private var h = 0
    private var frameNo = -1L
    private val hs = ArrayDeque<DoubleArray>() // forward homographies of the last kmax frames (change resolution)
    private var raw = 0; private var ring = 0; private var gr = 0; private var g8 = 0; private var stat = 0; private var par = 0; private var out = 0
    private var frameBuf: ByteBuffer = ByteBuffer.allocateDirect(0)
    private var maskBuf: ByteBuffer = ByteBuffer.allocateDirect(0)
    private val parBuf: ByteBuffer = ByteBuffer.allocateDirect(4 * nk * (1 + tiles)).order(ByteOrder.nativeOrder())
    private val zeroHist: ByteBuffer = ByteBuffer.allocateDirect(4 * 256).order(ByteOrder.nativeOrder())
    private var maskBytes = ByteArray(0); private var frameBytes = ByteArray(0)
    private val labels = Mat(); private val stats = Mat(); private val centroids = Mat()

    private class Prog(val id: Int, val loc: Map<String, Int>)
    private lateinit var blur: Prog; private lateinit var grad: Prog; private lateinit var dil: Prog
    private lateinit var sample: Prog; private lateinit var params: Prog; private lateinit var fin: Prog

    init {
        backend = try { gpu.run {
            fun prog(src: String, vararg names: String): Prog { val p = computeProgram(src); return Prog(p, names.associateWith { uniformLocation(p, it) }) }
            val frame = arrayOf("uW", "uH", "uCur")
            val warp = frame + arrayOf("uSlot", "uActive", "uHinv", "uQuad")
            blur = prog(Shaders.blur(), *frame)
            grad = prog(Shaders.grad(), *frame)
            dil = prog(Shaders.dilate(), "uW", "uH")
            sample = prog(Shaders.sample(nk, tx, ty), *(warp + arrayOf("uF", "uSW", "uSH")))
            params = prog(Shaders.params(cfg, tx, ty))
            fin = prog(Shaders.final(cfg, nk, tx, ty, ks), *(warp + arrayOf("uBorder")))
            "gpu: " + describe()
        } } catch (e: Throwable) { gpu.close(); throw e }
    }

    override fun reset() {
        frameNo = -1; hs.clear()
        if (!mask.empty()) mask.setTo(Scalar(0.0))
    }

    override fun close() {
        gpu.run {
            listOf(raw, ring, gr, g8, stat, par, out).filter { it != 0 }.forEach { deleteBuffer(it) }
            listOf(blur, grad, dil, sample, params, fin).forEach { deleteProgram(it.id) }
        }
        gpu.close()
    }

    private fun allocate(nw: Int, nh: Int) {
        require(nw % 4 == 0) { "GPU change detection needs a width divisible by 4 (got $nw)" }
        w = nw; h = nh
        val px = w * h
        gpu.run {
            listOf(raw, ring, gr, g8, stat, par, out).filter { it != 0 }.forEach { deleteBuffer(it) }
            raw = storageBuffer(px); ring = storageBuffer(px * slots); gr = storageBuffer(px); g8 = storageBuffer(px)
            stat = storageBuffer(4 * statStride * nk); par = storageBuffer(4 * nk * (1 + tiles)); out = storageBuffer(px)
        }
        frameBuf = ByteBuffer.allocateDirect(px); maskBuf = ByteBuffer.allocateDirect(px)
        maskBytes = ByteArray(px); frameBytes = ByteArray(px)
        reset()
    }

    override fun detect(full: Mat, hWork: Mat, scale: Double, timer: StageTimer, compute: Boolean): List<RawBlob> = timer.time("change") {
        require(full.type() == CvType.CV_8UC1 && full.isContinuous)
        if (full.cols() != w || full.rows() != h) allocate(full.cols(), full.rows())
        mask.create(h, w, CvType.CV_8U); mask.setTo(Scalar(0.0)); info.clear()
        val hFull = ChangeDetector.scaled(hWork, scale)
        val hv = DoubleArray(9); hFull.get(0, 0, hv); hFull.release()
        frameNo++
        if (frameNo > 0) { hs.addLast(hv); while (hs.size > kmax) hs.removeFirst() } // hs.last: previous → this frame
        val t = minOf(frameNo, kmax.toLong()).toInt() // older frames available
        val cur = (frameNo % slots).toInt()
        val active = IntArray(nk) { if (t >= ks[it]) 1 else 0 }
        val run = compute && cfg.changePairs.any { (a, b) -> active[ks.indexOf(a)] == 1 && active[ks.indexOf(b)] == 1 }

        val tU = System.nanoTime()
        full.get(0, 0, frameBytes); frameBuf.clear(); frameBuf.put(frameBytes); frameBuf.flip()
        val hinv = FloatArray(9 * nk); val quad = FloatArray(8 * nk); val slot = IntArray(nk)
        if (run) for ((i, k) in ks.withIndex()) {
            if (active[i] == 0) continue
            slot[i] = ((frameNo - k) % slots).toInt()
            var m = doubleArrayOf(1.0, 0.0, 0.0, 0.0, 1.0, 0.0, 0.0, 0.0, 1.0)
            for (j in hs.size - k until hs.size) m = mul(hs[j], m) // frame t−k → frame t
            inv(m).forEachIndexed { j, v -> hinv[9 * i + j] = v.toFloat() }
            validQuad(m).forEachIndexed { j, v -> quad[8 * i + j] = v }
        }
        timer.ms.merge("change.upload", (System.nanoTime() - tU) / 1e6, Double::plus)

        val tG = System.nanoTime()
        gpu.run {
            upload(raw, 0, frameBuf)
            val gx = (w / 4 + 15) / 16; val gy = (h + 15) / 16
            fun frameUniforms(p: Prog) { useProgram(p.id); p.loc["uW"]?.let { uniform1i(it, w) }; p.loc["uH"]?.let { uniform1i(it, h) }; p.loc["uCur"]?.let { uniform1i(it, cur) } }
            fun warpUniforms(p: Prog) { frameUniforms(p); uniform1iv(p.loc.getValue("uSlot"), slot); uniform1iv(p.loc.getValue("uActive"), active); uniform1fv(p.loc.getValue("uHinv"), hinv); uniform1fv(p.loc.getValue("uQuad"), quad) }
            bindStorage(0, raw); bindStorage(1, ring); bindStorage(2, gr); bindStorage(3, g8)
            bindStorage(4, stat); bindStorage(5, par); bindStorage(6, out)
            frameUniforms(blur); dispatch(gx, gy, 1); barrier()
            if (run) {
                frameUniforms(grad); dispatch(gx, gy, 1); barrier()
                useProgram(dil.id); uniform1i(dil.loc.getValue("uW"), w); uniform1i(dil.loc.getValue("uH"), h); dispatch(gx, gy, 1)
                for (i in 0 until nk) { zeroHist.clear(); upload(stat, 4 * statStride * i, zeroHist) }
                barrier()
                val f = max(1, w / 320)
                warpUniforms(sample); uniform1i(sample.loc.getValue("uF"), f); uniform1i(sample.loc.getValue("uSW"), w / f); uniform1i(sample.loc.getValue("uSH"), h / f)
                dispatch(tx, ty, nk); barrier()
                useProgram(params.id); dispatch(nk, 1, 1); barrier()
                warpUniforms(fin); uniform1i(fin.loc.getValue("uBorder"), cfg.changeBorderPx)
                dispatch(gx, gy, 1); barrier()
                maskBuf.clear(); read(out, 0, maskBuf)
                parBuf.clear(); read(par, 0, parBuf)
            }
        }
        timer.ms.merge("change.gpu", (System.nanoTime() - tG) / 1e6, Double::plus)
        if (!run) return@time emptyList()
        maskBuf.get(maskBytes); mask.put(0, 0, maskBytes)
        val pf = parBuf.asFloatBuffer()
        for ((i, k) in ks.withIndex()) if (active[i] == 1) {
            val o = i * (1 + tiles)
            tileEps[k] = FloatArray(tiles) { pf.get(o + 1 + it) / ChangeDetector.EPS_STEPS.toFloat() }
            info[k] = pf.get(o).toDouble() to (1..tiles).sumOf { pf.get(o + it).toDouble() } / tiles / ChangeDetector.EPS_STEPS
        }
        timer.time("change.cc") { ChangeDetector.components(mask, cfg, scale, labels, stats, centroids) }
    }

    /** The old frame's outline in this frame, inset towards its centre by 1.5 × border (as the CPU's fillConvexPoly). */
    private fun validQuad(m: DoubleArray): FloatArray {
        val c = doubleArrayOf(0.0, 0.0, w - 1.0, 0.0, w - 1.0, h - 1.0, 0.0, h - 1.0)
        val p = DoubleArray(8)
        for (i in 0 until 4) {
            val x = c[2 * i]; val y = c[2 * i + 1]; val d = m[6] * x + m[7] * y + m[8]
            p[2 * i] = (m[0] * x + m[1] * y + m[2]) / d; p[2 * i + 1] = (m[3] * x + m[4] * y + m[5]) / d
        }
        val mx = (p[0] + p[2] + p[4] + p[6]) / 4; val my = (p[1] + p[3] + p[5] + p[7]) / 4
        val q = FloatArray(8)
        for (i in 0 until 4) {
            val dx = p[2 * i] - mx; val dy = p[2 * i + 1] - my; val d = hypot(dx, dy)
            val f = if (d > 0) max(0.0, (d - 1.5 * cfg.changeBorderPx) / d) else 0.0
            // MatOfPoint truncates to int, as the CPU path does.
            q[2 * i] = (mx + dx * f).toInt().toFloat(); q[2 * i + 1] = (my + dy * f).toInt().toFloat()
        }
        var area = 0.0
        for (i in 0 until 4) { val j = (i + 1) % 4; area += q[2 * i] * q[2 * j + 1] - q[2 * j] * q[2 * i + 1] }
        // Degenerate (old frame almost entirely out of view): nothing is valid.
        return if (kotlin.math.abs(area) < 2.0) floatArrayOf(-10f, -10f, -9f, -10f, -9f, -9f, -10f, -9f) else q
    }

    companion object {
        /** Row-major 3×3 product a·b. */
        fun mul(a: DoubleArray, b: DoubleArray) = DoubleArray(9) { i -> val r = i / 3; val c = i % 3; a[3 * r] * b[c] + a[3 * r + 1] * b[3 + c] + a[3 * r + 2] * b[6 + c] }

        fun inv(m: DoubleArray): DoubleArray {
            val (a, b, c) = Triple(m[0], m[1], m[2]); val (d, e, f) = Triple(m[3], m[4], m[5]); val (g, hh, i) = Triple(m[6], m[7], m[8])
            val A = e * i - f * hh; val B = -(d * i - f * g); val C = d * hh - e * g
            val det = a * A + b * B + c * C
            val r = doubleArrayOf(A, -(b * i - c * hh), b * f - c * e, B, a * i - c * g, -(a * f - c * d), C, -(a * hh - b * g), a * e - b * d)
            return DoubleArray(9) { r[it] / det }
        }
    }
}
