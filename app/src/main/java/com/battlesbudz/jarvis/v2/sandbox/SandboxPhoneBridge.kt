package com.battlesbudz.jarvis.v2.sandbox

import com.battlesbudz.jarvis.v2.recipes.Recipe
import com.battlesbudz.jarvis.v2.recipes.RecipeInputValidation
import com.battlesbudz.jarvis.v2.recipes.RecipeInputs
import com.battlesbudz.jarvis.v2.recipes.RecipeOutcome
import com.battlesbudz.jarvis.v2.recipes.RecipeRunResult
import com.battlesbudz.jarvis.v2.recipes.RecipeStatus
import java.io.File
import java.security.SecureRandom

interface SandboxPhoneBridgeHandler {
    fun listRecipes(): List<Recipe>
    fun runRecipe(name: String, slots: Map<String, String>, surface: String): RecipeRunResult
}

/** A file mailbox inside the workspace, polled only for this sandbox run. */
class SandboxPhoneBridgeSession private constructor(
    private val runDir: File,
    private val helper: File,
    private val lock: File,
    private val handler: SandboxPhoneBridgeHandler,
    private val diagnostics: (String) -> Unit,
) {
    val guestBinDir = "/workspace/.faraday-bridge/bin"
    private val requests = File(runDir, "requests")
    private val responses = File(runDir, "responses")
    @Volatile private var stopped = false
    @Volatile internal var servedCount = 0
        private set
    private val poller = Thread({
        while (!stopped) {
            requests.listFiles()?.filter { it.isFile && it.name.endsWith(".req") }
                ?.sortedBy { it.name }?.forEach { serveOne(it) }
            try { Thread.sleep(100) } catch (_: InterruptedException) { break }
        }
    }, "sandbox-phone-bridge").apply { isDaemon = true }

    init { poller.start() }

    @Synchronized
    internal fun serveOne(requestFile: File): Boolean {
        if (stopped || !requestFile.isFile || !requestFile.name.endsWith(".req")) return false
        val id = requestFile.name.removeSuffix(".req")
        if (!ID.matches(id)) return false
        var verb = "-"
        var recipeName = "-"
        var surface = "-"
        var slotKeys = "-"
        var outcome = "error:bad request"
        try {
            val response = if (servedCount >= MAX_REQUESTS) {
                "status=error\nbridge request limit for this run reached"
            } else {
                servedCount++
                if (requestFile.length() > MAX_REQUEST_BYTES) throw BridgeError("request too large")
                val request = parse(requestFile.readText(Charsets.UTF_8))
                verb = request.verb
                recipeName = request.recipe ?: "-"
                surface = request.surface ?: "-"
                slotKeys = request.slots.keys.sorted().joinToString(",").ifEmpty { "-" }
                when (request.verb) {
                    "list" -> {
                        val body = handler.listRecipes().filter { it.status != RecipeStatus.BROKEN }
                            .sortedBy { it.name }
                            .joinToString("\n") { "${it.name} class=${it.recipeClass.name}" }
                        outcome = "ok"
                        "status=ok" + if (body.isEmpty()) "" else "\n$body"
                    }
                    "recipe" -> {
                        val name = request.recipe!!
                        val recipe = handler.listRecipes().firstOrNull { it.name == name }
                            ?: throw BridgeError("unknown recipe '$name'")
                        if (recipe.status == RecipeStatus.BROKEN) throw BridgeError("recipe '$name' is broken")
                        val checked = RecipeInputs.validate(recipe, request.slots)
                        if (checked is RecipeInputValidation.Rejected) throw BridgeError(checked.reason)
                        checked as RecipeInputValidation.Valid
                        // Class C still stops at the executor's exact-approval card. The command
                        // was already Battles-approved and this switch is settings-only, default-off.
                        val result = handler.runRecipe(name, checked.values, request.surface!!)
                        val ok = result.outcome is RecipeOutcome.Verified ||
                            result.outcome is RecipeOutcome.DispatchedUnverified
                        outcome = if (ok) "ok" else "error:recipe run failed"
                        val body = (listOf(result.outcome.message) + result.evidence)
                            .joinToString("\n") { sanitize(it) }.take(MAX_BODY_CHARS)
                        "status=${if (ok) "ok" else "error"}" + if (body.isEmpty()) "" else "\n$body"
                    }
                    else -> throw BridgeError("bad verb")
                }
            }
            if (servedCount >= MAX_REQUESTS && verb == "-") outcome = "error:request limit"
            writeResponse(id, response)
            requestFile.delete()
            audit(verb, recipeName, surface, slotKeys, outcome)
            return true
        } catch (e: Throwable) {
            val reason = sanitize(com.battlesbudz.jarvis.v2.actions.SecretRedactor.scrub(
                e.message?.takeIf { it.isNotBlank() } ?: "request could not be completed"))
                .take(240)
            val frames = e.stackTrace.asSequence()
                .filter { it.className.startsWith("com.battlesbudz.jarvis.v2.") }
                .take(8)
                .joinToString(" <- ") { "${it.className.substringAfterLast('.')}.${it.methodName}:${it.lineNumber}" }
                .ifBlank { "none" }
            runCatching { diagnostics("Sandbox phone bridge exception verb=$verb recipe=$recipeName surface=$surface " +
                "type=${e.javaClass.name} message=$reason app_frames=$frames") }
            val publicReason = "Recipe request failed. Check sandbox diagnostics for the error."
            outcome = "error:${e.javaClass.simpleName}:$reason"
            runCatching { writeResponse(id, "status=error\n$publicReason"); requestFile.delete() }
            audit(verb, recipeName, surface, slotKeys, outcome)
            return true
        }
    }

    @Synchronized
    fun stop() {
        if (stopped) return
        stopped = true
        poller.interrupt()
        if (Thread.currentThread() !== poller) runCatching { poller.join(250) }
        runCatching { runDir.deleteRecursively() }
        runCatching { helper.delete() }
        runCatching { lock.delete() }
    }

    private fun writeResponse(id: String, text: String) {
        val temp = File(responses, "$id.tmp")
        temp.writeText(text, Charsets.UTF_8)
        if (!temp.renameTo(File(responses, "$id.res"))) throw BridgeError("could not publish response")
    }

    private fun audit(verb: String, recipe: String, surface: String, keys: String, result: String) {
        runCatching {
            diagnostics("Sandbox phone bridge verb=$verb recipe=$recipe surface=$surface slot_keys=$keys outcome=${sanitize(result).take(240)}")
        }
    }

    private data class Request(val verb: String, val recipe: String?, val surface: String?, val slots: Map<String, String>)
    private class BridgeError(message: String) : Exception(message)

    private fun parse(text: String): Request {
        val lines = text.split('\n').let { if (it.lastOrNull() == "") it.dropLast(1) else it }
        var verb: String? = null
        var recipe: String? = null
        var surface: String? = null
        val slots = linkedMapOf<String, String>()
        for (line in lines) {
            val at = line.indexOf('=')
            if (at <= 0) throw BridgeError("malformed request line")
            val key = line.substring(0, at)
            val value = line.substring(at + 1)
            when {
                key == "verb" && verb == null -> verb = value
                key == "recipe" && recipe == null -> recipe = value
                key == "surface" && surface == null -> surface = value
                key.startsWith("slot.") -> {
                    val slot = key.removePrefix("slot.")
                    if (!SLOT_KEY.matches(slot) || slots.containsKey(slot)) throw BridgeError("bad slot key")
                    if (slots.size >= MAX_SLOTS) throw BridgeError("too many slots")
                    if (value.length > MAX_SLOT_CHARS) throw BridgeError("slot value too long")
                    if (value.any { Character.isISOControl(it) }) throw BridgeError("slot value has control characters")
                    slots[slot] = value
                }
                else -> throw BridgeError("unknown or duplicate request field")
            }
        }
        val actualVerb = verb ?: throw BridgeError("missing verb")
        if (actualVerb == "list") {
            if (recipe != null || surface != null || slots.isNotEmpty()) throw BridgeError("list takes no options")
            return Request(actualVerb, null, null, slots)
        }
        if (actualVerb != "recipe") throw BridgeError("bad verb")
        val actualRecipe = recipe ?: throw BridgeError("missing recipe")
        if (!RECIPE_NAME.matches(actualRecipe)) throw BridgeError("bad recipe name")
        val actualSurface = surface ?: "main"
        if (actualSurface != "main" && actualSurface != "operated") throw BridgeError("bad surface")
        return Request(actualVerb, actualRecipe, actualSurface, slots)
    }

    companion object {
        private val ID = Regex("[0-9]+-[0-9]+")
        private val RECIPE_NAME = Regex("[a-z0-9_][a-z0-9_-]{0,63}")
        private val SLOT_KEY = Regex("[a-zA-Z0-9_]{1,32}")
        private const val MAX_REQUEST_BYTES = 16 * 1024L
        private const val MAX_REQUESTS = 8
        private const val MAX_SLOTS = 16
        private const val MAX_SLOT_CHARS = 2000
        private const val MAX_BODY_CHARS = 8000

        fun start(
            workspaceDir: File,
            handler: SandboxPhoneBridgeHandler,
            diagnostics: (String) -> Unit = {},
        ): SandboxPhoneBridgeSession? {
            val bridgeDir = File(workspaceDir, ".faraday-bridge")
            val lock = File(bridgeDir, "active.lock")
            val helper = File(bridgeDir, "bin/faraday-phone")
            var runDir: File? = null
            try {
                if (!bridgeDir.exists() && !bridgeDir.mkdirs()) return null
                if (!lock.createNewFile()) return null
                val nonce = ByteArray(8).also { SecureRandom().nextBytes(it) }
                    .joinToString("") { "%02x".format(it.toInt() and 0xff) }
                val currentRunDir = File(bridgeDir, "run-$nonce")
                runDir = currentRunDir
                if (!File(currentRunDir, "requests").mkdirs() ||
                    !File(currentRunDir, "responses").mkdirs()) throw IllegalStateException("could not create bridge mailbox")
                if (!helper.parentFile!!.mkdirs() && !helper.parentFile!!.isDirectory)
                    throw IllegalStateException("could not create helper directory")
                helper.writeText(helperText("/workspace/.faraday-bridge/run-$nonce"), Charsets.UTF_8)
                if (!helper.setExecutable(true, true)) throw IllegalStateException("could not make helper executable")
                return SandboxPhoneBridgeSession(currentRunDir, helper, lock, handler, diagnostics)
            } catch (_: Throwable) {
                runCatching { runDir?.deleteRecursively() }
                runCatching { helper.delete() }
                runCatching { lock.delete() }
                return null
            }
        }

        private fun sanitize(text: String): String =
            text.replace(Regex("[\\r\\n\\p{Cntrl}]"), " ")

        private fun helperText(guestRun: String) = """#!/bin/sh
set -f
base='$guestRun'
usage() { echo 'usage: faraday-phone list | faraday-phone recipe <name> [key=value ...] [--surface main|operated]' >&2; }
fail() { usage; exit 2; }
[ "${'$'}#" -ge 1 ] || fail
verb=${'$'}1
shift
recipe=
surface=main
slots=
if [ "${'$'}verb" = list ]; then
    [ "${'$'}#" -eq 0 ] || fail
elif [ "${'$'}verb" = recipe ]; then
    [ "${'$'}#" -ge 1 ] || fail
    recipe=${'$'}1
    shift
    while [ "${'$'}#" -gt 0 ]; do
        case "${'$'}1" in
            --surface)
                [ "${'$'}#" -ge 2 ] || fail
                surface=${'$'}2
                [ "${'$'}surface" = main ] || [ "${'$'}surface" = operated ] || fail
                shift 2
                ;;
            -*) fail ;;
            *=*) if [ -z "${'$'}slots" ]; then slots="slot.${'$'}{1%%=*}=${'$'}{1#*=}"; else slots="${'$'}slots
slot.${'$'}{1%%=*}=${'$'}{1#*=}"; fi; shift ;;
            *) fail ;;
        esac
    done
else
    fail
fi
id="${'$'}${'$'}-${'$'}(date +%s)"
tmp="${'$'}base/requests/${'$'}id.tmp"
req="${'$'}base/requests/${'$'}id.req"
printf 'verb=%s\n' "${'$'}verb" > "${'$'}tmp" || exit 1
if [ "${'$'}verb" = recipe ]; then
    printf 'recipe=%s\nsurface=%s\n' "${'$'}recipe" "${'$'}surface" >> "${'$'}tmp" || exit 1
    if [ -n "${'$'}slots" ]; then printf '%s\n' "${'$'}slots" >> "${'$'}tmp" || exit 1; fi
fi
mv "${'$'}tmp" "${'$'}req" || exit 1
i=0
while [ "${'$'}i" -lt 110 ]; do
    if [ -f "${'$'}base/responses/${'$'}id.res" ]; then
        IFS= read -r status < "${'$'}base/responses/${'$'}id.res"
        sed '1d' "${'$'}base/responses/${'$'}id.res"
        [ "${'$'}status" = 'status=ok' ] && exit 0
        exit 1
    fi
    sleep 1
    i=${'$'}((i + 1))
done
echo 'faraday-phone: no answer from Faraday (bridge off or run ended)' >&2
exit 1
"""
    }
}
