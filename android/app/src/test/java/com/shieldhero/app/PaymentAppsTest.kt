package com.shieldhero.app

import com.shieldhero.app.domain.PaymentApps
import com.shieldhero.app.domain.PaymentApps.Front
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PaymentAppsTest {
    private val own = linkedSetOf("com.shieldhero.app/com.shieldhero.app.services.S", "com.shieldhero.app/.services.S")

    @Test fun recognisesPaymentAppsOnly() {
        assertTrue(PaymentApps.isPayment("com.phonepe.app", handlesUpi = false, isBrowser = false))
        assertTrue(PaymentApps.isPayment("some.bank", handlesUpi = true, isBrowser = false))
        assertFalse(PaymentApps.isPayment("some.app", handlesUpi = false, isBrowser = false))
        assertFalse(PaymentApps.isPayment("com.whatsapp", handlesUpi = true, isBrowser = false))
        assertFalse(PaymentApps.isPayment("com.instagram.android", handlesUpi = true, isBrowser = false))
        assertFalse(PaymentApps.isPayment("some.browser", handlesUpi = true, isBrowser = true))
        assertFalse(PaymentApps.isPayment("com.android.settings", handlesUpi = true, isBrowser = false))
    }

    @Test fun settingsIsOnlyAHelperForThePinPrompt() {
        fun kind(a: String) = PaymentApps.kindOf(a, setOf("com.phonepe.app"), setOf("com.launcher"))
        assertEquals(Front.PAYMENT, kind("com.phonepe.app/x.Main"))
        assertEquals(Front.HELPER, kind("com.android.settings/com.android.settings.password.ConfirmLockPassword"))
        assertEquals(Front.OTHER, kind("com.android.settings/com.android.settings.Settings"))
        assertEquals(Front.HOME, kind("com.launcher/x.Home"))
        assertEquals(Front.OTHER, kind("com.android.chrome/x.Main"))
    }

    @Test fun protectionComesBackAsSoonAsAnotherAppShows() {
        assertFalse(PaymentApps.mustResume(listOf(Front.PAYMENT), 0, true))
        assertTrue(PaymentApps.mustResume(listOf(Front.OTHER), 0, true))
        assertTrue("split screen", PaymentApps.mustResume(listOf(Front.PAYMENT, Front.OTHER), 0, true))
        assertTrue("screen off", PaymentApps.mustResume(listOf(Front.PAYMENT), 0, false))
        assertFalse(PaymentApps.mustResume(listOf(Front.HOME), PaymentApps.HOME_GRACE_MS - 1, true))
        assertTrue(PaymentApps.mustResume(listOf(Front.HOME), PaymentApps.HOME_GRACE_MS, true))
        assertTrue(PaymentApps.mustResume(emptyList(), PaymentApps.HOME_GRACE_MS, true))
        assertFalse(PaymentApps.mustResume(listOf(Front.HELPER), PaymentApps.HOME_GRACE_MS, true))
        assertTrue(PaymentApps.mustResume(listOf(Front.HELPER), PaymentApps.HELPER_GRACE_MS, true))
    }

    @Test fun otherAccessibilityServicesAreKept() {
        assertEquals("a/b:c/d", PaymentApps.withoutService("a/b:${own.last()}:c/d", own))
        assertEquals("", PaymentApps.withoutService(own.first(), own))
        assertEquals("a/b:${own.first()}", PaymentApps.withService("a/b", own))
        assertEquals(own.first(), PaymentApps.withService(null, own))
        assertEquals("a/b:${own.first()}", PaymentApps.withService("${own.last()}:a/b", own)) // never twice
    }
}
