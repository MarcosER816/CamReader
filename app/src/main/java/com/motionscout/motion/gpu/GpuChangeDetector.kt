package com.motionscout.motion.gpu

import com.motionscout.core.ignoreFailure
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
 * [ChangeDetector] on the GPU (D-037, D-038): the same per-pixel steps as OpenGL ES 3.1 compute shaders ([Shaders]), at
 * the full analysis resolution. Owns [gpu] and closes it in [close].
 *
 * The GPU reproduces the CPU arithmetic: the 3×3 Gaussian (OpenCV's bit-exact 1-2-1/16), Sobel and |·|/8 with
 * round-half-even, the 3×3 dilation, the warp with OpenCV's fixed-point bilinear weights (coordinates in 1/32 px, the
 * weights are then exact integers), the histogram median for the noise, the per-tile registration tolerance, and the
 * 8-bit threshold. The tile tolerance needs ΣD²/G² over the tile's edge pixels (G > 8s), but s is only known once the
 * whole histogram is in: so each tile keeps ΣD² and a count per G level, and ΣD²/G² for any s follows exactly from
 * those. Nothing comes back to the CPU before the end of the frame.
 *
 * Per frame the CPU uploads the luma (one native copy), and reads back only the list of changed pixels (usually a few
 * hundred, instead of the 1.2 MB mask), whose 8-connected regions it then finds in time proportional to their number.
 * If more than [cap] pixels changed, it reads the full mask instead. The mask itself is built only if asked for ([mask]).
 *
 * Buffers are uint arrays holding 4 pixels each, so the width must be a multiple of 4.
 *
 * @param profile wait for the GPU after each pass and time it ("gpu.prep" … "gpu.read"): slower, for the self-test only.
 *
 * Which prep variant is faster depends on the GPU (shared memory and barriers are cheap on GPUs, slow on Mesa's software
 * renderer), so unless [prepChoice] is given, both are timed once on this device and the faster one is used.
 */
class GpuChangeDetector(
    private val cfg: MotionConfig,
    private val gpu: GlThread,
    private val profile: Boolean = false,
    /** Force a prep variant; null = time both on this GPU at the first frame and keep the faster (D-038). */
    private val prepChoice: Prep? = null,
    /** Force a warp variant; null = time both on this GPU at the first frame and keep the faster (D-039). */
    private val warpChoice: Warp? = null,
) : ChangeStage {
    /** Blur + gradient + dilation as one pass through shared memory, or as three plain passes. Same output. */
    enum class Prep { FUSED, THREE_PASS }
    /** Old frames read from the storage buffer (4 loads per bilinear warp), or from a texture array (1 textureGather). */
    enum class Warp { BUFFER, TEXTURE }

    private val ks = cfg.changePairs.flatMap { listOf(it.first, it.second) }.distinct().sorted()
    private val nk = ks.size
    private val kmax = ks.maxOrNull() ?: 0
    private val slots = kmax + 1
    private val tx = cfg.changeTilesX; private val ty = cfg.changeTilesY; private val tiles = tx * ty
    /** uints per baseline in the stats buffer: global histogram, then per tile a count and a ΣD² per G level. */
    private val statStride = 256 + 2 * tiles * 256
    private val parFloats = nk * (1 + tiles)
    override val hasPairs = cfg.changePairs.isNotEmpty()
    override val info = LinkedHashMap<Int, Pair<Double, Double>>()
    /** Per baseline: ε per tile (px) of the last frame, row-major (for the GPU comparison tests). */
    internal val tileEps = LinkedHashMap<Int, FloatArray>()
    private val renderer: String
    /** "gpu: <renderer> | <GL version>, prep <variant>, warp <variant>" (variants are chosen at the first frame). */
    override val backend: String get() = "gpu: $renderer, prep ${prepMode.name.lowercase()}, warp ${warpMode.name.lowercase()}" +
        if (warpCheck?.startsWith("texture differs") == true) " (texture check failed)" else ""
    val limits: GlLimits

    private var w = 0; private var h = 0
    /** Most changed pixels read back as a list; above it the full mask is read. */
    var cap = 0; private set
    private var frameNo = -1L
    private val hs = ArrayDeque<DoubleArray>() // forward homographies of the last kmax frames (change resolution)
    var prepMode: Prep = prepChoice ?: Prep.FUSED; private set
    /** Median ms of each prep variant on this GPU, measured at the first frame (empty if [prepChoice] was given). */
    val prepTimesMs = LinkedHashMap<String, Double>()
    var warpMode: Warp = warpChoice ?: Warp.BUFFER; private set
    /** Median ms of sample + params + final with each warp variant, measured at the first frame (empty if [warpChoice] was given). */
    val warpTimesMs = LinkedHashMap<String, Double>()
    /** Result of the first-frame check that texture warps give exactly the buffer result (null if [warpChoice] was given). */
    var warpCheck: String? = null; private set
    private var ringTex = 0
    private var gr = 0
    private var raw = 0; private var ring = 0; private var g8 = 0; private var stat = 0; private var par = 0; private var out = 0
    private var frameBuf: ByteBuffer = ByteBuffer.allocateDirect(0)
    private var frameMat = Mat()
    private var maskBuf: ByteBuffer = ByteBuffer.allocateDirect(0)
    private val parBuf: ByteBuffer = ByteBuffer.allocateDirect(4 * (parFloats + 1)).order(ByteOrder.nativeOrder())
    private var listBuf: ByteBuffer = ByteBuffer.allocateDirect(0)
    private var points = IntArray(0); private var nPoints = 0; private var regionBits = LongArray(0)
    /** Last frame's result: the list of changed pixels (fullMask = false) or the full mask in [maskBytes]. */
    private var fullMask = false
    private var maskBytes = ByteArray(0)
    private val maskMat = Mat(); private var maskBuilt = false
    private val labels = Mat(); private val stats = Mat(); private val centroids = Mat(); private val small = Mat()
    private var overlayBytes = ByteArray(0)

    private class Prog(val id: Int, val loc: Map<String, Int>)
    private lateinit var blur: Prog; private lateinit var grad: Prog; private lateinit var dil: Prog
    private lateinit var prep: Prog; private lateinit var sample: Prog; private lateinit var params: Prog; private lateinit var fin: Prog
    private lateinit var sampleT: Prog; private lateinit var finT: Prog

    init {
        var lim: GlLimits? = null
        renderer = try { gpu.run {
            lim = limits()
            fun prog(src: String, vararg names: String): Prog { val p = computeProgram(src); return Prog(p, names.associateWith { uniformLocation(p, it) }) }
            val frame = arrayOf("uW", "uH", "uCur")
            val warp = frame + arrayOf("uSlot", "uActive", "uHinv", "uQuad")
            prep = prog(Shaders.prep(), *frame)
            blur = prog(Shaders.blur(), *frame); grad = prog(Shaders.grad(), *frame); dil = prog(Shaders.dilate(), "uW", "uH")
            sample = prog(Shaders.sample(nk, tx, ty), *(warp + arrayOf("uF", "uSW", "uSH")))
            params = prog(Shaders.params(cfg, nk, tx, ty))
            fin = prog(Shaders.final(cfg, nk, tx, ty, ks), *(warp + arrayOf("uBorder", "uCap")))
            sampleT = prog(Shaders.sample(nk, tx, ty, tex = true), *(warp + arrayOf("uF", "uSW", "uSH", "uRing")))
            finT = prog(Shaders.final(cfg, nk, tx, ty, ks, tex = true), *(warp + arrayOf("uBorder", "uCap", "uRing")))
            describe()
        } } catch (e: Throwable) { gpu.close(); throw e }
        limits = lim!!
    }

    /** Changed pixels of the last frame (255), at the change resolution. Built on demand (the live path never needs it). */
    override val mask: Mat
        get() {
            if (!maskBuilt) {
                maskMat.create(h, w, CvType.CV_8U)
                if (fullMask) maskMat.put(0, 0, maskBytes)
                else { maskMat.setTo(Scalar(0.0)); if (nPoints > 0) { java.util.Arrays.fill(maskBytes, 0); for (i in 0 until nPoints) maskBytes[points[i]] = -1; maskMat.put(0, 0, maskBytes) } }
                maskBuilt = true
            }
            return maskMat
        }

    override fun markOverlay(overlay: Mat) {
        if (w == 0) return
        if (fullMask) { ChangeDetector.markFromMask(mask, overlay, small); return }
        if (nPoints == 0) return
        val ow = overlay.cols(); val oh = overlay.rows()
        if (overlayBytes.size != ow * oh) overlayBytes = ByteArray(ow * oh)
        overlay.get(0, 0, overlayBytes)
        // An integer scale (1280 → 320) makes this exactly the CPU's INTER_AREA + threshold > 0.
        for (i in 0 until nPoints) { val p = points[i]; overlayBytes[(p / w) * oh / h * ow + (p % w) * ow / w] = -1 }
        overlay.put(0, 0, overlayBytes)
    }

    override fun reset() {
        frameNo = -1; hs.clear(); nPoints = 0; fullMask = false; maskBuilt = false
    }

    override fun close() {
        ignoreFailure {
            gpu.run {
                listOf(raw, ring, gr, g8, stat, par, out).filter { it != 0 }.forEach { deleteBuffer(it) }
                listOf(prep, blur, grad, dil, sample, params, fin, sampleT, finT).forEach { deleteProgram(it.id) }
                if (ringTex != 0) deleteTexture(ringTex)
            }
        }
        gpu.close()
    }

    private fun allocate(nw: Int, nh: Int) {
        require(nw % 4 == 0) { "GPU change detection needs a width divisible by 4 (got $nw)" }
        w = nw; h = nh
        val px = w * h
        cap = px / 16
        gpu.run {
            // The ε cap depends on the resolution (D-042), and it is a constant in the params shader: rebuild that one.
            deleteProgram(params.id)
            params = Prog(computeProgram(Shaders.params(cfg.copy(changeEpsMax = cfg.changeEpsMaxFor(w), changeEpsMaxScales = false), nk, tx, ty)), emptyMap())
            listOf(raw, ring, gr, g8, stat, par, out).filter { it != 0 }.forEach { deleteBuffer(it) }
            raw = storageBuffer(px); ring = storageBuffer(px * slots); gr = storageBuffer(px); g8 = storageBuffer(px)
            stat = storageBuffer(4 * statStride * nk); par = storageBuffer(4 * (parFloats + 1 + cap)); out = storageBuffer(px)
            upload(stat, 0, ByteBuffer.allocateDirect(4 * statStride * nk)) // histograms start at 0; [Shaders.params] clears them after use
            if (ringTex != 0) deleteTexture(ringTex)
            ringTex = textureArrayR8ui(w, h, slots)
        }
        frameBuf = ByteBuffer.allocateDirect(px); frameMat.release(); frameMat = Mat(h, w, CvType.CV_8U, frameBuf)
        maskBuf = ByteBuffer.allocateDirect(px); listBuf = ByteBuffer.allocateDirect(4 * cap).order(ByteOrder.nativeOrder())
        maskBytes = ByteArray(px); points = IntArray(cap); regionBits = LongArray(px / 64 + 1)
        if (prepChoice == null) tunePrep()
        if (warpChoice == null) tuneWarp()
        if (warpMode == Warp.BUFFER) { gpu.run { deleteTexture(ringTex) }; ringTex = 0 } // 11 MB not needed then
        reset()
    }

    /** Blur → ring slot [cur], gradient, dilation → G, by [prepMode]; ends with a storage barrier. */
    private fun Gl.runPrep(cur: Int, mode: Prep = prepMode) {
        fun uniforms(p: Prog) { useProgram(p.id); p.loc["uW"]?.let { uniform1i(it, w) }; p.loc["uH"]?.let { uniform1i(it, h) }; p.loc["uCur"]?.let { uniform1i(it, cur) } }
        if (mode == Prep.FUSED) {
            bindStorage(0, raw); bindStorage(1, ring); bindStorage(2, g8)
            uniforms(prep); dispatch((w + Shaders.TILE_W - 1) / Shaders.TILE_W, (h + Shaders.TILE_H - 1) / Shaders.TILE_H, 1)
        } else {
            val gx = (w / 4 + 15) / 16; val gy = (h + 7) / 8
            bindStorage(0, raw); bindStorage(1, ring); uniforms(blur); dispatch(gx, gy, 1); barrierStorage()
            bindStorage(0, ring); bindStorage(1, gr); uniforms(grad); dispatch(gx, gy, 1); barrierStorage()
            bindStorage(0, gr); bindStorage(1, g8); uniforms(dil); dispatch(gx, gy, 1)
        }
        barrierStorage() // also on frames without comparisons: the next frame's passes read and rewrite these buffers
    }

    /** Texture warps: the new blurred frame (ring slot [cur]) into texture layer [cur], copied on the GPU. */
    private fun Gl.copyToTexture(cur: Int) {
        barrierForCopy()
        copyBufferToLayer(ringTex, ring, cur * w * h, w, h, cur)
    }

    /** Statistics, parameters and the final pass (no read-back); [lap] times each when profiling. */
    private fun Gl.runWarp(mode: Warp, cur: Int, slot: IntArray, active: IntArray, hinv: FloatArray, quad: FloatArray, lap: (String) -> Unit = {}) {
        val tex = mode == Warp.TEXTURE
        val smp = if (tex) sampleT else sample; val fn = if (tex) finT else fin
        fun warpUniforms(p: Prog) {
            useProgram(p.id); uniform1i(p.loc.getValue("uW"), w); uniform1i(p.loc.getValue("uH"), h); uniform1i(p.loc.getValue("uCur"), cur)
            uniform1iv(p.loc.getValue("uSlot"), slot); uniform1iv(p.loc.getValue("uActive"), active); uniform1fv(p.loc.getValue("uHinv"), hinv); uniform1fv(p.loc.getValue("uQuad"), quad)
            if (tex) uniform1i(p.loc.getValue("uRing"), 0)
        }
        if (tex) bindTextureArray(0, ringTex) else bindStorage(0, ring)
        val f = max(1, w / 320)
        bindStorage(1, g8); bindStorage(2, stat)
        warpUniforms(smp); uniform1i(smp.loc.getValue("uF"), f); uniform1i(smp.loc.getValue("uSW"), w / f); uniform1i(smp.loc.getValue("uSH"), h / f)
        dispatch(tx, ty, nk); barrierStorage()
        lap("sample")
        bindStorage(0, stat); bindStorage(1, par)
        useProgram(params.id); dispatch(nk, 1, 1); barrierStorage()
        lap("params")
        if (!tex) bindStorage(0, ring)
        bindStorage(1, g8); bindStorage(2, par); bindStorage(3, out)
        warpUniforms(fn); uniform1i(fn.loc.getValue("uBorder"), cfg.changeBorderPx); uniform1i(fn.loc.getValue("uCap"), cap)
        dispatch((w + Shaders.TILE_W - 1) / Shaders.TILE_W, (h + Shaders.TILE_H - 1) / Shaders.TILE_H, 1); barrierForRead()
        lap("final")
    }

    /**
     * Times both warp variants on this GPU (2 warm-up rounds, then 5 alternating, median; the texture variant includes
     * its per-frame buffer → texture copy) and keeps the faster. The frames are the uploaded empty frame with identity
     * warps and all baselines active: every pixel is unchanged, which is the common case and the one that costs (the
     * first warp of each pair per pixel).
     */
    private fun tuneWarp() {
        val t = HashMap<Warp, ArrayList<Double>>()
        val slot = IntArray(nk) { ((slots - ks[it]) % slots + slots) % slots }; val active = IntArray(nk) { 1 }
        val id = doubleArrayOf(1.0, 0.0, 0.0, 0.0, 1.0, 0.0, 0.0, 0.0, 1.0)
        val hinv = FloatArray(9 * nk) { id[it % 9].toFloat() }
        val q = validQuad(id); val quad = FloatArray(8 * nk) { q[it % 8] }
        gpu.run {
            upload(raw, 0, frameBuf.also { it.rewind() })
            for (s in 0 until slots) { runPrep(s); copyToTexture(s) }
            for (round in 0 until 7) for (m in Warp.entries) {
                finish(); val t0 = System.nanoTime()
                if (m == Warp.TEXTURE) copyToTexture(0) // the texture variant pays this copy every frame
                runWarp(m, 0, slot, active, hinv, quad); finish()
                if (round >= 2) t.getOrPut(m) { ArrayList() } += (System.nanoTime() - t0) / 1e6
            }
        }
        for (m in Warp.entries) warpTimesMs[m.name] = t.getValue(m).sorted()[2]
        val same = textureMatchesBuffer()
        warpMode = if (same) Warp.entries.minBy { warpTimesMs.getValue(it.name) } else Warp.BUFFER
    }

    /**
     * Both warp variants on synthetic frames under a sub-pixel warp with a slight roll, compared bit for bit: noise
     * statistics, tolerances, count and full mask. A driver whose gather picked other texels (or rounded the texture
     * coordinate differently) would fail here, and the buffer variant is then used whatever the timing said.
     */
    private fun textureMatchesBuffer(): Boolean {
        // A smooth scene with light noise (random bytes alone are all edge, and their tolerance would hide any change).
        // The newest frame adds +50 to a block in the middle (a quarter of each side), which then reads as changed.
        val rnd = java.util.Random(7)
        val old = ByteArray(w * h); val new = ByteArray(w * h)
        for (y in 0 until h) for (x in 0 until w) {
            val v = 110 + 50 * kotlin.math.sin(x * 0.07) * kotlin.math.cos(y * 0.05) + 25 * kotlin.math.sin((x + 2 * y) * 0.023) + rnd.nextInt(7) - 3
            val inBlock = y in 3 * h / 8 until 5 * h / 8 && x in 3 * w / 8 until 5 * w / 8
            old[y * w + x] = v.toInt().coerceIn(0, 255).toByte(); new[y * w + x] = (v.toInt() + if (inBlock) 50 else 0).coerceIn(0, 255).toByte()
        }
        val a = 0.002; val m = doubleArrayOf(kotlin.math.cos(a), -kotlin.math.sin(a), 3.37, kotlin.math.sin(a), kotlin.math.cos(a), -2.61, 0.0, 0.0, 1.0)
        val mi = inv(m); val hinv = FloatArray(9 * nk) { mi[it % 9].toFloat() }
        val q = validQuad(m); val quad = FloatArray(8 * nk) { q[it % 8] }
        val slot = IntArray(nk) { ((slots - ks[it]) % slots + slots) % slots }; val active = IntArray(nk) { 1 }
        val got = HashMap<Warp, Pair<ByteArray, ByteArray>>()
        gpu.run {
            for (s in 0 until slots) {
                frameBuf.rewind(); frameBuf.put(if (s == 0) new else old); frameBuf.rewind()
                upload(raw, 0, frameBuf); runPrep(s); copyToTexture(s)
            }
            for (mode in Warp.entries) {
                runWarp(mode, 0, slot, active, hinv, quad)
                parBuf.clear(); read(par, 0, parBuf); maskBuf.clear(); read(out, 0, maskBuf)
                got[mode] = ByteArray(parBuf.remaining()).also { parBuf.get(it) } to ByteArray(maskBuf.remaining()).also { maskBuf.get(it) }
            }
        }
        frameBuf.rewind(); frameBuf.put(ByteArray(w * h)); frameBuf.rewind()
        val (pb, mb) = got.getValue(Warp.BUFFER); val (pt, mt) = got.getValue(Warp.TEXTURE)
        val changed = mb.count { it != 0.toByte() }
        val differ = mb.indices.count { mb[it] != mt[it] }
        val same = differ == 0 && pb.contentEquals(pt)
        warpCheck = if (same) "texture = buffer ($changed of ${mb.size} px changed in the check)"
        else "texture differs from buffer: $differ px, statistics ${if (pb.contentEquals(pt)) "same" else "differ"}; using buffer"
        return same
    }

    /** Times both prep variants (2 warm-up rounds, then 5 alternating rounds, median) and keeps the faster. */
    private fun tunePrep() {
        val t = HashMap<Prep, ArrayList<Double>>()
        gpu.run {
            upload(raw, 0, frameBuf.also { it.rewind() })
            for (round in 0 until 7) for (m in Prep.entries) {
                finish(); val t0 = System.nanoTime(); runPrep(0, m); finish()
                if (round >= 2) t.getOrPut(m) { ArrayList() } += (System.nanoTime() - t0) / 1e6
            }
        }
        for (m in Prep.entries) prepTimesMs[m.name] = t.getValue(m).sorted()[2]
        prepMode = Prep.entries.minBy { prepTimesMs.getValue(it.name) }
    }

    override fun detect(full: Mat, hWork: Mat, scale: Double, timer: StageTimer, compute: Boolean): List<RawBlob> = timer.time("change") {
        require(full.type() == CvType.CV_8UC1)
        if (full.cols() != w || full.rows() != h) allocate(full.cols(), full.rows())
        info.clear(); nPoints = 0; fullMask = false; maskBuilt = false
        val hFull = ChangeDetector.scaled(hWork, scale)
        val hv = DoubleArray(9); hFull.get(0, 0, hv); hFull.release()
        frameNo++
        if (frameNo > 0) { hs.addLast(hv); while (hs.size > kmax) hs.removeFirst() } // hs.last: previous → this frame
        val t = minOf(frameNo, kmax.toLong()).toInt() // older frames available
        val cur = (frameNo % slots).toInt()
        val active = IntArray(nk) { if (t >= ks[it]) 1 else 0 }
        val run = compute && cfg.changePairs.any { (a, b) -> active[ks.indexOf(a)] == 1 && active[ks.indexOf(b)] == 1 }

        val tU = System.nanoTime()
        full.copyTo(frameMat) // one native copy into the direct buffer
        frameBuf.rewind()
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
        var count = 0
        gpu.run {
            var tp = System.nanoTime()
            fun lap(name: String) { if (profile) { finish(); val n = System.nanoTime(); timer.ms.merge("gpu.$name", (n - tp) / 1e6, Double::plus); tp = n } }
            upload(raw, 0, frameBuf)
            lap("upload")
            // Each pass binds its own buffers to 0–3 (ES 3.1 guarantees only 4 bindings).
            runPrep(cur)
            lap("prep")
            if (warpMode == Warp.TEXTURE) { copyToTexture(cur); lap("copy") } // every frame: later frames warp this one
            if (run) {
                runWarp(warpMode, cur, slot, active, hinv, quad, ::lap)
                parBuf.clear(); read(par, 0, parBuf)
                count = parBuf.getInt(4 * parFloats)
                if (count <= cap) { listBuf.clear(); listBuf.limit(4 * count); if (count > 0) read(par, 4 * (parFloats + 1), listBuf) }
                else { maskBuf.clear(); read(out, 0, maskBuf) }
                lap("read")
            }
        }
        timer.ms.merge("change.gpu", (System.nanoTime() - tG) / 1e6, Double::plus)
        if (!run) return@time emptyList()
        val pf = parBuf.asFloatBuffer()
        for ((i, k) in ks.withIndex()) if (active[i] == 1) {
            val o = i * (1 + tiles)
            tileEps[k] = FloatArray(tiles) { pf.get(o + 1 + it) / ChangeDetector.EPS_STEPS.toFloat() }
            info[k] = pf.get(o).toDouble() to (1..tiles).sumOf { pf.get(o + it).toDouble() } / tiles / ChangeDetector.EPS_STEPS
        }
        timer.time("change.cc") {
            if (count <= cap) {
                nPoints = count; listBuf.asIntBuffer().get(points, 0, count)
                ChangeDetector.blobs(ChangeDetector.sparseRegions(points, count, w, regionBits), cfg, scale, w, h)
            } else {
                fullMask = true; maskBuf.get(maskBytes)
                ChangeDetector.components(mask, cfg, scale, labels, stats, centroids)
            }
        }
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
