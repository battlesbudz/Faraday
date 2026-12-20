package com.battlesbudz.jarvis.v2.display

import android.content.Context
import android.hardware.display.DisplayManager
import android.os.Build
import android.os.PowerManager
import android.util.DisplayMetrics
import android.view.Display
import com.battlesbudz.jarvis.v2.privilege.IPrivilegeHelper
import com.battlesbudz.jarvis.v2.privilege.OperatedDisplayFlags
import com.battlesbudz.jarvis.v2.privilege.PrivilegeHandoffState

/** Deterministic, single-display health check. Android access is kept behind [Port] for tests. */
internal class OperatedDisplayCheck(private val port: Port) {
    data class Start(val apk: String, val sdk: Int, val device: String)
    data class MainDisplay(val width: Int, val height: Int, val densityDpi: Int, val rotation: Int)
    data class Granted(
        val name: String,
        val state: Int,
        val rotation: Int,
        val modeWidth: Int,
        val modeHeight: Int,
        val refreshRate: Float,
        val flags: Int,
    )
    data class Frame(val width: Int, val height: Int, val bytes: Int, val capturedAtMs: Long)
    data class Outcome(val lines: List<String>, val passed: Boolean, val failedStep: String?)

    interface Port {
        fun start(): Start
        fun helper(): Helper
        fun pairingConnected(): Boolean
        fun batteryWhitelist(): Boolean?
        fun mainDisplay(): MainDisplay
        fun create(width: Int, height: Int, densityDpi: Int): Int
        fun granted(displayId: Int): Granted
        fun readFrame(displayId: Int): Frame?
        fun release(displayId: Int)
        fun isListed(displayId: Int): Boolean
        fun recordImportant(line: String)
    }

    data class Helper(val present: Boolean, val binderAlive: Boolean, val state: String)

    fun run(): Outcome {
        val lines = mutableListOf<String>()
        fun emit(body: String) {
            val line = "Piece0 $body"
            lines += line
            port.recordImportant(line)
        }
        var failedStep: String? = null
        fun fail(step: String, error: Throwable) {
            if (failedStep == null) failedStep = step
            emit("error step=$step class=${error.javaClass.name} message=${error.message ?: ""}")
        }
        fun done(): Outcome {
            emit("done pass=${failedStep == null} failedStep=${failedStep ?: "none"}")
            return Outcome(lines.toList(), failedStep == null, failedStep)
        }

        val start = try { port.start() } catch (error: Throwable) {
            fail("start", error)
            return done()
        }
        emit("start apk=${start.apk} sdk=${start.sdk} device=${start.device}")

        val helper = try { port.helper() } catch (error: Throwable) {
            fail("helper", error)
            return done()
        }
        emit("helper present=${helper.present} binderAlive=${helper.binderAlive} state=\"${helper.state}\"")
        if (!helper.present || !helper.binderAlive) {
            failedStep = "helper"
            return done()
        }

        try {
            val connected = port.pairingConnected()
            val battery = port.batteryWhitelist()?.toString() ?: "ABSENT"
            emit("pairing connected=$connected batteryWhitelist=$battery")
        } catch (error: Throwable) {
            fail("pairing", error)
            return done()
        }

        val main = try { port.mainDisplay() } catch (error: Throwable) {
            fail("main", error)
            return done()
        }
        emit("main displayId=0 width=${main.width} height=${main.height} densityDpi=${main.densityDpi} rotation=${main.rotation}")
        val flagsRequested = OperatedDisplayFlags.forSdk(start.sdk)
        emit("create requested name=Faraday-piece0-check width=${main.width} height=${main.height} densityDpi=${main.densityDpi} flagsRequested=$flagsRequested flagsRequestedNames=${decodeFlags(flagsRequested).joinToString(",")}")

        val created = try {
            val id = port.create(main.width, main.height, main.densityDpi)
            emit("create result displayId=$id ok=${id > 0} error=none")
            id
        } catch (error: Throwable) {
            emit("create result displayId=-1 ok=false error=${error.javaClass.name}:${error.message ?: ""}")
            fail("create", error)
            return done()
        }
        if (created <= 0) {
            failedStep = "create"
            return done()
        }

        try {
            val granted = port.granted(created)
            emit("granted displayId=$created name=${granted.name} state=${granted.state} rotation=${granted.rotation} mode=${granted.modeWidth}x${granted.modeHeight}@${granted.refreshRate} flagsRaw=${granted.flags} flagsDecoded=${decodeFlags(granted.flags).joinToString(",")} trustedBit=${(granted.flags and OperatedDisplayFlags.TRUSTED) != 0} ownFocusBit=${(granted.flags and OperatedDisplayFlags.OWN_FOCUS) != 0}")
        } catch (error: Throwable) {
            fail("granted", error)
        }

        if (failedStep == null) {
            try {
                val frame = port.readFrame(created)
                emit("frame displayId=$created result=${if (frame == null) "null" else "frame"} width=${frame?.width ?: 0} height=${frame?.height ?: 0} bytes=${frame?.bytes ?: 0} capturedAtMs=${frame?.capturedAtMs ?: 0}")
            } catch (error: Throwable) {
                fail("frame", error)
            }
        }

        var released = false
        try {
            port.release(created)
            released = true
        } catch (error: Throwable) {
            fail("release", error)
        }
        val stillListed = try { port.isListed(created) } catch (error: Throwable) {
            fail("release", error)
            true
        }
        emit("release displayId=$created released=$released stillListed=$stillListed")
        if (stillListed && failedStep == null) failedStep = "release"
        return done()
    }

    private fun decodeFlags(flags: Int): List<String> = listOf(
        DisplayManager.VIRTUAL_DISPLAY_FLAG_PUBLIC to "PUBLIC",
        DisplayManager.VIRTUAL_DISPLAY_FLAG_PRESENTATION to "PRESENTATION",
        DisplayManager.VIRTUAL_DISPLAY_FLAG_OWN_CONTENT_ONLY to "OWN_CONTENT_ONLY",
        DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR to "AUTO_MIRROR",
        OperatedDisplayFlags.SUPPORTS_TOUCH to "SUPPORTS_TOUCH",
        OperatedDisplayFlags.ROTATES_WITH_CONTENT to "ROTATES_WITH_CONTENT",
        OperatedDisplayFlags.DESTROY_CONTENT_ON_REMOVAL to "DESTROY_CONTENT_ON_REMOVAL",
        OperatedDisplayFlags.SHOULD_SHOW_SYSTEM_DECORATIONS to "SHOULD_SHOW_SYSTEM_DECORATIONS",
        OperatedDisplayFlags.TRUSTED to "TRUSTED",
        OperatedDisplayFlags.OWN_DISPLAY_GROUP to "OWN_DISPLAY_GROUP",
        OperatedDisplayFlags.ALWAYS_UNLOCKED to "ALWAYS_UNLOCKED",
        OperatedDisplayFlags.TOUCH_FEEDBACK_DISABLED to "TOUCH_FEEDBACK_DISABLED",
        OperatedDisplayFlags.OWN_FOCUS to "OWN_FOCUS",
        OperatedDisplayFlags.DEVICE_DISPLAY_GROUP to "DEVICE_DISPLAY_GROUP",
    ).filter { (bit, _) -> (flags and bit) != 0 }.map { it.second }.ifEmpty { listOf("none") }
}

/** Android adapter used by the Settings action. It always uses the app's existing helper path. */
internal class AndroidOperatedDisplayCheckPort(
    private val context: Context,
    private val pairingConnectedValue: Boolean,
    private val record: (String) -> Unit,
) : OperatedDisplayCheck.Port {
    private val displayManager = context.getSystemService(DisplayManager::class.java)
    private var operatedDisplay: HelperOperatedDisplay? = null

    override fun start(): OperatedDisplayCheck.Start {
        val info = context.packageManager.getPackageInfo(context.packageName, 0)
        val version = "${info.versionName ?: "unknown"}/${info.longVersionCode}"
        return OperatedDisplayCheck.Start(version, Build.VERSION.SDK_INT, Build.MODEL ?: "unknown")
    }

    override fun helper(): OperatedDisplayCheck.Helper {
        val binder = PrivilegeHandoffState.helper.get()
        val alive = binder?.isBinderAlive == true
        val state = if (!alive) "ABSENT" else IPrivilegeHelper.Stub.asInterface(binder).getPrivilegeState()
        return OperatedDisplayCheck.Helper(binder != null, alive, state)
    }

    override fun pairingConnected() = pairingConnectedValue

    override fun batteryWhitelist(): Boolean? = runCatching {
        context.getSystemService(PowerManager::class.java)?.isIgnoringBatteryOptimizations(context.packageName)
    }.getOrNull()

    @Suppress("DEPRECATION")
    override fun mainDisplay(): OperatedDisplayCheck.MainDisplay {
        val windowManager = context.getSystemService(android.view.WindowManager::class.java)
            ?: throw IllegalStateException("WindowManager is unavailable")
        val display = displayManager.getDisplay(Display.DEFAULT_DISPLAY)
            ?: throw IllegalStateException("Main display 0 is unavailable")
        val metrics = DisplayMetrics()
        windowManager.defaultDisplay.getRealMetrics(metrics)
        return OperatedDisplayCheck.MainDisplay(metrics.widthPixels, metrics.heightPixels, metrics.densityDpi, display.rotation)
    }

    override fun create(width: Int, height: Int, densityDpi: Int): Int {
        val owner = HelperOperatedDisplay()
        operatedDisplay = owner
        return owner.create("piece0-check", "Piece 0", width, height, densityDpi).displayId
    }

    override fun granted(displayId: Int): OperatedDisplayCheck.Granted {
        val display = displayManager.getDisplay(displayId)
            ?: throw IllegalStateException("DisplayManager did not list displayId=$displayId")
        val mode = display.mode
        return OperatedDisplayCheck.Granted(display.name, display.state, display.rotation,
            mode.physicalWidth, mode.physicalHeight, mode.refreshRate, display.flags)
    }

    override fun readFrame(displayId: Int): OperatedDisplayCheck.Frame? =
        operatedDisplay?.readFrame()?.let { OperatedDisplayCheck.Frame(it.width, it.height, it.rgba.size, it.capturedAtMs) }

    override fun release(displayId: Int) { operatedDisplay?.close() }

    override fun isListed(displayId: Int) = displayManager.getDisplay(displayId) != null

    override fun recordImportant(line: String) = record(line)
}
