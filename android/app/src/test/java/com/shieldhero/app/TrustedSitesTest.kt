package com.shieldhero.app

import com.shieldhero.app.domain.PolicyCompiler
import com.shieldhero.app.domain.PolicyInputs
import com.shieldhero.app.domain.PublicSuffixList
import com.shieldhero.app.domain.SharedLists
import com.shieldhero.app.domain.WhitelistMaturity
import com.shieldhero.app.domain.model.BlockKind
import com.shieldhero.app.domain.model.KeywordMode
import com.shieldhero.app.domain.model.Rule
import com.shieldhero.app.domain.model.RuleType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.time.LocalDateTime

class TrustedSitesTest {
    private val psl = File("src/main/assets/PublicSuffixDatabase.list").inputStream().use { PublicSuffixList.parse(it) }
    private val site = "subtitlecat.com"
    private val url = "https://www.subtitlecat.com/subs/1/movie.html"
    private fun auto(host: String) = Rule(1, RuleType.DOMAIN, host, label = Rule.AUTO_LABEL)
    private fun manual(host: String) = Rule(2, RuleType.DOMAIN, host)

    private fun policy(trusted: List<String>, rules: List<Rule>, shared: List<String> = emptyList(), categories: Set<String> = emptySet()) =
        PolicyCompiler.compile(
            PolicyInputs(
                rules = rules, profiles = emptyList(), schedules = emptyList(), enabledCategories = categories, enabledFeeds = emptySet(),
                focusProfileId = null, focusActive = false, safeSearch = true, sharedBlocked = shared, trusted = trusted,
            ),
            LocalDateTime.of(2026, 12, 27, 12, 0), psl,
        )

    @Test fun trustLiftsOnlyAutomaticBlocks() {
        assertEquals(BlockKind.DOMAIN, policy(emptyList(), listOf(auto(site))).checkUrl(url)?.kind)
        val p = policy(listOf(site), listOf(auto(site)))
        assertNull(p.checkUrl(url))
        assertNull(p.checkHost(site))
        assertTrue(p.isTrusted(url))
        assertFalse(p.isTrusted("https://subtitlecat.com.evil.example/"))
        assertFalse(p.isTrusted("https://notsubtitlecat.com/"))
        assertEquals(BlockKind.DOMAIN, policy(listOf(site), listOf(auto("other.com"))).checkUrl("https://other.com/")?.kind)
    }

    @Test fun otherRulesStillBlockATrustedSite() {
        assertEquals(BlockKind.DOMAIN, policy(listOf(site), listOf(manual(site))).checkUrl(url)?.kind)
        assertEquals(BlockKind.DOMAIN, policy(listOf(site), emptyList(), shared = listOf(site)).checkUrl(url)?.kind)
        val word = Rule(3, RuleType.KEYWORD, "porn", KeywordMode.SUBSTRING)
        assertEquals(BlockKind.KEYWORD, policy(listOf(site), listOf(word)).checkUrl("https://subtitlecat.com/?q=porn")?.kind)
    }

    @Test fun explicitPagesNeverBlockATrustedOrGeneralSiteAsAWhole() {
        val p = policy(listOf(site), emptyList())
        assertFalse(p.blocksWholeSite(url))
        assertFalse(p.isAllowlisted(url)) // so its pages are still scanned
        assertFalse(p.blocksWholeSite("https://old.reddit.com/r/x"))
        assertTrue(p.blocksWholeSite("https://other.example.com/"))
        assertTrue(policy(emptyList(), emptyList()).blocksWholeSite(url))
    }

    @Test fun trustingASubdomainDoesNotUnblockTheWholeSite() =
        assertEquals(BlockKind.DOMAIN, policy(listOf("a.example.com"), listOf(auto("example.com"))).checkUrl("https://example.com/")?.kind)

    @Test fun adultSitesAndSuffixesCantBeTrusted() {
        for (h in listOf("pornhub.com", "de.pornhub.com", "anything.xxx", "freeporn-videos.example", "co.uk", "github.io", "1.2.3.4")) {
            assertFalse(h, SharedLists.canTrust(h, psl))
            assertFalse(h, policy(listOf(h), emptyList()).isTrusted("https://$h/"))
        }
        assertTrue(SharedLists.canTrust(site, psl))
        val p = policy(listOf("pornhub.com"), listOf(auto("pornhub.com")), categories = setOf("adult"))
        assertEquals(BlockKind.DOMAIN, p.checkUrl("https://pornhub.com/")?.kind)
    }

    @Test fun newSitesWaitAndRemovalsApplyAtOnce() {
        val h = 3_600_000L
        val t0 = 1_800_000_000_000L
        val remote = listOf(site, "new.com")
        var c = WhitelistMaturity.update(WhitelistMaturity.Clock(), remote, t0)
        assertEquals(listOf(site), SharedLists.activeTrusted(listOf(site), emptyList(), false, WhitelistMaturity.Clock()))
        assertEquals(listOf(site), SharedLists.activeTrusted(listOf(site), remote, true, c))
        c = WhitelistMaturity.update(c, remote, t0 + 24 * h)
        assertEquals(remote, SharedLists.activeTrusted(listOf(site), remote, true, c))
        assertEquals(emptyList<String>(), SharedLists.activeTrusted(listOf(site), emptyList(), true, c)) // bundled, but removed on GitHub
    }

    @Test fun bundledFileMatchesTheRepoAndIsUsable() {
        val text = File("src/main/assets/${SharedLists.BUILT_IN_TRUSTED_ASSET}").readText()
        assertEquals(listOf(site), SharedLists.parseTrusted(text)!!.filter { SharedLists.canTrust(it, psl) })
    }
}
