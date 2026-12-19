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

    /** The D-038 version (sort + binary search per neighbour + HashMap), kept here as the reference for [linearIsFaster]. */
    private fun sparseRegionsD038(idx: IntArray, n: Int, w: Int): Int {
        java.util.Arrays.sort(idx, 0, n)
        val parent = IntArray(n) { it }
        fun find(a: Int): Int { var r = a; while (parent[r] != r) { parent[r] = parent[parent[r]]; r = parent[r] }; return r }
        for (i in 0 until n) {
            val p = idx[i]; val x = p % w
            for (q in intArrayOf(if (x > 0) p - 1 else -1, if (x > 0) p - w - 1 else -1, p - w, if (x < w - 1) p - w + 1 else -1)) {
                if (q < 0) continue
                val j = java.util.Arrays.binarySearch(idx, 0, i, q)
                if (j >= 0) { val a = find(i); val b = find(j); if (a != b) parent[maxOf(a, b)] = minOf(a, b) }
            }
        }
        val acc = HashMap<Int, LongArray>()
        for (i in 0 until n) { val a = acc.getOrPut(find(i)) { LongArray(7) }; a[4]++ }
        return acc.size
    }

    /** D-042: at the GPU path's cap (1/16 of 1280×960 changed: a very noisy frame) the linear pass is faster. */
    @Test fun linearIsFaster() {
        val w = 1280; val h = 960; val n = w * h / 16
        val rnd = Random(3)
        // Noise in clumps, as a badly registered frame gives: many small regions.
        val set = HashSet<Int>()
        while (set.size < n) { val c = rnd.nextInt(w * h); for (d in 0 until 4) set += (c + d * w + rnd.nextInt(3)).coerceIn(0, w * h - 1) }
        val base = set.toIntArray().also { it.shuffle(rnd) }.copyOf(n)
        val bits = LongArray(w * h / 64 + 1)
        fun time(f: (IntArray) -> Int): Pair<Double, Int> {
            var r = 0
            repeat(5) { r = f(base.copyOf()) } // warm-up
            val t = (0 until 15).map { val a = base.copyOf(); val t0 = System.nanoTime(); r = f(a); (System.nanoTime() - t0) / 1e6 }.sorted()
            return t[t.size / 2] to r
        }
        val (old, nOld) = time { sparseRegionsD038(it, n, w) }
        val (new, nNew) = time { ChangeDetector.sparseRegions(it, n, w, bits).size }
        println("sparse regions, $n changed pixels: D-038 %.2f ms → D-042 %.2f ms (median of 15, this machine), $nNew regions".format(old, new))
        assertEquals(nOld, nNew)
        org.junit.Assert.assertTrue("linear pass must be faster ($old → $new ms)", new < old)
    }
}
