package com.kilombino.kilowallet.core

import com.kilombino.kilowallet.core.chain.NodeAddress
import com.kilombino.kilowallet.core.chain.electrumViaTor
import com.kilombino.kilowallet.core.chain.isLocalHost
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Android 1.8.4: a server on the home network is always reached directly, even with "Connect to the server through
 * Tor" on (Tor can't reach a home network: an Umbrel at umbrel.local:50201 failed with "SOCKS server general
 * failure"); a .onion always goes through Tor.
 */
class HomeNetworkTest {
    private val onion = "f7bxv2tgul264mcme5hj4vamu327edlt564qpfdnndvw7n6qgjnjxead.onion"

    @Test fun homeNetworkHosts() {
        listOf("localhost", "umbrel.local", "UMBREL.LOCAL.", "adjective-noun.local", "node.lan", "umbrel.home.arpa", "umbrel",
            "127.0.0.1", "10.0.0.5", "172.16.0.1", "172.31.255.254", "192.168.1.20", "169.254.10.2",
            "::1", "[::1]", "fd12:3456::1", "fc00::1", "fe80::1", "fe80::1%en0", "febf::1", "::ffff:192.168.1.20",
        ).forEach { assertTrue(isLocalHost(it), it) }
        listOf("", "example.com", "electrum.kilombino.com", "fdroid.kilombino.com", "fd.example.com", "10.example.com",
            "192.168.example.com", "172.15.0.1", "172.32.0.1", "100.64.0.1", "100.127.1.1", "8.8.8.8", "203.0.113.9",
            "192.168.1.256", "1.2.3", "2001:db8::1", "fec0::1", "::ffff:8.8.8.8", "1234", onion, "x.local.example.com",
        ).forEach { assertFalse(isLocalHost(it), it) }
    }

    @Test fun torRoute() {
        assertFalse(electrumViaTor("192.168.1.20", throughTor = true))
        assertFalse(electrumViaTor("umbrel.local", throughTor = true))
        assertTrue(electrumViaTor("electrum.kilombino.com", throughTor = true))
        assertFalse(electrumViaTor("electrum.kilombino.com", throughTor = false))
        assertTrue(electrumViaTor(onion, throughTor = false))
        assertTrue(electrumViaTor(onion, throughTor = true))
    }

    @Test fun localNameThatDoesNotResolveGetsTheIpHint() {
        val l = NodeAddress.parse("umbrel.local:50201")
        assertTrue(NodeAddress.explain(NodeAddress.Kind.ELECTRUM, l, "Could not resolve umbrel.local: nodename nor servname provided").contains("192.168.1.20"))
        val n = NodeAddress.parse("ssl://nosuch.example.com:50002")
        assertTrue(NodeAddress.explain(NodeAddress.Kind.ELECTRUM, n, "nodename nor servname provided, or not known").contains("doesn't exist"))
        val h = NodeAddress.parse("192.168.1.20:50001")
        assertTrue(NodeAddress.explain(NodeAddress.Kind.ELECTRUM, h, "Could not connect to 192.168.1.20:50001: timed out").contains("Local Network"))
    }
}
