package com.motionscout.ui

import android.content.pm.PackageManager
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * MASTER_PROMPT rule 7: no network permission. Robolectric reads the merged manifest (the app's and its libraries'),
 * so a library that adds one fails this test. The Phase 9 review found ACCESS_NETWORK_STATE from media3-common
 * (CameraX camera-view → camera-video), in the APK since Phase 1 (D-052).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class NoNetworkPermissionTest {
    @Test fun noNetworkPermissionInTheMergedManifest() {
        val app = RuntimeEnvironment.getApplication()
        val requested = app.packageManager.getPackageInfo(app.packageName, PackageManager.GET_PERMISSIONS).requestedPermissions.orEmpty().toList()
        println("requested permissions: $requested")
        val network = requested.filter { p -> listOf("INTERNET", "NETWORK", "WIFI", "BLUETOOTH", "NEARBY").any { it in p } }
        assertTrue("network permissions: $network", network.isEmpty())
        assertTrue(requested.contains(android.Manifest.permission.CAMERA))
    }
}
