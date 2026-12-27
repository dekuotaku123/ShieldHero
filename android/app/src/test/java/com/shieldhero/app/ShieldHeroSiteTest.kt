package com.shieldhero.app

import com.shieldhero.app.domain.BuiltInLists
import com.shieldhero.app.domain.FilteredDns
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ShieldHeroSiteTest {
    @Test fun officialSiteIsNotPageScanned() {
        assertTrue(BuiltInLists.isShieldHeroSite("https://dekuotaku123.github.io/ShieldHero/"))
        assertTrue(BuiltInLists.isShieldHeroSite("dekuotaku123.github.io/ShieldHero/#download"))
        assertTrue(BuiltInLists.isShieldHeroSite("dekuotaku123.github.io/shieldhero"))
    }

    @Test fun lookalikesAreStillScanned() {
        assertFalse(BuiltInLists.isShieldHeroSite("dekuotaku123.github.io/ShieldHeroX/"))
        assertFalse(BuiltInLists.isShieldHeroSite("someone.github.io/ShieldHero/"))
        assertFalse(BuiltInLists.isShieldHeroSite("evil.com/dekuotaku123.github.io/ShieldHero/"))
    }

    @Test fun dnsFallbackIsTheFamilyFilter() {
        assertEquals("94.140.14.15", FilteredDns.DEFAULT)
    }
}
