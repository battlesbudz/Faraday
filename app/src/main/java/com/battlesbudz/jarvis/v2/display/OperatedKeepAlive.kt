package com.battlesbudz.jarvis.v2.display

/** Pure policy for retaining an operated recipe session after its recipe returns. */
object OperatedKeepAliveDecision {
    fun shouldHold(
        successfulOutcome: Boolean,
        spilled: Boolean,
        stopped: Boolean,
        launchSucceeded: Boolean,
    ): Boolean = successfulOutcome && !spilled && !stopped && launchSucceeded
}
