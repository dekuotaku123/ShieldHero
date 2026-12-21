package com.shieldhero.app

import com.shieldhero.app.domain.BuiltInLists
import com.shieldhero.app.domain.KeywordMatcher
import com.shieldhero.app.domain.KeywordRule
import com.shieldhero.app.domain.model.KeywordMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PerformerKeywordTest {
    private val adult = BuiltInLists.category("adult")!!
    private val matcher = KeywordMatcher(adult.keywords.map { KeywordRule(-1, it, KeywordMode.WORD) })

    @Test fun listHasAllHundredNamesInTheAdultCategory() {
        assertEquals(100, BuiltInLists.performerNames.size)
        assertTrue("lana rhoades" in adult.keywords)
        assertTrue("lanarhoades" in adult.keywords)
        assertTrue("sharinami" in adult.keywords)
    }

    @Test fun namesMatchInSearchesSlugsAndHandles() {
        listOf(
            "https://www.google.com/search?q=Lana+Rhoades",
            "https://www.google.com/search?q=lana%20rhoades%20videos",
            "https://example.com/model/riley-reid",
            "https://example.com/tags/mia_khalifa/",
            "lanarhoades.com",
            "search.brave.com/search?q=LaSirena69",
            "https://duckduckgo.com/?q=anna+claire+clouds",
        ).forEach { assertNotNull(it, matcher.firstMatch(it)) }
    }

    @Test fun partialWordsDoNotMatch() {
        assertNull(matcher.firstMatch("https://www.google.com/search?q=riley+reidsville+weather"))
        assertNull(matcher.firstMatch("https://example.com/blog/how-to-cook-rice"))
    }

    @Test fun allowlistOverridesBuiltInWordsIncludingRunTogetherForms() {
        val m = KeywordMatcher(adult.keywords.map { KeywordRule(-1, it, KeywordMode.WORD) }, allowed = listOf("Angela White", "Lana Rhoades"))
        assertNull(m.firstMatch("https://www.google.com/search?q=angela+white+architect"))
        assertNull(m.firstMatch("lanarhoades.com"))
        assertNotNull(m.firstMatch("https://www.google.com/search?q=riley+reid"))
        assertTrue(m.isAllowed("lana rhoades"))
    }

    @Test fun allowlistedPhraseShieldsContainingText() {
        val m = KeywordMatcher(listOf(KeywordRule(1, "sex", KeywordMode.SUBSTRING)), allowed = listOf("essex", "sussex"))
        assertNull(m.firstMatch("https://example.com/essex-county-news"))
        assertNull(m.firstMatch("https://www.google.com/search?q=sussex+university"))
        assertNotNull(m.firstMatch("https://example.com/sex-videos"))
    }

    @Test fun classifierIgnoresAllowlistedTerms() {
        val text = "anal anal analysis cock cockpit dick moby"
        val strong = com.shieldhero.app.domain.AdultContentClassifier.classify(text).strongTerms
        assertTrue("anal" in strong)
        val ignored = com.shieldhero.app.domain.AdultContentClassifier.classify(text, ignore = setOf("anal", "cock", "dick")).strongTerms
        assertTrue(ignored.isEmpty())
    }

    @Test fun reportedHentaiStreamingUrlIsBlocked() {
        val url = "https://oppai.stream/watch/Sare%20Tsuma%20wa%20Ubawaretai-2/from/search"
        assertNotNull("keyword 'oppai' must match", matcher.firstMatch(url))
        assertTrue("oppai.stream" in adult.domains)
        val psl = java.io.File("src/main/assets/PublicSuffixDatabase.list").inputStream().use { com.shieldhero.app.domain.PublicSuffixList.parse(it) }
        val dm = com.shieldhero.app.domain.DomainMatcher(psl, adult.domains, emptyList())
        assertTrue(dm.match(url) is com.shieldhero.app.domain.DomainVerdict.Blocked)
        assertTrue(dm.match("https://www.hanime.tv/videos/hentai/x") is com.shieldhero.app.domain.DomainVerdict.Blocked)
    }

    @Test fun userAddedAdultSitesAreBlocked() {
        val psl = java.io.File("src/main/assets/PublicSuffixDatabase.list").inputStream().use { com.shieldhero.app.domain.PublicSuffixList.parse(it) }
        val dm = com.shieldhero.app.domain.DomainMatcher(psl, adult.domains, emptyList())
        listOf(
            "https://www.superchatlive.com/", "https://m.kamababa.desi/video/1", "https://xvideos.com.mx/x",
            "https://danbooru.donmai.us/posts", "https://comics.8muses.com/comics", "https://desimms.com.co/a",
            "https://www.fuckpassvr.com/", "https://femjoy.com/", "https://f95zone.to/threads/1",
            "https://aagmaal.pro/x", "https://www.javtiful.com/v", "https://julesjordan.com/",
        ).forEach { assertTrue(it, dm.match(it) is com.shieldhero.app.domain.DomainVerdict.Blocked) }
        assertTrue(adult.domains.size == adult.domains.distinct().size)
        // Normal sites must stay reachable.
        listOf("https://www.google.com/", "https://en.wikipedia.org/wiki/Bang", "https://www.privateinternetaccess.com/")
            .forEach { assertTrue(it, dm.match(it) !is com.shieldhero.app.domain.DomainVerdict.Blocked) }
    }
}
