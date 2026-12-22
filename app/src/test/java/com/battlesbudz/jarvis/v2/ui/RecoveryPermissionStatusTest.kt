package com.battlesbudz.jarvis.v2.ui

import org.junit.Assert.assertEquals
import org.junit.Test

class RecoveryPermissionStatusTest {
    @Test fun classifiesPreciseLocationAsGranted() {
        assertEquals(
            RecoveryLocationPermissionStatus.PRECISE_GRANTED,
            recoveryLocationPermissionStatus(fineGranted = true, coarseGranted = true),
        )
        assertEquals(
            RecoveryLocationPermissionStatus.PRECISE_GRANTED,
            recoveryLocationPermissionStatus(fineGranted = true, coarseGranted = false),
        )
    }

    @Test fun classifiesApproximateAndMissingLocation() {
        assertEquals(
            RecoveryLocationPermissionStatus.APPROXIMATE_ONLY,
            recoveryLocationPermissionStatus(fineGranted = false, coarseGranted = true),
        )
        assertEquals(
            RecoveryLocationPermissionStatus.NOT_GRANTED,
            recoveryLocationPermissionStatus(fineGranted = false, coarseGranted = false),
        )
    }
}
