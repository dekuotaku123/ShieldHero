package com.shieldhero.app

import com.shieldhero.app.domain.KeywordMatcher
import com.shieldhero.app.domain.KeywordRule
import com.shieldhero.app.domain.model.KeywordMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class KeywordMatcherTest {
    private fun m(vararg rules: Pair<String, KeywordMode>) =
        KeywordMatcher(rules.mapIndexed { i, (p, mode) -> KeywordRule(i.toLong(), p, mode) })

    @Test fun substringIsCaseInsensitive() {
        val k = m("casino" to KeywordMode.SUBSTRING)
        assertNotNull(k.firstMatch("https://www.BestCASINOdeals.com"))
        assertNull(k.firstMatch("https://cas-ino.com"))
    }

    @Test fun wholeWordRespectsBoundaries() {
        val k = m("sex" to KeywordMode.WORD)
        assertNotNull(k.firstMatch("site.com/free-sex-videos"))
        assertNotNull(k.firstMatch("SEX education"))
        assertNull(k.firstMatch("essex county council"))
        assertNull(k.firstMatch("sussex.ac.uk"))
    }

    @Test fun matchesUrlEncodedText() {
        val k = m("hot girls" to KeywordMode.SUBSTRING)
        assertNotNull(k.firstMatch("https://google.com/search?q=hot%20girls"))
        assertNotNull(k.firstMatch("https://google.com/search?q=hot+girls"))
    }

    @Test fun regexRules() {
        val k = m("bet(ting)?\\s*odds" to KeywordMode.REGEX)
        assertNotNull(k.firstMatch("Best BETTING odds today"))
        assertNull(k.firstMatch("better coding"))
    }

    @Test fun invalidRegexNeverCrashes() {
        val k = m("([unclosed" to KeywordMode.REGEX, "ok" to KeywordMode.SUBSTRING)
        assertEquals(1, k.invalidRules.size)
        assertEquals("ok", k.firstMatch("this is ok")?.pattern)
        assertNull(k.firstMatch("nothing"))
        assertNotNull(KeywordMatcher.regexError("([unclosed"))
        assertNull(KeywordMatcher.regexError("a+b"))
    }

    @Test fun catastrophicRegexIsBounded() {
        val k = m("(a+)+$" to KeywordMode.REGEX)
        // Pathological patterns must return (no exception escapes) and inputs are capped to MAX_INPUT.
        val start = System.currentTimeMillis()
        assertNull(k.firstMatch("a".repeat(18) + "!"))
        assert(System.currentTimeMillis() - start < 10_000)
        assertNull(m("x" to KeywordMode.SUBSTRING).firstMatch("a".repeat(5000) + "x")) // beyond the cap
    }

    @Test fun blankPatternsAreIgnored() {
        val k = m("   " to KeywordMode.SUBSTRING)
        assertEquals(0, k.size)
        assertNull(k.firstMatch("anything"))
    }
}
