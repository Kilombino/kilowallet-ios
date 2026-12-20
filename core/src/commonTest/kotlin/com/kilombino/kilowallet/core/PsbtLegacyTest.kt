package com.kilombino.kilowallet.core

import com.kilombino.kilowallet.core.crypto.Ec
import com.kilombino.kilowallet.core.crypto.Psbt
import com.kilombino.kilowallet.core.crypto.ScriptType
import com.kilombino.kilowallet.core.crypto.TxBuilder
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * COLDCARD (Android 1.7.7): a PSBT made for a stock signer (plain SIGHASH_ALL, coins checked absent
 * from the SHA-256 chain) takes its ordinary signature, and only that PSBT does. It asks for 0x01 on
 * SegWit v0 inputs and nothing (SIGHASH_DEFAULT) on Taproot ones.
 */
class PsbtLegacyTest {
    private val secret = ByteArray(32) { (it + 7).toByte() }
    private val pub = Ec.publicKey(secret)
    private val coin = Psbt.Coin("ab".repeat(32), 1, 50_000, ScriptType.P2WPKH, pub)
    private val out = listOf(TxBuilder.Output(ByteArray(22).also { it[1] = 0x14; it[2] = 9 }, 49_000))
    private val input = TxBuilder.Input(coin.txid, coin.vout, coin.value, secret, pub, coin.sequence, coin.type)

    private fun withSig(psbt: ByteArray, sig: ByteArray): ByteArray {
        val p = Psbt.parse(psbt)
        return Psbt.serialize(Psbt.Parsed(p.global, listOf(p.inputs[0] + (byteArrayOf(0x02) + pub to sig)), p.outputs))
    }

    @Test fun oldStyleSignatureAcceptedOnlyForTheLegacyPsbt() {
        val legacy = Psbt.create(listOf(coin), out, sighash = Psbt.LEGACY_SIGHASH)
        val st = Psbt.parse(legacy).inputs[0].first { it.first.size == 1 && it.first[0] == 0x03.toByte() }.second
        assertEquals(1, st[0].toInt())
        val old = TxBuilder.witnessSignature(2, listOf(input), out, 0, 0, unified = false)
        val signed = withSig(legacy, old)
        val refused = runCatching { Psbt.finish(legacy, signed, listOf(coin), out) }
        assertTrue(refused.exceptionOrNull()?.message?.contains("old way") == true)
        assertTrue(Psbt.finish(legacy, signed, listOf(coin), out, allowLegacy = true).rawHex.isNotEmpty())
        // The unified kind still passes on the same PSBT, and against the 0x21 one (same transaction).
        val good = TxBuilder.witnessSignature(2, listOf(input), out, 0, 0, unified = true)
        Psbt.finish(legacy, withSig(legacy, good), listOf(coin), out, allowLegacy = true)
        val normal = Psbt.create(listOf(coin), out)
        Psbt.finish(normal, signed, listOf(coin), out, allowLegacy = true)
        // An old-style signature over something else never passes.
        val wrong = TxBuilder.witnessSignature(2, listOf(TxBuilder.Input(coin.txid, coin.vout, 49_999, secret, pub, coin.sequence)), out, 0, 0, unified = false)
        assertTrue(runCatching { Psbt.finish(legacy, withSig(legacy, wrong), listOf(coin), out, allowLegacy = true) }.isFailure)
        // Taproot: no SIGHASH_TYPE asked for in the legacy PSBT.
        val tr = Psbt.parse(Psbt.create(listOf(Psbt.Coin("cd".repeat(32), 0, 50_000, ScriptType.P2TR, pub)), out, sighash = Psbt.LEGACY_SIGHASH))
        assertTrue(tr.inputs[0].none { it.first.size == 1 && it.first[0] == 0x03.toByte() })
    }
}
