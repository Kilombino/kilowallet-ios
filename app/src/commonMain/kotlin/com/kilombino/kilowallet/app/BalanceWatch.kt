package com.kilombino.kilowallet.app

import com.kilombino.kilowallet.core.chain.ElectrumClient
import com.kilombino.kilowallet.core.chain.NodeEndpoint
import com.kilombino.kilowallet.core.tor.Tor
import com.kilombino.kilowallet.core.wallet.AddressRow
import com.kilombino.kilowallet.core.wallet.MovementTags
import com.kilombino.kilowallet.core.wallet.TxConf
import com.kilombino.kilowallet.core.wallet.formatSats

/**
 * "Tell me when the balance changes" with the app closed (Android's WatchService + Notifier, as far
 * as iOS lets an app): after each scan the app keeps the wallet's addresses (used ones and the
 * unused window) with what each holds; iOS's background refresh (BGAppRefreshTask, when iOS decides,
 * about 30 s) asks the server for their coins and says, with a local notification, what changed:
 * a payment in the mempool, one confirmed, or one sent. Nothing secret is kept: scripthashes and
 * amounts, as the scan already shows.
 *
 * Not when the server is reached through Tor (an onion, or "Connect to the server through Tor"):
 * Tor doesn't come up in a background refresh's half minute, and nothing goes without it.
 */
object BalanceWatch {
    /**
     * 1.8.12b (Android's BalanceWatch.evaluate, Kilombino TG 20349): a send's notification says how and
     * where it went with the movement chips' words (the way, then where), from what this phone already
     * knows (MovementTags). [txid] is the send's transaction when the look found it (its change back to
     * this wallet); without it, nothing is added.
     *
     * Never a destination that was not found out: the background look knows neither the fee nor the
     * outputs, so it can't tell a send from a move between the wallet's own addresses. Without [fee] or
     * [foreignOuts], only what the phone's records say is kept: the way (POOL, JOINBLAKET), a kept
     * destination of a pool round or JoinBlaket payment, LIGHTNING or ARK by their own records, and
     * another wallet of the phone that saw it come in. A guessed EXTERNAL or SELF is left out; with the
     * data, the chips as on the card (SELF when only the fee left).
     */
    fun sendWay(txid: String?, sats: Long, kind: String, src: MovementTags.Sources,
                fee: Long? = null, foreignOuts: List<String>? = null): String {
        val id = txid ?: return ""
        val tags = MovementTags.classify(TxConf(id, 0, true, -sats, fee = fee, foreignOuts = foreignOuts), kind, src)
        val known = if (fee != null || foreignOuts != null) tags else {
            val shared = id in src.pools || id in src.joinblaket
            val keptDest = shared && !src.dests[id].isNullOrEmpty()
            tags.filter { t ->
                when (t) {
                    MovementTags.POOL, MovementTags.JB -> true
                    MovementTags.LIGHTNING -> id in src.lightning || keptDest
                    MovementTags.ARK -> id in src.ark
                    MovementTags.HOT, MovementTags.WATCH -> true   // its own index saw this transaction, or the kept destination is it
                    MovementTags.EXTERNAL -> keptDest               // the kept destination is outside the phone
                    else -> false                                   // SELF, MINING: not known from here
                }
            }
        }
        return known.joinToString("") { " · " + MovementTags.label(it) }
    }

    /**
     * 1.8.12b: money in that another wallet of this phone (HOT or WATCH) sent is told once, by the
     * wallet that sent it, not again as "received" here: every one of [txids] is a send of it.
     */
    fun fromThePhone(txids: List<String>, kind: String, src: MovementTags.Sources): Boolean =
        txids.isNotEmpty() && txids.all { id ->
            listOf(MovementTags.HOT, MovementTags.WATCH).any { w -> w != kind && (src.ownTxs[w]?.get(id) ?: 0L) < 0 }
        }

    const val KEY_ON = "watch.notify"
    private const val KEY_LIST = "watch.list."

    /** One address: its scripthash, confirmed and unconfirmed sats. */
    data class Entry(val s: String, val c: Long, val u: Long)

    fun enabled(p: Prefs) = p.get(KEY_ON) == "1"

    /** Kept after a scan of the [kind] wallet ("HOT" or "WATCH"). */
    fun remember(p: Prefs, kind: String, rows: List<AddressRow>) {
        if (!enabled(p)) return
        p.put(KEY_LIST + kind, encode(rows.map { Entry(it.scriptHash, it.confirmed, it.unconfirmed) }))
    }

    /** The same from ready entries (the JoinMarket wallet's addresses, "JAM"). */
    fun rememberEntries(p: Prefs, kind: String, entries: List<Entry>) {
        if (!enabled(p)) return
        p.put(KEY_LIST + kind, encode(entries))
    }

    fun forget(p: Prefs, kind: String) = p.put(KEY_LIST + kind, null)

    private val SATS_AMOUNT = Regex("(?<![\\d.])(\\d{1,3}(?:[ \\u00A0\\u202F]\\d{3})*) sats\\b")

    /**
     * A notification's amounts in the unit the balance shows (1.7.7): with BTC on (the sats/BTC
     * switch), every "12 345 sats" of the (already translated) text becomes "0.00012345 BTC".
     */
    fun inUnit(p: Prefs, text: String): String {
        if (p.get("ui.balance_btc") != "1") return text   // WalletModel.K_BAL_BTC
        return SATS_AMOUNT.replace(text) { m ->
            val v = m.groupValues[1].filter { it.isDigit() }.toLongOrNull() ?: return@replace m.value
            com.kilombino.kilowallet.core.wallet.formatBtc(v) + " BTC"
        }
    }

    fun encode(list: List<Entry>): String = list.joinToString(";") { "${it.s},${it.c},${it.u}" }
    fun decode(text: String?): List<Entry> = text?.split(';')?.mapNotNull { e ->
        val f = e.split(','); if (f.size != 3) null else runCatching { Entry(f[0], f[1].toLong(), f[2].toLong()) }.getOrNull()
    } ?: emptyList()

    /**
     * What changed between [old] and [now] (scripthash → confirmed, unconfirmed), in the words of
     * Android's notifications. Empty when nothing did.
     */
    fun changes(old: List<Entry>, now: Map<String, Pair<Long, Long>>,
                /** 1.8.12b: the way and where a send of [sats] went, in the movement chips' words (empty when not known). */
                way: (sats: Long) -> String = { "" },
                /** 1.8.12b: the money in was sent by another wallet of this phone (it says so itself). */
                fromThePhone: Boolean = false): List<String> {
        val oc = old.sumOf { it.c }; val ou = old.sumOf { it.u }
        val nc = old.sumOf { now[it.s]?.first ?: it.c }; val nu = old.sumOf { now[it.s]?.second ?: it.u }
        val before = oc + ou; val after = nc + nu
        return when {
            after > before && fromThePhone -> emptyList()
            after > before && nu > ou -> listOf("New incoming payment in the mempool: +${formatSats(after - before)} sats")
            after > before -> listOf("Received: +${formatSats(after - before)} sats (confirmed)")
            after < before -> listOf("Sent: −${formatSats(before - after)} sats" + way(before - after))
            nc > oc -> listOf("Confirmed: ${formatSats(nc - oc)} sats")
            else -> emptyList()
        }
    }

    /** A notification: [title] and [body] in English (translated when shown); [id] replaces an earlier one with the same id. */
    data class Notice(val body: String, val title: String = "Kilowallet", val id: String? = null)

    /**
     * 1.8.13 (Kilombino TG 20427): the moves between two wallets of this phone in one wallet's look
     * ([OwnMoves]): [changed] the transactions of the coins at the addresses that changed, [dropped]
     * what the wallet lost (0 when it did not). A move is one notice for both wallets, told once in the
     * mempool and once more when it confirms; the txids it explains are returned so the plain notice
     * of the same change stays quiet.
     */
    fun moves(p: Prefs, kind: String, changed: Map<String, Boolean>, dropped: Long): Pair<List<Notice>, Set<String>> {
        val out = ArrayList<Notice>(); val explained = HashSet<String>()
        fun tell(rec: OwnMoves.Sent, conf: Boolean) {
            val told = OwnMoves.told(p, rec.txid)
            if (told == null || (told == false && conf)) {
                out += Notice(OwnMoves.text(rec.sent, rec.fee, conf), OwnMoves.title(rec.from, rec.to) + if (conf) " ✅" else "", "ownmove.${rec.txid}")
                OwnMoves.markTold(p, rec.txid, conf)
            }
        }
        for ((txid, conf) in changed) {
            val rec = OwnMoves.sent(p, txid) ?: continue
            if (kind != rec.from && kind !in rec.to) continue
            tell(rec, conf); explained += txid
        }
        // A send with no change back (nothing of it among this wallet's coins): the noted send whose
        // amount and fee are exactly what the wallet lost.
        if (dropped > 0 && explained.isEmpty()) OwnMoves.pendingFrom(p, kind)
            .firstOrNull { it.fee != null && it.sent + it.fee == dropped }?.let { rec -> tell(rec, false); explained += rec.txid }
        return out to explained
    }

    /**
     * The background check itself (blocking): every kept address list, against the wallet's server
     * with its pinned certificate. Returns the notices to show; the kept lists are updated.
     */
    @OptIn(kotlin.time.ExperimentalTime::class)
    fun check(platform: AppPlatform): List<Notice> {
        val p = platform.prefs
        if (!enabled(p)) return emptyList()
        val host = p.get("server.host"); val port = p.get("server.port")?.toIntOrNull()
        val endpoint = if (host != null && port != null) NodeEndpoint(host, port, true) else NodeEndpoint.DEFAULT
        if (com.kilombino.kilowallet.core.chain.electrumViaTor(endpoint.host, Tor.electrum)) return emptyList()
        val out = ArrayList<Notice>()
        val client = ElectrumClient(endpoint, p.get("pin.${endpoint.host}:${endpoint.port}"), platform.transports)
        // The movement chips' records (MovementTags), read from the same settings as the app's.
        if (MovementTags.store == null) MovementTags.store = object : MovementTags.Store {
            override fun get(key: String): String? = p.get("movetags.$key")
            override fun put(key: String, value: String?) = p.put("movetags.$key", value)
        }
        val sources by lazy { runCatching { MovementTags.gather() }.getOrDefault(MovementTags.Sources()) }
        try {
            client.connect()
            for (kind in listOf("HOT", "WATCH", "JAM")) {
                val old = decode(p.get(KEY_LIST + kind)).takeIf { it.isNotEmpty() } ?: continue
                val coins = client.listUnspentMany(old.map { it.s })
                val now = old.mapIndexed { i, e ->
                    val u = coins.getOrNull(i).orEmpty()
                    e.s to (u.filter { it.height > 0 }.sumOf { it.value } to u.filter { it.height <= 0 }.sumOf { it.value })
                }.toMap()
                // The transactions behind what came in since the last look: the coins of the addresses that gained.
                val gained = old.indices.filter { i -> (now[old[i].s]?.let { it.first + it.second } ?: 0) > old[i].c + old[i].u }
                    .flatMap { i -> coins.getOrNull(i).orEmpty() }
                val newTxids = (gained.filter { it.height <= 0 }.ifEmpty { gained }).map { it.txid }.distinct()
                // 1.8.13: the coins of every address that changed (came in, or confirmed), by transaction: confirmed or not.
                val changed = old.indices.filter { i -> now[old[i].s] != (old[i].c to old[i].u) }
                    .flatMap { i -> coins.getOrNull(i).orEmpty() }
                    .groupBy { it.txid }.mapValues { (_, us) -> us.all { it.height > 0 } }
                val before = old.sumOf { it.c + it.u }; val after = now.values.sumOf { it.first + it.second }
                val (moved, explained) = if (kind == "JAM") emptyList<Notice>() to emptySet() else moves(p, kind, changed, before - after)
                out += moved
                // The plain notice, unless the move told all of this change.
                val all = (changed.keys + newTxids).toSet()
                if (explained.isEmpty() || !explained.containsAll(all.ifEmpty { explained }))
                    out += changes(old, now,
                        way = { sats -> sendWay(newTxids.firstOrNull(), sats, kind, sources) },
                        fromThePhone = fromThePhone(newTxids, kind, sources),
                    ).map { Notice(if (kind == "JAM") "JoinMarket · $it" else it) }
                p.put(KEY_LIST + kind, encode(old.map { Entry(it.s, now[it.s]!!.first, now[it.s]!!.second) }))
            }
            // The JoinMarket wallet's fidelity bonds: a warning 7 days before one unlocks, when it unlocks, when it stops counting.
            out += runCatching { JamModel.bondAlerts(p, client, kotlin.time.Clock.System.now().epochSeconds) }.getOrDefault(emptyList()).map { Notice(it) }
        } finally { runCatching { client.close() } }
        return out
    }
}
