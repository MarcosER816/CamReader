package com.motionscout.motion

import com.motionscout.testing.TestOpenCv
import org.junit.Assert.assertEquals
import org.junit.Test
import org.opencv.core.Core
import org.opencv.core.CvType
import org.opencv.core.Mat
import org.opencv.core.Size
import org.opencv.imgproc.Imgproc
import org.opencv.video.DISOpticalFlow

class OpenCvSmokeTest {
    @Test fun desktopOpenCvRunsDis() {
        TestOpenCv.load()
        val a = Mat(240, 320, CvType.CV_8UC1); Core.randu(a, 0.0, 255.0); Imgproc.GaussianBlur(a, a, Size(5.0, 5.0), 1.5)
        val b = Mat(); val m = Mat(2, 3, CvType.CV_64F); m.put(0, 0, 1.0, 0.0, 2.0, 0.0, 1.0, 1.0)
        Imgproc.warpAffine(a, b, m, a.size())
        val flow = Mat(); DISOpticalFlow.create(DISOpticalFlow.PRESET_MEDIUM).calc(a, b, flow)
        val f = flow.get(120, 160)
        assertEquals(2.0, f[0], 0.3); assertEquals(1.0, f[1], 0.3)
    }
}
