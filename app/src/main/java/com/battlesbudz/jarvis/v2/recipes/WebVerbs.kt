package com.battlesbudz.jarvis.v2.recipes

import java.io.File
import java.net.URI

object WebVerbs {
    val MODES = setOf("hidden", "chrome", "blocked")
    const val MAX_URL = 2048
    const val MAX_SCRIPT = 4000
    private val placeholder = Regex("^\\{[a-z][a-z0-9_]*}$")
    private val hostPattern = Regex("^[a-z0-9]([a-z0-9-]*[a-z0-9])?(\\.[a-z0-9]([a-z0-9-]*[a-z0-9])?)+$")

    private fun literal(value: String?): String? = value?.takeUnless { placeholder.matches(it) }
    private fun validUrl(url: String): Boolean = url.length <= MAX_URL && runCatching {
        val uri = URI(url)
        uri.scheme?.lowercase() in setOf("http", "https") && !uri.host.isNullOrBlank()
    }.getOrDefault(false)

    fun validateCapture(fields: Map<String, String>): List<String> = buildList {
        val url = fields["url"]
        if (url.isNullOrBlank()) add("web_capture needs url")
        else literal(url)?.let { if (!validUrl(it)) add("web_capture url must be an absolute http or https URL up to $MAX_URL characters") }
    }

    fun validateEvaluate(fields: Map<String, String>): List<String> = buildList {
        val url = fields["url"]
        if (url.isNullOrBlank()) add("web_evaluate_js needs url")
        else literal(url)?.let { if (!validUrl(it)) add("web_evaluate_js url must be an absolute http or https URL up to $MAX_URL characters") }
        val script = fields["script"]
        if (script.isNullOrBlank()) add("web_evaluate_js needs script")
        else literal(script)?.let { if (it.length > MAX_SCRIPT) add("web_evaluate_js script must be 1..$MAX_SCRIPT characters") }
    }

    fun validateSiteMode(fields: Map<String, String>): List<String> = buildList {
        val host = fields["host"]
        if (host.isNullOrBlank()) add("web_site_mode needs host")
        else literal(host)?.let { if (!hostPattern.matches(it.lowercase())) add("web_site_mode host must be a hostname without scheme, port, or path") }
        val action = fields["action"]
        if (action.isNullOrBlank()) add("web_site_mode needs action")
        else if (literal(action)?.let { it !in setOf("get", "set") } == true) add("web_site_mode action must be get or set")
        if (literal(action) == "set") {
            val mode = fields["mode"]
            if (mode.isNullOrBlank()) add("web_site_mode set needs mode")
            else if (literal(mode)?.let { it !in MODES } == true) add("web_site_mode mode must be hidden, chrome, or blocked")
        }
    }

    fun hostOf(url: String): String? = runCatching { URI(url).host?.lowercase()?.takeIf { it.isNotBlank() } }.getOrNull()

    private fun modeFile(root: File) = File(root, "site-modes.txt")
    private fun stored(root: File, host: String): String? = runCatching {
        modeFile(root).takeIf { it.isFile }?.readLines()?.asSequence()?.mapNotNull { line ->
            val split = line.indexOf('=')
            if (split <= 0) null else line.substring(0, split).trim().lowercase().takeIf { it == host }
                ?.let { line.substring(split + 1).trim().takeIf { mode -> mode in MODES } }
        }?.lastOrNull()
    }.getOrNull()

    fun siteMode(root: File, host: String): String = stored(root, host.lowercase()) ?: "hidden"

    fun getSiteMode(root: File, host: String): FileVerbResult {
        val normalized = host.lowercase()
        if (!hostPattern.matches(normalized)) return FileVerbResult(false, "web_site_mode host is invalid.")
        val value = stored(root, normalized)
        return FileVerbResult(true, "Site mode for $normalized: ${value ?: "hidden"}.${if (value == null) " (default)" else ""}")
    }

    fun setSiteMode(root: File, host: String, mode: String): FileVerbResult {
        val normalized = host.lowercase()
        if (!hostPattern.matches(normalized)) return FileVerbResult(false, "web_site_mode host is invalid.")
        if (mode !in MODES) return FileVerbResult(false, "web_site_mode mode is invalid.")
        return try {
            root.mkdirs()
            val file = modeFile(root)
            val lines = if (file.isFile) file.readLines() else emptyList()
            val preserved = lines.filter { line ->
                val split = line.indexOf('=')
                split <= 0 || line.substring(0, split).trim().lowercase() != normalized
            }
            val temp = File(root, "site-modes.txt.tmp")
            temp.writeText((preserved + "$normalized=$mode").joinToString("\n", postfix = "\n"))
            if (!temp.renameTo(file)) { file.writeText(temp.readText()); temp.delete() }
            if (stored(root, normalized) != mode) FileVerbResult(false, "Site mode for $normalized could not be verified.")
            else FileVerbResult(true, "Site mode for $normalized set to $mode (read back).")
        } catch (e: Exception) { FileVerbResult(false, "Site mode for $normalized could not be written: ${e.message ?: "write failed"}.") }
    }

    fun modeRefusal(root: File, url: String): String? {
        if (!validUrl(url)) return "Web URL is invalid; the hidden browser did not open it."
        val host = hostOf(url) ?: return "Web URL is invalid; the hidden browser did not open it."
        return when (siteMode(root, host)) {
            "hidden" -> null
            "blocked" -> "Site mode for $host is blocked; the hidden browser did not open it."
            "chrome" -> "Site mode for $host is chrome; use a Chrome recipe (open_url) instead — the hidden browser did not open it."
            else -> null
        }
    }

    data class PageResult(val ok: Boolean, val title: String = "", val text: String = "", val finalUrl: String = "", val host: String = "", val error: String = "")
    fun captureMessage(result: PageResult): FileVerbResult {
        if (!result.ok) return FileVerbResult(false, "Web capture failed: ${result.error.take(500)}")
        val title = result.title.take(200)
        val body = result.text.take(8000)
        return FileVerbResult(true, "Captured ${hostOf(result.finalUrl) ?: "page"}: ${if (title.isBlank()) "" else "$title\n"}$body")
    }
    fun evaluateMessage(result: PageResult): FileVerbResult = if (result.ok)
        FileVerbResult(true, "JavaScript result from ${hostOf(result.finalUrl) ?: "page"}: ${result.text.take(MAX_SCRIPT)}")
    else FileVerbResult(false, "JavaScript evaluation failed: ${result.error.take(500)}")
}
