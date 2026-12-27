package com.kilombino.kilowallet.app

import com.kilombino.kilowallet.core.crypto.TxParse
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class AddressDeltaTest {
    private val watched = byteArrayOf(0x51)
    private val other = byteArrayOf(0x52)
    private fun input(i: Int, index: Int = 0) =
        TxParse.In(i.toString(16).padStart(64, '0'), index, byteArrayOf(), 0L, emptyList())
    private fun tx(inputs: List<TxParse.In>, value: Long = 250, script: ByteArray = watched) =
        TxParse.Tx(2L, inputs, listOf(TxParse.Out(value, script)), 0L)

    @Test fun completeInputsGiveTheNetNotTheGross() {
        val credit = tx(emptyList(), 1000)
        assertEquals(-750L, ChainAlerts.addressDelta(tx(listOf(input(1))), watched) { credit })
        assertEquals(250L, ChainAlerts.addressDelta(tx(listOf(input(1))), watched) { tx(emptyList(), 1000, other) })
    }

    @Test fun missingPreviousTransactionOrOutputDoesNotGuessDirection() {
        assertNull(ChainAlerts.addressDelta(tx(listOf(input(1))), watched) { error("unavailable") })
        assertNull(ChainAlerts.addressDelta(tx(listOf(input(1, 1))), watched) { tx(emptyList(), 1000) })
    }

    @Test fun lookupLimitNeverProducesAPartialNet() {
        val ids = (1..26).map { input(it) }
        var calls = 0
        val net = ChainAlerts.addressDelta(tx(ids), watched) {
            calls++
            tx(emptyList(), 1000, if (it == ids.last().txid) watched else other)
        }
        assertNull(net)
        assertEquals(0, calls)
        assertEquals(250L, ChainAlerts.addressDelta(tx(ids.take(25)), watched) { tx(emptyList(), 1, other) })
    }

    @Test fun coinbaseHasNoPreviousOutputToResolve() {
        var calls = 0
        val net = ChainAlerts.addressDelta(tx(listOf(input(0, -1))), watched) { calls++; error("unexpected lookup") }
        assertEquals(250L, net)
        assertEquals(0, calls)
    }
}
