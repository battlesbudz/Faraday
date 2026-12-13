package com.battlesbudz.jarvis.v2.actions

import android.content.Intent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AssistantLaunchVerificationTest {
    private fun launch(
        assistantResult: ExecutionResult,
        verification: LaunchVerification,
        verifierCalls: MutableList<String>
    ): ExecutionResult {
        val context = RuntimeEnvironment.getApplication()
        val executor = AndroidMobileActionExecutor(
            context = context,
            canLaunchDirectly = { false },
            assistantBindingAvailable = { true },
            assistantLaunch = { _, _ -> assistantResult },
            overlayExempt = { false },
            launchVerifier = LaunchVerifier { pkg, label ->
                verifierCalls += "$pkg:$label"
                verification
            }
        )
        val method = AndroidMobileActionExecutor::class.java.getDeclaredMethod(
            "launchViaRoute", Intent::class.java, String::class.java, String::class.java,
            Boolean::class.javaPrimitiveType)
        method.isAccessible = true
        return method.invoke(executor, Intent(), "Faraday", "com.example.faraday", true) as ExecutionResult
    }

    @Test fun assistantRouteVerifiedOpeningSucceeds() {
        val calls = mutableListOf<String>()
        val result = launch(assistantSubmittedLaunchReceipt("Faraday"), LaunchVerification.Verified, calls)
        assertEquals(ExecutionResult.Outcome.SUCCEEDED, result.outcome)
        assertEquals("Opened Faraday.", result.message)
        assertEquals(listOf("com.example.faraday:Faraday"), calls)
    }

    @Test fun assistantRouteUnconfirmedReturnsOriginalReceipt() {
        val original = assistantSubmittedLaunchReceipt("Faraday")
        val calls = mutableListOf<String>()
        val result = launch(original, LaunchVerification.Unconfirmed("not observed"), calls)
        assertEquals(ExecutionResult.Outcome.UNKNOWN_COMPLETION, result.outcome)
        assertEquals(original.message, result.message)
        assertEquals(1, calls.size)
    }

    @Test fun failedAssistantHandoffSkipsVerifier() {
        val original = assistantRejectedLaunchReceipt("Faraday", "handoff rejected")
        val calls = mutableListOf<String>()
        val result = launch(original, LaunchVerification.Verified, calls)
        assertEquals(ExecutionResult.Outcome.FAILED, result.outcome)
        assertEquals(original.message, result.message)
        assertTrue(calls.isEmpty())
    }
}
