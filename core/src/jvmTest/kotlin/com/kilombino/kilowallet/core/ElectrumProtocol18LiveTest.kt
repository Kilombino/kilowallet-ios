package com.kilombino.kilowallet.core

import com.kilombino.kilowallet.core.chain.ElectrumClient
import com.kilombino.kilowallet.core.chain.JvmTransport
import com.kilombino.kilowallet.core.chain.NodeEndpoint
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * Android 1.8.5: against a real Electrs Pruned (paulscode/electrs-pruned on electrs 0.11.1) over a regtest BLAKE2b
 * chain, KW_EHV2=host:port (plain TCP). Skipped without it.
 */
class ElectrumProtocol18LiveTest {
    @Test fun liveElectrsPruned() {
        val at = System.getenv("KW_EHV2") ?: return
        val c = ElectrumClient(NodeEndpoint(at.substringBeforeLast(':'), at.substringAfterLast(':').toInt(), true), null, JvmTransport)
        try {
            c.connect()
            assertEquals("1.8", c.protocol)
            assertEquals(0.00001, c.relayFeePerKb())
            println("iOS core against Electrs Pruned: 1.8, tip ${c.blockHeight()}")
        } finally { c.close() }
    }
}
