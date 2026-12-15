package com.childsafety.engine.dns

import com.childsafety.engine.nativebridge.SafeFrameNative

/**
 * Family DNS providers (2.6.0). Each blocks adult sites at the resolver; CleanBrowsing and AdGuard
 * also force Google / Bing / YouTube into their safe modes. Which one (or none) is the parent's
 * choice: with any of them the child's DNS lookups (site names, never content) go to that company.
 */
enum class DnsProvider(val wire: String, val servers: List<String>, val safeSearch: Boolean) {
    CLEANBROWSING("cleanbrowsing", listOf("185.228.168.168", "185.228.169.168"), safeSearch = true),
    ADGUARD("adguard", listOf("94.140.14.15", "94.140.15.16"), safeSearch = true),
    CLOUDFLARE("cloudflare", listOf("1.1.1.3", "1.0.0.3"), safeSearch = false);

    companion object {
        /** "" or unknown = off. */
        fun from(wire: String?): DnsProvider? = entries.firstOrNull { it.wire == wire }
    }
}

/**
 * IPv4 / UDP packets on the VPN interface (2.6.0). Only what the DNS-only tunnel needs: read a UDP
 * datagram sent to our virtual DNS address, and wrap the resolver's answer back the other way.
 * Pure, so it is unit-tested; works on caller-owned arrays.
 */
object DnsPacket {
    const val DNS_PORT = 53

    /** A parsed IPv4/UDP datagram: addresses as ints, payload as an offset/length into the packet. */
    class Udp(val srcIp: Int, val dstIp: Int, val srcPort: Int, val dstPort: Int, val payloadOffset: Int, val payloadLength: Int)

    private val parseScratch = ThreadLocal.withInitial { IntArray(6) }

    /** Null unless [packet] (first [length] bytes) is an unfragmented IPv4 UDP datagram. */
    fun parse(packet: ByteArray, length: Int): Udp? {
        if (length < 28) return null
        if (SafeFrameNative.enabled) {
            val fields = parseScratch.get()!!
            return if (SafeFrameNative.nativeDnsParseUdp(packet, length, fields)) {
                Udp(fields[0], fields[1], fields[2], fields[3], fields[4], fields[5])
            } else {
                null
            }
        }
        val version = (packet[0].toInt() ushr 4) and 0xF
        if (version != 4) return null
        val ihl = (packet[0].toInt() and 0xF) * 4
        if (ihl < 20 || length < ihl + 8) return null
        val total = u16(packet, 2)
        if (total > length || total < ihl + 8) return null
        if (packet[9].toInt() and 0xFF != 17) return null // UDP
        val fragment = u16(packet, 6)
        if (fragment and 0x3FFF != 0) return null // MF set or offset: fragments are not handled
        val udpLength = u16(packet, ihl + 4)
        if (udpLength < 8 || ihl + udpLength > total) return null
        return Udp(
            srcIp = i32(packet, 12), dstIp = i32(packet, 16),
            srcPort = u16(packet, ihl), dstPort = u16(packet, ihl + 2),
            payloadOffset = ihl + 8, payloadLength = udpLength - 8
        )
    }

    /**
     * Writes an IPv4/UDP datagram into [out] and returns its length: from [srcIp]:[srcPort] to
     * [dstIp]:[dstPort], with [payload]'s first [payloadLength] bytes. The IP header checksum is
     * set; the UDP checksum is 0, which IPv4 allows.
     */
    fun build(out: ByteArray, srcIp: Int, srcPort: Int, dstIp: Int, dstPort: Int, payload: ByteArray, payloadLength: Int, id: Int = 0): Int {
        val total = 28 + payloadLength
        require(out.size >= total && total <= 0xFFFF) { "packet too large" }
        if (SafeFrameNative.enabled) {
            val w = SafeFrameNative.nativeDnsBuildUdp(out, srcIp, srcPort, dstIp, dstPort, payload, payloadLength, id)
            if (w == total) return w
        }
        out[0] = 0x45; out[1] = 0
        put16(out, 2, total)
        put16(out, 4, id and 0xFFFF)
        put16(out, 6, 0x4000) // don't fragment
        out[8] = 64; out[9] = 17
        put16(out, 10, 0)
        put32(out, 12, srcIp)
        put32(out, 16, dstIp)
        put16(out, 10, checksum(out, 0, 20))
        put16(out, 20, srcPort)
        put16(out, 22, dstPort)
        put16(out, 24, 8 + payloadLength)
        put16(out, 26, 0)
        System.arraycopy(payload, 0, out, 28, payloadLength)
        return total
    }

    fun checksum(b: ByteArray, off: Int, len: Int): Int {
        if (SafeFrameNative.enabled) {
            // 3.6.0: -1 = out of range or a failed native call: the Kotlin path decides (and throws
            // on a bad range exactly as before) instead of a silent zero checksum.
            val c = SafeFrameNative.nativeDnsChecksum(b, off, len)
            if (c >= 0) return c
        }
        var sum = 0L
        var i = off
        while (i + 1 < off + len) { sum += u16(b, i); i += 2 }
        if (i < off + len) sum += (b[i].toInt() and 0xFF) shl 8
        while (sum shr 16 != 0L) sum = (sum and 0xFFFF) + (sum shr 16)
        return (sum.inv() and 0xFFFF).toInt()
    }

    fun ipv4(text: String): Int {
        val p = text.split('.').map { it.toInt() }
        require(p.size == 4 && p.all { it in 0..255 })
        return (p[0] shl 24) or (p[1] shl 16) or (p[2] shl 8) or p[3]
    }

    fun u16(b: ByteArray, i: Int) = ((b[i].toInt() and 0xFF) shl 8) or (b[i + 1].toInt() and 0xFF)
    private fun i32(b: ByteArray, i: Int) = (u16(b, i) shl 16) or u16(b, i + 2)
    private fun put16(b: ByteArray, i: Int, v: Int) { b[i] = (v ushr 8).toByte(); b[i + 1] = v.toByte() }
    private fun put32(b: ByteArray, i: Int, v: Int) { put16(b, i, v ushr 16); put16(b, i + 2, v) }
}
