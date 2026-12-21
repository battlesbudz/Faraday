package com.battlesbudz.jarvis.v2.knowledge

import java.io.File
import java.nio.charset.StandardCharsets

/** A knowledge pack is a short set of verified facts about an app or website. This library is not yet wired into the model prompt. */
enum class KnowledgePackKind(val wireName: String) {
    APP("app"), WEBSITE("website"), SKILL("skill"),
}

/** A named deep link into a screen or location in a knowledge pack's app or site. */
data class KnowledgePackDeepLink(val name: String, val uri: String)

/** Facts about an app, website, or skill. This library is not yet wired into the model prompt. */
data class KnowledgePack(
    val id: String,
    val kind: KnowledgePackKind,
    val title: String,
    val description: String,
    val packageName: String? = null,
    val site: String? = null,
    val aliases: List<String> = emptyList(),
    val paceCareful: Boolean = false,
    val deepLinks: List<KnowledgePackDeepLink> = emptyList(),
    val body: String,
) {
    /** Render this pack in its canonical plain text format. */
    fun toText(): String {
        val headers = mutableListOf(
            "id: $id",
            "kind: ${kind.wireName}",
            "title: $title",
            "description: $description",
        )
        packageName?.let { headers += "package: $it" }
        site?.let { headers += "site: $it" }
        if (aliases.isNotEmpty()) headers += "aliases: ${aliases.joinToString(", ")}"
        if (paceCareful) headers += "pace: careful"
        if (deepLinks.isNotEmpty()) headers += "deep_links: ${deepLinks.joinToString("; ") { "${it.name}=${it.uri}" }}"
        return "---\n${headers.joinToString("\n")}\n---\n$body"
    }
}

/** Parses and validates plain text knowledge packs without depending on Android. */
object KnowledgePackParser {
    private val idPattern = Regex("[a-z0-9][a-z0-9-]{0,63}")
    private val packagePattern = Regex("[a-zA-Z][a-zA-Z0-9_]*(\\.[a-zA-Z][a-zA-Z0-9_]*)+")
    private val sitePattern = Regex("[A-Za-z0-9](?:[A-Za-z0-9-]{0,61}[A-Za-z0-9])?(?:\\.[A-Za-z0-9](?:[A-Za-z0-9-]{0,61}[A-Za-z0-9])?)*")
    private val deepLinkNamePattern = Regex("[a-z0-9][a-z0-9_-]*")

    /** Parse a fenced header and factual body, rejecting malformed or unsupported fields. */
    fun parse(text: String): KnowledgePack {
        require(text.startsWith("---\n") || text == "---") { "knowledge pack: missing opening fence" }
        val lines = text.split('\n')
        val values = linkedMapOf<String, String>()
        var closingIndex = -1
        for (index in 1 until lines.size) {
            val line = lines[index].removeSuffix("\r")
            if (line == "---") {
                closingIndex = index
                break
            }
            require(line.isNotEmpty()) { "knowledge pack: blank line in header" }
            val separator = line.indexOf(": ")
            require(separator > 0) { "knowledge pack: malformed header line '$line'" }
            val key = line.substring(0, separator)
            val value = line.substring(separator + 2)
            require(key in setOf("id", "kind", "title", "description", "package", "site", "aliases", "pace", "deep_links")) {
                "knowledge pack: unknown header key '$key'"
            }
            require(key !in values) { "knowledge pack: duplicate header key '$key'" }
            require(value.isNotEmpty()) { "knowledge pack: empty value for '$key'" }
            values[key] = value
        }
        require(closingIndex >= 0) { "knowledge pack: missing closing fence" }
        val body = if (closingIndex + 1 < lines.size) lines.subList(closingIndex + 1, lines.size).joinToString("\n") else ""
        val kindValue = values["kind"]
        val kind = KnowledgePackKind.values().firstOrNull { it.wireName == kindValue }
            ?: throw IllegalArgumentException(if (kindValue == null) "knowledge pack: missing required key 'kind'" else "knowledge pack: invalid kind '$kindValue'")
        val pack = KnowledgePack(
            id = required(values, "id"),
            kind = kind,
            title = required(values, "title"),
            description = required(values, "description"),
            packageName = values["package"],
            site = values["site"],
            aliases = values["aliases"]?.split(',')?.map(String::trim) ?: emptyList(),
            paceCareful = when (val pace = values["pace"]) {
                null, "normal" -> false
                "careful" -> true
                else -> throw IllegalArgumentException("knowledge pack: invalid pace '$pace'")
            },
            deepLinks = values["deep_links"]?.split(';')?.map { entry ->
                val split = entry.indexOf('=')
                require(split > 0 && split < entry.lastIndex) { "knowledge pack: invalid deep link '$entry'" }
                KnowledgePackDeepLink(entry.substring(0, split).trim(), entry.substring(split + 1).trim())
            } ?: emptyList(),
            body = body,
        )
        validate(pack)
        return pack
    }

    /** Check all field rules for a pack created directly in Kotlin. */
    fun validate(pack: KnowledgePack) {
        require(idPattern.matches(pack.id)) { "knowledge pack: invalid id '${pack.id}'" }
        require(pack.title.isNotEmpty() && pack.title.length <= 80 && !pack.title.contains('\n') && !pack.title.contains('\r')) {
            "knowledge pack: title must be a single line of at most 80 characters"
        }
        require(pack.description.isNotEmpty() && pack.description.length <= 200 && !pack.description.contains('\n') && !pack.description.contains('\r')) {
            "knowledge pack: description must be a single line of at most 200 characters"
        }
        pack.packageName?.let { require(packagePattern.matches(it)) { "knowledge pack: invalid package '$it'" } }
        pack.site?.let { require(sitePattern.matches(it) && !it.contains("://") && !it.contains('/')) { "knowledge pack: invalid site '$it'" } }
        require(pack.aliases.size <= 8) { "knowledge pack: aliases may contain at most 8 entries" }
        pack.aliases.forEach { require(it.isNotEmpty() && it == it.trim() && !it.contains(',') && !it.contains('\n')) { "knowledge pack: invalid alias '$it'" } }
        require(pack.deepLinks.size <= 16) { "knowledge pack: deep_links may contain at most 16 entries" }
        val deepLinkNames = mutableSetOf<String>()
        pack.deepLinks.forEach { link ->
            require(deepLinkNamePattern.matches(link.name)) { "knowledge pack: invalid deep link name '${link.name}'" }
            require(deepLinkNames.add(link.name)) { "knowledge pack: duplicate deep link name '${link.name}'" }
            require(link.uri.contains(':') && link.uri.substringBefore(':').matches(Regex("[A-Za-z][A-Za-z0-9+.-]*")) && link.uri.none(Char::isWhitespace)) {
                "knowledge pack: invalid deep link uri '${link.uri}'"
            }
        }
        require(pack.body.trim().isNotEmpty()) { "knowledge pack: body must not be empty" }
        require(pack.body.length <= 2500) { "knowledge pack: body must be at most 2500 characters" }
    }

    private fun required(values: Map<String, String>, key: String): String =
        values[key] ?: throw IllegalArgumentException("knowledge pack: missing required key '$key'")
}

/** The compact facts shown before the full body is requested. */
data class KnowledgePackSummary(
    val id: String,
    val kind: KnowledgePackKind,
    val title: String,
    val description: String,
    val packageName: String?,
    val site: String?,
    val aliases: List<String>,
    val paceCareful: Boolean,
)

/** Return the header facts suitable for a catalog. */
fun KnowledgePack.summary(): KnowledgePackSummary =
    KnowledgePackSummary(id, kind, title, description, packageName, site, aliases, paceCareful)

/** A filename and parse failure discovered while reading the library. */
data class KnowledgePackLoadError(val fileName: String, val error: String)

/** The readable packs and any damaged files found in the library. */
data class KnowledgePackIndex(val packs: List<KnowledgePackSummary>, val errors: List<KnowledgePackLoadError>)

/** Reads and writes knowledge packs in a directory using one .pack file per id. */
class KnowledgePackStore(private val root: File) {
    /** Validate and atomically replace the file for this pack. */
    fun save(pack: KnowledgePack): File {
        KnowledgePackParser.validate(pack)
        if (!root.exists() && !root.mkdirs()) throw IllegalArgumentException("knowledge pack: could not create directory '${root.path}'")
        val destination = File(root, "${pack.id}.pack")
        var temp: File? = null
        try {
            val tempFile = File.createTempFile(".${pack.id}-", ".tmp", root)
            temp = tempFile
            tempFile.writeText(pack.toText(), StandardCharsets.UTF_8)
            if (!tempFile.renameTo(destination)) throw IllegalStateException("rename failed")
            return destination
        } catch (error: Exception) {
            temp?.delete()
            throw IllegalArgumentException("knowledge pack: could not atomically save '${destination.name}'", error)
        }
    }

    /** Read one pack, returning null when its file does not exist. */
    fun read(id: String): KnowledgePack? {
        validateId(id)
        val file = File(root, "$id.pack")
        if (!file.isFile) return null
        return try {
            KnowledgePackParser.parse(file.readText(StandardCharsets.UTF_8))
        } catch (error: IllegalArgumentException) {
            throw IllegalArgumentException("knowledge pack file '${file.name}': ${error.message}", error)
        }
    }

    /** Delete a pack file, returning false when it was absent. */
    fun delete(id: String): Boolean {
        validateId(id)
        val file = File(root, "$id.pack")
        return if (!file.isFile) false else file.delete()
    }

    /** Read all pack files, retaining good entries when another file is corrupt. */
    fun index(): KnowledgePackIndex {
        val files = root.listFiles { file -> file.isFile && file.name.endsWith(".pack") } ?: return KnowledgePackIndex(emptyList(), emptyList())
        val packs = mutableListOf<KnowledgePackSummary>()
        val errors = mutableListOf<KnowledgePackLoadError>()
        files.sortedBy { it.name }.forEach { file ->
            try {
                val pack = KnowledgePackParser.parse(file.readText(StandardCharsets.UTF_8))
                if (file.name != "${pack.id}.pack") {
                    errors += KnowledgePackLoadError(file.name, "knowledge pack: id '${pack.id}' does not match file name '${file.name}'")
                } else {
                    packs += pack.summary()
                }
            } catch (error: Exception) {
                errors += KnowledgePackLoadError(file.name, error.message ?: "knowledge pack: could not read file")
            }
        }
        return KnowledgePackIndex(
            packs.sortedWith(compareBy<KnowledgePackSummary>({ it.kind.wireName }, { it.title.lowercase() }, { it.id })),
            errors,
        )
    }

    /** Find the first summary with an exact Android package name. */
    fun findByPackage(packageName: String): KnowledgePackSummary? = index().packs.firstOrNull { it.packageName == packageName }

    private fun validateId(id: String) {
        if (!Regex("[a-z0-9][a-z0-9-]{0,63}").matches(id)) throw IllegalArgumentException("knowledge pack: invalid id '$id'")
    }
}

/** The result of asking the disclosure API for catalog or full pack text. */
data class KnowledgePackDisclosureResult(val ok: Boolean, val text: String, val error: String)

/** Offers pack summaries first and a full fact sheet only when requested by id. */
object KnowledgePackDisclosure {
    /** Render summaries without including any pack bodies. */
    fun catalogText(packs: List<KnowledgePackSummary>, maxEntries: Int = 50): String {
        if (packs.isEmpty()) return ""
        val limit = maxEntries.coerceAtLeast(0)
        val lines = mutableListOf("Knowledge packs describe apps and sites; request the full pack by id before working in that app or site.")
        packs.take(limit).forEach { pack ->
            val location = buildString {
                pack.packageName?.let { append(" package=$it") }
                pack.site?.let { append(" site=$it") }
            }
            lines += "- [${pack.id}] ${pack.title} (${pack.kind.wireName}): ${pack.description}$location"
        }
        if (packs.size > limit) lines += "${packs.size - limit} more knowledge packs exist."
        return lines.joinToString("\n")
    }

    /** Return a full rendered fact sheet, or a named error without throwing. */
    fun readText(store: KnowledgePackStore, id: String): KnowledgePackDisclosureResult {
        if (!Regex("[a-z0-9][a-z0-9-]{0,63}").matches(id)) {
            return KnowledgePackDisclosureResult(false, "", "knowledge pack: invalid id '$id'")
        }
        return try {
            val pack = store.read(id) ?: return KnowledgePackDisclosureResult(false, "", "knowledge pack: id '$id' not found")
            val lines = mutableListOf(pack.title, "kind: ${pack.kind.wireName}")
            pack.packageName?.let { lines += "package: $it" }
            pack.site?.let { lines += "site: $it" }
            if (pack.aliases.isNotEmpty()) lines += "aliases: ${pack.aliases.joinToString(", ")}"
            if (pack.paceCareful) lines += "pace: careful"
            pack.deepLinks.forEach { lines += "${it.name} -> ${it.uri}" }
            lines += pack.body
            KnowledgePackDisclosureResult(true, lines.joinToString("\n"), "")
        } catch (error: Exception) {
            KnowledgePackDisclosureResult(false, "", "knowledge pack: id '$id' could not be read: ${error.message}")
        }
    }
}
