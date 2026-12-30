package com.shieldhero.app

import com.shieldhero.app.domain.SafeApps
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SafeAppsTest {
    @Test fun aLimitOnASafeAppStillApplies() {
        val e = SafeApps.parse(setOf("com.instagram.android|0"))
        assertTrue(SafeApps.isExempt(e, "com.instagram.android", 1) { false })
        assertFalse(SafeApps.isExempt(e, "com.instagram.android", 1) { true })
        assertFalse(SafeApps.isExempt(e, "other.app", 1) { false })
    }

    private val t0 = 1_000_000_000_000L
    private val day = 24L * 60 * 60 * 1000

    @Test fun newSafeAppWaitsTwoDays() {
        val s = SafeApps.request(emptySet(), "com.example.maps", t0, partnerApproved = false)
        assertFalse("com.example.maps" in SafeApps.activePackages(s, t0))
        assertFalse("com.example.maps" in SafeApps.activePackages(s, t0 + 2 * day - 1))
        assertTrue("com.example.maps" in SafeApps.activePackages(s, t0 + 2 * day))
        assertEquals(2 * day, SafeApps.parse(s).single().remainingMs(t0))
    }

    @Test fun partnerApprovalActivatesImmediately() {
        val s = SafeApps.request(emptySet(), "com.example.maps", t0, partnerApproved = true)
        assertTrue("com.example.maps" in SafeApps.activePackages(s, t0))
    }

    @Test fun reRequestingNeverShortensOrResetsCooldown() {
        val s1 = SafeApps.request(emptySet(), "a.b", t0, false)
        val s2 = SafeApps.request(s1, "a.b", t0 + day, false)
        assertEquals(t0 + 2 * day, SafeApps.parse(s2).single().activeAt)
        assertEquals(1, SafeApps.parse(s2).size)
    }

    @Test fun removalIsImmediate() {
        val s = SafeApps.request(emptySet(), "a.b", t0, true)
        assertTrue(SafeApps.activePackages(SafeApps.remove(s, "a.b"), t0).isEmpty())
    }

    @Test fun settingsAndSelfCanNeverBeSafe() {
        assertFalse(SafeApps.canBeSafe("com.android.settings", "com.shieldhero.app"))
        assertFalse(SafeApps.canBeSafe("com.shieldhero.app", "com.shieldhero.app"))
        assertTrue(SafeApps.canBeSafe("com.google.android.apps.maps", "com.shieldhero.app"))
    }

    @Test fun importedBackupsRestartTheCooldown() {
        val s = SafeApps.fromBackup(listOf("a.b", "a.b", "c.d"), t0)
        assertEquals(2, SafeApps.parse(s).size)
        assertTrue(SafeApps.activePackages(s, t0 + day).isEmpty())
    }
}
