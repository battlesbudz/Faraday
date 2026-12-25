package com.battlesbudz.jarvis.v2.diagnostics

import com.battlesbudz.jarvis.v2.actions.CredentialBoundary
import org.junit.Assert.*
import org.junit.Test

class TraceExportTest {
    @Test fun masksSecretPairsBearerAndUrlCredentials() {
        listOf("password=secret-value", "door_token=secret-value", "api-key: secret-value",
            "Authorization: Bearer abc123", "https://alice:password123@example.com/path").forEach { input ->
            val result = TraceExport.redact(input)
            assertTrue("marker missing from $input", result.text.contains(CredentialBoundary.REDACTED))
            assertTrue("secret remains in $input", listOf("secret-value", "abc123", "alice:password123")
                .none { result.text.contains(it) })
            assertTrue(result.redactionCount >= 1)
        }
    }

    @Test fun keepsOrdinaryWordsValuesAndBuildText() {
        val input = "typing=fast spinner=on score=0.541 package=com.example.app build label release-42"
        assertEquals(input, TraceExport.redact(input).text)
    }

    @Test fun countsTwoSecretsAndHandlesEmptyInput() {
        val result = TraceExport.redact("password=one door_token=two")
        assertEquals(2, result.redactionCount)
        assertEquals("", TraceExport.redact("").text)
        assertEquals(0, TraceExport.redact("").redactionCount)
    }

    @Test fun countsPersonalMasksWithoutChangingCredentialCountSemantics() {
        val result = TraceExport.redact("recipient=Andrea email=avery@example.com outcome=Completed")
        assertEquals(2, result.redactionCount)
        assertFalse(result.text.contains("Andrea"))
        assertFalse(result.text.contains("avery@example.com"))
        assertTrue(result.text.contains("outcome=Completed"))
    }

    @Test fun traceExportRedactsAndTruncatesTheBody() {
        val input = "door_token=planted-secret-value\n${"x".repeat(100)}"
        val output = TraceExport.traceExport(input, 1234)
        assertTrue(output.startsWith("Faraday redacted trace export\ngeneratedAtMs=1234\n"))
        assertTrue(output.contains("(1 masked)."))
        assertFalse(output.contains("planted-secret-value"))
        assertTrue(output.contains(CredentialBoundary.REDACTED))
        assertTrue(TraceExport.traceExport(input, 1234, 20).contains("[trace truncated at 20 characters]"))
    }

    @Test fun falsePositiveWordsStayReadableAndExplanationsAreNotExported() {
        val input = "typing=fast spinner=on score=0.541 package=com.example.app build=release-42"
        val output = TraceExport.traceExport(input, 7)
        assertTrue(output.contains(input))
        assertFalse(output.contains("Permissions Faraday asks for"))
        assertFalse(output.contains("Backup and encryption posture"))
    }

    @Test fun assembledCopySectionsAreMaskedTogether() {
        val assembled = "recorder password=rec-secret\n\n" +
            "handoff Bearer handoff-secret\n\n" +
            "privilege api-key=priv-secret\n\n" +
            "sandbox https://person:url-secret@example.test\n\n" +
            "code typing=normal build=release-12"
        val exported = TraceExport.traceExport(assembled, 99)
        listOf("rec-secret", "handoff-secret", "priv-secret", "person:url-secret").forEach {
            assertFalse("copy retained $it", exported.contains(it))
        }
        assertTrue(exported.contains("typing=normal build=release-12"))
        assertTrue(exported.contains("(4 masked)."))
    }
}
