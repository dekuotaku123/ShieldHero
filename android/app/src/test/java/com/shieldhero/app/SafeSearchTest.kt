package com.shieldhero.app

import com.shieldhero.app.domain.DomainMatcher
import com.shieldhero.app.domain.PublicSuffixList
import com.shieldhero.app.domain.SafeSearch
import com.shieldhero.app.services.dns.DnsPacket
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.io.File

class SafeSearchTest {

    @Test fun turningSafeSearchOffInTheUrlIsOverridden() {
        assertEquals("https://www.google.com/search?q=x&safe=active", SafeSearch.enforcedUrl("https://www.google.com/search?q=x&safe=off"))
        assertEquals("https://www.google.com/search?q=x&safe=active", SafeSearch.enforcedUrl("https://www.google.com/search?safe=images&q=x"))
        assertEquals("https://www.bing.com/search?q=y&adlt=strict", SafeSearch.enforcedUrl("https://www.bing.com/search?q=y&adlt=off"))
        assertEquals("https://duckduckgo.com/?q=z&kp=1", SafeSearch.enforcedUrl("https://duckduckgo.com/?q=z&kp=-2"))
        assertNull(SafeSearch.enforcedUrl("https://www.google.co.in/search?q=x&safe=active"))
    }

    @Test fun braveSearchIsForcedStrict() {
        assertEquals("https://search.brave.com/search?q=a&safesearch=strict", SafeSearch.enforcedUrl("search.brave.com/search?q=a"))
        assertEquals("https://search.brave.com/images?q=a&safesearch=strict", SafeSearch.enforcedUrl("https://search.brave.com/images?q=a&safesearch=off"))
        assertNull(SafeSearch.enforcedUrl("https://search.brave.com/search?q=a&safesearch=strict"))
        assertNull(SafeSearch.enforcedUrl("https://brave.com/download"))
    }

    @Test fun dnsOverridesPointAtForcedSafeServers() {
        assertEquals(SafeSearch.GOOGLE_SAFE_IP, SafeSearch.dnsOverride("www.google.com"))
        assertEquals(SafeSearch.GOOGLE_SAFE_IP, SafeSearch.dnsOverride("google.co.in"))
        assertEquals(SafeSearch.BING_STRICT_IP, SafeSearch.dnsOverride("www.bing.com"))
        assertNull(SafeSearch.dnsOverride("mail.google.com"))
        assertNull(SafeSearch.dnsOverride("example.com"))
    }

    private fun query(name: String, type: Int): ByteArray {
        val q = ArrayList<Byte>()
        listOf(0x12, 0x34, 0x01, 0x00, 0, 1, 0, 0, 0, 0, 0, 0).forEach { q += it.toByte() }
        name.split('.').forEach { l -> q += l.length.toByte(); l.forEach { q += it.code.toByte() } }
        q += 0; q += 0; q += type.toByte(); q += 0; q += 1
        return q.toByteArray()
    }

    @Test fun aRecordAnswerIsWellFormed() {
        val q = query("www.google.com", 1)
        assertEquals(1, DnsPacket.questionType(q))
        val r = DnsPacket.answerA(q, "216.239.38.120")!!
        assertEquals(0x12, r[0].toInt() and 0xFF) // same id
        assertEquals(0x80, r[2].toInt() and 0x80) // response
        assertEquals(0, r[3].toInt() and 0x0F) // NOERROR
        assertEquals(1, r[7].toInt()) // one answer
        assertArrayEquals(byteArrayOf(216.toByte(), 239.toByte(), 38, 120), r.copyOfRange(r.size - 4, r.size))
        val aaaa = DnsPacket.answerA(query("www.google.com", 28), "216.239.38.120")!!
        assertEquals(0, aaaa[7].toInt()) // empty answer for AAAA
    }

    @Test fun ipAddressesKeepTheirFullRootDomain() {
        val psl = File("src/main/assets/PublicSuffixDatabase.list").inputStream().use { PublicSuffixList.parse(it) }
        val m = DomainMatcher(psl, emptyList(), emptyList())
        assertEquals("10.0.2.2", m.rootDomain("http://10.0.2.2:8765/comics.html"))
        assertEquals("fsicomics.com", m.rootDomain("https://www.fsicomics.com/all-porn-comics/"))
    }

    @Test fun redditSearchKeepsNsfwResultsOut() {
        assertEquals("https://www.reddit.com/search/?q=chloe&include_over_18=off", SafeSearch.enforcedUrl("https://www.reddit.com/search/?q=chloe"))
        assertEquals("https://www.reddit.com/search/?q=x&include_over_18=off", SafeSearch.enforcedUrl("https://www.reddit.com/search/?q=x&include_over_18=on"))
        assertEquals("https://reddit.com/r/pics/search?q=x&include_over_18=off", SafeSearch.enforcedUrl("reddit.com/r/pics/search?q=x"))
        assertNull(SafeSearch.enforcedUrl("https://www.reddit.com/search/?q=x&include_over_18=off"))
        assertNull(SafeSearch.enforcedUrl("https://www.reddit.com/r/searchandrescue/"))
        assertNull(SafeSearch.enforcedUrl("https://www.reddit.com/r/pics/comments/abc/search_party/"))
    }
}
