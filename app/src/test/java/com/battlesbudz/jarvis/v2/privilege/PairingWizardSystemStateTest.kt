package com.battlesbudz.jarvis.v2.privilege

import android.content.ComponentName
import android.content.Context
import android.provider.Settings
import androidx.test.core.app.ApplicationProvider
import com.battlesbudz.jarvis.v2.actions.ScreenControlService
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PairingWizardSystemStateTest {
    private val context: Context get() = ApplicationProvider.getApplicationContext()

    @After fun tearDown() {
        Settings.Secure.putString(
            context.contentResolver,
            Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES,
            "",
        )
    }

    @Test fun enabledScreenControlSettingCountsWithoutAServiceInstance() {
        assertNull(ScreenControlService.pairingReaderInstance())
        val component = ComponentName(context, ScreenControlService::class.java).flattenToString()
        Settings.Secure.putString(
            context.contentResolver,
            Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES,
            component,
        )

        assertTrue(PairingWizardSystemState.read(context).accessibilityRunning)

        Settings.Secure.putString(
            context.contentResolver,
            Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES,
            "",
        )
        assertFalse(PairingWizardSystemState.read(context).accessibilityRunning)
    }
}
