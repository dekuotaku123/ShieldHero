package com.shieldhero.app.domain

/**
 * Browsers cloned into another profile (Xiaomi Dual apps, work profiles such as Island or Shelter,
 * Samsung Secure Folder) run outside ShieldHero's DNS filter, because
 * Android keeps a separate VPN per profile. A clone keeps the original package name, so the rule is
 * simple: while a browser has a copy in another profile, that browser is blocked in every copy
 * until the copy is removed. A browser that came preinstalled in such a profile counts as a copy too.
 */
object CloneRules {
    /** An app found in another profile. */
    data class Clone(val packageName: String, val label: String)

    /** Browser packages recognised even when the original isn't installed in the main profile. */
    val knownBrowsers = setOf(
        "com.android.chrome", "com.chrome.beta", "com.chrome.dev", "com.chrome.canary",
        "com.brave.browser", "com.brave.browser_beta", "com.brave.browser_nightly",
        "org.mozilla.firefox", "org.mozilla.firefox_beta", "org.mozilla.fenix", "org.mozilla.focus", "org.mozilla.klar",
        "com.microsoft.emmx", "com.opera.browser", "com.opera.mini.native", "com.opera.gx", "com.opera.browser.beta",
        "com.sec.android.app.sbrowser", "com.sec.android.app.sbrowser.beta", "com.mi.globalbrowser", "com.android.browser",
        "com.UCMobile.intl", "com.uc.browser.en", "com.kiwibrowser.browser", "com.vivaldi.browser", "com.duckduckgo.mobile.android",
        "com.yandex.browser", "org.torproject.torbrowser", "info.guardianproject.orfox", "us.spotco.fennec_dos", "org.bromite.bromite",
        "mark.via.gp", "mark.via", "com.ecosia.android", "com.cloudmosa.puffinFree", "com.android.webview", "com.huawei.browser",
        "com.heytap.browser", "com.vivo.browser", "com.cake.browser", "org.adblockplus.browser", "com.aloha.browser", "com.ghostery.android.ghostery",
    )

    /**
     * Whether an app found in another profile is a browser: a browser in the main profile, a supported
     * or well-known browser, or anything that calls itself a browser.
     */
    fun isBrowserClone(pkg: String, label: String, mainBrowsers: Set<String>): Boolean =
        pkg in mainBrowsers || BuiltInLists.isSupportedBrowser(pkg) || pkg in knownBrowsers ||
            label.contains("browser", ignoreCase = true) || pkg.contains("browser", ignoreCase = true)

    /** Browsers among the apps found in other profiles (ShieldHero itself excluded), one entry per package. */
    fun browserClones(found: List<Clone>, mainBrowsers: Set<String>, ownPackage: String): List<Clone> =
        found.asSequence()
            .filter { it.packageName != ownPackage && it.packageName !in BuiltInLists.browserExemptPackages }
            .filter { isBrowserClone(it.packageName, it.label, mainBrowsers) }
            .distinctBy { it.packageName }
            .sortedBy { it.label.lowercase() }
            .toList()

    fun blockMessage(label: String): String =
        "A copy of $label is in another profile on this phone (Dual apps, a work profile or Secure Folder), " +
            "even if it came preinstalled there. ShieldHero can't filter that copy, so $label is blocked until the copy is removed."
}
