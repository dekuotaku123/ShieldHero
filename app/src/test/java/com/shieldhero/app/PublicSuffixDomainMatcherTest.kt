package com.shieldhero.app

import com.shieldhero.app.domain.DomainMatcher
import com.shieldhero.app.domain.DomainNormalizer
import com.shieldhero.app.domain.DomainVerdict
import com.shieldhero.app.domain.PublicSuffixList
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.BeforeClass
import org.junit.Test
import java.io.File

class PublicSuffixDomainMatcherTest {
    companion object {
        lateinit var psl: PublicSuffixList

        @BeforeClass
        @JvmStatic
        fun load() {
            psl = File("src/main/assets/PublicSuffixDatabase.list").inputStream().use { PublicSuffixList.parse(it) }
        }
    }

    private fun matcher(blocked: List<String>, allowed: List<String> = emptyList()) = DomainMatcher(psl, blocked, allowed)

    @Test fun listIsLoaded() = assertTrue("rules=${psl.size}", psl.size > 5000)

    @Test fun registrableDomains() {
        assertEquals("example.com", psl.registrableDomain("www.example.com"))
        assertEquals("example.com", psl.registrableDomain("example.com"))
        assertEquals("bbc.co.uk", psl.registrableDomain("news.bbc.co.uk"))
        assertEquals("flipkart.co.in", psl.registrableDomain("a.b.flipkart.co.in"))
        assertEquals("user.github.io", psl.registrableDomain("x.user.github.io"))
        assertNull(psl.registrableDomain("co.uk"))
        assertNull(psl.registrableDomain("com"))
        assertTrue(psl.isPublicSuffix("co.in"))
    }

    @Test fun wildcardAndExceptionRules() {
        assertEquals("foo.bar.ck", psl.registrableDomain("a.foo.bar.ck")) // *.ck
        assertEquals("www.ck", psl.registrableDomain("www.ck"))          // !www.ck
        assertEquals("www.ck", psl.registrableDomain("x.www.ck"))
    }

    @Test fun normalisesSchemesPortsPathsAndCase() {
        assertEquals("www.reddit.com", DomainNormalizer.host("HTTPS://WWW.Reddit.COM:443/r/all?x=1#top"))
        assertEquals("reddit.com", DomainNormalizer.host("reddit.com/r/all"))
        assertEquals("reddit.com", DomainNormalizer.host("user:pw@reddit.com"))
        assertEquals("reddit.com", DomainNormalizer.ruleValue("https://www.reddit.com/"))
        assertEquals("example.com", DomainNormalizer.host("example.com."))
        assertNull(DomainNormalizer.host("how to cook rice"))
        assertNull(DomainNormalizer.host("justaword"))
        assertNull(DomainNormalizer.host(""))
    }

    @Test fun matchesSubdomainsButNotLookalikes() {
        val m = matcher(listOf("reddit.com"))
        assertTrue(m.isBlocked("https://www.reddit.com/r/x?y=1"))
        assertTrue(m.isBlocked("old.reddit.com:8080/path"))
        assertTrue(m.isBlocked("reddit.com"))
        assertFalse(m.isBlocked("notreddit.com"))
        assertFalse(m.isBlocked("reddit.com.evil.org"))
        assertFalse(m.isBlocked("reddit.co"))
    }

    @Test fun wwwRuleBlocksBareDomain() {
        val m = matcher(listOf("www.facebook.com"))
        assertTrue(m.isBlocked("facebook.com"))
        assertTrue(m.isBlocked("m.facebook.com"))
    }

    @Test fun multiPartTlds() {
        val m = matcher(listOf("bbc.co.uk", "flipkart.co.in"))
        assertTrue(m.isBlocked("https://www.bbc.co.uk/news"))
        assertTrue(m.isBlocked("m.flipkart.co.in"))
        assertFalse(m.isBlocked("itv.co.uk"))
        // A bare public suffix as a rule never matches everything under it.
        assertFalse(matcher(listOf("co.uk")).isBlocked("bbc.co.uk"))
    }

    @Test fun punycode() {
        val m = matcher(listOf("bücher.de"))
        assertTrue(m.isBlocked("xn--bcher-kva.de"))
        assertTrue(m.isBlocked("https://www.bücher.de/katalog"))
        assertEquals("xn--bcher-kva.de", DomainNormalizer.host("bücher.de"))
    }

    @Test fun allowlistOverridesBlocklist() {
        val m = matcher(listOf("google.com"), listOf("docs.google.com"))
        assertTrue(m.match("docs.google.com/document/d/1") is DomainVerdict.Allowed)
        assertTrue(m.match("www.google.com") is DomainVerdict.Blocked)
        val m2 = matcher(listOf("ads.example.com"), listOf("example.com"))
        assertTrue(m2.match("ads.example.com") is DomainVerdict.Allowed)
    }

    @Test fun queryStringsDoNotCreateFalseMatches() {
        val m = matcher(listOf("pornhub.com"))
        assertFalse(m.isBlocked("https://example.com/?next=pornhub.com"))
    }

    @Test fun tldRules() {
        val m = matcher(listOf(".xxx"))
        assertTrue(m.isBlocked("anything.xxx"))
        assertFalse(m.isBlocked("xxx.com"))
    }

    @Test fun ipLiterals() {
        val m = matcher(listOf("192.168.1.10"))
        assertTrue(m.isBlocked("http://192.168.1.10:8080/admin"))
        assertFalse(m.isBlocked("192.168.1.11"))
    }

    @Test fun rootDomainForAnalytics() {
        assertEquals("bbc.co.uk", matcher(emptyList()).rootDomain("https://news.bbc.co.uk/x"))
    }
}
