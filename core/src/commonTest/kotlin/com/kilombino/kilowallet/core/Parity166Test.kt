package com.kilombino.kilowallet.core

import com.kilombino.kilowallet.core.ln.Inbound
import com.kilombino.kilowallet.core.wallet.TxConf
import com.kilombino.kilowallet.core.wallet.formatSats
import com.kilombino.kilowallet.core.wallet.movementAmount
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** Kilowallet for Android 1.6.6 parity: the LSP's v2 signed request and needs_operator, a send's fee apart. */
class Parity166Test {
    private val pk = "02" + "ab".repeat(32)

    @Test fun lspV2MessageAsTheServiceChecksIt() {
        assertEquals("kilowallet-lsp:v2:$pk:2000000:100:0:lightning:-", Inbound.v2Message(pk, 2_000_000, 100))
        assertEquals("kilowallet-lsp:v2:$pk:2000000:100:0:lightning:-", Inbound.v2Message(pk, 2_000_000, 100, refundAddress = "bc1qxyz"))
        // Same vector as kilo-lsp guards.js (sha256("abc")).
        assertEquals("kilowallet-lsp:v2:$pk:5000000:7:1:onchain:ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad",
            Inbound.v2Message(pk, 5_000_000, 7, true, "onchain", "abc"))
    }

    @Test fun needsOperatorEndsTheWait() {
        assertEquals(Inbound.Phase.OPERATOR, Inbound.phase("needs_operator"))
        assertEquals(Inbound.Phase.OPENED, Inbound.phase("opening"))
        assertEquals(Inbound.Phase.FAILED, Inbound.phase("failed"))
        assertEquals(Inbound.Phase.EXPIRED, Inbound.phase("expired"))
        assertEquals(Inbound.Phase.IN_PROGRESS, Inbound.phase("waiting_payment"))
    }

    private fun line(t: TxConf) = movementAmount(t) { formatSats(it) }!!.replace(' ', ' ')

    @Test fun aSendShowsTheRecipientsAmountAndTheFee() {
        assertEquals(50_000L, TxConf("a", 3, false, amount = -50_210, fee = 210).sent)
        assertEquals("−50 000 sats · fee 210", line(TxConf("a", 3, false, amount = -50_210, fee = 210)))
        assertEquals("−50 210 sats · fee incl.", line(TxConf("b", 3, false, amount = -50_210)))
        assertEquals("+12 000 sats", line(TxConf("c", 0, true, amount = 12_000, fee = 150)))
        assertEquals("−300 sats · fee only (to your own addresses)", line(TxConf("d", 6, false, amount = -300, fee = 300)))
        assertNull(movementAmount(TxConf("e", 1, false)) { formatSats(it) })
    }
}
