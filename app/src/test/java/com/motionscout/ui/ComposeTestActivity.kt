package com.motionscout.ui

import android.content.pm.ActivityInfo
import androidx.activity.ComponentActivity
import org.junit.rules.ExternalResource
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf

/**
 * Phase 9 (D-052): declares the activity `createComposeRule()` starts (androidx ComponentActivity) in Robolectric's
 * package manager, for the tests only. The usual way, the `ui-test-manifest` library, would add it to the debug APK the
 * phone runs, and that library declares it `exported="true"`. Must run before the compose rule (`order = 0`).
 */
class ComposeTestActivity : ExternalResource() {
    override fun before() {
        val app = RuntimeEnvironment.getApplication()
        shadowOf(app.packageManager).addOrUpdateActivity(ActivityInfo().apply {
            name = ComponentActivity::class.java.name
            packageName = app.packageName
            exported = false
        })
    }
}
