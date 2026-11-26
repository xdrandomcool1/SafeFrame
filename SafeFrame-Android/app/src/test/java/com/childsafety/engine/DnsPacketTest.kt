package com.childsafety.engine

import com.childsafety.engine.dns.DnsPacket
import com.childsafety.engine.dns.DnsProvider
import com.childsafety.engine.family.ScreenProtection
import com.childsafety.engine.sync.FamilyActions
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DnsPacketTest {

    private val query = byteArrayOf(0x12, 0x34, 1, 0, 0, 1, 0, 0, 0, 0, 0, 0, 3, 'w'.code.toByte(), 'w'.code.toByte(), 'w'.code.toByte(), 0, 0, 1, 0, 1)

    @Test
    fun builtDatagramParsesBackWithAValidHeaderChecksum() {
        val out = ByteArray(1500)
        val src = DnsPacket.ipv4("10.111.222.1")
        val dst = DnsPacket.ipv4("10.111.222.2")
        val len = DnsPacket.build(out, src, 40000, dst, 53, query, query.size, id = 7)
        assertEquals(28 + query.size, len)
        // A header with its checksum in place sums to zero.
        assertEquals(0, DnsPacket.checksum(out, 0, 20))
        val udp = DnsPacket.parse(out, len)
        assertNotNull(udp)
        udp!!
        assertEquals(src, udp.srcIp)
        assertEquals(dst, udp.dstIp)
        assertEquals(40000, udp.srcPort)
        assertEquals(53, udp.dstPort)
        assertEquals(query.size, udp.payloadLength)
        assertEquals(query.toList(), out.copyOfRange(udp.payloadOffset, udp.payloadOffset + udp.payloadLength).toList())
    }

    @Test
    fun knownHeaderChecksum() {
        // RFC 1071 style example header (checksum field zeroed): 0xb861.
        val h = intArrayOf(0x45, 0x00, 0x00, 0x73, 0x00, 0x00, 0x40, 0x00, 0x40, 0x11, 0x00, 0x00, 0xc0, 0xa8, 0x00, 0x01, 0xc0, 0xa8, 0x00, 0xc7)
            .map { it.toByte() }.toByteArray()
        assertEquals(0xb861, DnsPacket.checksum(h, 0, 20))
    }

    @Test
    fun anythingButUnfragmentedIpv4UdpIsIgnored() {
        val out = ByteArray(1500)
        val len = DnsPacket.build(out, 1, 1000, 2, 53, query, query.size)
        val tcp = out.copyOf(); tcp[9] = 6
        assertNull(DnsPacket.parse(tcp, len))
        val v6 = out.copyOf(); v6[0] = 0x60
        assertNull(DnsPacket.parse(v6, len))
        val frag = out.copyOf(); frag[6] = 0x20 // more fragments
        assertNull(DnsPacket.parse(frag, len))
        assertNull(DnsPacket.parse(out, 20))
        // Length field larger than what was read.
        assertNull(DnsPacket.parse(out, len - 1))
    }

    @Test
    fun providersAndTheSettingRoundTrip() {
        assertNull(DnsProvider.from(""))
        assertNull(DnsProvider.from("nope"))
        assertEquals(DnsProvider.CLEANBROWSING, DnsProvider.from("cleanbrowsing"))
        assertTrue(DnsProvider.entries.all { p -> p.servers.size == 2 && p.servers.all { DnsPacket.ipv4(it) != 0 } })
        val p = ScreenProtection(familyDns = "adguard", revision = 5)
        assertEquals("adguard", FamilyActions.parseProtection(FamilyActions.protectionJson(p)).familyDns)
        // From a 2.5 parent (no field): off.
        assertEquals("", FamilyActions.parseProtection(org.json.JSONObject().put("enabled", true)).familyDns)
    }
}
