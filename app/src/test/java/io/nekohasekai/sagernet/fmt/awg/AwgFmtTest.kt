package io.nekohasekai.sagernet.fmt.awg

import org.junit.Assert.*
import org.junit.Test

/**
 * Парсинг endpoint в .conf (AmneziaWG / WireGuard-формат).
 * Только синтетические данные — никаких реальных ключей.
 */
class AwgFmtTest {

    private val fakePriv = "A".repeat(43) + "="
    private val fakePub = "B".repeat(43) + "="

    private fun conf(endpointLine: String, extraPeer: String = "") = """
        [Interface]
        PrivateKey = $fakePriv
        Address = 10.0.0.2/32
        Jc = 4
        Jmin = 40
        Jmax = 70

        [Peer]
        PublicKey = $fakePub
        AllowedIPs = 0.0.0.0/0
        $endpointLine
        PersistentKeepalive = 25
        $extraPeer
    """.trimIndent()

    @Test fun findsSimpleIpv4Endpoint() {
        val b = parseAwgConf(conf("Endpoint = 1.2.3.4:4500")).single()
        assertEquals("1.2.3.4", b.serverAddress)
        assertEquals(4500, b.serverPort)
        assertEquals(fakePub, b.peerPublicKey)
    }

    @Test fun trimsWhitespaceAroundEndpointAndPort() {
        val b = parseAwgConf(conf("Endpoint =   1.2.3.4:4500   ")).single()
        assertEquals("1.2.3.4", b.serverAddress)
        assertEquals(4500, b.serverPort)
    }

    @Test fun domainEndpointIsKept() {
        val b = parseAwgConf(conf("Endpoint = tel.example.com:4500")).single()
        assertEquals("tel.example.com", b.serverAddress)
        assertEquals(4500, b.serverPort)
    }

    @Test fun bracketedIpv6EndpointIsKept() {
        val b = parseAwgConf(conf("Endpoint = [2001:db8::1]:4500")).single()
        assertEquals("2001:db8::1", b.serverAddress)
        assertEquals(4500, b.serverPort)
    }

    @Test fun readsAwgObfuscationAndKeepaliveRange() {
        val raw = """
            [Interface]
            PrivateKey = $fakePriv
            Address = 10.0.0.2/32
            Jc = 4
            Jmin = 40
            Jmax = 70
            S1 = 15
            S2 = 15
            H1 = 1
            H2 = 2
            H3 = 3
            H4 = 4

            [Peer]
            PublicKey = $fakePub
            AllowedIPs = 0.0.0.0/0
            Endpoint = 1.2.3.4:4500
            PersistentKeepalive = 25-30
        """.trimIndent()
        val b = parseAwgConf(raw).single()
        assertEquals(4, b.junkCount)
        assertEquals(40, b.junkMin)
        assertEquals(70, b.junkMax)
        assertEquals(15, b.initPadding)
        assertEquals(15, b.responsePadding)
        assertEquals("1", b.initHeader)
        assertEquals("2", b.responseHeader)
        assertEquals("3", b.cookieHeader)
        assertEquals("4", b.transportHeader)
        assertEquals(25, b.persistentKeepaliveInterval!!) // левая граница диапазона
    }

    @Test fun dropsBadPeersButKeepsValidOne() {
        val raw = """
            [Interface]
            PrivateKey = $fakePriv
            Address = 10.0.0.2/32

            [Peer]
            PublicKey = $fakePub
            AllowedIPs = 0.0.0.0/0
            Endpoint = no-port-here

            [Peer]
            PublicKey = $fakePub
            AllowedIPs = 0.0.0.0/0
            Endpoint = 1.2.3.4:not-a-port

            [Peer]
            AllowedIPs = 0.0.0.0/0
            Endpoint = 1.2.3.4:4500

            [Peer]
            PublicKey = $fakePub
            AllowedIPs = 0.0.0.0/0
            Endpoint = 5.6.7.8:4500
        """.trimIndent()
        val beans = parseAwgConf(raw)
        assertEquals(1, beans.size)
        assertEquals("5.6.7.8", beans[0].serverAddress)
        assertEquals(4500, beans[0].serverPort)
    }

    @Test fun caseInsensitiveKeys() {
        val raw = """
            [Interface]
            privatekey = $fakePriv
            address = 10.0.0.2/32
            jc = 4

            [Peer]
            publickey = $fakePub
            endpoint = 1.2.3.4:4500
        """.trimIndent()
        val b = parseAwgConf(raw).single()
        assertEquals("1.2.3.4", b.serverAddress)
        assertEquals(4500, b.serverPort)
        assertEquals(fakePub, b.peerPublicKey)
    }

    @Test fun rejectsOutOfRangePort() {
        assertThrows(IllegalStateException::class.java) {
            parseAwgConf(conf("Endpoint = 1.2.3.4:0"))
        }
        assertThrows(IllegalStateException::class.java) {
            parseAwgConf(conf("Endpoint = 1.2.3.4:70000"))
        }
    }
}
