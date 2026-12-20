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

    @Test fun listsTheDeclaredPermissionsAndBackupPosture() {
        val items = TraceExport.PERMISSIONS
        assertEquals(19, items.size)
        assertEquals(19, items.map { it.name }.distinct().size)
        assertTrue(items.all { it.name.startsWith("android.permission.") })
        assertTrue(items.any { it.name.endsWith("SCHEDULE_EXACT_ALARM") })
        assertTrue(items.any { it.name.endsWith("WAKE_LOCK") })
        assertTrue(items.all { it.why.isNotBlank() })
        assertTrue(items.all { it.kind in setOf("runtime", "special", "normal") })
        val section = TraceExport.permissionAndBackupSection()
        assertTrue(section.contains("Permissions Faraday asks for (19)"))
        assertTrue(section.contains("android.permission.RECORD_AUDIO"))
        assertTrue(section.contains("allowBackup=false"))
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
}
