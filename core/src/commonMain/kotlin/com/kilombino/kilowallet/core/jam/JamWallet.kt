package com.kilombino.kilowallet.core.jam

import com.kilombino.kilowallet.core.chain.ElectrumClient
import com.kilombino.kilowallet.core.crypto.Address
import com.kilombino.kilowallet.core.crypto.Bip32
import com.kilombino.kilowallet.core.crypto.Hashes
import com.kilombino.kilowallet.core.crypto.ScriptType
import com.kilombino.kilowallet.core.crypto.TxParse

/**
 * The JoinMarket wallet looked at (Android's `data/JamWatch.kt` and `data/JamLedger.kt`): its five
 * jars walked like any BIP-84 account, its fidelity bonds, the coins each jar holds and what the
 * wallet earned as a maker. Read-only throughout: nothing here can sign. One look is one Electrum
 * connection ([look]); the rest is pure and tested with made-up transactions.
 */
object JamWallet {
    /** An address of the wallet: [jar] 0–4, [chainIndex] 0 receive, 1 change, 2 a bond. */
    data class Row(
        val jar: Int, val chainIndex: Int, val index: Int, val address: String, val path: String, val scriptHash: String,
        val confirmed: Long = 0, val unconfirmed: Long = 0, val txCount: Int = 0,
    ) {
        val isUsed: Boolean get() = txCount > 0
        val total: Long get() = confirmed + unconfirmed
    }

    /** A movement of the wallet: what it did to each jar (+ in, − out), bonds left out. */
    data class Movement(val txid: String, val height: Int, val confirmations: Int, val jarNets: Map<Int, Long>,
                        /** 1.8.9: a mined reward, and the outputs that are not this wallet's (script hashes), for the movement's chips. */
                        val coinbase: Boolean = false, val foreignOuts: List<String>? = null) {
        val pending: Boolean get() = height <= 0
        val net: Long get() = jarNets.values.sum()
    }

    data class Coin(
        val txid: String, val vout: Int, val value: Long, val address: String, val path: String,
        val jar: Int, val chainIndex: Int, val confirmations: Int, val pending: Boolean,
    ) { val bond: Boolean get() = chainIndex == JoinMarket.BOND_BRANCH }

    data class MakerJoin(val txid: String, val earned: Long, val jar: Int?, val amount: Long, val equalOutputs: Int,
                         val confirmations: Int, val pending: Boolean)

    data class Earnings(val joins: List<MakerJoin>) {
        val total: Long get() = joins.sumOf { it.earned }
        val count: Int get() = joins.size
        fun forJar(jar: Int) = Earnings(joins.filter { it.jar == jar })
    }

    data class Look(
        val height: Int, val rows: List<Row>, val movements: List<Movement>, val bonds: List<JoinMarket.BondState>,
        val coins: List<Coin>, val coinsComplete: Boolean, val earnings: Earnings,
    ) {
        /** A jar's balance, bonds left out (coins put into a bond leave their jar). */
        fun jarTotal(jar: Int): Long = rows.filter { it.jar == jar && it.chainIndex != JoinMarket.BOND_BRANCH }.sumOf { it.total }
        val total: Long get() = rows.filter { it.chainIndex != JoinMarket.BOND_BRANCH }.sumOf { it.total }
        val bondsTotal: Long get() = bonds.sumOf { (it.value ?: 0) + it.extraValue }
    }

    const val MIN_EQUAL = 2

    /**
     * One look: each jar's two branches walked with [gap] empty addresses past the last used one and
     * never short of [walkTo] (how far a branch is known to be used), every bond asked about as it
     * is, their transactions fetched once (movements, coins, maker earnings) and the bonds' UTXOs
     * and confirmation times ([confTime]/[setConfTime]: kept once known).
     */
    fun look(
        client: ElectrumClient, e: JoinMarket.Export, gap: Int,
        walkTo: (xpub: String, branch: Int) -> Int = { _, _ -> 0 },
        confTime: (String) -> Long? = { null }, setConfTime: (String, Long) -> Unit = { _, _ -> },
        now: Long = 0,
    ): Look {
        val height = client.blockHeight()
        val rows = ArrayList<Row>()
        val heights = HashMap<String, Int>()
        val keys = e.accounts()
        for ((jar, key) in keys.withIndex()) for (chainIndex in 0..1) {
            val branch = Bip32.deriveChild(key, chainIndex)
            val floor = walkTo(e.xpubs[jar], chainIndex)
            var index = 0; var empty = 0
            while (empty < gap) {
                val need = if (index < floor) floor - index + gap else gap - empty
                val batch = (index until index + need).map { i ->
                    val pub = Bip32.deriveChild(branch, i).pubkey()
                    Triple(i, Address.encode(pub, ScriptType.P2WPKH), Address.scriptHashFor(pub, ScriptType.P2WPKH))
                }
                val st = client.statuses(batch.map { it.third })
                var stop = false
                for ((k, b) in batch.withIndex()) {
                    val (i, address, sh) = b
                    index = i + 1
                    if (st[k] != null) {
                        val hist = client.history(sh)
                        val bal = client.balance(sh)
                        hist.forEach { heights[it.txid] = it.height }
                        rows += Row(jar, chainIndex, i, address, "m/84'/${e.coinType}'/$jar'/$chainIndex/$i", sh, bal.confirmed, bal.unconfirmed, hist.size)
                        empty = 0
                    } else {
                        if (i < floor) empty = 0 else empty++
                        if (empty >= gap) { stop = true; break }
                    }
                }
                if (stop) break
            }
        }
        // The bonds: fixed scripts, used or not.
        val scripts = JoinMarket.bondScripts(e)
        val bondStatuses = if (scripts.isEmpty()) emptyList() else client.statuses(scripts.map { it.scriptHash })
        scripts.forEachIndexed { k, s ->
            val used = bondStatuses[k] != null
            val hist = if (used) client.history(s.scriptHash) else emptyList()
            val bal = if (used) client.balance(s.scriptHash) else null
            hist.forEach { heights[it.txid] = it.height }
            rows += Row(0, JoinMarket.BOND_BRANCH, s.bond.timenumber, s.address, s.path, s.scriptHash, bal?.confirmed ?: 0, bal?.unconfirmed ?: 0, hist.size)
        }
        val raw = HashMap<String, TxParse.Tx>()
        fun tx(id: String): TxParse.Tx? = raw[id] ?: runCatching { TxParse.parse(client.transaction(id)) }.getOrNull()?.also { raw[id] = it }
        heights.keys.forEach { tx(it) }
        val confs = heights.mapValues { (_, h) -> if (h <= 0) 0 else height - h + 1 }
        val bonds = bondStates(scripts, rows, if (scripts.isEmpty()) emptyList() else client.listUnspentMany(scripts.map { it.scriptHash }),
            confTime, setConfTime) { h -> runCatching { blockTime(client.blockHeader(h)) }.getOrNull() }
        val lookup: (String) -> TxParse.Tx? = { id -> raw[id] ?: if (id in heights) null else runCatching { tx(id) }.getOrNull() }
        val movements = movements(heights, confs, rows, txOf = { raw[it] }, prev = lookup)
        val (coins, complete) = coins(rows, heights, confs) { raw[it] }
        return Look(height, rows, movements, bonds, coins, complete, makerEarnings(rows, heights, confs, lookup))
    }

    /** A block header's time (bytes 68–71, little-endian), 80- or 164-byte headers alike. */
    fun blockTime(headerHex: String): Long {
        val b = Hashes.hexToBytes(headerHex)
        return (0 until 4).fold(0L) { a, i -> a or ((b[68 + i].toLong() and 0xff) shl (8 * i)) }
    }

    /** What each bond is doing: its largest UTXO counts as the bond (as in JoinMarket), confirmed when. */
    fun bondStates(
        scripts: List<JoinMarket.BondScript>, rows: List<Row>, unspent: List<List<ElectrumClient.Utxo>>,
        confTime: (String) -> Long?, setConfTime: (String, Long) -> Unit, headerTime: (Int) -> Long?,
    ): List<JoinMarket.BondState> {
        val used = rows.filter { it.chainIndex == JoinMarket.BOND_BRANCH && it.isUsed }.map { it.scriptHash }.toSet()
        return scripts.mapIndexed { k, s ->
            val utxos = unspent.getOrElse(k) { emptyList() }
            val best = utxos.maxByOrNull { it.value }
            val time = best?.takeIf { it.height > 0 }?.let { u -> confTime(u.txid) ?: headerTime(u.height)?.also { setConfTime(u.txid, it) } }
            JoinMarket.BondState(s, value = best?.value, txid = best?.let { "${it.txid}:${it.vout}" }, height = best?.height ?: 0,
                confirmationTime = time, extraValue = utxos.sumOf { it.value } - (best?.value ?: 0),
                everUsed = s.scriptHash in used || utxos.isNotEmpty())
        }
    }

    /**
     * Each movement split by jar: outputs to a jar's scripts minus that jar's coins it spends (bonds
     * left out). A spent coin is found in the previous transaction ([prev]); one not at hand is not counted.
     */
    fun movements(heights: Map<String, Int>, confs: Map<String, Int>, rows: List<Row>, txOf: (String) -> TxParse.Tx?,
                  prev: (String) -> TxParse.Tx?): List<Movement> {
        val jarOf = rows.filter { it.chainIndex != JoinMarket.BOND_BRANCH }.associate { it.scriptHash to it.jar }
        val ours = rows.map { it.scriptHash }.toSet()
        return heights.mapNotNull { (id, h) ->
            val tx = txOf(id) ?: return@mapNotNull null
            val nets = HashMap<Int, Long>()
            tx.outputs.forEach { o -> jarOf[Address.electrumScriptHash(o.scriptPubKey)]?.let { nets[it] = (nets[it] ?: 0) + o.value } }
            tx.inputs.forEach { i ->
                val p = prev(i.txid) ?: return@forEach
                val o = p.outputs.getOrNull(i.vout) ?: return@forEach
                jarOf[Address.electrumScriptHash(o.scriptPubKey)]?.let { nets[it] = (nets[it] ?: 0) - o.value }
            }
            Movement(id, h, confs[id] ?: 0, nets.filterValues { it != 0L }, coinbase = isCoinbase(tx),
                foreignOuts = tx.outputs.map { Address.electrumScriptHash(it.scriptPubKey) }.filter { it !in ours })
        }.sortedWith(compareBy({ !it.pending }, { it.confirmations }))
    }

    /** Every unspent output of [rows] among the wallet's transactions; complete when every one was at hand. */
    fun coins(rows: List<Row>, heights: Map<String, Int>, confs: Map<String, Int>, lookup: (String) -> TxParse.Tx?): Pair<List<Coin>, Boolean> {
        val byScript = rows.associateBy { it.scriptHash }
        val parsed = heights.keys.mapNotNull { id -> lookup(id)?.let { id to it } }
        val spent = parsed.flatMap { (_, tx) -> tx.inputs.map { it.txid to it.vout } }.toHashSet()
        val coins = parsed.flatMap { (id, tx) ->
            tx.outputs.mapIndexedNotNull { vout, o ->
                val row = byScript[Address.electrumScriptHash(o.scriptPubKey)] ?: return@mapIndexedNotNull null
                if ((id to vout) in spent) return@mapIndexedNotNull null
                Coin(id, vout, o.value, row.address, row.path, row.jar, row.chainIndex, confs[id] ?: 0, (heights[id] ?: 0) <= 0)
            }
        }.sortedByDescending { it.value }
        return coins to (parsed.size == heights.size)
    }

    private fun isCoinbase(tx: TxParse.Tx) = tx.inputs.size == 1 && tx.inputs[0].txid == "0".repeat(64)

    /**
     * What the wallet earned as a JoinMarket maker (Android's JamLedger.makerEarnings): a
     * transaction with ≥ [MIN_EQUAL] equal outputs, one ours; spending coins of ours (every input
     * accounted for: one in our history not at hand leaves it out); with more back than in.
     */
    fun makerEarnings(rows: List<Row>, heights: Map<String, Int>, confs: Map<String, Int>, lookup: (String) -> TxParse.Tx?): Earnings {
        val byScript = rows.associateBy { it.scriptHash }
        val joins = heights.keys.mapNotNull { id ->
            val tx = lookup(id) ?: return@mapNotNull null
            if (isCoinbase(tx)) return@mapNotNull null
            fun ours(o: TxParse.Out) = byScript[Address.electrumScriptHash(o.scriptPubKey)]
            val equal = tx.outputs.groupBy { it.value }.filter { (_, os) -> os.size >= MIN_EQUAL && os.any { ours(it) != null } }
            val amount = equal.keys.maxOrNull() ?: return@mapNotNull null
            var ourIn = 0L
            val inJars = HashSet<Int?>()
            for (i in tx.inputs) {
                val prev = lookup(i.txid)
                if (prev == null) { if (i.txid in heights) return@mapNotNull null else continue }
                val o = prev.outputs.getOrNull(i.vout) ?: continue
                val row = ours(o) ?: continue
                ourIn += o.value; inJars += row.jar
            }
            if (ourIn <= 0) return@mapNotNull null
            val earned = tx.outputs.sumOf { o -> if (ours(o) != null) o.value else 0L } - ourIn
            if (earned <= 0) return@mapNotNull null
            MakerJoin(id, earned, inJars.singleOrNull(), amount, equal.getValue(amount).size, confs[id] ?: 0, (heights[id] ?: 0) <= 0)
        }
        return Earnings(joins)
    }

    /** Bond alerts: each kind once per bond UTXO ([alerted]/[setAlerted]); [notify] gets (alert, amount, locktime, days). */
    fun alerts(states: List<JoinMarket.BondState>, now: Long, alerted: (String) -> Boolean, setAlerted: (String) -> Unit,
               notify: (JoinMarket.Alert, Long, Long, Int) -> Unit) {
        for (s in states) {
            val alert = JoinMarket.alertFor(s, now) ?: continue
            val key = "${s.txid}_${alert.name}"
            if (alerted(key)) continue
            val amount = s.value ?: continue
            notify(alert, amount, s.locktime, ((s.locktime - now + 86_399) / 86_400).toInt())
            setAlerted(key)
        }
    }
}
