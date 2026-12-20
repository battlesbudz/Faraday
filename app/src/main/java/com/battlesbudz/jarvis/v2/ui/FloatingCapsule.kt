package com.battlesbudz.jarvis.v2.ui

import android.content.Context
import android.content.Intent
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView
import com.battlesbudz.jarvis.v2.actions.ScreenControlService

/**
 * A small pill that can float over other apps to show Faraday status. It is off by default and
 * needs the draw-over-apps permission Battles grants in system settings. Tap the status to open
 * Faraday, tap Stop to ask the current screen-control task to stop, and drag the status area to
 * move the pill. Slice 1 provides status, open, and stop; needs-you queue, hold-to-talk, and
 * screen-capture-to-chat are later slices and are deliberately not built here.
 */
object FloatingCapsuleSettings {
    private const val PREFERENCES = "floating_capsule"
    private const val ENABLED = "enabled"

    fun isEnabled(context: Context): Boolean = runCatching {
        context.applicationContext.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE)
            .getBoolean(ENABLED, false)
    }.getOrDefault(false)

    fun setEnabled(context: Context, enabled: Boolean) {
        runCatching {
            context.applicationContext.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE)
                .edit().putBoolean(ENABLED, enabled).apply()
        }
    }

    fun shouldShow(enabled: Boolean, canDrawOverlays: Boolean): Boolean = enabled && canDrawOverlays

    fun statusLabel(status: String?): String {
        val trimmed = status?.trim().orEmpty()
        return if (trimmed.isBlank()) "Faraday · Ready" else "Faraday · ${trimmed.take(32)}"
    }

    fun canDrawOverlays(context: Context): Boolean = runCatching {
        android.provider.Settings.canDrawOverlays(context)
    }.getOrDefault(false)
}

object FloatingCapsuleController {
    @Volatile private var overlayView: LinearLayout? = null
    @Volatile private var windowManager: WindowManager? = null
    @Volatile private var statusText: TextView? = null
    @Volatile private var layoutParams: WindowManager.LayoutParams? = null

    @Synchronized
    fun refresh(context: Context): Boolean = runCatching {
        if (FloatingCapsuleSettings.shouldShow(
                FloatingCapsuleSettings.isEnabled(context), FloatingCapsuleSettings.canDrawOverlays(context))) {
            show(context)
        } else {
            hide()
            false
        }
    }.getOrDefault(false)

    @Synchronized
    fun show(context: Context, status: String? = null): Boolean {
        if (overlayView != null) {
            if (status != null) updateStatus(status)
            return true
        }
        if (!FloatingCapsuleSettings.canDrawOverlays(context)) return false

        val appContext = context.applicationContext
        return try {
            val manager = appContext.getSystemService(Context.WINDOW_SERVICE) as WindowManager
            val density = appContext.resources.displayMetrics.density
            fun dp(value: Int) = (value * density).toInt()
            val pill = LinearLayout(appContext).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(12), dp(8), dp(8), dp(8))
                background = GradientDrawable().apply {
                    setColor(0xE61C1C1E.toInt())
                    cornerRadius = dp(24).toFloat()
                }
            }
            val label = TextView(appContext).apply {
                text = FloatingCapsuleSettings.statusLabel(status)
                setTextColor(0xFFFFFFFF.toInt())
                textSize = 14f
                setPadding(0, dp(2), dp(8), dp(2))
            }
            val stop = TextView(appContext).apply {
                text = "Stop"
                setTextColor(0xFFFF7777.toInt())
                textSize = 14f
                setPadding(dp(8), dp(7), dp(8), dp(7))
                isClickable = true
                setOnClickListener {
                    runCatching { ScreenControlService.sharedSession.requestStop() }
                    updateStatus("Stopping")
                }
            }
            pill.addView(label)
            pill.addView(stop)

            // Dragging is attached only to the status area, leaving Stop as a plain click target.
            val params = WindowManager.LayoutParams(
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
                PixelFormat.TRANSLUCENT,
            ).apply {
                gravity = Gravity.TOP or Gravity.START
                x = dp(16)
                y = dp(96)
            }
            label.setOnTouchListener(object : View.OnTouchListener {
                private var downRawX = 0f
                private var downRawY = 0f
                private var startX = 0
                private var startY = 0
                private var dragging = false
                private val threshold = dp(8).toFloat()

                override fun onTouch(view: View, event: MotionEvent): Boolean = try {
                    when (event.actionMasked) {
                        MotionEvent.ACTION_DOWN -> {
                            downRawX = event.rawX
                            downRawY = event.rawY
                            startX = params.x
                            startY = params.y
                            dragging = false
                            true
                        }
                        MotionEvent.ACTION_MOVE -> {
                            val dx = event.rawX - downRawX
                            val dy = event.rawY - downRawY
                            if (dragging || kotlin.math.hypot(dx.toDouble(), dy.toDouble()) > threshold) {
                                dragging = true
                                params.x = startX + dx.toInt()
                                params.y = startY + dy.toInt()
                                manager.updateViewLayout(pill, params)
                            }
                            true
                        }
                        MotionEvent.ACTION_UP -> {
                            if (!dragging) openFaraday(appContext)
                            true
                        }
                        MotionEvent.ACTION_CANCEL -> true
                        else -> false
                    }
                } catch (_: Exception) {
                    false
                }
            })

            overlayView = pill
            windowManager = manager
            statusText = label
            layoutParams = params
            manager.addView(pill, params)
            true
        } catch (_: Exception) {
            overlayView = null
            windowManager = null
            statusText = null
            layoutParams = null
            false
        }
    }

    private fun openFaraday(context: Context) {
        runCatching {
            context.packageManager.getLaunchIntentForPackage(context.packageName)?.let { intent ->
                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                context.startActivity(intent)
            }
        }
    }

    @Synchronized
    fun updateStatus(status: String?) {
        runCatching { statusText?.text = FloatingCapsuleSettings.statusLabel(status) }
    }

    @Synchronized
    fun hide() {
        val view = overlayView
        val manager = windowManager
        try {
            if (view != null && manager != null) manager.removeView(view)
        } catch (_: Exception) {
            // The window may already have been removed by the system.
        } finally {
            overlayView = null
            windowManager = null
            statusText = null
            layoutParams = null
        }
    }

    @Synchronized
    fun isShowing(): Boolean = overlayView != null
}
