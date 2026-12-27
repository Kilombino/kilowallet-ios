package com.kilombino.kilowallet.core

import com.kilombino.kilowallet.core.chain.OtherChain
import com.kilombino.kilowallet.core.crypto.Hashes
import com.kilombino.kilowallet.core.crypto.Psbt
import com.kilombino.kilowallet.core.wallet.SpendGuard
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** As Android 1.8.1: strict DER, one spend at a time, the fail-closed replay check. */
class HardeningTest {
    private fun h(s: String) = Hashes.hexToBytes(s.replace(" ", ""))
    private val r32 = "7f" + "11".repeat(31)
    private val s32 = "22".repeat(32)

    @Test fun strictDer() {
        Psbt.der(h("30 44 02 20 $r32 02 20 $s32"))
        Psbt.der(h("30 45 02 21 00 ${"80" + "11".repeat(31)} 02 20 $s32"))
        listOf("30 45 02 20 $r32 02 20 $s32", "30 44 02 20 $r32 02 20 $s32 00", "31 44 02 20 $r32 02 20 $s32",
            "30 45 02 21 00 $r32 02 20 $s32", "30 45 02 20 $r32 02 21 00 $s32", "30 44 02 20 ${"80" + "11".repeat(31)} 02 20 $s32",
            "30 06 02 01 00 02 01 01", "30 06 02 01 01 02 01 00", "30 06 02 01 01 02", "30",
            "30 45 02 21 00 fffffffffffffffffffffffffffffffebaaedce6af48a03bbfd25e8cd0364141 02 20 $s32",
        ).forEach { assertTrue(runCatching { Psbt.der(h(it)) }.isFailure, it) }
    }

    @Test fun oneSpendAtATime() {
        assertTrue(SpendGuard.begin("t"))
        assertFalse(SpendGuard.begin("t"))
        assertTrue(SpendGuard.begin("u"))
        SpendGuard.end("t"); SpendGuard.end("u")
        assertTrue(SpendGuard.begin("t")); SpendGuard.end("t")
        assertFalse(SpendGuard.isBusy("t"))
    }

    @Test fun otherChainFailsClosed() {
        val coins = listOf(OtherChain.Coin("aa".repeat(32), 0, 1_000, byteArrayOf(0x00, 0x14) + ByteArray(20)))
        assertEquals(setOf("${"aa".repeat(32)}:0"), OtherChain.unspentOn(OtherChain.Lookup { _, _, _, _, _ -> true }, coins))
        assertTrue(OtherChain.unspentOn(OtherChain.Lookup { _, _, _, _, _ -> false }, coins).isEmpty())
        assertTrue(runCatching { OtherChain.unspentOn(OtherChain.Lookup { _, _, _, _, _ -> error("down") }, coins) }.isFailure)
    }
}
