package com.example.cryptoapp

import com.example.cryptoapp.Utils.PingHopParser
import org.junit.Assert.*
import org.junit.Test
import java.net.InetAddress

class PingHopParserTest {
    private val destination = InetAddress.getByName("203.0.113.10")

    @Test fun capitalizedTimeExceededIsIntermediateHop() {
        val hop = PingHopParser.parse("From 192.168.1.1: icmp_seq=1 Time to live exceeded", destination)!!
        assertEquals("192.168.1.1", hop.address)
        assertFalse(hop.reached)
        assertNull(hop.latencyMs)
    }

    @Test fun namedRouterUsesItsNumericAddress() {
        val hop = PingHopParser.parse("From router.example (198.51.100.1) icmp_seq=1 Time to live exceeded", destination)!!
        assertEquals("198.51.100.1", hop.address)
        assertFalse(hop.reached)
    }

    @Test fun echoReplyFromDestinationTerminatesTrace() {
        val hop = PingHopParser.parse("64 bytes from 203.0.113.10: icmp_seq=1 ttl=54 time=12.3 ms", destination)!!
        assertEquals("203.0.113.10", hop.address)
        assertEquals("12.3", hop.latencyMs)
        assertTrue(hop.reached)
    }

    @Test fun errorWithTimingDoesNotTerminateTrace() {
        val hop = PingHopParser.parse("From 203.0.113.10: icmp_seq=1 Destination Host Unreachable time=4 ms", destination)!!
        assertFalse(hop.reached)
    }

    @Test fun echoFromDifferentAddressDoesNotTerminateTrace() {
        val hop = PingHopParser.parse("64 bytes from 198.51.100.1: seq=1 ttl=50 time<1 ms", destination)!!
        assertFalse(hop.reached)
        assertEquals("<1", hop.latencyMs)
    }

    @Test fun ipv6TimeExceededAndEchoReply() {
        val target = InetAddress.getByName("2001:db8::10")
        val hop = PingHopParser.parse("From fe80::1%wlan0: icmp_seq=1 Hop limit exceeded", target)!!
        assertEquals("fe80::1%wlan0", hop.address)
        assertFalse(hop.reached)
        val echo = PingHopParser.parse("64 bytes from 2001:db8:0:0:0:0:0:10: icmp_seq=1 hlim=52 time=5 ms", target)!!
        assertTrue(echo.reached)
    }

    @Test fun pingHeaderAndTimeoutAreNotAResponse() {
        assertNull(PingHopParser.parse("PING example (203.0.113.10) from 192.168.1.2: 56 data bytes\n1 packets transmitted, 0 received", destination))
    }
}
