package com.kilombino.kilowallet.core.ln

import com.kilombino.kilowallet.core.crypto.Address
import com.kilombino.kilowallet.core.crypto.Bip32Priv
import com.kilombino.kilowallet.core.crypto.Ec
import com.kilombino.kilowallet.core.crypto.ScriptType
import com.kilombino.kilowallet.core.crypto.TxBuilder
import com.kilombino.kilowallet.core.crypto.TxParse
import kotlin.math.ceil

/**
 * Coins sent from the other chain (SHA-256) to the Lightning node's own on-chain addresses (FUND), ported from the
 * Android app's `ln/LnOtherChain.kt` (1.8.0). The node's keys come from [LnSeed.root], and the same scriptPubKey
 * exists on both chains, so whatever landed there on SHA-256 can be moved out with those keys, signed the SHA-256
 * way (BIP-143 SIGHASH_ALL, BIP-341 SIGHASH_DEFAULT; never the unified opt-in, which that chain does not know).
 *
 * LND's on-chain wallet (btcwallet, coin type 0) uses its default accounts: BIP-86 (p2tr, what FUND hands out),
 * BIP-84 (p2wkh) and BIP-49 (np2wkh to receive, but p2wkh for its change: btcwallet's "BIP0049Plus" scope), each
 * with receive (0) and change (1) branches. The node's BTC coins are never touched: nothing here talks to LND, and
 * a SHA-256 coin whose funding transaction also exists on BTC (it was replayed there) is left out.
 */
object LnOtherChain {
    /** The branches LND's default accounts derive addresses on, under the node's master key. */
    val BRANCHES: List<Pair<String, ScriptType>> = listOf(
        "m/86'/0'/0'/0" to ScriptType.P2TR, "m/86'/0'/0'/1" to ScriptType.P2TR,
        "m/84'/0'/0'/0" to ScriptType.P2WPKH, "m/84'/0'/0'/1" to ScriptType.P2WPKH,
        "m/49'/0'/0'/0" to ScriptType.P2SH_P2WPKH, "m/49'/0'/0'/1" to ScriptType.P2WPKH,
    )

    /** One address of the node: its path and type, and the key that spends it. */
    /** One address of the node: path, type and public key only (no private key in what a scan finds; [build] derives it again). */
    class Key(val path: String, val type: ScriptType, val pubkey: ByteArray) {
        val script: ByteArray by lazy { Address.scriptPubKey(pubkey, type) }
        val address: String by lazy { Address.encode(pubkey, type) }
        val scriptHash: String by lazy { Address.electrumScriptHash(script) }
    }

    /** A coin found on SHA-256 at one of the node's addresses. */
    class Coin(val key: Key, val txid: String, val vout: Int, val value: Long, val height: Int) {
        val outpoint: String get() = "$txid:$vout"
    }

    class Found(
        /** Confirmed, checked against their transaction, and not on BTC: what the sweep moves. */
        val coins: List<Coin>,
        /** Still unconfirmed on SHA-256: they can be moved once confirmed. */
        val unconfirmed: List<Coin>,
        /** Also on BTC (the funding transaction was replayed there): left alone, they are the node's. */
        val alsoOnBtc: List<Coin>,
        /** Addresses of the node used on BTC and on the other chain (an address can count in both). */
        val usedOnBtc: Int, val usedOnSha: Int, val scanned: Int,
    ) {
        val total: Long get() = coins.sumOf { it.value }
    }

    /** What the scan needs from the two chains: the app's Electrum clients (blocking, in the scanner's queue), or a fake in the tests. */
    interface Chains {
        /** Whether the address was ever used on SHA-256. */
        fun usedOnSha(scriptHash: String): Boolean
        /** Whether the address was ever used on BTC. Either chain counts for the gap. */
        fun usedOnBtc(scriptHash: String): Boolean
        /** Its unspent outputs on SHA-256: (txid, vout, value, height). */
        fun shaUnspent(scriptHash: String): List<Utxo>
        /** A SHA-256 transaction by txid. */
        fun shaTx(txid: String): TxParse.Tx
        /**
         * Whether [coin] (the same outpoint) is unspent on BTC too: its funding transaction was replayed there. Such a
         * coin is the node's and is never swept: a SHA-256 signature would be valid on BTC as well. A coin missing or
         * already spent on BTC can't be replayed there. Must throw when it can't tell (fail closed).
         */
        fun unspentOnBtc(coin: Coin): Boolean
    }

    class Utxo(val txid: String, val vout: Int, val value: Long, val height: Int)

    /** The node's master key from the wallet's BIP-39 seed bytes, as [LnSeed.masterXprv] hands it to LND. */
    fun master(bip39Seed: ByteArray): Bip32Priv.ExtendedPrivKey = LnSeed.root(bip39Seed)

    /** The key at [index] of [base] under [master]. */
    fun key(master: Bip32Priv.ExtendedPrivKey, base: String, type: ScriptType, index: Int): Key =
        Key("$base/$index", type, Bip32Priv.derivePath(master, "$base/$index").publicKey())

    /**
     * Walks every branch until [gap] addresses in a row were never used on either chain (an address the node
     * handed out and used on BTC counts, so a SHA-256 payment far down the branch is still reached), and gathers
     * what the SHA-256 side holds at them, each coin checked against the transaction that made it.
     */
    fun scan(master: Bip32Priv.ExtendedPrivKey, chains: Chains, gap: Int, progress: (String) -> Unit = {}): Found {
        val coins = ArrayList<Coin>(); val unconfirmed = ArrayList<Coin>(); val onBtc = ArrayList<Coin>()
        var usedBtc = 0; var usedSha = 0; var scanned = 0
        for ((base, type) in BRANCHES) {
            val branch = Bip32Priv.derivePath(master, base)
            var i = 0; var empty = 0
            while (empty < gap) {
                val k = Key("$base/$i", type, Bip32Priv.deriveChild(branch, i).publicKey())
                scanned++
                val onSha = chains.usedOnSha(k.scriptHash)
                val onBtcChain = chains.usedOnBtc(k.scriptHash)
                if (onBtcChain) usedBtc++
                if (onSha) usedSha++
                if (onSha || onBtcChain) empty = 0 else empty++
                // Only an address used on SHA-256 can hold coins there.
                if (onSha) {
                    for (u in chains.shaUnspent(k.scriptHash)) {
                        val c = Coin(k, u.txid, u.vout, u.value, u.height)
                        val out = chains.shaTx(u.txid).outputs.getOrNull(u.vout)
                        require(out != null && out.value == c.value && out.scriptPubKey.contentEquals(k.script)) {
                            "The server's data about a coin (${u.txid.take(8)}…:${u.vout}) does not match the transaction itself. Nothing was signed; try another server."
                        }
                        when {
                            chains.unspentOnBtc(c) -> onBtc += c
                            c.height <= 0 -> unconfirmed += c
                            else -> coins += c
                        }
                    }
                }
                if (scanned % 10 == 0) progress("checked $scanned addresses…")
                i++
            }
        }
        return Found(coins, unconfirmed, onBtc, usedBtc, usedSha, scanned)
    }

    /** The inputs, each key derived again from [master] and checked against the one the scan found the coin with. */
    private fun inputs(master: Bip32Priv.ExtendedPrivKey, coins: List<Coin>) = coins.map { c ->
        val priv = Bip32Priv.derivePath(master, c.key.path)
        require(priv.publicKey().contentEquals(c.key.pubkey)) { "A coin's key does not match. Nothing was signed." }
        TxBuilder.Input(c.txid, c.vout, c.value, priv.key, c.key.pubkey, 0xfffffffdL, c.key.type)
    }

    /** Throwaway-key inputs of the same shape, to size the fee without any private key. */
    private fun probeInputs(coins: List<Coin>): List<TxBuilder.Input> {
        val dummy = ByteArray(32).also { it[31] = 1 }
        val pub = Ec.publicKey(dummy)
        return coins.map { TxBuilder.Input(it.txid, it.vout, it.value, dummy, pub, 0xfffffffdL, it.key.type) }
    }

    /**
     * The sweep: every coin to [toScript] in one transaction, signed for SHA-256 (no unified sighash), replaceable
     * (sequence 0xfffffffd), the fee taken from the amount. The keys come from [master], derived only now.
     */
    fun build(master: Bip32Priv.ExtendedPrivKey, coins: List<Coin>, toScript: ByteArray, fee: Long): TxBuilder.Signed {
        require(coins.isNotEmpty()) { "Nothing to move." }
        val amount = coins.sumOf { it.value } - fee
        require(amount > 546) { "The coins (${coins.sumOf { it.value }} sats) do not cover the fee ($fee sats)." }
        return TxBuilder.build(inputs(master, coins), listOf(TxBuilder.Output(toScript, amount)), unified = false)
    }

    /** The fee for sweeping [coins] at [rate] sat/vB, from a signature of the same shape (a throwaway key). */
    fun fee(coins: List<Coin>, toScript: ByteArray, rate: Double): Long {
        val probe = TxBuilder.build(probeInputs(coins), listOf(TxBuilder.Output(toScript, coins.sumOf { it.value })), unified = false)
        return ceil(probe.vbytes * rate.coerceIn(0.1, 1000.0)).toLong()
    }
}
