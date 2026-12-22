package com.battlesbudz.jarvis.v2.ui

internal enum class RecoveryLocationPermissionStatus {
    PRECISE_GRANTED,
    APPROXIMATE_ONLY,
    NOT_GRANTED,
}

internal fun recoveryLocationPermissionStatus(
    fineGranted: Boolean,
    coarseGranted: Boolean,
): RecoveryLocationPermissionStatus = when {
    fineGranted -> RecoveryLocationPermissionStatus.PRECISE_GRANTED
    coarseGranted -> RecoveryLocationPermissionStatus.APPROXIMATE_ONLY
    else -> RecoveryLocationPermissionStatus.NOT_GRANTED
}
