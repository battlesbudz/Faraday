package com.battlesbudz.jarvis.v2.privilege

import android.annotation.SuppressLint
import android.app.Application
import android.app.Instrumentation
import android.content.AttributionSource
import android.content.Context
import android.content.ContextWrapper
import android.content.pm.ApplicationInfo
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.media.ImageReader
import android.os.Binder
import android.os.Build
import android.os.Bundle
import android.os.IBinder
import android.os.Looper
import android.os.Process
import android.util.Log
import android.view.InputEvent
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.Display
import java.io.File
import java.lang.reflect.Method
import java.util.concurrent.ConcurrentHashMap
import kotlin.system.exitProcess

/** app_process entry point. Launched only by wireless ADB; the handoff nonce is supplied on stdin. */
object PrivilegeHelperMain {
    @JvmStatic fun main(args: Array<String>) {
        if (args.size != 3 || args[1].toIntOrNull() == null) exitProcess(2)
        val packageName = args[0]
        val appUid = args[1].toInt()
        val certPin = args[2]
        System.err.println("faraday-helper stage=main pid=${Process.myPid()} uid=${Process.myUid()}")
        val nonce = runCatching { System.`in`.bufferedReader().readLine()?.trim() }.getOrNull()
        runCatching { System.`in`.close() }
        if (nonce.isNullOrBlank()) { System.err.println("faraday-helper stage=no-nonce"); exitProcess(2) }
        Looper.prepareMainLooper()
        val context = ShellContext.create()
        val backend = ShellPrivilegeBackend(context, packageName, appUid)
        val binder = object : IPrivilegeHelper.Stub() {
            override fun createVirtualDisplay(name: String, width: Int, height: Int, densityDpi: Int) = backend.createVirtualDisplay(name, width, height, densityDpi)
            override fun createVirtualDisplayWithFlags(name: String, width: Int, height: Int, densityDpi: Int, flagsVariant: Int) = backend.createVirtualDisplay(name, width, height, densityDpi, flagsVariant)
            override fun releaseVirtualDisplay(displayId: Int) = backend.releaseVirtualDisplay(displayId)
            override fun launchOnDisplay(component: String, displayId: Int) = backend.launchOnDisplay(component, displayId)
            override fun findTaskId(packageName: String) = backend.findTaskId(packageName)
            override fun enableAccessibilityService(component: String) = backend.enableAccessibilityService(component)
            override fun grantPermission(permissionName: String) = backend.grantPermission(permissionName)
            override fun getPrivilegeState() = backend.state()
            override fun injectInput(displayId: Int, event: Bundle) = backend.injectInput(displayId, event)
            override fun moveTaskToDisplay(taskId: Int, displayId: Int) = backend.moveTaskToDisplay(taskId, displayId)
            override fun getClipboardText() = backend.getClipboardText()
            override fun setClipboardText(text: String) = backend.setClipboardText(text)
            override fun readFrame(displayId: Int) = backend.readFrame(displayId)
            override fun onTransact(code: Int, data: android.os.Parcel, reply: android.os.Parcel?, flags: Int): Boolean {
                if (code in IBinder.FIRST_CALL_TRANSACTION..IBinder.LAST_CALL_TRANSACTION && Binder.getCallingUid() != appUid)
                    throw SecurityException("helper accepts calls only from its paired app uid")
                return super.onTransact(code, data, reply, flags)
            }
        }
        // Attach off the main thread (Mika's shape): the provider calls back
        // into this binder during handoff, and the main Looper must be free.
        Thread({ attach(packageName, appUid, certPin, nonce, binder) }, "faraday-helper-handoff")
            .apply { isDaemon = true; start() }
        Looper.loop()
    }

    @SuppressLint("PrivateApi", "DiscouragedPrivateApi", "NewApi")
    private fun attach(packageName: String, appUid: Int, certPin: String, nonce: String, binder: IBinder) {
        try {
            val activityManager = Class.forName("android.app.ActivityManager").getMethod("getService").invoke(null)!!
            val token = Binder()
            val authority = "$packageName.helper"
            val userId = appUid / 100000
            val holder = activityManager.javaClass.getMethod("getContentProviderExternal", String::class.java, Int::class.javaPrimitiveType, IBinder::class.java, String::class.java)
                .invoke(activityManager, authority, userId, token, "FaradayHelper") ?: exitProcess(1)
            try {
                val info = holder.javaClass.getField("info").get(holder) as? android.content.pm.ProviderInfo ?: exitProcess(1)
                if (info.packageName != packageName || info.applicationInfo?.uid != appUid) exitProcess(0)
                if (!signedAsPinned(packageName, appUid, certPin)) exitProcess(0)
                val provider = holder.javaClass.getField("provider").get(holder)!!
                val extras = Bundle().apply {
                    putString(HelperHandoff.NONCE, nonce); putBinder(HelperHandoff.HELPER, binder)
                    putInt(HelperHandoff.UID, Process.myUid()); putInt(HelperHandoff.PID, Process.myPid())
                    // Report the classpath the launch actually set; java.class.path
                    // alone was not guaranteed to equal the installed APK path.
                    putString(HelperHandoff.APK,
                        System.getenv("CLASSPATH")?.takeIf { it.isNotBlank() }
                            ?: System.getProperty("java.class.path"))
                }
                val call = provider.javaClass.methods.first { it.name == "call" && it.parameterTypes.size == 5 }
                val caller = AttributionSource.Builder(Process.myUid()).setPackageName("com.android.shell").build()
                System.err.println("faraday-helper stage=handoff-call authority=$authority")
                val result = call.invoke(provider, caller, authority, HelperHandoff.ATTACH, null, extras) as? Bundle
                if (result?.getBoolean(HelperHandoff.ACCEPTED) != true) {
                    System.err.println("faraday-helper stage=handoff-rejected reason=${result?.getString(HelperHandoff.REASON)}")
                    exitProcess(0)
                }
                System.err.println("faraday-helper stage=handoff-accepted")
                killOtherInstances(packageName)
                val appToken = result.getBinder(HelperHandoff.TOKEN) ?: exitProcess(1)
                appToken.linkToDeath({ ShellPrivilegeBackend.releaseAll() }, 0)
                val next = result.getString(HelperHandoff.NEXT) ?: exitProcess(1)
                // Reattach after app process death using the successor nonce.
                appToken.linkToDeath({
                    ShellPrivilegeBackend.releaseAll()
                    if (!isInstalled(packageName)) exitProcess(0)
                    Thread { Thread.sleep(1_000); attach(packageName, appUid, certPin, next, binder) }.apply { isDaemon = true; start() }
                }, 0)
            } finally {
                runCatching { activityManager.javaClass.getMethod("removeContentProviderExternalAsUser", String::class.java, IBinder::class.java, Int::class.javaPrimitiveType).invoke(activityManager, authority, token, userId) }
            }
        } catch (t: Throwable) {
            Log.e("FaradayHelper", "handoff failed", t)
            System.err.println("faraday-helper stage=handoff-failed ${t.javaClass.name}: ${t.message}")
            t.printStackTrace()
            exitProcess(1)
        }
    }

    /** A newly accepted helper replaces any stale same-name helper still resident. */
    private fun killOtherInstances(packageName: String) {
        val me = Process.myPid()
        val name = "$packageName:helper"
        runCatching {
            File("/proc").listFiles()?.forEach { dir ->
                val pid = dir.name.toIntOrNull() ?: return@forEach
                if (pid == me) return@forEach
                val cmdline = runCatching { File(dir, "cmdline").readBytes() }.getOrNull() ?: return@forEach
                val argv0 = String(cmdline.takeWhile { it != 0.toByte() }.toByteArray())
                if (argv0 == name) Process.killProcess(pid)
            }
        }
    }

    @SuppressLint("DiscouragedPrivateApi")
    private fun signedAsPinned(packageName: String, uid: Int, pin: String): Boolean = runCatching {
        val pm = ShellContext.create().packageManager
        val info = pm.getPackageInfo(packageName, android.content.pm.PackageManager.GET_SIGNING_CERTIFICATES)
        val signers = info.signingInfo?.apkContentsSigners ?: return@runCatching false
        val certs = signers.map { cert ->
            java.security.MessageDigest.getInstance("SHA-256").digest(cert.toByteArray()).joinToString("") { "%02x".format(it) }
        }.sorted().joinToString(",")
        info.applicationInfo?.uid == uid && certs == pin
    }.getOrDefault(false)

    private fun isInstalled(packageName: String): Boolean = runCatching {
        ShellContext.create().packageManager.getPackageInfo(packageName, 0); true
    }.getOrDefault(false)
}

/** Mika-derived minimal shell process context; OS services must see uid/package 2000. */
private class ShellContext(base: Context) : ContextWrapper(base) {
    override fun getPackageName() = "com.android.shell"
    override fun getOpPackageName() = "com.android.shell"
    @SuppressLint("NewApi") override fun getAttributionSource() = AttributionSource.Builder(2000).setPackageName("com.android.shell").build()
    override fun getApplicationContext(): Context = this
    companion object {
        @SuppressLint("PrivateApi", "DiscouragedPrivateApi", "SoonBlockedPrivateApi", "BlockedPrivateApi") fun create(): Context {
            val at = Class.forName("android.app.ActivityThread")
            val thread = at.getMethod("currentActivityThread").invoke(null) ?: run {
                val obj = at.getDeclaredConstructor().apply { isAccessible = true }.newInstance()
                at.getDeclaredField("sCurrentActivityThread").apply { isAccessible = true }.set(null, obj)
                at.getDeclaredField("mSystemThread").apply { isAccessible = true }.setBoolean(obj, true)
                // Mika's ShellContext: on API 31+ a hand-built ActivityThread also
                // needs its ConfigurationController before getSystemContext() is
                // safe; without it helper startup can die before handoff.
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) runCatching {
                    val cc = Class.forName("android.app.ConfigurationController")
                    val internal = Class.forName("android.app.ActivityThreadInternal")
                    val controller = cc.getDeclaredConstructor(internal).apply { isAccessible = true }.newInstance(obj)
                    at.getDeclaredField("mConfigurationController").apply { isAccessible = true }.set(obj, controller)
                }
                obj
            }
            runCatching {
                val bindData = Class.forName("android.app.ActivityThread\$AppBindData")
                    .getDeclaredConstructor().apply { isAccessible = true }.newInstance()
                bindData.javaClass.getDeclaredField("appInfo").apply { isAccessible = true }
                    .set(bindData, ApplicationInfo().apply { packageName = "com.android.shell" })
                at.getDeclaredField("mBoundApplication").apply { isAccessible = true }.set(thread, bindData)
            }
            val base = at.getDeclaredMethod("getSystemContext").invoke(thread) as Context
            val shell = ShellContext(base)
            if (at.getDeclaredField("mInitialApplication").apply { isAccessible = true }.get(thread) == null) runCatching {
                val app = Instrumentation.newApplication(Application::class.java, shell)
                at.getDeclaredField("mInitialApplication").apply { isAccessible = true }.set(thread, app)
            }
            return shell
        }
    }
}

/**
 * Virtual-display flags for a shell-owned display that hosts another app.
 * The hidden constants are defined locally the way scrcpy's shell server
 * defines them. PUBLIC + OWN_CONTENT_ONLY alone leave the display
 * untrusted: no own focus for the search field/IME, no system windows, and
 * content that can migrate to the main display when the operated display is
 * released at task end. TRUSTED/OWN_FOCUS and friends are what let the
 * operated app actually run, take focus, and be destroyed with the display
 * instead of landing on Battles's screen.
 */
internal object OperatedDisplayFlags {
    // Hidden DisplayManager constants (values from AOSP DisplayManager.java).
    const val SUPPORTS_TOUCH = 1 shl 6
    const val ROTATES_WITH_CONTENT = 1 shl 7
    const val DESTROY_CONTENT_ON_REMOVAL = 1 shl 8
    const val SHOULD_SHOW_SYSTEM_DECORATIONS = 1 shl 9
    const val TRUSTED = 1 shl 10
    const val OWN_DISPLAY_GROUP = 1 shl 11
    const val ALWAYS_UNLOCKED = 1 shl 12
    const val TOUCH_FEEDBACK_DISABLED = 1 shl 13
    const val OWN_FOCUS = 1 shl 14
    const val DEVICE_DISPLAY_GROUP = 1 shl 15

    fun forSdk(sdkInt: Int): Int {
        var flags = DisplayManager.VIRTUAL_DISPLAY_FLAG_PUBLIC or
            DisplayManager.VIRTUAL_DISPLAY_FLAG_PRESENTATION or
            DisplayManager.VIRTUAL_DISPLAY_FLAG_OWN_CONTENT_ONLY or
            SUPPORTS_TOUCH or ROTATES_WITH_CONTENT or
            DESTROY_CONTENT_ON_REMOVAL or SHOULD_SHOW_SYSTEM_DECORATIONS
        if (sdkInt >= 33) flags = flags or TRUSTED or OWN_DISPLAY_GROUP or
            ALWAYS_UNLOCKED or TOUCH_FEEDBACK_DISABLED
        if (sdkInt >= 34) flags = flags or OWN_FOCUS or DEVICE_DISPLAY_GROUP
        return flags
    }
}

/** Shell-side enforcement duplicates the charter's closed AIDL and A7 symbolic permission set. */
internal class ShellPrivilegeBackend(private val context: Context, private val appPackage: String, private val appUid: Int) {
    private val displays = ConcurrentHashMap<Int, android.hardware.display.VirtualDisplay>()
    private val displayReaders = ConcurrentHashMap<Int, ImageReader>()
    private val frameCache = HelperFrameCache(System::currentTimeMillis)
    fun createVirtualDisplay(name: String, width: Int, height: Int, densityDpi: Int, flagsVariant: Int = 0): Int {
        require(name.isNotBlank() && width in 1..8192 && height in 1..8192 && densityDpi in 1..1000)
        // The display surface comes from an ImageReader retained for the display's
        // lifetime (Mika's AgentDisplay route).
        val reader = ImageReader.newInstance(width, height, PixelFormat.RGBA_8888, 2)
        val display = try {
            val baseFlags = OperatedDisplayFlags.forSdk(Build.VERSION.SDK_INT)
            val flags = when (flagsVariant) {
                0 -> baseFlags
                1 -> baseFlags and DisplayManager.VIRTUAL_DISPLAY_FLAG_PRESENTATION.inv()
                2 -> baseFlags and DisplayManager.VIRTUAL_DISPLAY_FLAG_OWN_CONTENT_ONLY.inv()
                else -> { reader.close(); return -1 }
            }
            shellDisplayManager().createVirtualDisplay(name, width, height, densityDpi, reader.surface, flags)
        } catch (failure: Throwable) {
            reader.close()
            System.err.println("faraday-helper stage=create-virtual-display-failed ${failure.javaClass.name}: ${failure.message}")
            throw failure
        }
        if (display == null) { reader.close(); return -1 }
        displays[display.display.displayId] = display
        displayReaders[display.display.displayId] = reader
        System.err.println("faraday-helper stage=create-virtual-display-ok displayId=${display.display.displayId}")
        return display.display.displayId
    }

    /**
     * DisplayManager must be bound to the shell-identity context itself.
     * context.getSystemService(DisplayManager::class.java) delegates through
     * ContextWrapper to the base system context, so the manager reports the
     * "android" package (uid 1000) while this process runs as shell (uid
     * 2000); DisplayManagerService then rejects creation with
     * "packageName must match the owner uid" (build 2330 device evidence).
     * Constructing DisplayManager directly with the wrapper makes it report
     * com.android.shell, which matches the calling uid. This is the same
     * construction scrcpy's shell server uses.
     */
    @SuppressLint("PrivateApi", "DiscouragedPrivateApi")
    private fun shellDisplayManager(): DisplayManager {
        val constructor = DisplayManager::class.java.getDeclaredConstructor(Context::class.java)
        constructor.isAccessible = true
        return constructor.newInstance(context)
    }
    fun releaseVirtualDisplay(displayId: Int) {
        frameCache.invalidate(displayId)
        displays.remove(displayId)?.release()
        displayReaders.remove(displayId)?.close()
    }
    fun readFrame(displayId: Int): Bundle? {
        if (displayId == 0 || !ShellPrivilegePolicy.ownsDisplay(displayId, displays.keys)) return null
        val packed = frameCache.frame(displayId) {
            val reader = displayReaders[displayId] ?: return@frame null
            val image = runCatching { reader.acquireLatestImage() }.getOrNull() ?: return@frame null
            try {
                val plane = image.planes.firstOrNull() ?: return@frame null
                RgbaFramePacker.pack(plane.buffer, image.width, image.height, plane.rowStride,
                    plane.pixelStride, System.currentTimeMillis())
            } catch (_: Throwable) {
                null
            } finally {
                image.close()
            }
        } ?: return null
        return Bundle().apply {
            putInt("width", packed.width)
            putInt("height", packed.height)
            putByteArray("rgba", packed.rgba)
            putLong("capturedAtMs", packed.capturedAtMs)
        }
    }
    fun enableAccessibilityService(component: String): Boolean {
        require(component == ShellPrivilegePolicy.accessibilityComponent)
        val enabledResult = shellOutput("settings", "get", "secure", "enabled_accessibility_services")
        val enabled = enabledResult.trim().takeUnless { it == "null" }.orEmpty()
        val merged = (enabled.split(':').filter { it.isNotBlank() } + "$appPackage/.actions.ScreenControlService").distinct().joinToString(":")
        if (!runCommandSucceeded("settings", "put", "secure", "enabled_accessibility_services", merged)) return false
        return runCommandSucceeded("settings", "put", "secure", "accessibility_enabled", "1")
    }
    fun grantPermission(name: String): Boolean {
        require(ShellPrivilegePolicy.acceptsPermission(name))
        // A7 supplies symbolic capabilities only; it defines no Android permission mapping.
        return false
    }
    fun state(): String = "helper_uid=${Process.myUid()};helper_pid=${Process.myPid()};" +
        if (displays.isNotEmpty()) "present" else "present; helper active, no owned virtual displays"
    fun injectInput(displayId: Int, data: Bundle): Boolean {
        if (!ShellPrivilegePolicy.ownsDisplay(displayId, displays.keys)) return false
        if (data.getString("type") == "drag") return injectDragInput(displayId, data)
        val now = android.os.SystemClock.uptimeMillis()
        val type = data.getString("type")
        val event = when (type) {
            "key" -> {
                val keyCode = data.getInt("keyCode", -1)
                val metaState = data.getInt("metaState", 0)
                if (keyCode < 0) return false
                KeyEvent(now, now, KeyEvent.ACTION_DOWN, keyCode, 0, metaState)
            }
            "tap" -> {
                if (!data.containsKey("x") || !data.containsKey("y")) return false
                MotionEvent.obtain(now, now, MotionEvent.ACTION_DOWN, data.getFloat("x"), data.getFloat("y"), 0)
            }
            else -> return false
        }
        try {
            event.javaClass.getMethod("setDisplayId", Int::class.javaPrimitiveType).invoke(event, displayId)
            val manager = inputManager()
            val method = manager.javaClass.getMethod("injectInputEvent", InputEvent::class.java, Int::class.javaPrimitiveType)
            val downSent = method.invoke(manager, event, if (type == "key") 1 else 0) as Boolean
            if (!downSent) return if (type == "key" && data.getInt("metaState", 0) != 0) false else inputFallback(type!!, displayId, data)
            val up = when (event) {
                is KeyEvent -> KeyEvent(now, android.os.SystemClock.uptimeMillis(), KeyEvent.ACTION_UP, event.keyCode, 0, event.metaState)
                is MotionEvent -> MotionEvent.obtain(now, android.os.SystemClock.uptimeMillis(), MotionEvent.ACTION_UP, data.getFloat("x"), data.getFloat("y"), 0)
                else -> return false
            }
            try {
                up.javaClass.getMethod("setDisplayId", Int::class.javaPrimitiveType).invoke(up, displayId)
                return method.invoke(manager, up, if (type == "key") 1 else 0) as Boolean
            } finally { if (up is MotionEvent) up.recycle() }
        } catch (_: Throwable) {
            return if (type == "key" && data.getInt("metaState", 0) != 0) false else inputFallback(type!!, displayId, data)
        } finally {
            if (event is MotionEvent) event.recycle()
        }
    }
    private fun injectDragInput(displayId: Int, data: Bundle): Boolean {
        if (!data.containsKey("x") || !data.containsKey("y") ||
            !data.containsKey("endX") || !data.containsKey("endY")) return false
        val startX = data.getInt("x").toFloat()
        val startY = data.getInt("y").toFloat()
        val endX = data.getInt("endX").toFloat()
        val endY = data.getInt("endY").toFloat()
        val duration = data.getLong("durationMs", 450).coerceIn(50, 2_000)
        val manager = inputManager()
        val method = manager.javaClass.getMethod("injectInputEvent", InputEvent::class.java, Int::class.javaPrimitiveType)
        val downTime = android.os.SystemClock.uptimeMillis()
        fun motion(action: Int, x: Float, y: Float, eventTime: Long): MotionEvent {
            val event = MotionEvent.obtain(downTime, eventTime, action, x, y, 0)
            try {
                event.javaClass.getMethod("setDisplayId", Int::class.javaPrimitiveType).invoke(event, displayId)
                return event
            } catch (failure: Throwable) {
                event.recycle()
                throw failure
            }
        }
        val down = motion(MotionEvent.ACTION_DOWN, startX, startY, downTime)
        try {
            if (!(method.invoke(manager, down, 0) as Boolean)) return false
        } finally { down.recycle() }
        val steps = (duration / 16).toInt().coerceAtLeast(1)
        var movesSent = true
        try {
            for (step in 1 until steps) {
                val fraction = step.toFloat() / steps
                val move = motion(MotionEvent.ACTION_MOVE,
                    startX + (endX - startX) * fraction,
                    startY + (endY - startY) * fraction,
                    downTime + duration * step / steps)
                val sent = try { method.invoke(manager, move, 0) as Boolean }
                    finally { move.recycle() }
                if (!sent) { movesSent = false; break }
                android.os.SystemClock.sleep((duration / steps).coerceAtLeast(1))
            }
        } catch (_: Throwable) {
            movesSent = false
        }
        val up = motion(MotionEvent.ACTION_UP, endX, endY, downTime + duration)
        val upSent = try { method.invoke(manager, up, 0) as Boolean } catch (_: Throwable) { false }
            finally { up.recycle() }
        return movesSent && upSent
    }
    fun launchOnDisplay(component: String, displayId: Int): String {
        if (!validComponent(component) || !ShellPrivilegePolicy.ownsDisplay(displayId, displays.keys)) return "rejected"
        return runCatching {
            val process = ProcessBuilder("am", "start", "--display", displayId.toString(), "-n", component)
                .redirectErrorStream(true).start()
            val output = process.inputStream.bufferedReader().readText().take(2048).replace('\n', ' ')
            val code = process.waitFor()
            if (code == 0) "started $output" else "failed code=$code $output"
        }.getOrElse { "failed ${it.javaClass.simpleName}" }
    }

    fun findTaskId(packageName: String): Int {
        if (!validPackage(packageName)) return -1
        val output = runCatching {
            val process = ProcessBuilder("dumpsys", "activity", "activities").redirectErrorStream(true).start()
            process.inputStream.bufferedReader().readText().take(1_000_000).also { process.waitFor() }
        }.getOrDefault("")
        val escaped = Regex.escape(packageName)
        val taskBlocks = Regex("(?s)(?:Task\\{[^}]*\\}.*?)(?=\\n\\s*Task\\{|$)").findAll(output)
        for (block in taskBlocks) {
            if (Regex("(?:$escaped)(?:/|\\s|})").containsMatchIn(block.value)) {
                Regex("\\b(?:taskId|#)(?:=|\\s*)(\\d+)").find(block.value)?.groupValues?.getOrNull(1)?.toIntOrNull()?.let { return it }
            }
        }
        return -1
    }

    private fun validPackage(value: String) = value.matches(Regex("[A-Za-z0-9_]+(\\.[A-Za-z0-9_]+)+"))
    private fun validComponent(value: String): Boolean {
        if (value.length > 512 || value.count { it == '/' } != 1) return false
        val parts = value.split('/', limit = 2)
        return validPackage(parts[0]) && parts[1].matches(Regex("(?:[A-Za-z0-9_$.]+|\\.[A-Za-z0-9_$.]+)"))
    }

    fun moveTaskToDisplay(taskId: Int, displayId: Int): Boolean {
        if (taskId < 0 || !ShellPrivilegePolicy.ownsDisplay(displayId, displays.keys)) return false
        return runCatching {
            val service = Class.forName("android.app.ActivityTaskManager").getMethod("getService").invoke(null)
            service.javaClass.methods.first { it.name == "moveRootTaskToDisplay" && it.parameterTypes.size == 2 }.invoke(service, taskId, displayId)
            true
        }.getOrDefault(false)
    }
    // S10 has not supplied its single-task lock yet. Keep both operations fail-closed until
    // the caller can prove that lock is held; no ambient shell clipboard access is allowed.
    fun getClipboardText(): String? = null
    fun setClipboardText(text: String): Boolean { require(text.length <= 100_000); return false }
    private fun inputFallback(type: String, displayId: Int, data: Bundle): Boolean = when (type) {
        "key" -> runCommandSucceeded("input", "-d", "$displayId", "keyevent", "${data.getInt("keyCode")}")
        "tap" -> runCommandSucceeded("input", "-d", "$displayId", "tap", "${data.getFloat("x")}", "${data.getFloat("y")}")
        else -> false
    }
    private fun inputManager(): Any = runCatching { Class.forName("android.hardware.input.InputManagerGlobal").getMethod("getInstance").invoke(null) }
        .getOrElse { Class.forName("android.hardware.input.InputManager").getMethod("getInstance").invoke(null)!! }
    private fun runCommand(vararg args: String): String = try {
        val p = ProcessBuilder(*args).redirectErrorStream(true).start()
        val out = p.inputStream.bufferedReader().readText().take(4096)
        if (p.waitFor() == 0) out.ifBlank { "ok" } else ""
    } catch (_: Throwable) { "" }
    private fun runCommandSucceeded(vararg args: String): Boolean = try {
        val p = ProcessBuilder(*args).redirectErrorStream(true).start()
        p.inputStream.use { input -> val buffer = ByteArray(1024); while (input.read(buffer) >= 0) Unit }
        p.waitFor() == 0
    } catch (_: Throwable) { false }
    private fun shellOutput(vararg args: String): String = try {
        val p = ProcessBuilder(*args).redirectErrorStream(true).start()
        val out = p.inputStream.bufferedReader().readText().take(4096)
        if (p.waitFor() == 0) out else ""
    } catch (_: Throwable) { "" }
    companion object {
        @Volatile private var active: ShellPrivilegeBackend? = null
        fun releaseAll() {
            val backend = active ?: return
            backend.displays.values.toList().forEach { runCatching { it.release() } }
            backend.displays.clear()
            backend.displayReaders.values.toList().forEach { runCatching { it.close() } }
            backend.displayReaders.clear()
            backend.frameCache.clear()
        }
    }
    init { active = this }
}
