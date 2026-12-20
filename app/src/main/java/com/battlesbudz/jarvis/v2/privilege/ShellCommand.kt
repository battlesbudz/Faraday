package com.battlesbudz.jarvis.v2.privilege

import java.io.ByteArrayOutputStream
import java.util.concurrent.TimeUnit

data class ShellCommandResult(val exitCode: Int, val stdout: String, val stderr: String, val timedOut: Boolean = false, val truncated: Boolean = false)

object ShellCommandPolicy {
    const val MAX_COMMAND_CHARS = 2000
    const val MIN_TIMEOUT_MS = 100
    const val MAX_TIMEOUT_MS = 60000
    const val DEFAULT_TIMEOUT_MS = 15000
    const val MAX_OUTPUT_CHARS = 65536
    private const val REDACTED = "[REDACTED]"

    fun invalidReason(command: String?, timeoutMs: Int): String? = when {
        command == null || command.isBlank() -> "command is blank"
        command.length > MAX_COMMAND_CHARS -> "command exceeds $MAX_COMMAND_CHARS characters"
        command.any { it.code < 32 && it != '\n' && it != '\t' || it.code == 127 } -> "command contains a control character"
        timeoutMs !in MIN_TIMEOUT_MS..MAX_TIMEOUT_MS -> "timeout_ms must be $MIN_TIMEOUT_MS..$MAX_TIMEOUT_MS"
        else -> null
    }

    fun redact(text: String): String {
        var out = text
        out = Regex("(?i)(\\b(?:password|passwd|token|secret|api_key|apikey|authorization|credential)\\b\\s*[=:]\\s*)(\"(?:\\\\.|[^\"])*\"|'(?:\\\\.|[^'])*'|[^\\s,;]+)")
            .replace(out) { it.groupValues[1] + REDACTED }
        out = Regex("(?i)(\\bBearer\\s+)[A-Za-z0-9._~+/=-]+")
            .replace(out) { it.groupValues[1] + REDACTED }
        out = Regex("([A-Za-z][A-Za-z0-9+.-]*://)([^/@\\s:]+(?::[^/@\\s]*)?)@")
            .replace(out) { it.groupValues[1] + REDACTED + "@" }
        return out
    }

    fun irreversibleFlags(command: String): List<String> {
        val checks = listOf(
            "rm -rf" to Regex("(?i)\\brm\\s+(?=[^;&|\\n]*-[a-z]*r)(?=[^;&|\\n]*-[a-z]*f)[^;&|\\n]*"),
            "mkfs" to Regex("(?i)\\bmkfs(?:\\.[a-z0-9]+)?\\b"),
            "dd of=" to Regex("(?i)\\bdd\\b[^;&|]*\\bof\\s*="),
            "reboot" to Regex("(?i)\\breboot\\b"), "shutdown" to Regex("(?i)\\bshutdown\\b"),
            "pm uninstall/clear" to Regex("(?i)\\bpm\\s+(?:uninstall|clear)\\b"),
            "settings put secure" to Regex("(?i)\\bsettings\\s+put\\s+secure\\b"),
            "svc data/wifi disable" to Regex("(?i)\\bsvc\\s+(?:data|wifi)\\s+disable\\b"),
            "killall" to Regex("(?i)\\bkillall\\b"),
            "recursive chmod/chown on system paths" to Regex("(?i)\\b(?:chmod|chown)\\b[^;&|]*-R[^;&|]*(?:/(?:system|vendor|product|data/system)(?:/|\\b))"),
            "write to /dev" to Regex("(?:>|>>|\\bof=)\\s*/dev/"),
            "fork bomb" to Regex(":\\(\\)\\s*\\{[^}]*:&[^}]*\\}\\s*;\\s*:")
        )
        return checks.filter { it.second.containsMatchIn(command) }.map { it.first }
    }

    fun run(command: String, timeoutMs: Int, shell: List<String> = listOf("sh", "-c")): ShellCommandResult {
        invalidReason(command, timeoutMs)?.let { return ShellCommandResult(-1, "", "invalid_input: $it") }
        return try {
            val process = ProcessBuilder(shell + command).start()
            val stdout = Capture(process.inputStream)
            val stderr = Capture(process.errorStream)
            val outThread = Thread(stdout, "shell-command-stdout").apply { isDaemon = true; start() }
            val errThread = Thread(stderr, "shell-command-stderr").apply { isDaemon = true; start() }
            val done = process.waitFor(timeoutMs.toLong(), TimeUnit.MILLISECONDS)
            if (!done) {
                process.destroy()
                if (!process.waitFor(150, TimeUnit.MILLISECONDS)) process.destroyForcibly()
                process.waitFor(500, TimeUnit.MILLISECONDS)
            }
            outThread.join(500); errThread.join(500)
            ShellCommandResult(if (done) process.exitValue() else -1, stdout.text(), stderr.text(), !done, stdout.truncated || stderr.truncated)
        } catch (t: Throwable) {
            ShellCommandResult(-1, "", t.message ?: t.javaClass.simpleName)
        }
    }

    private class Capture(private val input: java.io.InputStream) : Runnable {
        private val bytes = ByteArrayOutputStream()
        @Volatile var truncated = false
            private set
        override fun run() {
            try {
                val buffer = ByteArray(4096)
                while (true) {
                    val n = input.read(buffer)
                    if (n < 0) break
                    val room = MAX_OUTPUT_CHARS - bytes.size()
                    if (room > 0) bytes.write(buffer, 0, minOf(room, n))
                    if (n > room) truncated = true
                }
            } catch (_: Throwable) { }
        }
        @Synchronized fun text(): String = String(bytes.toByteArray(), Charsets.UTF_8)
    }
}
