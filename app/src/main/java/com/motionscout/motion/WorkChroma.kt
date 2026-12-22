package com.motionscout.motion

import com.motionscout.pipeline.Frame
import com.motionscout.pipeline.PixelFormat
import org.opencv.core.CvType
import org.opencv.core.Mat
import org.opencv.core.Size
import org.opencv.imgproc.Imgproc

/** D-063: the colour planes of a frame at the size of the motion stage's work picture. */
object WorkChroma {
    /** U, then V, [w] × [h] each; null for a grey frame. */
    fun of(f: Frame, w: Int, h: Int): ByteArray? {
        if (f.format != PixelFormat.I420 || f.width % 2 != 0 || f.height % 2 != 0) return null
        val cw = f.width / 2; val ch = f.height / 2; val out = ByteArray(2 * w * h); val plane = ByteArray(w * h)
        val both = Mat(2 * ch, cw, CvType.CV_8UC1); val small = Mat()
        both.put(0, 0, f.data, f.width * f.height, 2 * cw * ch)
        for (p in 0..1) {
            val part = both.rowRange(p * ch, (p + 1) * ch)
            Imgproc.resize(part, small, Size(w.toDouble(), h.toDouble()), 0.0, 0.0, if (cw >= w) Imgproc.INTER_AREA else Imgproc.INTER_LINEAR)
            small.get(0, 0, plane); plane.copyInto(out, p * w * h); part.release()
        }
        small.release(); both.release()
        return out
    }
}
