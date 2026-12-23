package com.battlesbudz.jarvis.v2.capsule

/** Mika duration behavior (Apache-2.0) expressed with Faraday's plain English copy. */
object KeptPageCopy {
    fun duration(remainingMs: Long): String {
        val minutes = ((remainingMs.coerceAtLeast(0) + 59_999) / 60_000).coerceAtLeast(1)
        val hours = minutes / 60
        val tail = minutes % 60
        return when {
            hours == 0L -> "${tail}m"
            tail == 0L -> "${hours}h"
            else -> "${hours}h ${tail}m"
        }
    }
}
