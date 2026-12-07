package io.nekohasekai.sagernet.fmt

import org.junit.Assert.*
import org.junit.Test

class DnsProbeTest {

    private fun response(id: Int, flags: Int, qd: Int, an: Int): ByteArray {
        fun u16(v: Int) = byteArrayOf((v shr 8).toByte(), v.toByte())
        return u16(id) + u16(flags) + u16(qd) + u16(an) + u16(0) + u16(0) +
                byteArrayOf(0, 0, 0, 0)
    }

    @Test fun queryHasDnsHeaderAndQuestion() {
        val q = DnsProbe.buildQuery("example.com", 0x5A17)
        assertTrue(q.size > 12)
        assertEquals(0x5A, q[0].toInt() and 0xff)
        assertEquals(0x17, q[1].toInt() and 0xff)
        assertEquals(0, q[4].toInt() and 0xff) // QDCOUNT high
        assertEquals(1, q[5].toInt() and 0xff) // QDCOUNT low
        assertEquals(7, q[12].toInt()) // length of "example"
        assertEquals("example", String(q, 13, 7))
    }

    @Test fun acceptsValidResponse() {
        assertTrue(DnsProbe.isGoodResponse(response(0x5A17, 0x8180, 1, 1)))
    }

    @Test fun rejectsBadResponses() {
        assertFalse(DnsProbe.isGoodResponse(response(0x1234, 0x8180, 1, 1))) // wrong id
        assertFalse(DnsProbe.isGoodResponse(response(0x5A17, 0x0180, 1, 1))) // not QR
        assertFalse(DnsProbe.isGoodResponse(response(0x5A17, 0x8183, 1, 1))) // NXDOMAIN
        assertFalse(DnsProbe.isGoodResponse(response(0x5A17, 0x8180, 1, 0))) // no answer
        assertFalse(DnsProbe.isGoodResponse(byteArrayOf(0, 1, 2)))
    }

    @Test fun base64UrlHasNoPadding() {
        assertEquals("", DnsProbe.base64UrlNoPadding(byteArrayOf()))
        assertEquals("QQ", DnsProbe.base64UrlNoPadding(byteArrayOf(0x41)))
        assertEquals("QUI", DnsProbe.base64UrlNoPadding(byteArrayOf(0x41, 0x42)))
        assertEquals("QUJD", DnsProbe.base64UrlNoPadding(byteArrayOf(0x41, 0x42, 0x43)))
        assertFalse(DnsProbe.base64UrlNoPadding(ByteArray(64)).contains('='))
    }

    @Test fun parsesHostPort() {
        assertEquals("223.5.5.5" to 53, DnsProbe.hostPort("223.5.5.5"))
        assertEquals("223.5.5.5" to 5353, DnsProbe.hostPort("223.5.5.5:5353"))
        assertEquals("2001:db8::1" to 53, DnsProbe.hostPort("[2001:db8::1]"))
        assertEquals("2001:db8::1" to 5353, DnsProbe.hostPort("[2001:db8::1]:5353"))
        assertNull(DnsProbe.hostPort(""))
        assertNull(DnsProbe.hostPort("223.5.5.5:abc"))
        assertNull(DnsProbe.hostPort("223.5.5.5:70000"))
    }
}
