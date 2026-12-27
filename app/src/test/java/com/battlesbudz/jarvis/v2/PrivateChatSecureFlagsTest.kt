package com.battlesbudz.jarvis.v2

import android.view.WindowManager
import com.battlesbudz.jarvis.v2.ui.SecureReasons
import com.battlesbudz.jarvis.v2.ui.secureFlagForReasons
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Incognito-only FLAG_SECURE: private conversations block screenshots and
 * screen recordings; normal conversations stay screenshottable.
 */
class PrivateChatSecureFlagsTest {
    @Test fun privateChatSetsSecureFlag() {
        assertEquals(WindowManager.LayoutParams.FLAG_SECURE, secureFlagForReasons(SecureReasons(privateChat = true)))
    }

    @Test fun normalChatClearsSecureFlag() {
        assertEquals(0, secureFlagForReasons(SecureReasons()))
    }

    @Test fun unlockEditingRestoresNormalChatAndPrivateChatSurvivesOverlap() {
        assertEquals(WindowManager.LayoutParams.FLAG_SECURE,
            secureFlagForReasons(SecureReasons(unlockVisibleEditing = true)))
        assertEquals(WindowManager.LayoutParams.FLAG_SECURE,
            secureFlagForReasons(SecureReasons(privateChat = true, unlockVisibleEditing = true)))
        assertEquals(WindowManager.LayoutParams.FLAG_SECURE,
            secureFlagForReasons(SecureReasons(privateChat = true, unlockVisibleEditing = false)))
    }
}
