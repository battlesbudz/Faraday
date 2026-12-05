package com.battlesbudz.jarvis.v2.diagnostics

import android.content.SharedPreferences
import java.lang.reflect.Proxy
import org.json.JSONArray
import org.junit.Assert.*
import org.junit.Test

class EngineBackendLogTest {
    @Test fun recordsOutcomesBoundsRetentionAndExportsPersistedRecords() {
        val prefs = preferences()
        EngineBackendLog.bindAndRestore(prefs)
        val error = IllegalStateException("requested GPU unavailable")
        EngineBackendLog.record("backend-log-success", "GPU", "GPU", "CPU", EngineBackendLog.Outcome.INITIALIZED)
        EngineBackendLog.record("backend-log-failure", "GPU", "NONE", "NONE", EngineBackendLog.Outcome.FAILED, error)

        val successLine = EngineBackendLog.lines().last { it.contains("model=backend-log-success") }
        val failureLine = EngineBackendLog.lines().last { it.contains("model=backend-log-failure") }
        assertTrue(successLine.contains("text=GPU vision=GPU audio=CPU"))
        assertTrue(successLine.endsWith("result=INITIALIZED"))
        assertTrue(failureLine.contains("result=FAILED error=IllegalStateException: requested GPU unavailable"))
        val failureJson = EngineBackendLog.json().let { array ->
            (0 until array.length()).map { array.getJSONObject(it) }.last { it.getString("modelId") == "backend-log-failure" }
        }
        assertEquals("FAILED", failureJson.getString("outcome"))
        assertEquals("GPU", failureJson.getString("requestedTextBackend"))
        assertEquals("IllegalStateException", failureJson.getString("errorClass"))
        assertEquals("requested GPU unavailable", failureJson.getString("errorMessage"))

        repeat(40) { index ->
            EngineBackendLog.record("backend-bound-$index", "CPU", "NONE", "NONE", EngineBackendLog.Outcome.INITIALIZED)
        }
        val bounded = EngineBackendLog.lines()
        assertEquals(32, bounded.size)
        assertFalse(bounded.any { it.contains("model=backend-log-success") || it.contains("model=backend-log-failure") })
        assertTrue(bounded.last().contains("model=backend-bound-39"))

        val recorder = DiagnosticRecorder(prefs, "backend-log-test")
        val text = recorder.snapshot()
        assertTrue(text.contains("Engine backend creations (latest 32):"))
        assertTrue(text.contains("model=backend-bound-39"))
        val exported = recorder.snapshotJson()
        assertTrue(exported.has("engineBackends"))
        assertEquals(32, exported.getJSONArray("engineBackends").length())

        val persisted = JSONArray(prefs.getString("engine_backend_records", "[]"))
        assertEquals(32, persisted.length())
        EngineBackendLog.bindAndRestore(prefs)
        assertEquals(32, EngineBackendLog.json().length())
    }

    private fun preferences(): SharedPreferences {
        val values = mutableMapOf<String, Any?>()
        lateinit var editor: SharedPreferences.Editor
        editor = Proxy.newProxyInstance(javaClass.classLoader, arrayOf(SharedPreferences.Editor::class.java)) { _, method, args ->
            when (method.name) {
                "putString" -> { values[args!![0] as String] = args[1]; editor }
                "remove" -> { values.remove(args!![0] as String); editor }
                "apply" -> null
                "commit" -> true
                else -> editor
            }
        } as SharedPreferences.Editor
        return Proxy.newProxyInstance(javaClass.classLoader, arrayOf(SharedPreferences::class.java)) { _, method, args ->
            when (method.name) {
                "edit" -> editor
                "getString" -> values[args!![0]] ?: args[1]
                else -> null
            }
        } as SharedPreferences
    }
}
