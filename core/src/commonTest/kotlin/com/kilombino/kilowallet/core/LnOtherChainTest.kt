package com.kilombino.kilowallet.core

import com.kilombino.kilowallet.core.crypto.Address
import com.kilombino.kilowallet.core.crypto.Bip39
import com.kilombino.kilowallet.core.crypto.Hashes.toHex
import com.kilombino.kilowallet.core.crypto.ScriptType
import com.kilombino.kilowallet.core.crypto.TxParse
import com.kilombino.kilowallet.core.ln.LnOtherChain
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/**
 * Coins sent from the other chain to the Lightning node's addresses (Android 1.8.0's LnOtherChain): the keys are
 * LND's, checked against a regtest LND made from the same master key, and the sweep is SHA-256-signed.
 */
class LnOtherChainTest {
    private val seed = Bip39.toSeed("abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon about".split(" "))

    /** What LND itself derives for these words: its first address of each kind, and BIP-49's change being P2WPKH. */
    @Test fun keysAreLnds() {
        val m = LnOtherChain.master(seed)
        assertEquals("512009a8c2216acf3ffe3955e1063b1ddf2ec0bf6b2fea479ddea5a3f1af5b8c2ea4", LnOtherChain.key(m, "m/86'/0'/0'/0", ScriptType.P2TR, 0).script.toHex())
        assertEquals("00148605cd38e2d2084fd528fc895cd462bcaa5c4833", LnOtherChain.key(m, "m/84'/0'/0'/0", ScriptType.P2WPKH, 0).script.toHex())
        assertEquals("a914c85f5660d581e6e04132b15fe74fe8b85f6bf1b587", LnOtherChain.key(m, "m/49'/0'/0'/0", ScriptType.P2SH_P2WPKH, 0).script.toHex())
        val t491 = LnOtherChain.BRANCHES.single { it.first == "m/49'/0'/0'/1" }.second
        assertEquals(ScriptType.P2WPKH, t491)
        assertEquals("001451bf605db395bd6aa34fd0c5f6b875e0ba9ef5c8", LnOtherChain.key(m, "m/49'/0'/0'/1", t491, 0).script.toHex())
    }

    private fun fakeTx(value: Long, script: ByteArray) =
        TxParse.Tx(2, emptyList(), listOf(TxParse.Out(value, script)), 0)

    /** The gap counts BTC use, coins also on BTC are left out, and the sweep is replaceable and plain SIGHASH_ALL / default. */
    @Test fun scanAndSweep() {
        val m = LnOtherChain.master(seed)
        val k25 = LnOtherChain.key(m, "m/86'/0'/0'/0", ScriptType.P2TR, 24)
        val k49 = LnOtherChain.key(m, "m/49'/0'/0'/1", ScriptType.P2WPKH, 0)
        val usedOnBtc = (0 until 24).map { LnOtherChain.key(m, "m/86'/0'/0'/0", ScriptType.P2TR, it).scriptHash }.toSet()
        val txs = mapOf("aa".repeat(32) to fakeTx(50_000, k25.script), "bb".repeat(32) to fakeTx(30_000, k49.script),
            "cc".repeat(32) to fakeTx(20_000, k25.script))
        val found = LnOtherChain.scan(m, object : LnOtherChain.Chains {
            override fun usedOnBtc(scriptHash: String) = scriptHash in usedOnBtc
            override fun usedOnSha(scriptHash: String) = scriptHash == k25.scriptHash || scriptHash == k49.scriptHash
            override fun shaUnspent(scriptHash: String) = when (scriptHash) {
                k25.scriptHash -> listOf(LnOtherChain.Utxo("aa".repeat(32), 0, 50_000, 900_000), LnOtherChain.Utxo("cc".repeat(32), 0, 20_000, 900_001))
                k49.scriptHash -> listOf(LnOtherChain.Utxo("bb".repeat(32), 0, 30_000, 900_002))
                else -> emptyList()
            }
            override fun shaTx(txid: String) = txs.getValue(txid)
            override fun unspentOnBtc(coin: LnOtherChain.Coin) = coin.txid == "cc".repeat(32)
        }, gap = 10)
        assertEquals(80_000, found.total)
        assertEquals(1, found.alsoOnBtc.size)
        // Counted apart (1.8.1): 24 used on BTC only, 2 on the other chain.
        assertEquals(24, found.usedOnBtc)
        assertEquals(2, found.usedOnSha)
        val to = Address.decodeToScriptPubKey("bc1qcr8te4kr609gcawutmrza0j4xv80jy8z306fyu")
        val fee = LnOtherChain.fee(found.coins, to, 2.0)
        val tx = TxParse.parse(LnOtherChain.build(m, found.coins, to, fee).rawHex)
        assertEquals(80_000 - fee, tx.outputs.single().value)
        assertTrue(tx.inputs.all { it.sequence == 0xfffffffdL })
    }

    /** 1.8.1: when BTC can't be asked whether a coin is there too, the scan stops (it used to count it as other-chain only). */
    @Test fun aBtcCheckThatFailsStopsTheScan() {
        val m = LnOtherChain.master(seed)
        val k = LnOtherChain.key(m, "m/86'/0'/0'/0", ScriptType.P2TR, 0)
        assertFailsWith<IllegalStateException> {
            LnOtherChain.scan(m, object : LnOtherChain.Chains {
                override fun usedOnSha(scriptHash: String) = scriptHash == k.scriptHash
                override fun usedOnBtc(scriptHash: String) = false
                override fun shaUnspent(scriptHash: String) = if (scriptHash == k.scriptHash) listOf(LnOtherChain.Utxo("aa".repeat(32), 0, 1_000, 5)) else emptyList()
                override fun shaTx(txid: String) = fakeTx(1_000, k.script)
                override fun unspentOnBtc(coin: LnOtherChain.Coin): Boolean = throw IllegalStateException("BTC server down")
            }, gap = 5)
        }
    }
}
