package com.battlesbudz.jarvis.v2.voice

/** Admission for input prefill during listening; final recognition/replies remain committed work. */
class VoiceWorkScheduler {
    companion object {
        /** Shared ASR-backlog ceiling for optional prefill and pause speculation admission. */
        const val PREFILL_BACKLOG_LIMIT_MS = 200L
    }

    var reason = "ready"
        private set
    /** Incremental prefill preserves state; it does not need restart/draft cooldowns. */
    @Synchronized fun admitPrefill(backlogMs: Long, thermalStatus: Int): Boolean {
        reason = when {
            thermalStatus >= 5 -> "thermal_emergency"
            backlogMs > PREFILL_BACKLOG_LIMIT_MS -> "asr_backlog"
            else -> "ready"
        }
        return reason == "ready"
    }
}
