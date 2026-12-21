package com.battlesbudz.jarvis.v2.display

import android.app.ActivityOptions
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Rect
import android.os.Build
import com.battlesbudz.jarvis.v2.actions.TaskLocation
import com.battlesbudz.jarvis.v2.actions.TaskLocationProvider
import com.battlesbudz.jarvis.v2.perception.OperatedTreeAccessibilityService

/** Existing source-compatible launch contract consumed by recipe sessions. */
fun interface OperatedAppLauncher {
    fun launch(packageName: String, identity: OperatedDisplayIdentity): Boolean
}

enum class OperatedLaunchRung(val wireName: String) {
    EXPLICIT("explicit_component"), SHELL_DISPLAY("shell_am_display"), LAUNCH_MOVE("launch_then_move"),
    FREEFORM("freeform_bounds"), DISPLAY_VARIANT("display_flag_variant"), ALTERNATE_ACTIVITY("alternate_exported_activity")
}

data class OperatedLaunchAttempt(val rung: OperatedLaunchRung, val outcome: String, val success: Boolean)

/** Pure decision/evidence helpers, deliberately free of Android types for local JVM tests. */
object OperatedLaunchLadder {
    enum class VerifyOutcome(val wireName: String) { CONFIRMED("confirmed"), BOUNCED_TO_MAIN("bounced_to_main"), NEVER_APPEARED("never_appeared"), STILL_LOADING_TIMEOUT("still_loading_timeout") }
    val sequence = OperatedLaunchRung.values().toList()
    fun verifyWindowMs(rung: OperatedLaunchRung): Long = if (rung == OperatedLaunchRung.EXPLICIT) 8_000L else 5_000L
    fun shouldRecreateStaleDisplay(foregroundHasDisplay: Boolean, frameReadSucceeded: Boolean, helperAvailable: Boolean): Boolean =
        !foregroundHasDisplay && !frameReadSucceeded && !helperAvailable
    fun classifyVerify(targetPackage: String, operatedPackage: String?, mainPackage: String?, operatedShowsLauncher: Boolean, bouncedForMs: Long): VerifyOutcome = when {
        operatedPackage == targetPackage -> VerifyOutcome.CONFIRMED
        operatedShowsLauncher && mainPackage == targetPackage && bouncedForMs >= 1_000L -> VerifyOutcome.BOUNCED_TO_MAIN
        operatedShowsLauncher -> VerifyOutcome.STILL_LOADING_TIMEOUT
        else -> VerifyOutcome.NEVER_APPEARED
    }
    fun launcherLike(packageName: String?): Boolean = packageName == null || packageName.contains("launcher", ignoreCase = true) || packageName.contains("home", ignoreCase = true)
    fun shouldContinue(attempt: OperatedLaunchAttempt): Boolean = !attempt.success
    fun exhausted(attempts: List<OperatedLaunchAttempt>): Boolean =
        sequence.all { rung -> attempts.any { it.rung == rung } } && attempts.none { it.success }
    fun evidence(attempt: OperatedLaunchAttempt): String = "launch_ladder rung=${attempt.rung.wireName} outcome=${attempt.outcome}"
    fun refusal(attempts: List<OperatedLaunchAttempt>): String =
        if (attempts.any { it.success }) "" else "All operated-display launch methods were exhausted without foreground confirmation."
}

/** Runs the ordered, foreground-verified forcing ladder for an operated display. */
class AndroidOperatedAppLauncher(
    private val context: Context,
    private val diagnostics: (String) -> Unit = {},
    private val foregroundPackages: () -> Map<Int, String> = OperatedTreeAccessibilityService::displayForegroundPackages,
    private val pollMs: Long = 100L,
    private val verifyTimeoutMs: Long? = null,
) : OperatedAppLauncher {
    private var launchBounds: Rect? = null
    override fun launch(packageName: String, identity: OperatedDisplayIdentity): Boolean =
        launchWithLadder(packageName, identity, null, null)

    /** Optional orchestration hooks are supplied by AndroidRecipeSession; legacy callers keep the one-method contract. */
    fun launchWithLadder(
        packageName: String,
        initial: OperatedDisplayIdentity,
        display: HelperOperatedDisplay?,
        onDisplayChanged: ((OperatedDisplayIdentity) -> Unit)?,
    ): Boolean {
        require(validPackage(packageName)) { "Invalid package name." }
        require(initial.displayId > 0)
        val activities = exportedActivities(packageName)
        val launcher = launcherComponent(packageName)
        if (launcher == null) {
            diagnostics(OperatedLaunchLadder.evidence(OperatedLaunchAttempt(OperatedLaunchRung.EXPLICIT, "no_launcher_activity", false)))
        }
        var target = initial
        launchBounds = display?.bounds()
        val attempts = mutableListOf<OperatedLaunchAttempt>()
        fun verify(rung: OperatedLaunchRung, before: Map<Int, String>): Pair<OperatedLaunchLadder.VerifyOutcome, Boolean> {
            val deadline = android.os.SystemClock.uptimeMillis() + (verifyTimeoutMs ?: OperatedLaunchLadder.verifyWindowMs(rung))
            var mainBounceSince = -1L
            var matchingSince = -1L
            do {
                val now = android.os.SystemClock.uptimeMillis()
                val state = foregroundPackages()
                if (state[target.displayId] == packageName) {
                    if (before[target.displayId] != packageName) return OperatedLaunchLadder.VerifyOutcome.CONFIRMED to true
                    if (matchingSince < 0) matchingSince = now
                    if (now - matchingSince >= 300L) return OperatedLaunchLadder.VerifyOutcome.CONFIRMED to true
                } else matchingSince = -1L
                val launcherVisible = OperatedLaunchLadder.launcherLike(state[target.displayId])
                if (launcherVisible && state[0] == packageName) {
                    if (mainBounceSince < 0) mainBounceSince = now
                    if (now - mainBounceSince >= 1_000L) return OperatedLaunchLadder.VerifyOutcome.BOUNCED_TO_MAIN to false
                } else mainBounceSince = -1L
                try { Thread.sleep(pollMs) } catch (_: InterruptedException) {
                    Thread.currentThread().interrupt()
                    return OperatedLaunchLadder.VerifyOutcome.NEVER_APPEARED to false
                }
            } while (android.os.SystemClock.uptimeMillis() < deadline)
            val state = foregroundPackages()
            val outcome = OperatedLaunchLadder.classifyVerify(packageName, state[target.displayId], state[0], OperatedLaunchLadder.launcherLike(state[target.displayId]),
                if (mainBounceSince < 0) 0 else android.os.SystemClock.uptimeMillis() - mainBounceSince)
            return outcome to false
        }
        fun record(rung: OperatedLaunchRung, mainMustBeFreed: Boolean = false, action: () -> String): Boolean {
            val before = foregroundPackages()
            val raw = try { action() } catch (failure: Exception) { "error_${failure.javaClass.simpleName.lowercase()}" }
            val mainFreed = if (!mainMustBeFreed) true else {
                val deadline = android.os.SystemClock.uptimeMillis() + (verifyTimeoutMs ?: OperatedLaunchLadder.verifyWindowMs(rung))
                var freed = false
                do {
                    if (foregroundPackages()[0] != packageName) { freed = true; break }
                    try { Thread.sleep(pollMs) } catch (_: InterruptedException) { Thread.currentThread().interrupt(); break }
                } while (android.os.SystemClock.uptimeMillis() < deadline)
                freed
            }
            val (verifyOutcome, foreground) = verify(rung, before)
            val success = foreground && mainFreed
            val result = if (success) "${OperatedLaunchLadder.VerifyOutcome.CONFIRMED.wireName}" else if (raw.startsWith("issued")) verifyOutcome.wireName else raw
            val attempt = OperatedLaunchAttempt(rung, result, success)
            attempts += attempt
            diagnostics(OperatedLaunchLadder.evidence(attempt) + " verify=${verifyOutcome.wireName} preDisplay=${before[target.displayId] ?: "none"} preMain=${before[0] ?: "none"} displayId=${target.displayId} package=$packageName")
            return success
        }
        if (record(OperatedLaunchRung.EXPLICIT) { launcher?.let { launchComponent(it, target, false) } ?: "no_launcher_activity" }) return true
        if (record(OperatedLaunchRung.SHELL_DISPLAY) {
                val component = launcher ?: return@record "no_launcher_activity"
                val evidence = display?.launchOnDisplay(component, target.displayId) ?: return@record "helper_unavailable"
                if (evidence.startsWith("started")) "issued_shell" else "shell_${evidence.take(96).replace(' ', '_')}"
            }) return true
        // The session blocks packages already on main before reaching us. Record the observed task before launch
        // as a second guard; never move a task whose ID existed before this attempt.
        val beforeTask = display?.findTaskId(packageName) ?: -1
        if (record(OperatedLaunchRung.LAUNCH_MOVE, mainMustBeFreed = true) {
                context.startActivity(Intent(Intent.ACTION_MAIN).setPackage(packageName).addCategory(Intent.CATEGORY_LAUNCHER).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                val task = display?.findTaskId(packageName) ?: -1
                if (task < 0 || task == beforeTask) "task_not_created" else if (display.moveTask(task, target.displayId)) "issued_move" else "move_rejected"
            }) return true
        if (record(OperatedLaunchRung.FREEFORM) { launcher?.let { launchComponent(it, target, true) } ?: "no_launcher_activity" }) return true
        if (launcher != null && display != null) {
            for (variant in 1..2) {
                val changed = display.recreateVariant(target, variant)
                if (changed == null) {
                    val attempt = OperatedLaunchAttempt(OperatedLaunchRung.DISPLAY_VARIANT, "variant_${variant}_recreate_failed", false)
                    attempts += attempt; diagnostics(OperatedLaunchLadder.evidence(attempt) + " displayId=${target.displayId} package=$packageName")
                    continue
                }
                target = changed; onDisplayChanged?.invoke(changed)
                if (record(OperatedLaunchRung.DISPLAY_VARIANT) { launchComponent(launcher, target, false) }) return true
            }
        } else {
            val attempt = OperatedLaunchAttempt(OperatedLaunchRung.DISPLAY_VARIANT, "display_variant_unavailable", false)
            attempts += attempt; diagnostics(OperatedLaunchLadder.evidence(attempt) + " displayId=${target.displayId} package=$packageName")
        }
        val alternatives = activities.filter { it != launcher }.sorted().take(MAX_ALTERNATE_ACTIVITIES)
        if (alternatives.isEmpty()) {
            record(OperatedLaunchRung.ALTERNATE_ACTIVITY) { "no_alternate_exported_activity" }
        } else for (component in alternatives) {
            if (record(OperatedLaunchRung.ALTERNATE_ACTIVITY) { launchComponent(component, target, false) }) return true
        }
        val reason = OperatedLaunchLadder.refusal(attempts)
        diagnostics("launch_ladder exhausted reason=foreground_not_confirmed displayId=${target.displayId} package=$packageName display_suspect=true")
        throw IllegalStateException(reason)
    }

    private fun launchComponent(flat: String, identity: OperatedDisplayIdentity, freeform: Boolean): String {
        val component = ComponentName.unflattenFromString(flat) ?: return "invalid_component"
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
            .setComponent(component)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_MULTIPLE_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
        val options = ActivityOptions.makeBasic()
        setIntOption(options, "setLaunchDisplayId", identity.displayId)
        setIntOption(options, "setTargetDisplayId", identity.displayId)
        if (freeform) {
            runCatching { options.javaClass.getMethod("setLaunchWindowingMode", Int::class.javaPrimitiveType).invoke(options, 5) }
            val bounds = launchBounds ?: context.getSystemService(android.view.WindowManager::class.java).currentWindowMetrics.bounds
            runCatching { options.javaClass.getMethod("setLaunchBounds", Rect::class.java).invoke(options, Rect(0, 0, bounds.width(), bounds.height())) }
        }
        context.startActivity(intent, options.toBundle())
        return "issued"
    }

    private fun setIntOption(options: ActivityOptions, name: String, value: Int) {
        runCatching { options.javaClass.getMethod(name, Int::class.javaPrimitiveType).invoke(options, value) }
    }
    private fun launcherComponent(pkg: String): String? = runCatching {
        val intent = context.packageManager.getLaunchIntentForPackage(pkg) ?: return@runCatching null
        intent.component?.flattenToString() ?: context.packageManager.resolveActivity(intent, 0)?.activityInfo?.let { "${it.packageName}/${it.name}" }
    }.getOrNull()
    private fun exportedActivities(pkg: String): List<String> = runCatching {
        @Suppress("DEPRECATION")
        val info = context.packageManager.getPackageInfo(pkg, android.content.pm.PackageManager.GET_ACTIVITIES)
        info.activities.orEmpty().filter { it.exported && it.packageName == pkg && validClass(it.name) }
            .map { "$pkg/${it.name}" }
    }.getOrDefault(emptyList())
    private fun validClass(value: String) = value.matches(Regex("[A-Za-z0-9_$.]+"))
    private fun validPackage(value: String) = value.matches(Regex("[A-Za-z0-9_]+(\\.[A-Za-z0-9_]+)+"))
    companion object { private const val MAX_ALTERNATE_ACTIVITIES = 8 }
}

/** Accessibility only reports focused-window packages; it cannot detect a vanished task elsewhere. */
class AccessibilityTaskLocationProvider(
    private val foregroundPackages: () -> Map<Int, String> = OperatedTreeAccessibilityService::displayForegroundPackages,
    private val ownDisplayId: () -> Int? = { null },
) : TaskLocationProvider {
    override fun location(packageName: String): TaskLocation {
        val packages = foregroundPackages()
        if (packages[0] == packageName) return TaskLocation.MAIN_DISPLAY
        val match = packages.entries.firstOrNull { it.value == packageName }
        if (match == null) {
            val own = ownDisplayId()
            return if (own != null && own > 0 && packages.containsKey(own)) TaskLocation.DEAD_VIRTUAL else TaskLocation.NONE
        }
        return TaskLocation.LIVE_VIRTUAL
    }
}
