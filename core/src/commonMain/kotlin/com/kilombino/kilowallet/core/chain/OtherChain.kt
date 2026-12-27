package com.kilombino.kilowallet.core.chain

import com.kilombino.kilowallet.core.crypto.Address

/**
 * The one question every replay check asks (as Android 1.8.1): is this coin (the same outpoint) unspent on the
 * other chain? Fail closed: when the other chain can't be asked this throws, never answering "not there" for
 * "don't know". An Electrum server is asked by the coin's scripthash, the user's own node with gettxout.
 */
object OtherChain {
    class Coin(val txid: String, val vout: Int, val value: Long, val script: ByteArray) {
        val outpoint: String get() = "$txid:$vout"
    }

    fun interface Lookup {
        fun isUnspent(scriptHash: String, txid: String, vout: Int, value: Long, script: ByteArray): Boolean
        companion object {
            fun of(c: ElectrumClient) = Lookup { sh, txid, vout, value, script -> c.isUnspent(sh, txid, vout, value, script) }
        }
    }

    /** Which of [coins] are unspent on the chain [client] follows (outpoints). Throws when it can't tell. */
    fun unspentOn(client: Lookup, coins: List<Coin>): Set<String> =
        coins.filter { client.isUnspent(Address.electrumScriptHash(it.script), it.txid, it.vout, it.value, it.script) }
            .map { it.outpoint }.toSet()
}
