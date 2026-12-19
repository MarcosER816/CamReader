package com.motionscout.motion

import com.motionscout.testing.TestOpenCv
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.opencv.core.CvType
import org.opencv.core.Mat
import org.opencv.imgproc.Imgproc
import kotlin.random.Random

/**
 * D-038: the GPU path finds regions from the list of changed pixels ([ChangeDetector.sparseRegions]); it must give
 * exactly what connectedComponentsWithStats gives on the full mask (8-connected: boxes, areas, centroids).
 */
class SparseRegionsTest {
    @Before fun load() = TestOpenCv.load()

    @Test fun sameRegionsAsOpenCv() {
        val w = 1280; val h = 960
        val labels = Mat(); val stats = Mat(); val centroids = Mat()
        var total = 0
        for (seed in 1..30) {
            val rnd = Random(seed)
            val bytes = ByteArray(w * h)
            // Clusters of random pixels (diagonal touches, holes, borders included) plus scattered single pixels.
            repeat(rnd.nextInt(5, 60)) {
                val cx = rnd.nextInt(w); val cy = rnd.nextInt(h); val r = rnd.nextInt(1, 9)
                repeat(rnd.nextInt(1, 4 * r * r + 2)) {
                    val x = (cx + rnd.nextInt(-r, r + 1)).coerceIn(0, w - 1); val y = (cy + rnd.nextInt(-r, r + 1)).coerceIn(0, h - 1)
                    bytes[y * w + x] = -1
                }
            }
            repeat(rnd.nextInt(0, 200)) { bytes[rnd.nextInt(w * h)] = -1 }
            for (x in 0 until w step 97) bytes[x] = -1 // first row
            val mask = Mat(h, w, CvType.CV_8U); mask.put(0, 0, bytes)
            val n = Imgproc.connectedComponentsWithStats(mask, labels, stats, centroids, 8, CvType.CV_32S)
            val st = IntArray(n * 5); stats.get(0, 0, st); val c = DoubleArray(n * 2); centroids.get(0, 0, c)
            val expected = (1 until n).map { k -> listOf(st[k * 5], st[k * 5 + 1], st[k * 5 + 2], st[k * 5 + 3], st[k * 5 + 4]) to (c[k * 2] to c[k * 2 + 1]) }
                .sortedWith(compareBy({ it.first[1] }, { it.first[0] }, { it.first[4] }, { it.second.second }, { it.second.first }))
            val idx = bytes.indices.filter { bytes[it] != 0.toByte() }.shuffled(rnd).toIntArray()
            val got = ChangeDetector.sparseRegions(idx, idx.size, w).map { listOf(it.left, it.top, it.width, it.height, it.area) to (it.cx to it.cy) }
                .sortedWith(compareBy({ it.first[1] }, { it.first[0] }, { it.first[4] }, { it.second.second }, { it.second.first }))
            assertEquals("seed $seed: region count", expected.size, got.size)
            for (i in expected.indices) {
                assertEquals("seed $seed region $i stats", expected[i].first, got[i].first)
                assertEquals(expected[i].second.first, got[i].second.first, 1e-9); assertEquals(expected[i].second.second, got[i].second.second, 1e-9)
            }
            total += expected.size
        }
        println("sparse regions = OpenCV regions on 30 random masks ($total regions)")
    }
}
