package com.battlesbudz.jarvis.v2.capsule

import androidx.test.core.app.ApplicationProvider
import android.content.Context
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class CapsuleSettingsTest {
    private val context: Context get() = ApplicationProvider.getApplicationContext()

    @Test fun modeDefaultsToAlwaysAndPersistsSelection() {
        context.getSharedPreferences("faraday_capsule", Context.MODE_PRIVATE).edit().clear().commit()
        assertEquals(CapsuleMode.Always, CapsuleSettings.mode(context))
        CapsuleSettings.setMode(context, CapsuleMode.DuringTasks)
        assertEquals(CapsuleMode.DuringTasks, CapsuleSettings.mode(context))
    }
}
