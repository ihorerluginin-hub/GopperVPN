package io.nekohasekai.sagernet.fmt

import org.junit.Assert.*
import org.junit.Test

class DnsAutoSelectorTest {

    @Test fun hasManyDistinctCandidates() {
        val list = DnsAutoSelector.CANDIDATES
        assertTrue("expected at least 25 DNS candidates, got ${list.size}", list.size >= 25)
        assertEquals("DNS candidates must be unique", list.size, list.toSet().size)
    }

    @Test fun allCandidatesAreParseable() {
        DnsAutoSelector.CANDIDATES.forEach { candidate ->
            if (candidate.contains("://")) {
                assertTrue("bad DoH URL: $candidate", candidate.startsWith("https://"))
                assertTrue("DoH URL must have a path: $candidate", candidate.indexOf('/', 8) > 0)
            } else {
                assertNotNull("bad DNS address: $candidate", DnsProbe.hostPort(candidate))
            }
        }
    }

    @Test fun containsRuAndGlobalResolvers() {
        val candidates = DnsAutoSelector.CANDIDATES.toSet()
        listOf(
            "223.5.5.5",
            "223.6.6.6",
            "https://dns.alidns.com/dns-query",
            "119.29.29.29",
            "https://doh.pub/dns-query",
            "1.1.1.1",
            "8.8.8.8",
            "https://dns.google/dns-query",
            "9.9.9.9",
            "https://dns.adguard-dns.com/dns-query",
        ).forEach { resolver -> assertTrue("missing $resolver", resolver in candidates) }
    }
}
