package com.shieldhero.app

import com.shieldhero.app.domain.AdultContentClassifier
import com.shieldhero.app.domain.PolicyCompiler
import com.shieldhero.app.domain.PolicyInputs
import com.shieldhero.app.domain.PublicSuffixList
import com.shieldhero.app.domain.SharedLists
import com.shieldhero.app.domain.WhitelistMatcher
import com.shieldhero.app.domain.WhitelistMaturity
import com.shieldhero.app.domain.model.BlockKind
import com.shieldhero.app.domain.model.ContentSensitivity
import com.shieldhero.app.domain.model.KeywordMode
import com.shieldhero.app.domain.model.Rule
import com.shieldhero.app.domain.model.RuleType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.BeforeClass
import org.junit.Test
import java.io.File
import java.time.LocalDateTime

class SharedListsTest {
    companion object {
        lateinit var psl: PublicSuffixList

        @BeforeClass @JvmStatic fun load() {
            psl = File("src/main/assets/PublicSuffixDatabase.list").inputStream().use { PublicSuffixList.parse(it) }
        }

        const val H = 3_600_000L
        const val T0 = 1_800_000_000_000L
    }

    private fun entry(s: String) = SharedLists.parseWhitelistEntry(s)!!

    // ---- Parsing -------------------------------------------------------------------------------

    @Test fun blocklistParsing() {
        val text = """
            # comment
              Example.COM
            https://www.Bad-Site.net/
            #another.com

            sub.example.org
            not a host
            example.com/path
            com
            example.com
        """.trimIndent()
        assertEquals(listOf("example.com", "bad-site.net", "sub.example.org"), SharedLists.parseBlocklist(text))
    }

    @Test fun whitelistParsing() {
        val e = entry("Reddit.com/r/EarthPorn")
        assertEquals("reddit.com", e.host)
        assertEquals("/r/earthporn", e.path)
        assertEquals("EarthPorn", e.name)
        assertEquals(e.key, entry("https://www.reddit.com/r/earthporn/").key)
        val parsed = SharedLists.parseWhitelist("# x\nreddit.com/r/NoFap\nREDDIT.COM/r/nofap\n\nbad entry\nreddit.com/r/x?y=1\nlocalhost/a\nexample.org\n")!!
        assertEquals(listOf("reddit.com/r/nofap", "example.org"), parsed.map { it.key })
    }

    @Test fun sizeLimits() {
        val ok = (1..SharedLists.MAX_ENTRIES).joinToString("\n") { "s$it.example.com" }
        assertEquals(SharedLists.MAX_ENTRIES, SharedLists.parseBlocklist(ok)!!.size)
        // Comments and blank lines don't count towards the entry limit.
        assertNotNull(SharedLists.parseBlocklist("# note\n\n" + ok))
        assertNull(SharedLists.parseBlocklist(ok + "\nextra.example.com"))
        assertNull(SharedLists.parseWhitelist((1..5_001).joinToString("\n") { "reddit.com/r/s$it" }))
        val big = "# " + "x".repeat(SharedLists.MAX_BYTES) + "\nexample.com"
        assertNull(SharedLists.parseBlocklist(big))
        assertNull(SharedLists.parseWhitelist(big))
    }

    @Test fun bundledWhitelistIsClean() {
        val list = SharedLists.parseWhitelist(File("src/main/assets/${SharedLists.BUILT_IN_ASSET}").readText())!!
        assertEquals(187, list.size)
        assertTrue(list.all { it.host == "reddit.com" && it.path.startsWith("/r/") })
        assertEquals(187, SharedLists.usable(list, psl).size)
    }

    // ---- Matching ------------------------------------------------------------------------------

    @Test fun whitelistMatching() {
        val m = WhitelistMatcher(listOf(entry("reddit.com/r/EarthPorn")))
        assertNotNull(m.match("https://old.reddit.com/r/earthporn/comments/x"))
        assertNotNull(m.match("reddit.com/r/EarthPorn"))
        assertNotNull(m.match("https://www.reddit.com/r/EarthPorn/?sort=top"))
        assertNotNull(m.match("np.reddit.com/r/EARTHPORN/"))
        assertNotNull(m.match("https://m.reddit.com/r/Earth%50orn/top"))
        assertNull(m.match("https://old.reddit.com/r/earthpornx"))
        assertNull(m.match("https://old.reddit.com/r/other"))
        assertNull(m.match("https://reddit.com/"))
        assertNull(m.match("https://notreddit.com/r/earthporn"))
        assertNull(m.match("https://reddit.com.evil.example/r/earthporn"))
    }

    // ---- 24-hour wait (GitHub Date header) --------------------------------------------------------

    @Test fun maturityAfter24HoursOfGitHubTime() {
        val k = "reddit.com/r/newsub"
        var c = WhitelistMaturity.update(WhitelistMaturity.Clock(), listOf(k), T0)
        assertFalse(WhitelistMaturity.isActive(c, k))
        c = WhitelistMaturity.update(c, listOf(k), T0 + 23 * H)
        assertFalse(WhitelistMaturity.isActive(c, k))
        assertEquals(H, WhitelistMaturity.remainingMs(c, k))
        c = WhitelistMaturity.update(c, listOf(k), T0 + 24 * H)
        assertTrue(WhitelistMaturity.isActive(c, k))
    }

    @Test fun noDateRecordsNothingAndMaturesNothing() {
        val k = "reddit.com/r/newsub"
        var c = WhitelistMaturity.update(WhitelistMaturity.Clock(), listOf(k), null)
        assertTrue(c.firstSeen.isEmpty())
        c = WhitelistMaturity.update(c, listOf(k), T0)
        c = WhitelistMaturity.update(c, listOf(k), null)
        c = WhitelistMaturity.update(c, listOf(k), 0L)
        assertFalse(WhitelistMaturity.isActive(c, k))
        assertEquals(T0, c.latestServerDate)
    }

    @Test fun removalForgetsAndReAddRestartsTheWait() {
        val k = "reddit.com/r/newsub"
        var c = WhitelistMaturity.update(WhitelistMaturity.Clock(), listOf(k), T0)
        c = WhitelistMaturity.update(c, listOf(k), T0 + 25 * H)
        assertTrue(WhitelistMaturity.isActive(c, k))
        c = WhitelistMaturity.update(c, emptyList(), T0 + 26 * H)       // removed: applies at once
        assertFalse(WhitelistMaturity.isActive(c, k))
        assertNull(c.firstSeen[k])
        c = WhitelistMaturity.update(c, listOf(k), T0 + 27 * H)         // re-added: wait starts again
        assertFalse(WhitelistMaturity.isActive(c, k))
        c = WhitelistMaturity.update(c, listOf(k), T0 + 50 * H)
        assertFalse(WhitelistMaturity.isActive(c, k))
        c = WhitelistMaturity.update(c, listOf(k), T0 + 51 * H)
        assertTrue(WhitelistMaturity.isActive(c, k))
    }

    @Test fun clockJumpsCantShortenTheWait() {
        val a = "reddit.com/r/a"
        val b = "reddit.com/r/b"
        // The phone clock is not an input at all: only GitHub's Date header counts.
        var c = WhitelistMaturity.update(WhitelistMaturity.Clock(), listOf(a), T0)
        // A Date that goes backwards doesn't lower the latest time...
        c = WhitelistMaturity.update(c, listOf(a), T0 - 48 * H)
        assertEquals(T0, c.latestServerDate)
        assertFalse(WhitelistMaturity.isActive(c, a))
        // ...and an entry first seen in such a response is stamped with the latest time, not the older one.
        c = WhitelistMaturity.update(c, listOf(a, b), T0 - 30 * H)
        assertEquals(T0, c.firstSeen[b])
        c = WhitelistMaturity.update(c, listOf(a, b), T0 + 23 * H)
        assertFalse(WhitelistMaturity.isActive(c, a))
        assertFalse(WhitelistMaturity.isActive(c, b))
        c = WhitelistMaturity.update(c, listOf(a, b), T0 + 24 * H)
        assertTrue(WhitelistMaturity.isActive(c, a))
        assertTrue(WhitelistMaturity.isActive(c, b))
    }

    // ---- Adult refusal -------------------------------------------------------------------------

    @Test fun adultSitesCantBeWhitelisted() {
        val guard = SharedLists.adultGuard(psl)
        assertTrue(guard.refuses(entry("pornhub.com/view_video")))
        assertTrue(guard.refuses(entry("www.pornhub.com")))
        assertTrue(guard.refuses(entry("de.pornhub.com/categories")))
        assertTrue(guard.refuses(entry("anything.xxx/page")))          // adult TLD
        assertTrue(guard.refuses(entry("freeporn-videos.example")))     // bare host with an adult word
        assertFalse(guard.refuses(entry("reddit.com/r/EarthPorn")))
        assertFalse(guard.refuses(entry("example.org")))
        val usable = SharedLists.usable(listOf(entry("pornhub.com/x"), entry("reddit.com/r/NoFap")), psl)
        assertEquals(listOf("reddit.com/r/nofap"), usable.map { it.key })
    }

    // ---- Keyword exemption ("name only") ---------------------------------------------------------

    private fun policy(whitelist: List<String>, shared: List<String> = emptyList(), categories: Set<String> = emptySet()) =
        PolicyCompiler.compile(
            PolicyInputs(
                rules = listOf(Rule(1, RuleType.KEYWORD, "porn", KeywordMode.SUBSTRING), Rule(2, RuleType.KEYWORD, "milf", KeywordMode.SUBSTRING)),
                profiles = emptyList(), schedules = emptyList(), enabledCategories = categories, enabledFeeds = emptySet(),
                focusProfileId = null, focusActive = false, safeSearch = true,
                sharedBlocked = shared, whitelist = whitelist.map(::entry),
            ),
            LocalDateTime.of(2026, 12, 22, 12, 0), psl,
        )

    @Test fun keywordExemptionIsNameOnly() {
        val p = policy(listOf("reddit.com/r/EarthPorn"))
        assertNull(p.checkUrl("https://old.reddit.com/r/earthporn/comments/x"))
        assertNull(p.checkUrl("reddit.com/r/EarthPorn"))
        assertNull(p.checkUrl("https://www.reddit.com/r/EarthPorn/comments/abc/sunset_over_lake/"))
        // The same word on a page that isn't whitelisted still blocks.
        assertEquals(BlockKind.KEYWORD, p.checkUrl("https://old.reddit.com/r/earthpornx")?.kind)
        assertEquals(BlockKind.KEYWORD, p.checkUrl("https://old.reddit.com/r/other_porn")?.kind)
        assertEquals(BlockKind.KEYWORD, policy(emptyList()).checkUrl("https://old.reddit.com/r/earthporn/comments/x")?.kind)
        // Only the name is exempt: another keyword in the same address still blocks.
        assertEquals(BlockKind.KEYWORD, p.checkUrl("https://reddit.com/r/EarthPorn/comments/abc/hot_milf_pics")?.kind)
        assertEquals(BlockKind.KEYWORD, p.checkUrl("https://reddit.com/r/EarthPorn/search?q=porn+videos")?.kind)
    }

    @Test fun whitelistNeverBeatsDomainLists() {
        // Built-in adult domain: the entry is refused and the domain list still blocks.
        val p = policy(listOf("pornhub.com/view_video"), categories = setOf("adult"))
        assertEquals(BlockKind.DOMAIN, p.checkUrl("https://www.pornhub.com/view_video?x=1")?.kind)
        assertNotNull(p.checkHost("pornhub.com"))
        // A whitelisted page on a site from the shared blocklist is still blocked.
        val q = policy(listOf("example.org/r/EarthPorn"), shared = listOf("example.org"))
        assertEquals(BlockKind.DOMAIN, q.checkUrl("https://example.org/r/EarthPorn")?.kind)
    }

    @Test fun sharedBlocklistBlocksLikeCustomSites() {
        val p = policy(emptyList(), shared = listOf("bad-site.net", "co.uk"))
        assertEquals(BlockKind.DOMAIN, p.checkUrl("https://cdn.bad-site.net/x")?.kind)
        assertEquals(BlockKind.DNS, p.checkHost("www.bad-site.net")?.kind)
        assertNull(p.checkHost("bbc.co.uk"))   // a public suffix is never blocked as a whole
    }

    @Test fun pageTextLosesOnlyTheWhitelistedName() {
        val p = policy(listOf("reddit.com/r/EarthPorn"))
        val url = "https://www.reddit.com/r/EarthPorn/"
        val text = "r/EarthPorn Earth Porn: beautiful landscapes. earth_porn"
        val cleaned = p.textForWordChecks(url, text)
        assertFalse(cleaned.contains("porn", ignoreCase = true))
        assertTrue(cleaned.contains("beautiful landscapes"))
        // Other words on the page still count, and other pages are untouched.
        assertTrue(p.textForWordChecks(url, "Earth Porn porn").contains("porn"))
        assertEquals(text, p.textForWordChecks("https://www.reddit.com/r/other/", text))
        val explicitWords = "porn xxx hentai blowjob milf pussy " .repeat(3)
        assertTrue(AdultContentClassifier.classify(p.textForWordChecks(url, "Earth Porn $explicitWords"), ContentSensitivity.BALANCED).explicit)
    }
}
