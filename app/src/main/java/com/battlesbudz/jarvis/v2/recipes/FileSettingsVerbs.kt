package com.battlesbudz.jarvis.v2.recipes

import java.io.File

data class FileVerbResult(val ok: Boolean, val message: String)

object WorkspaceFiles {
    const val MAX_READ_CHARS = 20000
    const val MAX_WRITE_CHARS = 10000
    const val MAX_SEARCH_RESULTS = 50
    const val MAX_SEARCH_FILE_BYTES = 262144L
    private const val MAX_WALKED_FILES = 2000
    private val opaque = Regex("(?<![A-Za-z0-9_+/=-])[A-Za-z0-9_+/=-]{40,}(?![A-Za-z0-9_+/=-])")
    private val assignment = Regex("(?im)^([^\\r\\n=:]*(?:token|password|secret|api_key|apikey|credential|auth)[^\\r\\n=:]*[=:]\\s*)([^\\r\\n]*)")
    private val bearer = Regex("(?i)\\bBearer\\s+[^\\s,;]+")

    fun resolve(root: File, relativePath: String): File? {
        if (relativePath.isBlank() || '\u0000' in relativePath || relativePath.startsWith('/') ||
            relativePath.startsWith('~') || Regex("^[A-Za-z]:").containsMatchIn(relativePath)) return null
        return runCatching {
            val base = root.canonicalFile
            val target = File(base, relativePath).canonicalFile
            if (target.path == base.path || target.path.startsWith(base.path + File.separator)) target else null
        }.getOrNull()
    }

    fun isSecretName(relativePath: String): Boolean = relativePath.split('/').any { raw ->
        val segment = raw.lowercase()
        segment in setOf(".env", ".ssh", ".aws", ".gnupg", ".netrc") ||
            listOf("secret", "token", "password", "passwd", "credential", "api_key", "apikey", "private_key").any(segment::contains) ||
            listOf(".pem", ".key", ".p12", ".keystore").any(segment::endsWith) ||
            segment.startsWith("id_rsa") || segment.startsWith("id_ed25519")
    }

    fun redactSecrets(text: String): String {
        val assignments = assignment.replace(text) { "${it.groupValues[1]}[redacted]" }
        return opaque.replace(bearer.replace(assignments) { "Bearer [redacted]" }) { "[redacted]" }
    }

    fun read(root: File, relativePath: String): FileVerbResult {
        val file = resolve(root, relativePath) ?: return FileVerbResult(false, "File path is outside the workspace or invalid.")
        if (isSecretName(relativePath) || isSecretName(file.relativeTo(root.canonicalFile).path)) return FileVerbResult(false, "Secret-named files cannot be read.")
        if (!file.exists() || !file.isFile) return FileVerbResult(false, "File was not found.")
        return runCatching {
            val bytes = ByteArray(8192)
            val count = file.inputStream().use { it.read(bytes) }
            if (bytes.take(if (count < 0) 0 else count).any { it == 0.toByte() }) return FileVerbResult(false, "Binary files cannot be read.")
            val text = file.readText(Charsets.UTF_8)
            val redacted = redactSecrets(text)
            val truncated = text.length > MAX_READ_CHARS || redacted.length > MAX_READ_CHARS
            FileVerbResult(true, if (truncated) redacted.take(MAX_READ_CHARS) + "\n[truncated]" else redacted)
        }.getOrElse { FileVerbResult(false, "File could not be read.") }
    }

    fun write(root: File, relativePath: String, text: String, append: Boolean): FileVerbResult {
        val file = resolve(root, relativePath) ?: return FileVerbResult(false, "File path is outside the workspace or invalid.")
        if (isSecretName(relativePath) || isSecretName(file.relativeTo(root.canonicalFile).path)) return FileVerbResult(false, "Secret-named files cannot be written.")
        if (text.length > MAX_WRITE_CHARS) return FileVerbResult(false, "Text exceeds the $MAX_WRITE_CHARS character limit.")
        return runCatching {
            val old = if (append && file.exists()) file.readText(Charsets.UTF_8) else ""
            if (old.length + text.length > 1_000_000) return FileVerbResult(false, "Combined file would exceed the size limit.")
            file.parentFile?.mkdirs()
            if (file.exists() && !file.isFile) return FileVerbResult(false, "Path is not a file.")
            val tmp = File.createTempFile(".faraday-", ".tmp", file.parentFile)
            try {
                tmp.writeText(old + text, Charsets.UTF_8)
                if (!tmp.renameTo(file)) return FileVerbResult(false, "File could not be saved.")
            } finally { tmp.delete() }
            FileVerbResult(true, "Wrote ${old.length + text.length} characters to $relativePath.")
        }.getOrElse { FileVerbResult(false, "File could not be written.") }
    }

    fun search(root: File, query: String, subPath: String?): FileVerbResult {
        if (query.isBlank() || query.length > 200) return FileVerbResult(false, "Search query must be 1-200 characters.")
        val start = if (subPath.isNullOrBlank()) root.canonicalFile else resolve(root, subPath)
            ?: return FileVerbResult(false, "Search path is outside the workspace or invalid.")
        if (subPath?.let(::isSecretName) == true) return FileVerbResult(true, "No matches.")
        if (!start.exists() || (!start.isDirectory && !start.isFile)) return FileVerbResult(false, "Search path was not found.")
        val hits = mutableListOf<String>()
        var walked = 0
        var capped = false
        fun walk(file: File) {
            if (hits.size >= MAX_SEARCH_RESULTS || walked >= MAX_WALKED_FILES) { capped = true; return }
            val relative = file.relativeTo(root.canonicalFile).path
            val confined = if (relative.isEmpty()) root.canonicalFile else resolve(root, relative)
            val targetRelative = if (confined == null) "" else confined.relativeTo(root.canonicalFile).path
            if (confined == null || confined.canonicalPath != file.canonicalPath || isSecretName(relative) || isSecretName(targetRelative)) return
            if (file.isDirectory) file.listFiles()?.forEach { walk(it) }
            else if (file.isFile) {
                walked++
                if (file.length() <= MAX_SEARCH_FILE_BYTES) runCatching {
                    val bytes = ByteArray(8192)
                    val count = file.inputStream().use { it.read(bytes) }
                    if (bytes.take(if (count < 0) 0 else count).none { it == 0.toByte() }) file.useLines(Charsets.UTF_8) { lines ->
                        lines.forEachIndexed { index, line ->
                            if (line.contains(query, true) && hits.size < MAX_SEARCH_RESULTS)
                                hits += "$relative:${index + 1}: ${redactSecrets(line).take(200)}"
                        }
                    }
                }
            }
        }
        walk(start)
        if (hits.size >= MAX_SEARCH_RESULTS || walked >= MAX_WALKED_FILES) capped = true
        val message = when {
            hits.isEmpty() -> "No matches."
            else -> hits.joinToString("\n")
        }
        val limitNotice = if (capped) "Search stopped at its file or result limit." else ""
        return FileVerbResult(true, message + when {
            limitNotice.isEmpty() -> ""
            hits.size >= MAX_SEARCH_RESULTS -> " $limitNotice"
            else -> "\n$limitNotice"
        })
    }
}

object FaradaySettings {
    val NAMES = listOf("torch", "brightness", "volume")
    fun describe(name: String): String? = when (name) {
        "torch" -> "on, off, or toggle"
        "brightness" -> "integer 0-100 (percent)"
        "volume" -> "integer level, 0 up to the device maximum"
        else -> null
    }
    fun validValue(name: String, value: String): Boolean = when (name) {
        "torch" -> value in RecipeFences.TORCH_STATES
        "brightness" -> RecipeFences.validBrightnessLevel(value)
        "volume" -> value.toIntOrNull()?.let { it in 0..100 } == true
        else -> false
    }
}
