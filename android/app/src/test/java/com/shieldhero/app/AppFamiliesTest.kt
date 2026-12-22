package com.shieldhero.app

import com.shieldhero.app.domain.AppFamilies
import com.shieldhero.app.domain.PolicyCompiler
import com.shieldhero.app.domain.PolicyInputs
import com.shieldhero.app.domain.PublicSuffixList
import com.shieldhero.app.domain.model.Rule
import com.shieldhero.app.domain.model.RuleType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.time.LocalDateTime

class AppFamiliesTest {
    private val psl by lazy { File("src/main/assets/PublicSuffixDatabase.list").inputStream().use { PublicSuffixList.parse(it) } }

    private fun policy(vararg rules: Rule) = PolicyCompiler.compile(
        PolicyInputs(rules.toList(), emptyList(), emptyList(), emptySet(), emptySet(), focusProfileId = null, focusActive = false, safeSearch = true),
        LocalDateTime.of(2026, 12, 22, 12, 0), psl,
    )

    @Test fun otherVersionsOfAnAppAreRecognised() {
        assertEquals("instagram", AppFamilies.forPackage("com.instagram.lite")?.id)
        // Unknown mod, recognised by its name.
        assertEquals("instagram", AppFamilies.forPackage("com.some.mod", "Instander")?.id)
        assertEquals("instagram", AppFamilies.forPackage("x.y.z", "Instagram Pro")?.id)
        assertTrue(AppFamilies.isLabelOnlyMember("x.y.z", AppFamilies.forPackage("x.y.z", "Instagram Pro")!!))
        // Not every app with a similar name.
        assertNull(AppFamilies.forPackage("com.instacart.client", "Instacart"))
        assertNull(AppFamilies.forPackage("com.instagram.barcelona", "Threads"))
        assertNull(AppFamilies.forPackage("com.google.android.apps.youtube.music", "YouTube Music"))
        assertEquals("youtube", AppFamilies.forPackage("org.schabi.newpipe")?.id)
    }

    @Test fun websitesBelongToTheirApp() {
        assertEquals("instagram", AppFamilies.forHost("www.instagram.com")?.id)
        assertEquals("instagram", AppFamilies.forHost("m.instagram.com")?.id)
        assertEquals("youtube", AppFamilies.forHost("m.youtube.com")?.id)
        assertNull(AppFamilies.forHost("music.youtube.com"))
        assertNull(AppFamilies.forHost("notinstagram.com"))
        assertEquals("instagram.com", AppFamilies.hostOf("instagram.com/direct/inbox/"))
        assertEquals("www.instagram.com", AppFamilies.hostOf("https://www.instagram.com/reels/abc?x=1"))
        val ig = AppFamilies.forHost("instagram.com")!!
        assertTrue(AppFamilies.isMessagesUrl(ig, "https://www.instagram.com/direct/t/123/"))
        assertFalse(AppFamilies.isMessagesUrl(ig, "instagram.com/reels/"))
        assertFalse(AppFamilies.isMessagesUrl(ig, "instagram.com"))
    }

    @Test fun aRuleCoversTheWholeFamily() {
        val p = policy(Rule(1, RuleType.APP, "com.instagram.android", quotaMinutes = 30))
        assertEquals(30, p.appRuleFor("com.instagram.lite")?.quotaMinutes)
        assertEquals("com.instagram.android", p.appRuleFor("com.mod.app", "AeroInsta")?.value)
        assertEquals("com.instagram.android", p.ruleForHost("www.instagram.com")?.second?.value)
        assertNull(p.appRuleFor("com.google.android.youtube"))
        assertNull(p.ruleForHost("youtube.com"))
        // The limit is reached for the family as a whole.
        val rule = p.appRuleFor("com.instagram.lite")!!
        assertNull(p.checkRule(rule, "Instagram") { 29 })
        assertNotNull(p.checkRule(rule, "Instagram") { 30 })
    }

    @Test fun anAlwaysBlockedVersionBeatsALimit() {
        val p = policy(
            Rule(1, RuleType.APP, "com.instagram.android", quotaMinutes = 60),
            Rule(2, RuleType.APP, "com.instagram.lite"),
        )
        assertEquals(0, p.appRuleFor("me.austinhuang.instagrabber")?.quotaMinutes)
        assertEquals(0, p.ruleForHost("instagram.com")?.second?.quotaMinutes)
        // Each listed app keeps its own rule.
        assertEquals(60, p.appRuleFor("com.instagram.android")?.quotaMinutes)
    }
}
