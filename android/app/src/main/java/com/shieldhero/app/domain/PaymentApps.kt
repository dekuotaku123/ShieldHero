package com.shieldhero.app.domain

/**
 * UPI and bank apps refuse to run while another app's accessibility service is on. ShieldHero really
 * switches its service off while one of them is on screen (see PaymentPause), and back on afterwards.
 * This decides which apps count, and when the pause must end.
 */
object PaymentApps {
    /** Common Indian payment and bank apps. Others are recognised by handling upi:// links. */
    val known = setOf(
        "com.google.android.apps.nbu.paisa.user", // Google Pay
        "com.phonepe.app",
        "net.one97.paytm",
        "in.org.npci.upiapp", // BHIM
        "com.dreamplug.androidapp", // CRED
        "com.mobikwik_new",
        "com.freecharge.android",
        "com.naviapp",
        "money.super.payments",
        "com.sbi.lotusintouch", // YONO SBI
        "com.sbi.SBIFreedomPlus", // YONO Lite
        "com.sbi.upi",
        "com.snapwork.hdfc",
        "com.csam.icici.bank.imobile",
        "com.axis.mobile",
        "com.msf.kbank.mobile", // Kotak
    )

    /** These handle upi:// links too, but are chat, shopping or social apps: they never pause protection. */
    private val neverPayment = setOf("com.whatsapp", "com.whatsapp.w4b", "in.amazon.mShop.android.shopping", "com.flipkart.android")

    fun isPayment(pkg: String, handlesUpi: Boolean, isBrowser: Boolean): Boolean = when {
        isBrowser || pkg in neverPayment || AppFamilies.forPackage(pkg) != null || pkg in BuiltInLists.settingsPackages -> false
        else -> pkg in known || handlesUpi
    }

    enum class Front { PAYMENT, HELPER, HOME, OTHER }

    private val helpers = setOf(
        "com.android.systemui", "android", "com.google.android.gms",
        "com.google.android.permissioncontroller", "com.android.permissioncontroller",
    )

    /** What the activity "package/class" is during a payment. */
    fun kindOf(activity: String, payment: Set<String>, home: Set<String>): Front {
        val pkg = activity.substringBefore('/')
        val cls = activity.substringAfter('/', "")
        return when {
            pkg in payment -> Front.PAYMENT
            // The phone's PIN / pattern prompt that payment apps open is part of Settings.
            pkg in helpers || (pkg == "com.android.settings" && (cls.contains("ConfirmDeviceCredential") || cls.contains("ConfirmLock"))) -> Front.HELPER
            pkg in home -> Front.HOME
            else -> Front.OTHER
        }
    }

    /** The home screen, recents or a gap between two screens: long enough to reopen the payment app. */
    const val HOME_GRACE_MS = 20_000L
    /** A permission or PIN prompt on top of the payment app. */
    const val HELPER_GRACE_MS = 120_000L

    /**
     * Whether protection must come back now. [resumed] are the activities on screen (several in split
     * screen); [sincePaymentMs] is how long ago a payment app was last seen. Any other app on screen
     * ends the pause at once, even beside a payment app.
     */
    fun mustResume(resumed: Collection<Front>, sincePaymentMs: Long, screenOn: Boolean): Boolean = when {
        !screenOn || Front.OTHER in resumed -> true
        Front.PAYMENT in resumed -> false
        Front.HELPER in resumed -> sincePaymentMs >= HELPER_GRACE_MS
        else -> sincePaymentMs >= HOME_GRACE_MS
    }

    /** The enabled-services setting ("pkg/cls:pkg/cls") without the service [names] stands for; others are kept. */
    fun withoutService(raw: String?, names: Set<String>): String =
        raw.orEmpty().split(':').filter { it.isNotBlank() && it !in names }.joinToString(":")

    /** The setting with the service on (once); other apps' services are kept. */
    fun withService(raw: String?, names: Set<String>): String =
        listOf(withoutService(raw, names), names.first()).filter { it.isNotEmpty() }.joinToString(":")
}
