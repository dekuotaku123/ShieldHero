package com.shieldhero.app

import com.shieldhero.app.domain.PolicyCompiler
import com.shieldhero.app.domain.PolicyInputs
import com.shieldhero.app.domain.PublicSuffixList
import com.shieldhero.app.domain.SafeSearch
import com.shieldhero.app.domain.model.BlockKind
import com.shieldhero.app.domain.model.KeywordMode
import com.shieldhero.app.domain.model.Profile
import com.shieldhero.app.domain.model.Rule
import com.shieldhero.app.domain.model.RuleType
import com.shieldhero.app.domain.model.WeeklySchedule
import com.shieldhero.app.services.dns.DnsPacket
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.time.LocalDateTime

class DnsPacketAndPolicyTest {
    private val psl by lazy { File("src/main/assets/PublicSuffixDatabase.list").inputStream().use { PublicSuffixList.parse(it) } }

    private fun query(name: String): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(byteArrayOf(0x12, 0x34, 0x01, 0x00, 0, 1, 0, 0, 0, 0, 0, 0))
        name.split('.').forEach { out.write(it.length); out.write(it.toByteArray()) }
        out.write(byteArrayOf(0, 0, 1, 0, 1))
        return out.toByteArray()
    }

    @Test fun dnsRoundTrip() {
        val q = query("www.Example.com")
        assertEquals("www.example.com", DnsPacket.questionName(q))
        val src = byteArrayOf(10, 111, 222.toByte(), 1)
        val dst = byteArrayOf(10, 111, 222.toByte(), 2)
        val packet = DnsPacket.buildIpv4Udp(src, dst, 40000, 53, q)
        assertEquals(0, DnsPacket.checksum(packet, 0, 20)) // valid header checksum
        val udp = DnsPacket.parseIpv4Udp(packet, packet.size)!!
        assertEquals(53, udp.dstPort)
        assertEquals(40000, udp.srcPort)
        assertTrue(udp.payload.contentEquals(q))

        val nx = DnsPacket.nxdomain(q)!!
        assertEquals(0x12, nx[0].toInt()); assertEquals(0x34, nx[1].toInt())
        assertEquals(0x80, nx[2].toInt() and 0x80)  // QR
        assertEquals(3, nx[3].toInt() and 0x0F)     // NXDOMAIN
        assertEquals("www.example.com", DnsPacket.questionName(nx))
        assertNull(DnsPacket.parseIpv4Udp(ByteArray(10), 10))
    }

    @Test fun policyCombinesProfilesSchedulesAndFocus() {
        val rules = listOf(
            Rule(1, RuleType.DOMAIN, "reddit.com"),
            Rule(2, RuleType.APP, "com.instagram.android", profileId = 5),
            Rule(3, RuleType.KEYWORD, "casino", KeywordMode.WORD, profileId = 6),
            Rule(4, RuleType.APP, "com.youtube", quotaMinutes = 30),
            Rule(5, RuleType.DOMAIN, "x.com", enabled = false),
        )
        val profiles = listOf(Profile(5, "Deep Work", strict = true), Profile(6, "Night"))
        val schedules = listOf(WeeklySchedule(1, 6, 22 * 60, 6 * 60, 0b1111111))
        val inputs = PolicyInputs(rules, profiles, schedules, setOf("adult"), setOf("yt_shorts"), focusProfileId = 5, focusActive = false, safeSearch = true)

        val noon = PolicyCompiler.compile(inputs, LocalDateTime.of(2026, 12, 21, 12, 0), psl)
        assertNotNull(noon.checkUrl("https://old.reddit.com/r/all"))
        assertNull(noon.checkUrl("https://x.com"))                       // disabled rule
        assertEquals(BlockKind.DOMAIN, noon.checkUrl("pornhub.com")?.kind) // category
        assertNull(noon.checkApp("com.instagram.android", "Instagram") { 0 }) // profile inactive
        assertNull(noon.checkUrl("casino.example.com/play"))               // night profile inactive
        assertNull(noon.checkApp("com.youtube", "YouTube") { 10 })         // under quota
        assertNotNull(noon.checkApp("com.youtube", "YouTube") { 30 })      // quota reached
        assertTrue(noon.feeds.any { it.id == "yt_shorts" })

        val night = PolicyCompiler.compile(inputs, LocalDateTime.of(2026, 12, 21, 23, 0), psl)
        assertEquals(BlockKind.KEYWORD, night.checkUrl("https://example.com/best-casino")?.kind)

        val focus = PolicyCompiler.compile(inputs.copy(focusActive = true), LocalDateTime.of(2026, 12, 21, 12, 0), psl)
        assertNotNull(focus.checkApp("com.instagram.android", "Instagram") { 0 })
        assertTrue(focus.activeProfiles.any { it.strict })
    }

    @Test fun safeSearchRewrite() {
        assertEquals("https://www.google.com/search?q=x&safe=active", SafeSearch.enforcedUrl("https://www.google.com/search?q=x"))
        assertNull(SafeSearch.enforcedUrl("https://www.google.com/search?q=x&safe=active"))
        assertEquals("https://bing.com/search?q=y&adlt=strict", SafeSearch.enforcedUrl("bing.com/search?q=y"))
        assertNull(SafeSearch.enforcedUrl("https://example.com"))
    }
}
