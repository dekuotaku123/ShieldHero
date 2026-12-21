package com.shieldhero.app

import com.shieldhero.app.domain.CloneRules
import com.shieldhero.app.domain.CloneRules.Clone
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CloneRulesTest {
    private val own = "com.shieldhero.app"

    @Test fun mainProfileBrowserIsABrowserClone() {
        assertTrue(CloneRules.isBrowserClone("org.example.surf", "Surf", setOf("org.example.surf")))
    }

    @Test fun supportedAndKnownBrowsersCountEvenIfNotInstalledHere() {
        assertTrue(CloneRules.isBrowserClone("com.android.chrome", "Chrome", emptySet()))
        assertTrue(CloneRules.isBrowserClone("com.opera.mini.native", "Opera Mini", emptySet()))
    }

    @Test fun anythingCalledBrowserCounts() {
        assertTrue(CloneRules.isBrowserClone("com.acme.fast", "Super-Fast Browser", emptySet()))
        assertTrue(CloneRules.isBrowserClone("com.acme.browserlite", "Lite", emptySet()))
    }

    @Test fun messengersAndOtherClonesAreLeftAlone() {
        assertFalse(CloneRules.isBrowserClone("com.whatsapp", "WhatsApp", setOf("com.android.chrome")))
        assertFalse(CloneRules.isBrowserClone("com.instagram.android", "Instagram", emptySet()))
    }

    @Test fun browserClonesFiltersDeduplicatesAndSkipsShieldHero() {
        val found = listOf(
            Clone("com.whatsapp", "WhatsApp"),
            Clone("com.android.chrome", "Chrome"),
            Clone("com.android.chrome", "Chrome"),
            Clone(own, "ShieldHero browser guard"),
            Clone("com.google.android.googlequicksearchbox", "Google"),
            Clone("com.brave.browser", "Brave"),
        )
        val clones = CloneRules.browserClones(found, setOf("com.brave.browser"), own)
        assertEquals(listOf("com.brave.browser", "com.android.chrome"), clones.map { it.packageName })
    }

    @Test fun messageNamesTheBrowser() {
        assertTrue(CloneRules.blockMessage("Chrome").contains("Chrome is blocked until the copy is removed"))
    }
}
