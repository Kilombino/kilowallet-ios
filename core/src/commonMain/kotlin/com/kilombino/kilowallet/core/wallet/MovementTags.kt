package com.kilombino.kilowallet.core.wallet

import com.kilombino.kilowallet.core.crypto.Address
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
        /** 1.8.10: script hashes of the Lightning node's FUND addresses this app showed. */
        val lightningScripts: Set<String> = emptySet(),
        /** 1.8.10: per pool round or JoinBlaket payment this phone made, the script hashes it paid (its destination). */
        val dests: Map<String, Set<String>> = emptyMap(),
    )

    /**
     * The chips of [t], seen from the wallet [self] (HOT, WATCH or JAM). Order (1.8.12b): the way
     * (POOL, JB), then where it went or came from; never JAM. Empty when the amount is unknown.
     */
    fun classify(t: TxConf, self: String, src: Sources): List<String> {
        val a = t.amount ?: return emptyList()
        val out = LinkedHashSet<String>()
        // 1.8.12b (Kilombino TG 20349): never a JAM chip. The JoinMarket wallet watched here is the one
        // JoinBlaket runs on, and its addresses showed up where they mean nothing to the HOT wallet (its
        // maker outputs in the HOT wallet's own JoinBlaket payments, a round's outputs): it counts as
        // outside the phone's wallets (EXTERNAL), like any other wallet.
        val others = src.ownScripts.filterKeys { it != self && it != JAM }
        val ownTxs = src.ownTxs.filterKeys { it != self && it != JAM }
        val mine = src.ownScripts[self].orEmpty()
        val viaPool = t.txid in src.pools
        val viaJb = t.txid in src.joinblaket
        val shared = viaPool || viaJb
        /** Which wallet of the phone (or the Lightning node) a script hash is, if any. */
        fun ownerOf(sh: String): String? = when {
            sh in mine -> SELF
            sh in src.lightningScripts -> LIGHTNING
            else -> others.entries.firstOrNull { sh in it.value }?.key
        }
        if (a < 0) {
            // A send: where its outputs that are not ours went.
            if (t.txid in src.lightning) out += LIGHTNING
            if (t.txid in src.ark) out += ARK
            val dest = src.dests[t.txid]
            if (shared && !dest.isNullOrEmpty()) {
                // 1.8.10: a pool round or a JoinBlaket payment knows where it paid: that is its
                // destination, the other outputs are the other people's.
                for (sh in dest) out += ownerOf(sh) ?: EXTERNAL
                // A destination of the phone beats "outside" when the node or Ark also saw it.
                if (out.size > 1) out.remove(EXTERNAL)
            } else {
                val foreign = t.foreignOuts
                var external = false
                if (foreign != null) {
                    // Every output ours: moved within this wallet (a consolidation, a self-transfer).
                    if (foreign.isEmpty()) out += SELF
                    for (sh in foreign) {
                        val owner = ownerOf(sh)?.takeIf { it != SELF }
                        if (owner != null) out += owner else external = true
                    }
                } else {
                    // Outputs not known: the same transaction seen as money in by another wallet of the phone.
                    ownTxs.forEach { (w, m) -> if ((m[t.txid] ?: 0) > 0) out += w }
                    external = out.isEmpty()
                }
                // A pool's or a JoinBlaket payment's other outputs are the other people's, not a
                // recipient: POOL / JB says it; a Lightning or Ark transaction pays the node or Ark.
                if (external && !shared && LIGHTNING !in out && ARK !in out) out += EXTERNAL
                // 1.8.12 (Kilombino TG 20335): a pool round or JoinBlaket payment whose destination was
                // never kept (made before 1.8.10) still says where it went: nothing left the wallet but
                // the fee, so back to itself (SELF); otherwise out of the phone (EXTERNAL).
                if (shared && out.isEmpty()) out += if (t.sent == 0L) SELF else EXTERNAL
            }
        } else {
            // Money in: who it came from.
            when {
                t.coinbase -> out += MINING
                // 1.8.12: POOL is the way chip: the wallet of the phone that paid into the round if there
                // is one, nothing more otherwise (no "POOL POOL").
                viaPool -> ownTxs.forEach { (w, m) -> if ((m[t.txid] ?: 0) < 0) out += w }
                t.txid in src.lightning -> out += LIGHTNING
                t.txid in src.ark -> out += ARK
                else -> {
                    ownTxs.forEach { (w, m) -> if ((m[t.txid] ?: 0) < 0) out += w }
                    // 1.8.10: a JoinBlaket payment into this wallet from outside the phone: someone else paid through it.
                    if (out.isEmpty()) out += EXTERNAL
                }
            }
        }
        // 1.8.12b: the way first (POOL / JOINBLAKET), then where it went or came from.
        val way = listOfNotNull(POOL.takeIf { viaPool }, JB.takeIf { viaJb })
        return way + out.filter { it != JAM && it !in way }
    }

    /**
     * 1.8.10: the chips of an on-chain movement of the Lightning node's wallet (the FUND list), seen
     * from the node: a channel opened, closed or swept moves within it (SELF); money in or out says
     * which wallet of the phone it came from or went to, else EXTERNAL; and the way (POOL, JB).
     */
    fun lightningChain(txid: String, sats: Long, label: String, src: Sources): List<String> {
        val out = LinkedHashSet<String>()
        val l = label.lowercase()
        val viaPool = txid in src.pools
        val viaJb = txid in src.joinblaket
        when {
            l == "external-close" -> out += EXTERNAL
            "openchannel" in l || "closechannel" in l || "close" in l || "sweep" in l -> out += SELF
            else -> {
                // The same transaction the other way round in another wallet of the phone.
                src.ownTxs.filterKeys { it != JAM }.forEach { (w, m) -> val o = m[txid] ?: 0; if ((sats > 0 && o < 0) || (sats < 0 && o > 0)) out += w }
                if (out.isEmpty()) when {
                    txid in src.ark -> out += ARK
                    sats > 0 && viaPool -> {} // the way chip (POOL) says it
                    else -> out += EXTERNAL
                }
            }
        }
        // 1.8.12b: the way first (POOL / JOINBLAKET), then where it went or came from.
        val way = listOfNotNull(POOL.takeIf { viaPool }, JB.takeIf { viaJb })
        return way + out.filter { it != JAM && it !in way }
    }

    /**
     * 1.8.10: the chips of a Lightning payment (the PAY and INVOICE lists): one paid to a Kiloswap swap
     * says the wallet its coins went to ([swapTo]: payment hash -> script hash of the swap's address),
     * anything else is someone outside the phone (EXTERNAL). Always LIGHTNING as the way.
     */
    fun lightningPayment(hash: String?, src: Sources, swapTo: Map<String, String> = emptyMap()): List<String> {
        val sh = hash?.let { swapTo[it] }
        val dest = sh?.let { s -> src.ownScripts.filterKeys { it != JAM }.entries.firstOrNull { s in it.value }?.key } ?: EXTERNAL
        // 1.8.12b: the way (LIGHTNING) first, then where it went.
        return listOf(LIGHTNING, dest)
    }

    /**
     * The chip's words (English; the screen translates MINING, SELF, EXTERNAL and POOL). 1.8.12
     * (Kilombino TG 20335): JoinBlaket in full, JOINBLAKET (a name: never translated).
     */
    fun label(tag: String): String = when (tag) { JB -> "JOINBLAKET"; else -> tag }

    /** 1.8.12: each chip in the colour of what it names (ARGB), the same on every platform of the app. */
    fun colorOf(tag: String): Long = when (tag) {
        HOT -> 0xFFF7931A        // the hot wallet's orange
        WATCH -> 0xFFB39DDB      // watch-only
        JAM -> 0xFF2EC4B6        // JoinMarket's teal
        LIGHTNING -> 0xFFF5B83D  // Lightning's gold
        ARK -> 0xFFE5484D        // Ark's red
        POOL -> 0xFF278BF5       // Kilojoin's blue
        JB -> 0xFF34D399         // JoinBlaket's green
        MINING -> 0xFFFFC53D
        SELF -> 0xFFE4EAF4       // the text colour
        else -> 0xFFA7B4C8       // EXTERNAL: the soft text colour
    }

    /** An address's Electrum script hash, or null when it can't be read. */
    fun scriptHashOf(address: String): String? =
        runCatching { Address.electrumScriptHash(Address.decodeToScriptPubKey(address)) }.getOrNull()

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

        private const val DEST = "dest"

        /**
         * 1.8.10: where a pool round or a JoinBlaket payment sent this phone's money (the script hashes
         * of the outputs it paid: a JoinBlaket recipient, a round's equal outputs), so its movement can
         * say the destination as well as the way. Only on this phone.
         */
        fun markDest(txid: String, scriptHashes: Collection<String>) {
            val s = store ?: return
            if (txid.length != 64 || scriptHashes.isEmpty()) return
            runCatching {
                val all = LinkedHashMap(dests())
                val cur = all[txid].orEmpty()
                if (cur.containsAll(scriptHashes)) return
                all.remove(txid)
                all[txid] = cur + scriptHashes
                // The oldest go first once there are too many.
                val kept = all.entries.toList().takeLast(MAX)
                s.put(DEST, kept.joinToString("|") { (id, shs) -> id + "=" + shs.joinToString(",") })
            }
        }

        /** What [markDest] kept: txid -> the script hashes it paid. */
        fun dests(): Map<String, Set<String>> = runCatching {
            val raw = store?.get(DEST) ?: return emptyMap()
            raw.split('|').filter { '=' in it }.associate { e ->
                e.substringBefore('=') to e.substringAfter('=').split(',').filter { it.isNotEmpty() }.toSet()
            }.filterValues { it.isNotEmpty() }
        }.getOrDefault(emptyMap())
    }

    /**
     * Everything [classify] needs from the store, plus what the app holds in memory: [pools]
     * (its rounds' txids, kept in the registry too) and [lightning] (its Kiloswap swaps).
     */
    fun gather(pools: Collection<String> = emptyList(), lightning: Collection<String> = emptyList(),
               /** 1.8.10: the Lightning node's FUND addresses this app showed. */
               lightningAddresses: Collection<String> = emptyList()): Sources {
        val ownScripts = HashMap<String, Set<String>>(); val ownTxs = HashMap<String, Map<String, Long>>()
        for (w in listOf(HOT, WATCH, JAM)) OwnIndex.load(w)?.let { (s, t) -> ownScripts[w] = s; ownTxs[w] = t }
        Registry.mark(POOL, pools)
        return Sources(ownScripts, ownTxs,
            lightning = Registry.of(LIGHTNING) + lightning,
            ark = Registry.of(ARK),
            pools = Registry.of(POOL) + pools,
            joinblaket = Registry.of(JB),
            lightningScripts = lightningAddresses.mapNotNull { scriptHashOf(it) }.toSet(),
            dests = Registry.dests())
    }
}
