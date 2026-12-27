package com.battlesbudz.jarvis.v2.ui

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

internal data class SecureReasons(val privateChat: Boolean = false, val unlockVisibleEditing: Boolean = false) {
    val secure: Boolean get() = privateChat || unlockVisibleEditing
}

internal fun secureFlagForReasons(reasons: SecureReasons): Int =
    if (reasons.secure) android.view.WindowManager.LayoutParams.FLAG_SECURE else 0

/** UI surfaces publish reasons; MainActivity is the sole FLAG_SECURE owner. */
internal object SecureWindowState {
    private val mutable = MutableStateFlow(SecureReasons())
    val state = mutable.asStateFlow()
    fun unlockVisibleEditing(active: Boolean) { mutable.value = mutable.value.copy(unlockVisibleEditing = active) }
}
