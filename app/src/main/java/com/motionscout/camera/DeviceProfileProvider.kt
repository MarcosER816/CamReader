package com.motionscout.camera

import android.content.Context
import com.motionscout.profile.DeviceCameraProfile

/**
 * The device profile comes from Mark's Phase 0 probe, shipped as an asset
 * (assets/device/phase0_probe.json == docs/proof/phase0_probe.json; a unit test keeps them identical).
 */
object DeviceProfileProvider {
    const val ASSET = "device/phase0_probe.json"
    @Volatile private var cached: DeviceCameraProfile? = null

    fun get(context: Context): DeviceCameraProfile = cached ?: synchronized(this) {
        cached ?: DeviceCameraProfile.fromJson(context.assets.open(ASSET).bufferedReader().use { it.readText() }).also { cached = it }
    }
}
