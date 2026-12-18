package com.motionscout.profile

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File

/** The app loads its device profile from an asset copy of Mark's Phase 0 probe; keep them identical. */
class DeviceAssetTest {
    private val root = generateSequence(File("").absoluteFile) { it.parentFile }.first { File(it, "docs/proof/phase0_probe.json").exists() }

    @Test fun assetMatchesCommittedProbe() {
        val asset = File(root, "app/src/main/assets/device/phase0_probe.json")
        assertArrayEquals(File(root, "docs/proof/phase0_probe.json").readBytes(), asset.readBytes())
        val p = DeviceCameraProfile.fromJson(asset.readText())
        assertEquals("0", p.logicalCameraId)
        assertEquals(0.6f, p.zoomRatioMin, 1e-6f)
        assertEquals("3", p.lenses.first { it.role == LensRole.ULTRAWIDE }.id)
    }
}
