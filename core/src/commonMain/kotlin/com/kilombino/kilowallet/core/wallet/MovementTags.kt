package com.kilombino.kilowallet.core.wallet

import kotlin.concurrent.Volatile

/**
 * Where a movement went or came from, as small chips on its card (Android 1.8.9 `MovementTags`):
 * HOT, WATCH, JAM, SELF, EXTERNAL, LIGHTNING, ARK, POOL, MINING, and the way it went (POOL: a
 * Kilojoin pool, JB: JoinBlaket). Unlike Android there is no separate chip for the way through a
 * pool: on iOS a send through a pool says POOL too.
 *
 * Only what this phone already knows is used: the addresses and movements of each of its wallets
 * (saved after each look, [OwnIndex]), the transactions its Lightning node, Ark, Kiloswap,
 * pools and JoinBlaket made or saw ([Registry]), and the transactions a look already fetched (a
 * coinbase input, the outputs that are not the wallet's: [TxConf.coinbase], [TxConf.foreignOuts]).
 * Nothing is asked to any server or explorer to find out.
 */
object MovementTags {
    const val HOT = "HOT"; const val WATCH = "WATCH"; const val JAM = "JAM"
    const val SELF = "SELF"; const val EXTERNAL = "EXTERNAL"; const val LIGHTNING = "LIGHTNING"; const val ARK = "ARK"
    const val POOL = "POOL"; const val MINING = "MINING"; const val JB = "JB"

    /** What the phone knows, gathered once per list; all of it local. */
    data class Sources(
        /** Per wallet of the phone (HOT, WATCH, JAM): the script hashes of its addresses. */
        val ownScripts: Map<String, Set<String>> = emptyMap(),
        /** Per wallet: its movements, txid -> its amount there (+ in, − out). */
        val ownTxs: Map<String, Map<String, Long>> = emptyMap(),
        /** Transactions of the Lightning node's on-chain wallet and of Kiloswap swaps. */
        val lightning: Set<String> = emptySet(),
        /** Transactions of the Ark wallet's on-chain side (deposits, boarding, exits). */
        val ark: Set<String> = emptySet(),
        /** Kilojoin rounds (group transactions) this phone took part in. */
        val pools: Set<String> = emptySet(),
        /** JoinBlaket CoinJoins this phone made. */
        val joinblaket: Set<String> = emptySet(),
    )

    /**
     * The chips of [t], seen from the wallet [self] (HOT, WATCH or JAM). Order: where it went or
     * came from, then the way (POOL, JB). Empty when the amount is unknown.
     */
    fun classify(t: TxConf, self: String, src: Sources): List<String> {
        val a = t.amount ?: return emptyList()
        val out = LinkedHashSet<String>()
        val others = src.ownScripts.filterKeys { it != self }
        val viaPool = t.txid in src.pools
        val viaJb = t.txid in src.joinblaket
        if (a < 0) {
            // A send: where its outputs that are not ours went.
            if (t.txid in src.lightning) out += LIGHTNING
            if (t.txid in src.ark) out += ARK
            val foreign = t.foreignOuts
            var external = false
            if (foreign != null) {
                // Every output ours: moved within this wallet (a consolidation, a self-transfer).
                if (foreign.isEmpty()) out += SELF
                for (sh in foreign) {
                    val owner = others.entries.firstOrNull { sh in it.value }?.key
                    if (owner != null) out += owner else external = true
                }
            } else {
                // Outputs not known: the same transaction seen as money in by another wallet of the phone.
                src.ownTxs.filterKeys { it != self }.forEach { (w, m) -> if ((m[t.txid] ?: 0) > 0) out += w }
                external = out.isEmpty()
            }
            // A pool's or a JoinBlaket payment's other outputs are the other people's, not a
            // recipient: POOL / JB says it; a Lightning or Ark transaction pays the node or Ark.
            if (external && !viaPool && !viaJb && LIGHTNING !in out && ARK !in out) out += EXTERNAL
        } else {
            // Money in: who it came from.
            when {
                t.coinbase -> out += MINING
                viaPool -> out += POOL
                t.txid in src.lightning -> out += LIGHTNING
                t.txid in src.ark -> out += ARK
                else -> {
                    src.ownTxs.filterKeys { it != self }.forEach { (w, m) -> if ((m[t.txid] ?: 0) < 0) out += w }
                    if (out.isEmpty() && !viaJb) out += EXTERNAL
                }
            }
        }
        if (viaPool) out += POOL
        if (viaJb) out += JB
        return out.toList()
    }

    /** Where the registry and the wallets' index are kept (the app's settings store); null: nothing kept. */
    interface Store {
        fun get(key: String): String?
        fun put(key: String, value: String?)
    }

    @Volatile var store: Store? = null

    /** What each wallet of the phone owns, saved after each of its looks (ids only, no coins). */
    object OwnIndex {
        private fun key(wallet: String) = "own.$wallet"

        fun save(wallet: String, scripts: Collection<String>, txs: Collection<Pair<String, Long>>) {
            val s = store ?: return
            runCatching {
                s.put(key(wallet), scripts.distinct().joinToString(",") + "|" + txs.joinToString(",") { (id, v) -> "$id=$v" })
            }
        }

        fun load(wallet: String): Pair<Set<String>, Map<String, Long>>? = runCatching {
            val raw = store?.get(key(wallet)) ?: return null
            val scripts = raw.substringBefore('|').split(',').filter { it.isNotEmpty() }.toSet()
            val txs = raw.substringAfter('|', "").split(',').filter { it.isNotEmpty() }.mapNotNull { e ->
                val v = e.substringAfter('=', "").toLongOrNull() ?: return@mapNotNull null
                e.substringBefore('=') to v
            }.toMap()
            scripts to txs
        }.getOrNull()

        fun forget(wallet: String) { runCatching { store?.put(key(wallet), null) } }
    }

    /** Transactions the Lightning, Ark, pools and JoinBlaket parts of the app made or saw, by tag (this phone only). */
    object Registry {
        private const val MAX = 2000
        private fun key(tag: String) = "reg.$tag"

        fun mark(tag: String, txids: Collection<String>) {
            val s = store ?: return
            val ids = txids.filter { it.length == 64 }
            if (ids.isEmpty()) return
            runCatching {
                val cur = LinkedHashSet(of(tag))
                if (cur.containsAll(ids)) return
                cur.addAll(ids)
                s.put(key(tag), cur.toList().takeLast(MAX).joinToString(","))
            }
        }

        fun of(tag: String): Set<String> =
            runCatching { store?.get(key(tag))?.split(',')?.filter { it.isNotEmpty() }?.toSet() }.getOrNull() ?: emptySet()
    }

    /**
     * Everything [classify] needs from the store, plus what the app holds in memory: [pools]
     * (its rounds' txids, kept in the registry too) and [lightning] (its Kiloswap swaps).
     */
    fun gather(pools: Collection<String> = emptyList(), lightning: Collection<String> = emptyList()): Sources {
        val ownScripts = HashMap<String, Set<String>>(); val ownTxs = HashMap<String, Map<String, Long>>()
        for (w in listOf(HOT, WATCH, JAM)) OwnIndex.load(w)?.let { (s, t) -> ownScripts[w] = s; ownTxs[w] = t }
        Registry.mark(POOL, pools)
        return Sources(ownScripts, ownTxs,
            lightning = Registry.of(LIGHTNING) + lightning,
            ark = Registry.of(ARK),
            pools = Registry.of(POOL) + pools,
            joinblaket = Registry.of(JB))
    }
}
