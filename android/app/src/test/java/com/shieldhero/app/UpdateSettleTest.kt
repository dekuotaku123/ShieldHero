package com.shieldhero.app

import com.shieldhero.app.services.PermissionWatchdog
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class UpdateSettleTest {
    private val t0 = 1_000_000_000_000L

    @Test fun neverUpdatedIsNotSettling() {
        assertFalse(PermissionWatchdog.settling(0L, t0))
    }

    @Test fun settlesForThreeMinutesAfterAnUpdate() {
        assertTrue(PermissionWatchdog.settling(t0, t0))
        assertTrue(PermissionWatchdog.settling(t0, t0 + PermissionWatchdog.UPDATE_SETTLE_MS - 1))
        assertFalse(PermissionWatchdog.settling(t0, t0 + PermissionWatchdog.UPDATE_SETTLE_MS))
    }

    @Test fun clockMovedBackDoesNotExtendTheWindow() {
        assertFalse(PermissionWatchdog.settling(t0, t0 - 1))
    }
}
