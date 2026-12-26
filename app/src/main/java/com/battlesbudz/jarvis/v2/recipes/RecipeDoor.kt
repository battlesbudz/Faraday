package com.battlesbudz.jarvis.v2.recipes

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import com.battlesbudz.jarvis.v2.actions.VerbCatalog
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.File
import java.io.InputStreamReader
import java.net.ServerSocket
import java.net.Socket
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import kotlin.concurrent.thread

/**
 * Local recipe door (Battles 2026-12-17): named recipe + typed inputs ->
 * verified JSON result, so Scout can push commands through the executor
 * skipping Gemma while primitives are proven on the main screen. Gemma
 * later picks recipe+slots in-process through the same executor.
 *
 * The door is recipe-shaped only. It never exposes generic droid-mcp
 * tools or arbitrary intents; shell runs only inside an approved class-C
 * recipe with exact per-action approval, including the exact command.
 * recipe and fills its declared slots, and the executor's fences and
 * class A/B/C gates apply unchanged (class C actions require exact
 * per-action approval, including the exact shell command when present).
 *
 * Wire shape mirrors the proven MacroDroid router replies:
 *   POST /recipe  {"recipe":"flashlight","slots":{"state":"on"},
 *                  "surface":"main","request_id":"test1"}
 *   -> {"result":"verified","recipe":"flashlight","request_id":"test1",
 *       "message":"...","evidence":[...]}
 *   POST /recipe/cancel -> cancels the active recipe and queued recipe requests.
 *   GET /health   -> {"result":"ok","accessibility_connected":true,
 *                     "accessibility_enabled":true,...}
 *   GET /recipes  -> {"result":"ok","recipes":[...]}
 *   GET /verbs    -> progressive verb catalog summary
 *   GET /verbs/<category> -> category verb list
 *   GET /verbs/verb/<name> -> one full verb entry
 *   POST /browser/read {"url":"https://example.com/"}
 *     -> {"result":"ok","title":"...","text":"...",
 *         "final_url":"...","host":"virtual_display"}
 *   POST /recipes/schedule {"recipe":"flashlight","slots":{},"in_seconds":60}
 *   GET /recipes/schedules -> {"result":"ok","schedules":[...]}
 *   POST /recipes/schedule/cancel {"id":"sched-..."}
 * Auth: Authorization: Bearer <token> (or X-Recipe-Token). The door is
 * off until enabled in settings; the token is generated on first enable
 * and shown in settings for Scout's client config. Bind is all
 * interfaces so the tailnet can reach it, like the MacroDroid door;
 * token + recipe fences are the gate, never the network alone.
 * Browser reads are test infrastructure behind the same token gate and do
 * not widen the door beyond Battles/Scout (decision 18a: no outside control relay).
 */
object RecipeDoorSettings {
    const val PORT = 18771
    private const val PREFS = "recipe_door"
    private const val KEY_ENABLED = "enabled"
    private const val KEY_TOKEN = "token"

    private fun prefs(context: Context): SharedPreferences =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun isEnabled(context: Context): Boolean = prefs(context).getBoolean(KEY_ENABLED, false)

    fun setEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_ENABLED, enabled).apply()
        if (enabled) token(context)
    }

    fun token(context: Context): String {
        val existing = prefs(context).getString(KEY_TOKEN, null)
        if (!existing.isNullOrBlank()) return existing
        val bytes = ByteArray(24).also { SecureRandom().nextBytes(it) }
        val created = bytes.joinToString("") { "%02x".format(it) }
        prefs(context).edit().putString(KEY_TOKEN, created).apply()
        return created
    }
}

/** What the door needs from the runtime: run one recipe, report health. */
interface RecipeDoorRunner {
    suspend fun run(recipe: String, slots: Map<String, String>, surface: String): RecipeRunResult
    fun accessibilityConnected(): Boolean
    fun accessibilityEnabled(): Boolean = accessibilityConnected()
    fun listRecipes(): List<Recipe> = RecipeRegistry.offered
    suspend fun importRecipe(jsonText: String): RecipeImportResult =
        RecipeImportResult(errors = listOf("recipe import is unavailable"))
    suspend fun browserRead(url: String): BrowserReadResult =
        BrowserReadResult(ok = false, error = "hidden browser is unavailable")
    fun scheduleRecipe(recipe: String, slots: Map<String, String>, surface: String,
        fireAtMs: Long, repeatDaily: Boolean): RecipeSchedule? = null
    fun listRecipeSchedules(): List<RecipeSchedule> = emptyList()
    fun cancelRecipeSchedule(id: String): Boolean = false
}

data class BrowserReadResult(
    val ok: Boolean,
    val title: String = "",
    val text: String = "",
    val finalUrl: String = "",
    val host: String = "",
    val error: String = "",
)

class RecipeDoorHandler(
    private val token: String,
    private val runner: RecipeDoorRunner,
    private val diagnostics: (String) -> Unit = {},
    private val recoveryRootProvider: (() -> File?)? = null,
) {
    data class Reply(val status: Int, val json: String)
    private val recipeMutex = Mutex()
    private val requestLock = Any()
    private val queuedRecipeJobs = linkedSetOf<Job>()
    private val cancelledRecipeJobs = linkedSetOf<Job>()
    private var runningRecipeJob: Job? = null

    suspend fun handle(method: String, path: String, headers: Map<String, String>, body: String): Reply {
        return try {
            if (!authorized(headers)) {
                runCatching { diagnostics("Recipe door rejected reason=unauthorized path=$path") }
                return Reply(401, errorJson("unauthorized", "Missing or wrong recipe door token."))
            }
            when {
                method == "GET" && path == "/health" -> Reply(200, JSONObject()
                    .put("result", "ok")
                    .put("accessibility_connected", runner.accessibilityConnected())
                    .put("accessibility_enabled", runner.accessibilityEnabled())
                    .put("recipes", runner.listRecipes().filter { it.status != RecipeStatus.BROKEN }.map { it.name })
                    .put("recipe_entries", recipeEntries())
                    .toString())
                method == "GET" && path == "/recovery/latest" -> recoveryLatest()
                method == "GET" && path.startsWith("/recovery/photo/") -> recoveryPhoto(path.removePrefix("/recovery/photo/"))
                method == "GET" && path == "/recipes" -> Reply(200, recipesJson())
                method == "GET" && path == "/verbs" -> Reply(200, VerbCatalog.summaryJson())
                method == "GET" && path.startsWith("/verbs/verb/") -> {
                    val name = path.removePrefix("/verbs/verb/")
                    VerbCatalog.detailJson(name)?.let { Reply(200, it) }
                        ?: Reply(404, errorJson("unknown_verb", "Unknown verb '$name'. See GET /verbs for the catalog."))
                }
                method == "GET" && path.startsWith("/verbs/") -> {
                    val category = path.removePrefix("/verbs/")
                    VerbCatalog.categoryJson(category)?.let { Reply(200, it) }
                        ?: Reply(404, errorJson("unknown_category", "Unknown category '$category'. Valid categories: " + VerbCatalog.categories().joinToString { it.category.wireName } + "."))
                }
                method == "POST" && path == "/recipes/import" -> importRecipe(body)
                method == "POST" && path == "/recipes/schedule" -> scheduleRecipe(body)
                method == "GET" && path == "/recipes/schedules" -> schedulesJson()
                method == "POST" && path == "/recipes/schedule/cancel" -> cancelSchedule(body)
                method == "POST" && path == "/browser/read" -> browserRead(body)
                method == "POST" && path == "/recipe" -> runRecipe(body)
                method == "POST" && path == "/recipe/cancel" -> cancelRecipes()
                else -> Reply(404, errorJson("unknown_path", "Use GET /health, GET /recipes, GET /verbs, GET /verbs/<category>, GET /verbs/verb/<name>, POST /recipe, POST /recipe/cancel, POST /recipes/import, POST /browser/read, POST /recipes/schedule, GET /recipes/schedules, or POST /recipes/schedule/cancel."))
            }
        } catch (failure: Throwable) {
            if (failure is CancellationException) throw failure
            runCatching { diagnostics(unexpectedFailureDiagnostic(failure, path)) }
            Reply(500, errorJson("internal_error", "The request could not be completed."))
        }
    }

    private fun unexpectedFailureDiagnostic(failure: Throwable, path: String): String {
        val message = com.battlesbudz.jarvis.v2.diagnostics.TraceExport
            .redact(failure.message.orEmpty()).text
            .replace(Regex("[\\r\\n\\t]+"), " ").take(240)
        val appFrames = failure.stackTrace.asSequence()
            .filter { it.className.startsWith("com.battlesbudz.jarvis.v2.") }
            .take(4)
            .joinToString("|") { "${it.className}.${it.methodName}:${it.lineNumber}" }
        return "Recipe door rejected unexpected failure=${failure.javaClass.simpleName} path=$path" +
            (if (message.isNotBlank()) " message=$message" else "") +
            (if (appFrames.isNotBlank()) " app_frames=$appFrames" else "")
    }

    private fun recoveryLatest(): Reply {
        val metadata = recoveryDirectories().asSequence().map { File(it, "metadata.json") }.firstOrNull { it.isFile }
            ?: return Reply(404, errorJson("no_burst", "No recovery burst is available."))
        val json = runCatching { metadata.readText() }.getOrNull()
            ?: return Reply(404, errorJson("no_burst", "No recovery burst is available."))
        diagnostics("Recovery door latest served")
        return Reply(200, json)
    }

    private fun recoveryPhoto(name: String): Reply {
        if (!isValidPhotoName(name)) return Reply(400, errorJson("invalid_photo_name", "Photo name is invalid."))
        val file = recoveryDirectories().asSequence().map { File(it, name) }.firstOrNull { it.isFile }
            ?: return Reply(404, errorJson("photo_not_found", "Photo was not found."))
        if (file.length() > 8L * 1024 * 1024) return Reply(413, errorJson("photo_too_large", "Photo exceeds the 8 MB limit."))
        val encoded = runCatching { Base64.getEncoder().encodeToString(file.readBytes()) }.getOrNull()
            ?: return Reply(404, errorJson("photo_not_found", "Photo was not found."))
        diagnostics("Recovery door photo served name=$name")
        return Reply(200, JSONObject().put("name", name).put("base64", encoded).toString())
    }

    private fun recoveryDirectories(): List<File> = runCatching {
        recoveryRootProvider?.invoke()?.listFiles()?.filter { it.isDirectory }
            ?.sortedByDescending { it.name.removePrefix("burst-").toLongOrNull() ?: Long.MIN_VALUE }
            .orEmpty()
    }.getOrDefault(emptyList())

    private fun authorized(headers: Map<String, String>): Boolean {
        val presented = headers["authorization"]?.removePrefix("Bearer ")?.trim()
            ?: headers["x-recipe-token"]?.trim()
            ?: return false
        return MessageDigest.isEqual(
            presented.toByteArray(Charsets.UTF_8), token.toByteArray(Charsets.UTF_8))
    }

    private suspend fun runRecipe(body: String): Reply {
        val request = try {
            JSONObject(body)
        } catch (_: Exception) {
            return Reply(400, errorJson("bad_json", "Request body must be a JSON object."))
        }
        for (field in listOf("recipe", "surface", "request_id")) {
            if (request.has(field) && request.opt(field) !is String)
                return Reply(400, errorJson("bad_request", "$field must be a string."))
        }
        if (request.has("slots") && request.opt("slots") !is JSONObject)
            return Reply(400, errorJson("bad_request", "slots must be an object."))
        val recipeName = request.optString("recipe").trim()
        val requestId = request.optString("request_id").ifBlank { "door" }
        val surface = request.optString("surface").ifBlank { "main" }
        if (surface !in setOf("main", "operated"))
            return Reply(400, rejectedJson(recipeName, requestId,
                "Surface must be \"main\" or \"operated\"."))
        val recipe = runner.listRecipes().firstOrNull { it.name == recipeName }
            ?: return Reply(400, rejectedJson(recipeName, requestId,
                "Unknown recipe '$recipeName'. Known recipes: " +
                    runner.listRecipes().joinToString { it.name } + "."))
        if (recipe.status == RecipeStatus.BROKEN)
            return Reply(400, rejectedJson(recipeName, requestId,
                "Recipe $recipeName is marked broken and is not offered."))
        val slotsJson = request.optJSONObject("slots") ?: JSONObject()
        val slots = mutableMapOf<String, String>()
        val keys = slotsJson.keys()
        while (keys.hasNext()) {
            val key = keys.next()
            val value = slotsJson.opt(key)
            slots[key] = when (value) {
                is String -> value
                is Number, is Boolean -> value.toString()
                else -> return Reply(400, rejectedJson(recipeName, requestId,
                    "Slot '$key' must be a string, number, or boolean."))
            }
        }
        // Same strict slot validation Gemma's tool path gets, before anything runs.
        when (val validation = RecipeInputs.validate(recipe, slots)) {
            is RecipeInputValidation.Rejected ->
                return Reply(400, rejectedJson(recipeName, requestId, validation.reason))
            is RecipeInputValidation.Valid -> Unit
        }
        diagnostics("Recipe door run recipe=$recipeName surface=$surface request_id=$requestId")
        val parentJob = currentCoroutineContext()[Job]
            ?: return Reply(500, errorJson("internal_error", "Recipe request has no cancellable job."))
        // Keep recipe cancellation local to this request so handle() can return
        // its cancelled reply without cancelling the caller that awaits it.
        val requestJob = SupervisorJob(parentJob)
        synchronized(requestLock) { queuedRecipeJobs += requestJob }
        val result = try {
            withContext(requestJob) {
                recipeMutex.withLock {
                    synchronized(requestLock) {
                        queuedRecipeJobs.remove(requestJob)
                        if (requestJob.isActive) runningRecipeJob = requestJob
                    }
                    if (!requestJob.isActive) throw CancellationException("Recipe request cancelled before start")
                    runner.run(recipeName, slots, surface)
                }
            }
        } catch (failure: CancellationException) {
            val cancelledByDoor = synchronized(requestLock) { cancelledRecipeJobs.remove(requestJob) }
            if (!cancelledByDoor) throw failure
            return Reply(200, JSONObject().put("result", "cancelled")
                .put("recipe", recipeName).put("request_id", requestId).toString())
        } finally {
            synchronized(requestLock) {
                queuedRecipeJobs.remove(requestJob)
                cancelledRecipeJobs.remove(requestJob)
                if (runningRecipeJob === requestJob) runningRecipeJob = null
            }
            requestJob.cancel()
        }
        val outcome = when (result.outcome) {
            is RecipeOutcome.Verified -> "verified"
            is RecipeOutcome.DispatchedUnverified -> "dispatched_unverified"
            is RecipeOutcome.Blocked -> "blocked"
            is RecipeOutcome.Declined -> "declined"
            is RecipeOutcome.Failed -> "failed"
        }
        return Reply(200, JSONObject()
            .put("result", outcome)
            .put("recipe", recipeName)
            .put("request_id", requestId)
            .put("surface", surface)
            .put("message", result.outcome.message)
            .put("evidence", JSONArray(result.evidence))
            .toString())
    }

    private fun cancelRecipes(): Reply {
        val (running, queued) = synchronized(requestLock) {
            val active = runningRecipeJob?.takeIf { it.isActive }
            val waiting = queuedRecipeJobs.toList()
            queuedRecipeJobs.clear()
            cancelledRecipeJobs.addAll(waiting)
            if (active != null) cancelledRecipeJobs += active
            active to waiting
        }
        queued.forEach { it.cancel(CancellationException("Recipe request cancelled while queued")) }
        running?.cancel(CancellationException("Recipe cancelled by door request"))
        return Reply(200, JSONObject().put("result", "ok")
            .put("cancelled_running", running != null)
            .put("cleared_queued", queued.size).toString())
    }

    private fun scheduleRecipe(body: String): Reply {
        val request = try { JSONObject(body) } catch (_: Exception) {
            return Reply(400, errorJson("bad_json", "Request body must be a JSON object."))
        }
        val recipeName = request.optString("recipe").trim()
        val surface = request.optString("surface").ifBlank { "main" }
        if (surface !in setOf("main", "operated"))
            return Reply(400, rejectedJson(recipeName, "schedule", "Surface must be \"main\" or \"operated\"."))
        val recipe = runner.listRecipes().firstOrNull { it.name == recipeName }
            ?: return Reply(400, rejectedJson(recipeName, "schedule", "Unknown recipe '$recipeName'. Known recipes: ${runner.listRecipes().joinToString { it.name }}."))
        if (recipe.status == RecipeStatus.BROKEN)
            return Reply(400, rejectedJson(recipeName, "schedule", "Recipe $recipeName is marked broken and is not offered."))
        val slotsJson = request.optJSONObject("slots") ?: JSONObject()
        val slots = mutableMapOf<String, String>()
        val keys = slotsJson.keys()
        while (keys.hasNext()) {
            val key = keys.next()
            val value = slotsJson.opt(key)
            slots[key] = when (value) {
                is String -> value
                is Number, is Boolean -> value.toString()
                else -> return Reply(400, rejectedJson(recipeName, "schedule", "Slot '$key' must be a string, number, or boolean."))
            }
        }
        when (val validation = RecipeInputs.validate(recipe, slots)) {
            is RecipeInputValidation.Rejected -> return Reply(400, rejectedJson(recipeName, "schedule", validation.reason))
            is RecipeInputValidation.Valid -> Unit
        }
        val hasAbsolute = request.has("fire_at_ms") && !request.isNull("fire_at_ms")
        val hasRelative = request.has("in_seconds") && !request.isNull("in_seconds")
        if (hasAbsolute == hasRelative)
            return Reply(400, rejectedJson(recipeName, "schedule", "Provide exactly one of fire_at_ms or in_seconds."))
        val now = System.currentTimeMillis()
        val fireAtMs = try {
            if (hasAbsolute) request.getLong("fire_at_ms") else {
                val seconds = request.getDouble("in_seconds")
                if (!seconds.isFinite() || seconds <= 0 || seconds > Long.MAX_VALUE / 1000.0) throw IllegalArgumentException()
                now + (seconds * 1000).toLong()
            }
        } catch (_: Exception) {
            return Reply(400, rejectedJson(recipeName, "schedule", "Fire time must be a valid number."))
        }
        RecipeScheduleMath.validateFireTime(fireAtMs, now)?.let {
            return Reply(400, rejectedJson(recipeName, "schedule", it))
        }
        val repeat = request.optString("repeat", "once")
        if (repeat !in setOf("once", "daily"))
            return Reply(400, rejectedJson(recipeName, "schedule", "Repeat must be \"once\" or \"daily\"."))
        val schedule = runner.scheduleRecipe(recipeName, slots, surface, fireAtMs, repeat == "daily")
            ?: return Reply(500, errorJson("unavailable", "scheduling is unavailable"))
        return Reply(200, JSONObject().put("result", "scheduled").put("id", schedule.id)
            .put("recipe", schedule.recipe).put("surface", schedule.surface)
            .put("fire_at_ms", schedule.fireAtMs).put("repeat", if (schedule.repeatDaily) "daily" else "once").toString())
    }

    private fun schedulesJson(): Reply {
        val schedules = JSONArray()
        runner.listRecipeSchedules().forEach { schedule ->
            val slots = JSONObject()
            schedule.slots.forEach { (key, value) -> slots.put(key, value) }
            schedules.put(JSONObject().put("id", schedule.id).put("recipe", schedule.recipe)
                .put("slots", slots).put("surface", schedule.surface).put("fire_at_ms", schedule.fireAtMs)
                .put("repeat", if (schedule.repeatDaily) "daily" else "once"))
        }
        return Reply(200, JSONObject().put("result", "ok").put("schedules", schedules).toString())
    }

    private fun cancelSchedule(body: String): Reply {
        val id = try { JSONObject(body).optString("id") } catch (_: Exception) { "" }
        if (id.isBlank() || !runner.cancelRecipeSchedule(id))
            return Reply(404, errorJson("unknown_schedule", "Unknown recipe schedule id."))
        return Reply(200, JSONObject().put("result", "cancelled").put("id", id).toString())
    }

    private fun recipesJson(): String {
        val recipes = recipeEntries()
        return JSONObject().put("result", "ok").put("recipes", recipes).toString()
    }

    private fun recipeEntries(): JSONArray {
        val recipes = JSONArray()
        runner.listRecipes().filter { it.status != RecipeStatus.BROKEN }.forEach { recipe ->
            val slots = JSONArray()
            recipe.inputs.forEach { input ->
                slots.put(JSONObject()
                    .put("name", input.name)
                    .put("required", input.required)
                    .put("enum", input.enumValues?.let { JSONArray(it) } ?: JSONObject.NULL)
                    .put("default", input.default ?: JSONObject.NULL))
            }
            recipes.put(JSONObject()
                .put("name", recipe.name)
                .put("version", recipe.version)
                .put("source", recipe.source)
                .put("title", recipe.title)
                .put("class", recipe.recipeClass.name)
                .put("status", recipe.status.name.lowercase())
                .put("slots", slots))
        }
        return recipes
    }

    private suspend fun importRecipe(body: String): Reply {
        return try {
            if (MacroDroidMacro.isMacroText(body)) {
                val result = runner.importRecipe(body)
                return if (result.imported) Reply(200, JSONObject().put("result", "imported")
                    .put("name", result.name).put("version", result.version).toString())
                else Reply(400, JSONObject().put("result", "rejected").put("errors", JSONArray(result.errors)).toString())
            }
            val text = try {
                val root = JSONObject(body)
                if (root.has("recipe") && root.opt("recipe") !is JSONObject)
                    return Reply(400, JSONObject().put("result", "rejected")
                        .put("errors", JSONArray().put("recipe must be an object")).toString())
                (root.optJSONObject("recipe") ?: root).toString()
            } catch (_: Exception) {
                return Reply(400, JSONObject().put("result", "rejected")
                    .put("errors", JSONArray().put("body must be recipe JSON or a raw MacroDroid .macro object")).toString())
            }
            val result = runner.importRecipe(text)
            if (result.imported) Reply(200, JSONObject().put("result", "imported")
                .put("name", result.name).put("version", result.version).toString())
            else Reply(400, JSONObject().put("result", "rejected")
                .put("errors", JSONArray(result.errors)).toString())
        } catch (failure: Throwable) {
            runCatching { diagnostics("Recipe door import failed type=${failure.javaClass.simpleName}") }
            Reply(500, errorJson("internal_error", "The recipe could not be imported."))
        }
    }

    private suspend fun browserRead(body: String): Reply {
        val request = try {
            JSONObject(body)
        } catch (_: Exception) {
            return Reply(400, errorJson("bad_json", "Request body must be a JSON object."))
        }
        if (request.has("url") && request.opt("url") !is String)
            return Reply(400, errorJson("bad_request", "url must be a string."))
        val url = request.optString("url").trim()
        if (url.isBlank()) return Reply(400, errorJson("bad_request", "URL is required."))
        val result = runner.browserRead(url)
        return if (result.ok) Reply(200, JSONObject()
            .put("result", "ok")
            .put("title", result.title)
            .put("text", result.text)
            .put("final_url", result.finalUrl)
            .put("host", result.host)
            .toString())
        else Reply(200, JSONObject().put("result", "error").put("error", result.error).toString())
    }

    private fun rejectedJson(recipe: String, requestId: String, message: String): String =
        JSONObject()
            .put("result", "rejected")
            .put("recipe", recipe)
            .put("request_id", requestId)
            .put("message", message)
            .toString()

    private fun errorJson(code: String, message: String): String =
        JSONObject().put("result", "rejected").put("error", code)
            .put("message", message).toString()
}

/**
 * Minimal bounded HTTP/1.1 server for the door. One request per
 * connection, 64 KiB body cap, read timeout; no generic routing beyond
 * the handler's known routes.
 */
class RecipeDoorServer(
    private val handler: RecipeDoorHandler,
    private val port: Int = RecipeDoorSettings.PORT,
    private val diagnostics: (String) -> Unit = {},
) {
    @Volatile private var socket: ServerSocket? = null

    val isRunning: Boolean get() = socket?.isClosed == false

    fun start() {
        if (isRunning) return
        val server = ServerSocket(port)
        socket = server
        diagnostics("Recipe door listening port=$port")
        thread(name = "recipe-door", isDaemon = true) {
            while (!server.isClosed) {
                val client = try { server.accept() } catch (_: Throwable) { if (server.isClosed) break else continue }
                thread(name = "recipe-door-client", isDaemon = true) { serve(client) }
            }
        }
    }

    fun stop() {
        runCatching { socket?.close() }
        socket = null
        diagnostics("Recipe door stopped")
    }

    private fun serve(client: Socket) {
        try {
            client.use { socket ->
                try {
                    socket.soTimeout = 120_000
                    val reader = BufferedReader(InputStreamReader(socket.getInputStream(), Charsets.UTF_8))
                    val requestLine = reader.readLine() ?: return
                    val parts = requestLine.split(" ")
                    if (parts.size < 2) return
                    val method = parts[0].uppercase()
                    val path = parts[1].substringBefore('?')
                    val headers = mutableMapOf<String, String>()
                    var contentLength = 0L
                    var invalidContentLength = false
                    while (true) {
                        val line = reader.readLine() ?: break
                        if (line.isBlank()) break
                        val colon = line.indexOf(':')
                        if (colon > 0) {
                            val name = line.substring(0, colon).trim().lowercase()
                            val value = line.substring(colon + 1).trim()
                            headers[name] = value
                            if (name == "content-length") { contentLength = value.toLongOrNull() ?: -1L; if (contentLength < 0) invalidContentLength = true }
                        }
                    }
                    if (contentLength > MAX_BODY_BYTES) { writeReply(socket, 413, """{"result":"rejected","error":"body_too_large"}"""); return }
                    if (invalidContentLength || contentLength < 0) { writeReply(socket, 400, """{"result":"rejected","error":"invalid_content_length"}"""); return }
                    val bodyChars = CharArray(contentLength.toInt())
                    var read = 0
                    while (read < bodyChars.size) { val count = reader.read(bodyChars, read, bodyChars.size - read); if (count < 0) break; read += count }
                    val reply = runBlocking { handler.handle(method, path, headers, String(bodyChars, 0, read)) }
                    writeReply(socket, reply.status, reply.json)
                } catch (failure: Throwable) {
                    runCatching { diagnostics("Recipe door client failure=${failure.javaClass.simpleName} path=unknown") }
                    runCatching { writeReply(socket, 500, """{"result":"rejected","error":"internal_error","message":"The request could not be completed."}""") }
                }
            }
        } catch (failure: Throwable) {
            runCatching { diagnostics("Recipe door socket close failed type=${failure.javaClass.simpleName}") }
        }
    }

    private fun writeReply(socket: Socket, status: Int, json: String) {
        val bytes = json.toByteArray(Charsets.UTF_8)
        val head = "HTTP/1.1 $status ${reason(status)}\r\n" +
            "Content-Type: application/json\r\n" +
            "Content-Length: ${bytes.size}\r\n" +
            "Connection: close\r\n\r\n"
        socket.getOutputStream().apply {
            write(head.toByteArray(Charsets.UTF_8))
            write(bytes)
            flush()
        }
    }

    private fun reason(status: Int): String = when (status) {
        200 -> "OK"; 400 -> "Bad Request"; 401 -> "Unauthorized"
        404 -> "Not Found"; 413 -> "Payload Too Large"; else -> "Error"
    }

    private companion object { // PRE-Router-v28.macro is about 913 KB; imports need room up to 2 MiB.
        const val MAX_BODY_BYTES = 2_097_152
    }
}
