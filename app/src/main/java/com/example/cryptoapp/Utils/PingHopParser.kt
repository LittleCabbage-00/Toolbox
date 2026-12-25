package com.example.cryptoapp.Utils

import java.net.InetAddress

/** Parses iputils and toybox ping responses without treating ICMP errors as echo replies. */
internal object PingHopParser {
    data class Hop(val address: String, val latencyMs: String?, val reached: Boolean)

    private val response = Regex(
        """^\s*(?:(\d+)\s+bytes\s+)?from\s+(.+?)\s+(?:icmp_seq|seq)[=\s]\s*\d+\b""",
        RegexOption.IGNORE_CASE
    )
    private val parenthesized = Regex("""\(([^()]+)\)""")
    private val latency = Regex("""\btime\s*([=<])\s*(\d+(?:[.,]\d+)?)\s*ms\b""", RegexOption.IGNORE_CASE)
    private val icmpError = Regex(
        """(?:time(?:\s+to\s+live)?\s+exceeded|hop\s+limit\s+exceeded|ttl\s+exceeded|unreachable|packet too big|parameter problem|bad checksum)""",
        RegexOption.IGNORE_CASE
    )
    private val ipv4 = Regex("""\d{1,3}(?:\.\d{1,3}){3}""")
    private val ipv6 = Regex("""[0-9a-fA-F:.]+""")

    fun parse(output: String, destination: InetAddress): Hop? {
        var intermediate: Hop? = null
        for (line in output.lineSequence()) {
            val match = response.find(line) ?: continue
            val endpoint = match.groupValues[2]
            val raw = parenthesized.find(endpoint)?.groupValues?.get(1) ?: endpoint
            // iputils appends a colon after the address; preserve IPv6's double-colon abbreviation.
            val address = raw.trim().let {
                if (it.endsWith(":::") || (it.endsWith(":") && !it.endsWith("::"))) it.dropLast(1)
                else it
            }.removeSurrounding("[", "]")
            val numeric = address.substringBefore('%')
            if (!ipv4.matches(numeric) && !(numeric.contains(':') && ipv6.matches(numeric))) continue
            val parsed = runCatching { InetAddress.getByName(numeric) }.getOrNull() ?: continue
            val time = latency.find(line)?.let {
                (if (it.groupValues[1] == "<") "<" else "") + it.groupValues[2]
            }
            val reached = match.groupValues[1].isNotEmpty() &&
                !icmpError.containsMatchIn(line) && parsed.address.contentEquals(destination.address)
            val hop = Hop(address, time, reached)
            if (reached) return hop
            if (intermediate == null) intermediate = hop
        }
        return intermediate
    }
}
