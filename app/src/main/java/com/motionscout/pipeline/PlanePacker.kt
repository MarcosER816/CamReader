package com.motionscout.pipeline

import java.nio.ByteBuffer

/** Copies camera planes (arbitrary row/pixel stride) into tightly packed arrays. Pure JVM. */
object PlanePacker {
    /** Copy a [w]x[h] plane from [src] (rowStride, pixelStride) into [dst] at [dstOffset]. */
    fun pack(src: ByteBuffer, rowStride: Int, pixelStride: Int, w: Int, h: Int, dst: ByteArray, dstOffset: Int) {
        val base = src.position()
        if (pixelStride == 1) {
            val dup = src.duplicate()
            for (y in 0 until h) {
                dup.position(base + y * rowStride)
                dup.get(dst, dstOffset + y * w, w)
            }
        } else {
            // Bulk-copy each row, then pick every pixelStride-th byte (per-byte ByteBuffer.get was the slow part).
            val dup = src.duplicate()
            val rowLen = (w - 1) * pixelStride + 1
            val tmp = ByteArray(rowLen)
            var o = dstOffset
            for (y in 0 until h) {
                dup.position(base + y * rowStride)
                dup.get(tmp, 0, rowLen)
                var i = 0
                for (x in 0 until w) { dst[o++] = tmp[i]; i += pixelStride }
            }
        }
    }

    /** The Y plane alone (GRAY8): what motion analysis needs, two thirds of I420's bytes, and no strided chroma copy. */
    fun toGray(y: ByteBuffer, yRow: Int, yPix: Int, w: Int, h: Int): ByteArray =
        ByteArray(w * h).also { pack(y, yRow, yPix, w, h, it, 0) }

    /** I420 from three YUV_420_888 planes. */
    fun toI420(
        y: ByteBuffer, yRow: Int, yPix: Int,
        u: ByteBuffer, uRow: Int, uPix: Int,
        v: ByteBuffer, vRow: Int, vPix: Int,
        w: Int, h: Int,
    ): ByteArray {
        val out = ByteArray(PixelFormat.I420.byteCount(w, h))
        pack(y, yRow, yPix, w, h, out, 0)
        val cw = w / 2; val ch = h / 2
        pack(u, uRow, uPix, cw, ch, out, w * h)
        pack(v, vRow, vPix, cw, ch, out, w * h + cw * ch)
        return out
    }

    /** 2x2 box average of a GRAY8 plane (w, h even). */
    fun downscale2x(src: ByteArray, w: Int, h: Int): ByteArray {
        val ow = w / 2; val oh = h / 2
        val out = ByteArray(ow * oh)
        for (y in 0 until oh) {
            val r0 = 2 * y * w; val r1 = r0 + w
            for (x in 0 until ow) {
                val s = (src[r0 + 2 * x].toInt() and 0xFF) + (src[r0 + 2 * x + 1].toInt() and 0xFF) +
                    (src[r1 + 2 * x].toInt() and 0xFF) + (src[r1 + 2 * x + 1].toInt() and 0xFF)
                out[y * ow + x] = ((s + 2) / 4).toByte()
            }
        }
        return out
    }
}
