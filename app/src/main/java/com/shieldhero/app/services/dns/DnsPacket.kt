package com.shieldhero.app.services.dns

import java.nio.ByteBuffer

/** Minimal IPv4 + UDP + DNS helpers for the on-device DNS filter. Pure Kotlin, unit-testable. */
object DnsPacket {
    data class UdpPacket(
        val srcIp: ByteArray,
        val dstIp: ByteArray,
        val srcPort: Int,
        val dstPort: Int,
        val payload: ByteArray,
    )

    /** Parses an IPv4/UDP packet. Returns null for anything else. */
    fun parseIpv4Udp(packet: ByteArray, length: Int): UdpPacket? {
        if (length < 28) return null
        val version = (packet[0].toInt() shr 4) and 0xF
        if (version != 4) return null
        val ihl = (packet[0].toInt() and 0xF) * 4
        if (packet[9].toInt() != 17 || length < ihl + 8) return null
        val src = packet.copyOfRange(12, 16)
        val dst = packet.copyOfRange(16, 20)
        val srcPort = u16(packet, ihl)
        val dstPort = u16(packet, ihl + 2)
        val udpLen = u16(packet, ihl + 4)
        val end = (ihl + udpLen).coerceAtMost(length)
        if (end <= ihl + 8) return null
        return UdpPacket(src, dst, srcPort, dstPort, packet.copyOfRange(ihl + 8, end))
    }

    /** Reads the first question name of a DNS message, lower-cased, without trailing dot. */
    fun questionName(dns: ByteArray): String? {
        if (dns.size < 12) return null
        if (u16(dns, 4) < 1) return null
        var pos = 12
        val labels = mutableListOf<String>()
        while (pos < dns.size) {
            val len = dns[pos].toInt() and 0xFF
            if (len == 0) return labels.joinToString(".").lowercase()
            if (len and 0xC0 != 0) return null // compression not expected in questions
            if (pos + 1 + len > dns.size) return null
            labels += String(dns, pos + 1, len, Charsets.US_ASCII)
            pos += 1 + len
        }
        return null
    }

    /** End offset of the question section (name + qtype + qclass). */
    private fun questionEnd(dns: ByteArray): Int? {
        var pos = 12
        while (pos < dns.size) {
            val len = dns[pos].toInt() and 0xFF
            if (len == 0) return (pos + 5).takeIf { it <= dns.size }
            pos += 1 + len
        }
        return null
    }

    /** Query type of the first question (1 = A, 28 = AAAA), or null if malformed. */
    fun questionType(dns: ByteArray): Int? {
        val end = questionEnd(dns) ?: return null
        return u16(dns, end - 4)
    }

    /**
     * Answers [query] with a single A record pointing at [ipv4] (TTL 300 s). For non-A
     * questions (e.g. AAAA) returns an empty NOERROR answer so the client falls back to IPv4.
     */
    fun answerA(query: ByteArray, ipv4: String): ByteArray? {
        val end = questionEnd(query) ?: return null
        val type = u16(query, end - 4)
        val header = query.copyOf(end)
        val rd = query[2].toInt() and 0x01
        header[2] = (0x80 or (query[2].toInt() and 0x78) or rd or 0x04).toByte() // QR=1, AA=1
        header[3] = 0x80.toByte() // RA=1, RCODE=0
        header[4] = 0; header[5] = 1
        for (i in 6..11) header[i] = 0
        if (type != 1) return header
        header[7] = 1 // ANCOUNT = 1
        val ip = ipv4.split('.').map { it.toInt().toByte() }
        val answer = byteArrayOf(
            0xC0.toByte(), 0x0C, // name: pointer to the question
            0, 1, 0, 1, // type A, class IN
            0, 0, 0x01, 0x2C, // TTL 300
            0, 4, ip[0], ip[1], ip[2], ip[3],
        )
        return header + answer
    }

    /** Builds an NXDOMAIN response for [query]: same id, question echoed, no records. */
    fun nxdomain(query: ByteArray): ByteArray? {
        val end = questionEnd(query) ?: return null
        val out = query.copyOf(end)
        val rd = query[2].toInt() and 0x01
        out[2] = (0x80 or (query[2].toInt() and 0x78) or rd).toByte() // QR=1, opcode copied, RD copied
        out[3] = (0x80 or 0x03).toByte() // RA=1, RCODE=3 (NXDOMAIN)
        out[4] = 0; out[5] = 1 // QDCOUNT = 1
        for (i in 6..11) out[i] = 0 // AN/NS/AR = 0
        return out
    }

    /** Wraps a UDP payload into an IPv4 packet going from [src]:[srcPort] to [dst]:[dstPort]. */
    fun buildIpv4Udp(src: ByteArray, dst: ByteArray, srcPort: Int, dstPort: Int, payload: ByteArray): ByteArray {
        val total = 20 + 8 + payload.size
        val buf = ByteBuffer.allocate(total)
        buf.put(0x45.toByte()).put(0)
        buf.putShort(total.toShort())
        buf.putShort(0).putShort(0x4000.toShort()) // id, DF
        buf.put(64).put(17).putShort(0) // TTL, UDP, checksum placeholder
        buf.put(src).put(dst)
        buf.putShort(srcPort.toShort()).putShort(dstPort.toShort())
        buf.putShort((8 + payload.size).toShort()).putShort(0) // UDP checksum optional for IPv4
        buf.put(payload)
        val bytes = buf.array()
        val sum = checksum(bytes, 0, 20)
        bytes[10] = (sum shr 8).toByte()
        bytes[11] = sum.toByte()
        return bytes
    }

    fun checksum(data: ByteArray, offset: Int, length: Int): Int {
        var sum = 0L
        var i = offset
        while (i < offset + length - 1) {
            sum += u16(data, i)
            i += 2
        }
        if (length % 2 == 1) sum += (data[offset + length - 1].toInt() and 0xFF) shl 8
        while (sum shr 16 != 0L) sum = (sum and 0xFFFF) + (sum shr 16)
        return sum.inv().toInt() and 0xFFFF
    }

    private fun u16(b: ByteArray, i: Int) = ((b[i].toInt() and 0xFF) shl 8) or (b[i + 1].toInt() and 0xFF)
}
