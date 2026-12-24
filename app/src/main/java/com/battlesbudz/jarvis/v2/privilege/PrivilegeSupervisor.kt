package com.battlesbudz.jarvis.v2.privilege

import android.content.Context
import android.content.pm.PackageManager
import android.os.IBinder
import android.view.accessibility.AccessibilityManager
import android.accessibilityservice.AccessibilityServiceInfo
import android.provider.Settings
import android.util.Log
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.Worker
import androidx.work.WorkerParameters
import java.util.concurrent.TimeUnit
import java.util.concurrent.Executors
import java.security.MessageDigest

/** Owns helper liveness, consented recovery decisions, diagnostics and periodic health scheduling. */
internal class PrivilegeSupervisor private constructor(private val context: Context) {
    private val app = context.applicationContext
    private val prefs get() = app.getSharedPreferences("app_control_privilege", Context.MODE_PRIVATE)
    @Volatile private var identityProblem: String? = PairingIdentity.initialize(app)
    private val recoveryExecutor = Executors.newSingleThreadExecutor { r -> Thread(r, "privilege-supervisor").apply { isDaemon = true } }
    @Volatile private var recoveryQueued = false
    @Volatile private var lastLaunchFinishedAtMs = 0L
    @Volatile private var lastFailureDetail: String? =
        app.getSharedPreferences("app_control_privilege", Context.MODE_PRIVATE)
            .getString("last_helper_failure", null)
    @Volatile private var lifecyclePassAttempted = false
    private val watchdog = PrivilegeWatchdogController(
        helperResponsive = { helperBinder()?.pingBinder() == true },
        pairingValid = { identityProblem == null && PairingIdentity.peerInfo() != null && prefs.getBoolean("adb_pairing_complete", false) },
        pairingRevoked = { prefs.getBoolean("adb_pairing_revoked", false) },
        recoveryConsentGranted = { prefs.getBoolean(CONSENT, false) },
        requestConsentedRecovery = { recover("watchdog") },
        lastRecoveryFailure = { lastFailureDetail ?: PrivilegeHandoffState.lastReject.get() },
    )

    fun start() {
        PrivilegeHandoffState.restoreNonces(app)
        PrivilegeHandoffState.onHelperDeath = { record("helper death", false); check("helper death") }
        PrivilegeHandoffState.onHelperAttached = { check("helper attached") }
        WorkManager.getInstance(app).enqueueUniquePeriodicWork(
            HEALTH_WORK, ExistingPeriodicWorkPolicy.UPDATE,
            PeriodicWorkRequestBuilder<PrivilegeHealthWorker>(15, TimeUnit.MINUTES).build(),
        )
        check("app start")
    }

    fun onForeground() = check("foreground")
    fun status(): PrivilegeWatchdogController.Status = check("state query")
    fun refreshForOperation(): PrivilegeWatchdogController.Status = check("operated task")
    fun enableAccessibilityService(): Boolean {
        val binder = helperBinder() ?: return false
        return runCatching {
            IPrivilegeHelper.Stub.asInterface(binder).enableAccessibilityService(
                ShellPrivilegePolicy.accessibilityComponent)
        }.getOrDefault(false)
    }
    fun recordPairingConsent(consented: Boolean) {
        // commit(), not apply(): consent is durable security state — the
        // write must be on disk before anything acts on it, matching
        // PairingIdentity.storePeerInfo's commit() in the pairing path.
        prefs.edit().putBoolean(CONSENT, consented)
            .apply { if (consented) putBoolean("adb_pairing_revoked", false) }
            .commit()
        if (consented) check("pairing consent") else record("pairing consent revoked", false, "wireless-debugging recovery requires user consent")
    }

    /** Revokes pairing admission without deleting the identity record initialized for this process. */
    fun revokePairing() {
        helperBinder()?.let { binder -> runCatching {
            IPrivilegeHelper.Stub.asInterface(binder).setAppRestoreWish(false)
        } }
        // commit(): a revocation must be durable the moment it returns —
        // an apply() still queued for disk flush could let a stale
        // on-disk consent survive a process death and resurrect pairing.
        prefs.edit().putBoolean(CONSENT, false).putBoolean("adb_pairing_complete", false)
            .putBoolean("adb_pairing_revoked", true)
            .remove("helper_next_nonce").remove("helper_launch_nonce").commit()
        PrivilegeHandoffState.launchNonce.set(null)
        PrivilegeHandoffState.resumeNonce.set(null)
        check("pairing revoked")
    }

    @Synchronized fun check(source: String): PrivilegeWatchdogController.Status {
        val result = if (identityProblem != null) {
            PrivilegeWatchdogController.Status(false, identityProblem)
        } else watchdog.refresh()
        if (!result.present) {
            lifecyclePassAttempted = false
        } else {
            if (!lifecyclePassAttempted) {
                lifecyclePassAttempted = true
                recoveryExecutor.execute { runLifecyclePass() }
            }
        }
        record(source, result.present, result.reason)
        return result
    }

    private fun runLifecyclePass() {
        val consented = prefs.getBoolean(CONSENT, false)
        val binder = helperBinder()
        val helper = binder?.let { IPrivilegeHelper.Stub.asInterface(it) }
        val outcomes = mutableListOf<String>()
        val wish = runCatching { helper?.setAppRestoreWish(consented) == true }
            .fold({ "restore wish=${if (it) "set" else "failed"}" }, { "restore wish failed: ${it.message ?: "error"}" })
        outcomes += wish

        val permission = "android.permission.WRITE_SECURE_SETTINGS"
        val held = app.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED
        if (!consented) {
            outcomes += "boot restore permission skipped (no consent)"
        } else if (held) {
            outcomes += "boot restore permission held"
        } else {
            val prepared = runCatching { helper?.prepareBootRestore() == true }
            val nowHeld = app.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED
            outcomes += when {
                nowHeld -> "boot restore permission granted"
                prepared.getOrDefault(false) -> "boot restore permission still missing after helper grant"
                else -> "boot restore permission still missing after helper grant attempt"
            }
        }

        val component = ShellPrivilegePolicy.accessibilityComponent
        val enabledList = runCatching {
            Settings.Secure.getString(app.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES)
        }.getOrNull()
        val inList = listContainsComponent(enabledList, component)
        val bound = try {
            val manager = app.getSystemService(AccessibilityManager::class.java)
            if (manager == null) false else manager.getEnabledAccessibilityServiceList(
                AccessibilityServiceInfo.FEEDBACK_ALL_MASK).any { it.id == component }
        } catch (_: Throwable) {
            // Unknown binding state is treated as bound so a read failure never triggers a destructive rebind.
            inList
        }
        val plan = accessibilityRepairPlan(inList, bound, consented)
        val repair = when (plan) {
            AccessibilityRepairPlan.NONE -> "none"
            AccessibilityRepairPlan.ENABLE -> runCatching { helper?.enableAccessibilityService(component) == true }
                .fold({ if (it) "enabled" else "enable failed" }, { "enable failed: ${it.message ?: "error"}" })
            AccessibilityRepairPlan.REBIND -> runCatching { helper?.restartAccessibilityService(component) == true }
                .fold({ if (it) "rebound" else "rebind failed" }, { "rebind failed: ${it.message ?: "error"}" })
        }
        outcomes += "accessibility=$plan ($repair)"
        // This repair pass only restores lifecycle support; a running recipe still stops and reports on its own.
        prefs.edit().putString("lifecycle_last_pass", outcomes.joinToString("; "))
            .putLong("lifecycle_last_pass_at_ms", System.currentTimeMillis()).apply()
    }

    /** Recovery always rediscovers the endpoint before an attempted connect. */
    private fun recover(source: String): Boolean {
        if (helperBinder() != null) return true
        synchronized(this) {
            if (recoveryQueued) return false
            // The wizard polls status every second; without a floor each poll
            // after a failed attempt queued another launch and rotated the
            // nonce a slow helper might still be carrying.
            if (System.currentTimeMillis() - lastLaunchFinishedAtMs < RETRY_FLOOR_MS) return false
            recoveryQueued = true
        }
        recoveryExecutor.execute {
            try { launchHelper(source) }
            finally {
                lastLaunchFinishedAtMs = System.currentTimeMillis()
                recoveryQueued = false
                if (helperBinder() != null) check("helper attached")
            }
        }
        return false
    }

    /**
     * Candidate connect endpoints in Mika's AdbConnectPort order: last port that
     * worked, the Settings.Global wireless-debugging port, every mDNS-advertised
     * port (stale records included — each is tried), then the Wi-Fi-address form.
     */
    private fun candidateEndpoints(): List<AdbEndpoint> {
        val candidates = LinkedHashSet<AdbEndpoint>()
        prefs.getInt("last_connect_port", 0).takeIf { it in 1..65535 }
            ?.let { candidates += AdbEndpoint("127.0.0.1", it) }
        runCatching {
            Settings.Global.getInt(app.contentResolver, "adb_wifi_port", -1)
        }.getOrNull()?.takeIf { it in 1..65535 }
            ?.let { candidates += AdbEndpoint("127.0.0.1", it) }
        candidates += AndroidAdbMdnsDiscovery(app).findConnectEndpoints()
        AndroidAdbEndpointDiscovery(app).discover()?.let { candidates += it }
        return candidates.toList()
    }

    private fun launchHelper(source: String): Boolean {
        if (identityProblem != null || PairingIdentity.peerInfo() == null) {
            return failLaunch(source, identityProblem ?: "wireless-debugging pairing identity is missing")
        }
        ensureWirelessDebuggingForRestore()
        val endpoints = candidateEndpoints()
        if (endpoints.isEmpty()) {
            val bootReason = prefs.getString("boot_restore_last", null)?.takeIf { it.isNotBlank() }
            return failLaunch(source, "wireless-debugging connect endpoint is unavailable " +
                "(no cached, Settings, mDNS, or Wi-Fi endpoint found)" +
                (bootReason?.let { "; boot restore: $it" } ?: ""))
        }
        val packageInfo = runCatching {
            app.packageManager.getPackageInfo(app.packageName, android.content.pm.PackageManager.GET_SIGNING_CERTIFICATES)
        }.getOrElse {
            return failLaunch(source, "cannot read app signing certificate: ${it.message ?: "unknown error"}")
        }
        val certs = packageInfo.signingInfo?.apkContentsSigners?.map { it.toByteArray() }.orEmpty()
        if (certs.isEmpty()) return failLaunch(source, "app signing certificate is unavailable")
        val pin = certs.map { MessageDigest.getInstance("SHA-256").digest(it).joinToString("") { b -> "%02x".format(b) } }.sorted().joinToString(",")
        val command = HelperHandoff.command(app.applicationInfo.sourceDir, app.packageName, android.os.Process.myUid(), pin)
        val failures = mutableListOf<String>()
        for (endpoint in endpoints) {
            if (helperBinder() != null) return true
            // A fresh launch nonce per attempt, persisted before use; the resume
            // slot is left alone so a resident helper can still reattach, and a
            // timed-out attempt does not clear the slot a slow helper carries.
            val nonce = HelperHandoff.nonce()
            PrivilegeHandoffState.launchNonce.set(nonce)
            prefs.edit().putString("helper_launch_nonce", nonce).commit()
            var attempt = 0
            while (attempt < 2) {
                attempt++
                try {
                    val attached = AndroidAdbExecTransport().launch(endpoint, command, nonce) {
                        helperBinder() != null
                    }
                    if (attached) {
                        prefs.edit().putInt("last_connect_port", endpoint.port).apply()
                        lastFailureDetail = null
                        record("$source recovery", true)
                        return true
                    }
                    failures += "${endpoint.host}:${endpoint.port} exec ran but helper did not attach " +
                        "within ${AndroidAdbExecTransport.ATTACH_WAIT_SECONDS}s" +
                        (PrivilegeHandoffState.lastReject.get()?.let { "; $it" } ?: "") +
                        probeHelper(endpoint)
                    break
                } catch (t: Throwable) {
                    val detail = "${endpoint.host}:${endpoint.port} paired ADB exec failed at " +
                        "${t.javaClass.simpleName}: ${t.message ?: "no message"}"
                    failures += detail
                    // Some systems let another service take the first TLS handshake
                    // on the port and reject every certificate; one retry lands on
                    // adbd (Mika's AdbConnectPort). Only retry handshake-shaped errors.
                    val handshakeShaped = t is javax.net.ssl.SSLException ||
                        (t.message?.contains("TLS", ignoreCase = true) == true) ||
                        (t.message?.contains("rejected the paired", ignoreCase = true) == true) ||
                        (t.message?.contains("closed before", ignoreCase = true) == true)
                    if (!handshakeShaped || attempt >= 2) break
                    Thread.sleep(300)
                }
            }
        }
        return failLaunch(source, failures.joinToString(" | ").ifBlank { "helper launch failed" })
    }

    private fun ensureWirelessDebuggingForRestore() {
        val consented = prefs.getBoolean(CONSENT, false)
        val held = app.checkSelfPermission("android.permission.WRITE_SECURE_SETTINGS") == PackageManager.PERMISSION_GRANTED
        val enabled = runCatching { Settings.Global.getInt(app.contentResolver, "adb_wifi_enabled", 0) }.getOrDefault(0)
        when (wirelessDebuggingAction(consented, held, enabled)) {
            WirelessDebuggingAction.ALREADY_ON -> prefs.edit().putString("boot_restore_last", "wireless debugging already on").apply()
            WirelessDebuggingAction.BLOCKED_NO_CONSENT -> prefs.edit().putString("boot_restore_last", "wireless debugging restore blocked: pairing consent is off").apply()
            WirelessDebuggingAction.BLOCKED_NO_PERMISSION -> prefs.edit().putString("boot_restore_last", "wireless debugging restore blocked: WRITE_SECURE_SETTINGS is not held").apply()
            WirelessDebuggingAction.TURN_ON -> {
                val written = runCatching { Settings.Global.putInt(app.contentResolver, "adb_wifi_enabled", 1) }.getOrDefault(false)
                if (!written) {
                    prefs.edit().putString("boot_restore_last", "wireless debugging turn-on write failed").apply()
                    return
                }
                var outcome: String? = null
                val deadline = System.currentTimeMillis() + 8_000L
                while (System.currentTimeMillis() < deadline) {
                    val port = runCatching { Settings.Global.getInt(app.contentResolver, "adb_wifi_port", 0) }.getOrDefault(0)
                    if (port > 0) {
                        outcome = "wireless debugging turned on; connect port ready"
                        break
                    }
                    val nowEnabled = runCatching { Settings.Global.getInt(app.contentResolver, "adb_wifi_enabled", 0) }.getOrDefault(0)
                    if (nowEnabled == 0) {
                        outcome = "system turned wireless debugging back off (untrusted network?); not retrying the write"
                        break
                    }
                    Thread.sleep(500)
                }
                prefs.edit().putString("boot_restore_last", outcome ?: "wireless debugging write succeeded; connect port not ready after 8 seconds").apply()
            }
        }
    }

    /** Best-effort readback of the helper's stderr log and process state after a failed attach. */
    private fun probeHelper(endpoint: AdbEndpoint): String = runCatching {
        val out = AndroidAdbExecTransport().execText(endpoint,
            "echo pidof=\$(pidof '${app.packageName}:helper' 2>/dev/null); " +
                "tail -c 1500 ${HelperHandoff.HELPER_LOG_PATH} 2>/dev/null")
            .trim().replace(Regex("\\s+"), " ").take(900)
        if (out.isBlank()) "" else "; helper probe: $out"
    }.getOrDefault("")

    private fun failLaunch(source: String, detail: String): Boolean {
        lastFailureDetail = detail
        prefs.edit().putString("last_helper_failure", detail).apply()
        record("$source recovery", false, detail)
        return false
    }

    private fun helperBinder(): IBinder? = PrivilegeHandoffState.helper.get()?.takeIf { it.isBinderAlive }
    private fun record(source: String, present: Boolean, reason: String? = null) {
        val state = if (present) "present" else "blocked: ${reason ?: "helper unavailable"}"
        prefs.edit().putString(STATE, state).putString("last_attempt", "$source: $state")
            .putLong("last_attempt_at_ms", System.currentTimeMillis()).apply()
        Log.i(TAG, "$source: $state")
    }

    companion object {
        const val CONSENT = "pairing_consent"
        private const val STATE = "state"
        private const val HEALTH_WORK = "privilege-helper-health"
        private const val TAG = "PrivilegeSupervisor"
        private const val RETRY_FLOOR_MS = 15_000L
        @Volatile private var instance: PrivilegeSupervisor? = null
        fun get(context: Context): PrivilegeSupervisor = instance ?: synchronized(this) {
            instance ?: PrivilegeSupervisor(context.applicationContext).also { instance = it }
        }
        fun runHealth(context: Context) = get(context).check("periodic health")
        fun savedState(context: Context): String? = context.applicationContext
            .getSharedPreferences("app_control_privilege", Context.MODE_PRIVATE).getString(STATE, null)

        /**
         * App-control block for the diagnostics export. Reads persisted state
         * only (no recovery attempt, no nonce or peer-info values) so the next
         * helper-start failure is visible in the file Battles sends back.
         */
        fun diagnosticsText(context: Context): String {
            val app = context.applicationContext
            val prefs = app.getSharedPreferences("app_control_privilege", Context.MODE_PRIVATE)
            PrivilegeHandoffState.restoreNonces(app)
            val helper = PrivilegeHandoffState.helper.get()
            return buildString {
                appendLine("App control (privilege helper):")
                appendLine("helperBinderPresent=${helper != null} helperBinderAlive=${helper?.isBinderAlive == true}")
                appendLine("pairingComplete=${prefs.getBoolean("adb_pairing_complete", false)} " +
                    "consent=${prefs.getBoolean(CONSENT, false)} revoked=${prefs.getBoolean("adb_pairing_revoked", false)}")
                appendLine("state=${prefs.getString(STATE, null)}")
                appendLine("lastAttempt=${prefs.getString("last_attempt", null)} atMs=${prefs.getLong("last_attempt_at_ms", 0)}")
                appendLine("lastHelperFailure=${prefs.getString("last_helper_failure", null)}")
                appendLine("lifecycleLastPass=${prefs.getString("lifecycle_last_pass", null)} atMs=${prefs.getLong("lifecycle_last_pass_at_ms", 0)}")
                appendLine("bootRestoreLast=${prefs.getString("boot_restore_last", null)}")
                appendLine("writeSecureSettingsHeld=${app.checkSelfPermission("android.permission.WRITE_SECURE_SETTINGS") == PackageManager.PERMISSION_GRANTED}")
                appendLine("adbWifiEnabled=${runCatching { Settings.Global.getInt(app.contentResolver, "adb_wifi_enabled", 0) }.getOrDefault(0)}")
                appendLine("lastHandoffReject=${PrivilegeHandoffState.lastReject.get() ?: prefs.getString("last_handoff_reject", null)}")
                appendLine("lastConnectPort=${prefs.getInt("last_connect_port", 0).takeIf { it > 0 }}")
                appendLine("launchNonceOutstanding=${!PrivilegeHandoffState.launchNonce.get().isNullOrBlank()} " +
                    "resumeNonceOutstanding=${!PrivilegeHandoffState.resumeNonce.get().isNullOrBlank()}")
            }.trimEnd()
        }
    }
}

class PrivilegeHealthWorker(context: Context, params: WorkerParameters) : Worker(context, params) {
    override fun doWork(): Result {
        PrivilegeSupervisor.runHealth(applicationContext)
        return Result.success()
    }
}
