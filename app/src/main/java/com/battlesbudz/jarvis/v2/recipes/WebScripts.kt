package com.battlesbudz.jarvis.v2.recipes

import java.io.File

/** Workspace-backed saved page scripts and per-site named commands. */
object WebScripts {
    private val namePattern = Regex("^[a-z][a-z0-9_-]{0,63}$")
    private val hostPattern = Regex("^[a-z0-9]([a-z0-9-]*[a-z0-9])?(\\.[a-z0-9]([a-z0-9-]*[a-z0-9])?)+$")
    private val placeholder = Regex("^\\{[a-z][a-z0-9_]*}$")
    private val controlOrSpace = Regex("[\\s\\p{Cntrl}]")
    private fun literal(value: String?): String? = value?.takeUnless { placeholder.matches(it) }
    private fun validName(value: String) = namePattern.matches(value)
    private fun validHost(value: String) = hostPattern.matches(value.lowercase())
    private fun validUrl(value: String): Boolean = value.length <= WebVerbs.MAX_URL &&
        WebVerbs.hostOf(value) != null && runCatching {
            val scheme = java.net.URI(value).scheme?.lowercase()
            scheme == "http" || scheme == "https"
        }.getOrDefault(false)

    fun validateScript(fields: Map<String, String>): List<String> = buildList {
        val action = fields["action"]
        if (action.isNullOrBlank()) add("web_script needs action")
        else if (literal(action)?.let { it !in setOf("save", "list", "run", "delete") } == true) add("web_script action must be save, list, run, or delete")
        val concrete = literal(action)
        if (concrete in setOf("save", "run", "delete")) {
            val name = fields["name"]
            if (name.isNullOrBlank()) add("web_script $concrete needs name")
            else literal(name)?.let { if (!validName(it)) add("web_script name is invalid") }
        }
        if (concrete == "save") {
            val script = fields["script"]
            if (script.isNullOrBlank()) add("web_script save needs script")
            else literal(script)?.let { if (it.length !in 1..WebVerbs.MAX_SCRIPT) add("web_script script must be 1..${WebVerbs.MAX_SCRIPT} characters") }
        }
        if (concrete == "run") {
            val url = fields["url"]
            if (url.isNullOrBlank()) add("web_script run needs url")
            else literal(url)?.let { if (!validUrl(it)) add("web_script url must be an absolute http or https URL up to ${WebVerbs.MAX_URL} characters") }
        }
    }

    fun validateSiteCommand(fields: Map<String, String>): List<String> = buildList {
        val action = fields["action"]
        if (action.isNullOrBlank()) add("web_site_command needs action")
        else if (literal(action)?.let { it !in setOf("list", "add", "remove", "run") } == true) add("web_site_command action must be list, add, remove, or run")
        val concrete = literal(action)
        val host = fields["host"]
        if (concrete in setOf("add", "remove", "run")) {
            if (host.isNullOrBlank()) add("web_site_command $concrete needs host")
            else literal(host)?.let { if (!validHost(it)) add("web_site_command host must be a hostname without scheme, port, or path") }
        } else if (concrete == "list" && !host.isNullOrBlank()) literal(host)?.let { if (!validHost(it)) add("web_site_command host must be a hostname without scheme, port, or path") }
        if (concrete in setOf("add", "remove", "run")) {
            val name = fields["name"]
            if (name.isNullOrBlank()) add("web_site_command $concrete needs name")
            else literal(name)?.let { if (!validName(it)) add("web_site_command name is invalid") }
        }
        if (concrete == "add") {
            val kind = fields["kind"]
            if (kind.isNullOrBlank()) add("web_site_command add needs kind")
            else if (literal(kind)?.let { it !in setOf("script", "url") } == true) add("web_site_command kind must be script or url")
            val target = fields["target"]
            if (target.isNullOrBlank()) add("web_site_command add needs target")
            else literal(target)?.let { if (it.length > WebVerbs.MAX_URL || controlOrSpace.containsMatchIn(it)) add("web_site_command target is invalid") }
            if (literal(kind) == "script" && !target.isNullOrBlank()) literal(target)?.let { if (!validName(it)) add("web_site_command script target must be a valid script name") }
            if (literal(kind) == "url" && !target.isNullOrBlank()) literal(target)?.let {
                if (!validUrl(it)) add("web_site_command URL target must be an absolute http or https URL up to ${WebVerbs.MAX_URL} characters")
                val targetHost = WebVerbs.hostOf(it)
                val literalHost = literal(host)
                if (literalHost != null && targetHost != null && targetHost != literalHost.lowercase()) add("web_site_command URL target host must match host")
            }
        }
        if (concrete == "run") fields["url"]?.let { value ->
            if (value.isNotBlank()) literal(value)?.let { if (!validUrl(it)) add("web_site_command url must be an absolute http or https URL up to ${WebVerbs.MAX_URL} characters") }
        }
    }

    private fun scriptDir(root: File) = File(root, "web-scripts")
    private fun scriptFile(root: File, name: String) = File(scriptDir(root), "$name.js")

    private fun atomicWrite(root: File, file: File, text: String) {
        root.mkdirs(); file.parentFile?.mkdirs()
        val temp = File(file.parentFile, file.name + ".tmp")
        temp.writeText(text)
        if (!temp.renameTo(file)) { file.writeText(temp.readText()); temp.delete() }
    }

    fun saveScript(root: File, name: String, script: String): FileVerbResult { return try {
        if (!validName(name)) return FileVerbResult(false, "Script name is invalid.")
        if (script.isBlank() || script.length > WebVerbs.MAX_SCRIPT) return FileVerbResult(false, "Script must be 1..${WebVerbs.MAX_SCRIPT} characters.")
        val dir = scriptDir(root)
        if (dir.exists() && !dir.isDirectory) return FileVerbResult(false, "Saved script store is not a directory.")
        val files = if (dir.isDirectory) dir.listFiles() ?: return FileVerbResult(false, "Saved scripts could not be listed.") else emptyArray()
        val existing = files.count { it.isFile && it.name.matches(Regex("^[a-z][a-z0-9_-]{0,63}\\.js$")) }
        if (!scriptFile(root, name).exists() && existing >= 100) return FileVerbResult(false, "Saved script limit (100) reached.")
        val file = scriptFile(root, name)
        atomicWrite(root, file, script)
        if (!file.isFile || file.readText() != script) FileVerbResult(false, "Script $name could not be verified after write.")
        else FileVerbResult(true, "Saved script $name (${script.length} chars, read back).")
    } catch (e: Exception) { FileVerbResult(false, "Script $name could not be written: ${e.message ?: "write failed"}.") } }

    fun listScripts(root: File): FileVerbResult { return try {
        val dir = scriptDir(root)
        if (dir.exists() && !dir.isDirectory) return FileVerbResult(false, "Saved script store is not a directory.")
        val files = if (dir.isDirectory) dir.listFiles() ?: return FileVerbResult(false, "Saved scripts could not be listed.") else emptyArray()
        val items = files.filter { it.isFile && it.name.matches(Regex("^[a-z][a-z0-9_-]{0,63}\\.js$")) }
            .map { it.name.removeSuffix(".js") to it.length().coerceAtMost(Int.MAX_VALUE.toLong()).toInt() }.sortedBy { it.first }
        FileVerbResult(true, if (items.isEmpty()) "Saved scripts: none." else "Saved scripts:\n" + items.joinToString("\n") { "${it.first} (${it.second} chars)" })
    } catch (e: Exception) { FileVerbResult(false, "Saved scripts could not be listed: ${e.message ?: "read failed"}.") } }

    fun loadScript(root: File, name: String): String? { return runCatching {
        if (!validName(name)) return null
        scriptFile(root, name).takeIf { it.isFile }?.readText()?.takeIf { it.isNotBlank() && it.length <= WebVerbs.MAX_SCRIPT }
    }.getOrNull() }

    fun deleteScript(root: File, name: String): FileVerbResult { return try {
        if (!validName(name)) return FileVerbResult(false, "Script name is invalid.")
        val file = scriptFile(root, name)
        if (!file.isFile) return FileVerbResult(false, "No saved script named $name.")
        if (!file.delete() || file.exists()) FileVerbResult(false, "Script $name could not be deleted.")
        else FileVerbResult(true, "Deleted script $name.")
    } catch (e: Exception) { FileVerbResult(false, "Script $name could not be deleted: ${e.message ?: "delete failed"}.") } }

    data class SiteCommand(val host: String, val name: String, val kind: String, val target: String)
    private fun registry(root: File) = File(root, "site-commands.txt")
    private fun parse(line: String): SiteCommand? {
        val p = line.split('\t')
        if (p.size != 4) return null
        val (host, name, kind, target) = p
        if (!validHost(host) || !validName(name) || kind !in setOf("script", "url") || target.isBlank() || controlOrSpace.containsMatchIn(target)) return null
        if (kind == "script" && !validName(target)) return null
        if (kind == "url" && (!validUrl(target) || WebVerbs.hostOf(target) != host)) return null
        return SiteCommand(host, name, kind, target)
    }
    private fun commands(root: File): List<SiteCommand> = runCatching { registry(root).takeIf { it.isFile }?.readLines()?.mapNotNull(::parse).orEmpty() }.getOrDefault(emptyList())
    fun lookupSiteCommand(root: File, host: String, name: String): SiteCommand? = commands(root).lastOrNull { it.host == host.lowercase() && it.name == name }

    fun listSiteCommands(root: File, host: String?): FileVerbResult { return try {
        val filter = host?.takeIf { it.isNotBlank() }?.lowercase()
        val file = registry(root)
        if (file.exists() && !file.isFile) return FileVerbResult(false, "Site command registry is not a file.")
        val items = (if (file.isFile) file.readLines().mapNotNull(::parse) else emptyList())
            .filter { filter == null || it.host == filter }.sortedWith(compareBy<SiteCommand> { it.host }.thenBy { it.name })
        FileVerbResult(true, if (items.isEmpty()) if (filter == null) "Site commands: none." else "Site commands for $filter: none."
            else (if (filter == null) "Site commands:" else "Site commands for $filter:") + "\n" + items.joinToString("\n") { "${it.host} ${it.name} ${it.kind} ${it.target}" })
    } catch (e: Exception) { FileVerbResult(false, "Site commands could not be listed: ${e.message ?: "read failed"}.") } }

    fun addSiteCommand(root: File, host: String, name: String, kind: String, target: String): FileVerbResult { return try {
        val normalizedHost = host.lowercase()
        val errors = validateSiteCommand(mapOf("action" to "add", "host" to normalizedHost, "name" to name, "kind" to kind, "target" to target))
        if (errors.isNotEmpty()) return FileVerbResult(false, errors.joinToString("; ") + ".")
        val file = registry(root); val lines = if (file.isFile) file.readLines() else emptyList()
        val preserved = lines.filter { line -> parse(line)?.let { it.host == normalizedHost && it.name == name } != true }
        if (preserved.mapNotNull(::parse).size >= 200) return FileVerbResult(false, "Site command limit (200) reached.")
        atomicWrite(root, file, (preserved + listOf("$normalizedHost\t$name\t$kind\t$target")).joinToString("\n", postfix = "\n"))
        if (lookupSiteCommand(root, normalizedHost, name) != SiteCommand(normalizedHost, name, kind, target)) FileVerbResult(false, "Site command $normalizedHost $name could not be verified after write.")
        else FileVerbResult(true, "Site command $normalizedHost $name ($kind) saved (read back).")
    } catch (e: Exception) { FileVerbResult(false, "Site command $host $name could not be written: ${e.message ?: "write failed"}.") } }

    fun removeSiteCommand(root: File, host: String, name: String): FileVerbResult { return try {
        val normalizedHost = host.lowercase()
        if (!validHost(normalizedHost) || !validName(name)) return FileVerbResult(false, "Site command host or name is invalid.")
        if (lookupSiteCommand(root, normalizedHost, name) == null) return FileVerbResult(false, "No site command $name for $normalizedHost.")
        val file = registry(root); val lines = file.readLines()
        atomicWrite(root, file, lines.filter { line -> parse(line)?.let { it.host == normalizedHost && it.name == name } != true }.joinToString("\n", postfix = if (lines.isEmpty()) "" else "\n"))
        if (lookupSiteCommand(root, normalizedHost, name) != null) FileVerbResult(false, "Site command $normalizedHost $name could not be verified after removal.")
        else FileVerbResult(true, "Site command $normalizedHost $name removed.")
    } catch (e: Exception) { FileVerbResult(false, "Site command $host $name could not be removed: ${e.message ?: "delete failed"}.") } }
}
