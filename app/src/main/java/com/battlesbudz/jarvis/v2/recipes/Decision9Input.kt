package com.battlesbudz.jarvis.v2.recipes
import android.content.ClipData
import android.os.Build
import android.os.PersistableBundle
import android.view.KeyEvent
object CtrlKeys {
 val NAMES = setOf("ctrl_a", "ctrl_c", "ctrl_v", "ctrl_x", "ctrl_z")
 fun keyCode(name: String): Int? = when(name) { "ctrl_a" -> KeyEvent.KEYCODE_A; "ctrl_c" -> KeyEvent.KEYCODE_C; "ctrl_v" -> KeyEvent.KEYCODE_V; "ctrl_x" -> KeyEvent.KEYCODE_X; "ctrl_z" -> KeyEvent.KEYCODE_Z; else -> null }
 fun metaState(): Int = KeyEvent.META_CTRL_ON or KeyEvent.META_CTRL_LEFT_ON
}

enum class ClipboardWriteResult { VERIFIED, SET_READBACK_UNAVAILABLE, FAILED }

/** Classifies clipboard writes without treating denied readback as a failed set. */
object ClipboardWriteClassification {
 fun classify(setAccepted: Boolean, readback: String?, expected: String): ClipboardWriteResult = when {
  !setAccepted -> ClipboardWriteResult.FAILED
  readback == expected -> ClipboardWriteResult.VERIFIED
  readback == null || (readback.isEmpty() && expected.isNotEmpty()) -> ClipboardWriteResult.SET_READBACK_UNAVAILABLE
  else -> ClipboardWriteResult.FAILED
 }
}

object SensitiveClipboard {
 const val EXTRA_KEY = "android.content.extra.IS_SENSITIVE"
 fun shouldMark(sdkInt: Int) = sdkInt >= 33
 /** Sensitive marking tells Android not to show the clipboard preview popup for text Faraday copied. */
 fun clip(text: String): ClipData = ClipData.newPlainText("faraday", text).apply { if (shouldMark(Build.VERSION.SDK_INT)) description.extras = PersistableBundle().apply { putBoolean(EXTRA_KEY, true) } }
}
