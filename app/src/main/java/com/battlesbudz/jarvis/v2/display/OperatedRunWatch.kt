package com.battlesbudz.jarvis.v2.display

import android.graphics.Bitmap
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Small, process-local projection of the currently running operated recipe. */
object OperatedRunWatch {
    data class State(
        val recipeName: String,
        val appLabel: String,
        val displayId: Int,
        val bitmap: Bitmap?,
        val startedAtMs: Long,
        val stopRequested: Boolean,
        val paused: Boolean = false,
        val handedOver: Boolean = false,
        val taskId: String? = null,
    )

    private val mutableState = MutableStateFlow<State?>(null)
    val state: StateFlow<State?> = mutableState.asStateFlow()

    @Volatile var onStop: (() -> Unit)? = null

    @Synchronized fun publish(state: State) { mutableState.value = state }

    @Synchronized fun update(transform: (State) -> State) {
        mutableState.value = mutableState.value?.let(transform)
    }

    @Synchronized fun clear() {
        onStop = null
        mutableState.value = null
    }

    fun requestStop() {
        update { it.copy(stopRequested = true) }
        onStop?.invoke()
    }

    fun isSpill(targetPackage: String?, mainForeground: String?): Boolean =
        !targetPackage.isNullOrBlank() && !mainForeground.isNullOrBlank() && targetPackage == mainForeground
}
