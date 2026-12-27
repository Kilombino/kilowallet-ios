package com.kilombino.kilowallet.app

import com.kilombino.kilowallet.core.chain.ElectrumClient
import com.kilombino.kilowallet.core.crypto.Address
import com.kilombino.kilowallet.core.crypto.BlockHeader
import com.kilombino.kilowallet.core.crypto.TxParse
import com.kilombino.kilowallet.core.market.Fiat
import com.kilombino.kilowallet.core.market.MarketData
import com.kilombino.kilowallet.core.market.MarketFeed
import com.kilombino.kilowallet.core.market.RecentBlock
import com.kilombino.kilowallet.core.wallet.formatSats
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import kotlin.math.abs
import kotlin.math.pow
import kotlin.math.roundToLong

/**
 * The alerts of Settings → Notifications (Android 1.7.9's `data/ChainAlerts.kt`): price above or
 * below a line, a block height reached, a transaction confirmed, any address paying or being paid,
 * a difficulty change and, if wanted, every block. All of it from the same Electrum server the
 * wallet reads BTC from (plus the price feed for prices); nothing is registered anywhere, no push
 * server knows the phone.
 *
 * On iPhone there is no connection kept open in the background: [check] runs in iOS's background
 * refresh (when iOS decides, often every 15–30 minutes or more) and every minute while the app is
 * open. It compares what the server says now with what was seen last time, so it can run as often
 * as wanted: repeat checks only drain outstanding address batches.
 *
 * Unlike Android, no price in Poolsats (that word never reaches the iOS app).
 */
object ChainAlerts {

    // ---------------------------------------------------------------- what the user asked for

    /** [unit]: "USD" or a [Fiat] code. [above]: fires when the price rises past [value]. */
    data class PriceAlert(val id: String, val unit: String, val above: Boolean, val value: Double)

    /** [confs]: confirmations to wait for (1 = mined). */
    data class TxWatch(val txid: String, val confs: Int, val label: String = "")

    data class AddressWatch(val address: String, val label: String = "")

    data class Config(
        val prices: List<PriceAlert> = emptyList(),
        val heights: List<Long> = emptyList(),
        val txs: List<TxWatch> = emptyList(),
        val addresses: List<AddressWatch> = emptyList(),
        val difficulty: Boolean = false,
        /** [BLOCKS_OFF], [BLOCKS_QUIET] (a notification, no sound) or [BLOCKS_SOUND]. */
        val everyBlock: Int = BLOCKS_OFF,
    ) {
        /** Anything that needs the chain (all but prices). */
        val watchesChain: Boolean get() = heights.isNotEmpty() || txs.isNotEmpty() || addresses.isNotEmpty() || difficulty || everyBlock != BLOCKS_OFF
        val any: Boolean get() = watchesChain || prices.isNotEmpty()
        /** How many alerts are set (the settings row says it). */
        val count: Int get() = prices.size + heights.size + txs.size + addresses.size + (if (difficulty) 1 else 0) +
            (if (everyBlock != BLOCKS_OFF) 1 else 0)
    }

    const val BLOCKS_OFF = 0
    const val BLOCKS_QUIET = 1
    const val BLOCKS_SOUND = 2

    private const val KEY_CONFIG = "alerts.config"
    private const val KEY_STATE = "alerts.state"
    /** "1" while any alert is set: iOS's background refresh is then asked for (BalanceWatch.swift reads it). */
    const val KEY_ON = "alerts.on"
    private const val KEY_TXSH = "alerts.txsh."

    /** A notification to show: [id] stays the same for the same event, so showing it again replaces it. */
    data class Alert(val id: String, val title: String, val body: String, val sound: Boolean = true)

    fun config(p: Prefs): Config = runCatching { fromJson(Json.parseToJsonElement(p.get(KEY_CONFIG) ?: "{}").jsonObject) }
        .getOrDefault(Config())

    fun enabled(p: Prefs): Boolean = p.get(KEY_ON) == "1"

    fun save(p: Prefs, c: Config) {
        p.put(KEY_CONFIG, toJson(c).toString())
        p.put(KEY_ON, if (c.any) "1" else null)
        // What changed starts from now: a new address or transaction is first looked at
        // without notifying what it already had.
        val st = state(p)
        val addrs = c.addresses.map { it.address }.toSet()
        st.addrStatus.keys.retainAll(addrs)
        st.addrTxids.keys.retainAll(addrs)
        st.addrMore.retainAll(addrs)
        st.addrUnordered.retainAll(addrs)
        st.txDone.retainAll(c.txs.map { it.txid }.toSet())
        st.priceFired.retainAll(c.prices.map { it.id }.toSet())
        saveState(p, st)
    }

    internal fun toJson(c: Config): JsonObject = buildJsonObject {
        put("prices", buildJsonArray { c.prices.forEach { a -> add(buildJsonObject { put("id", a.id); put("unit", a.unit); put("above", a.above); put("value", a.value) }) } })
        put("heights", buildJsonArray { c.heights.forEach { add(JsonPrimitive(it)) } })
        put("txs", buildJsonArray { c.txs.forEach { t -> add(buildJsonObject { put("txid", t.txid); put("confs", t.confs); put("label", t.label) }) } })
        put("addresses", buildJsonArray { c.addresses.forEach { a -> add(buildJsonObject { put("address", a.address); put("label", a.label) }) } })
        put("difficulty", c.difficulty)
        put("everyBlock", c.everyBlock)
    }

    private fun JsonObject.str(k: String): String? = (this[k] as? JsonPrimitive)?.takeIf { it !is JsonNull }?.contentOrNull
    private fun JsonObject.objs(k: String): List<JsonObject> = (this[k] as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }

    internal fun fromJson(o: JsonObject): Config = Config(
        prices = o.objs("prices").mapNotNull { a ->
            val v = (a["value"] as? JsonPrimitive)?.doubleOrNull
            if (v == null || v.isNaN() || v <= 0) null
            else PriceAlert(a.str("id")?.ifEmpty { null } ?: "p$v", a.str("unit") ?: "USD",
                (a["above"] as? JsonPrimitive)?.booleanOrNull ?: true, v)
        },
        heights = (o["heights"] as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.longOrNull }.filter { it > 0 },
        txs = o.objs("txs").mapNotNull { t ->
            t.str("txid")?.lowercase()?.takeIf { isTxid(it) }?.let {
                TxWatch(it, ((t["confs"] as? JsonPrimitive)?.intOrNull ?: 1).coerceIn(1, 100), t.str("label") ?: "")
            }
        },
        addresses = o.objs("addresses").mapNotNull { a -> a.str("address")?.trim()?.takeIf { it.isNotEmpty() }?.let { AddressWatch(it, a.str("label") ?: "") } },
        difficulty = (o["difficulty"] as? JsonPrimitive)?.booleanOrNull ?: false,
        everyBlock = ((o["everyBlock"] as? JsonPrimitive)?.intOrNull ?: BLOCKS_OFF).coerceIn(BLOCKS_OFF, BLOCKS_SOUND),
    )

    fun isTxid(s: String): Boolean = s.length == 64 && s.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }

    /** The scripthash Electrum knows [address] by, or null when it is not a valid address. */
    fun scriptHash(address: String): String? =
        runCatching { Address.electrumScriptHash(Address.decodeToScriptPubKey(address)) }.getOrNull()

    // ---------------------------------------------------------------- what was seen last time

    private const val ADDRESS_WINDOW = 500
    private const val ADDRESS_BATCH = 5

    internal class State(
        var lastHeight: Long = 0,
        var lastBits: Long = 0,
        val addrStatus: MutableMap<String, String?> = HashMap(),
        val addrTxids: MutableMap<String, MutableSet<String>> = HashMap(),
        val addrMore: MutableSet<String> = HashSet(),
        /**
         * Addresses whose seen ids were saved before 1.8.2, from a HashSet: in no useful order.
         * The first time each one's history is read they are put in history order, or, when the
         * saved window was full (it may have kept any 500), the address starts again silently.
         */
        val addrUnordered: MutableSet<String> = HashSet(),
        val txDone: MutableSet<String> = HashSet(),
        /** Price alerts that fired and wait for the price to come back across before firing again. */
        val priceFired: MutableSet<String> = HashSet(),
    )

    private fun state(p: Prefs): State = runCatching {
        val o = Json.parseToJsonElement(p.get(KEY_STATE) ?: "{}").jsonObject
        val st = State((o["lastHeight"] as? JsonPrimitive)?.longOrNull ?: 0, (o["lastBits"] as? JsonPrimitive)?.longOrNull ?: 0)
        (o["addrStatus"] as? JsonObject)?.forEach { (k, v) -> st.addrStatus[k] = (v as? JsonPrimitive)?.takeIf { it !is JsonNull }?.contentOrNull }
        (o["addrTxids"] as? JsonObject)?.forEach { (k, v) -> st.addrTxids[k] = v.jsonArray.map { it.jsonPrimitive.content }.toMutableSet() }
        (o["addrMore"] as? JsonArray)?.forEach { st.addrMore += it.jsonPrimitive.content }
        if (o["addrOrdered"] == null) st.addrUnordered += st.addrTxids.keys
        else (o["addrUnordered"] as? JsonArray)?.forEach { st.addrUnordered += it.jsonPrimitive.content }
        (o["txDone"] as? JsonArray)?.forEach { st.txDone += it.jsonPrimitive.content }
        (o["priceFired"] as? JsonArray)?.forEach { st.priceFired += it.jsonPrimitive.content }
        st
    }.getOrDefault(State())

    private fun saveState(p: Prefs, st: State) {
        p.put(KEY_STATE, buildJsonObject {
            put("lastHeight", st.lastHeight); put("lastBits", st.lastBits)
            put("addrStatus", buildJsonObject { st.addrStatus.forEach { (k, v) -> put(k, v?.let { JsonPrimitive(it) } ?: JsonNull) } })
            put("addrTxids", buildJsonObject { st.addrTxids.forEach { (k, v) -> put(k, buildJsonArray { v.toList().takeLast(ADDRESS_WINDOW).forEach { add(JsonPrimitive(it)) } }) } })
            put("addrMore", buildJsonArray { st.addrMore.forEach { add(JsonPrimitive(it)) } })
            put("addrOrdered", true)
            put("addrUnordered", buildJsonArray { st.addrUnordered.forEach { add(JsonPrimitive(it)) } })
            put("txDone", buildJsonArray { st.txDone.forEach { add(JsonPrimitive(it)) } })
            put("priceFired", buildJsonArray { st.priceFired.forEach { add(JsonPrimitive(it)) } })
        }.toString())
    }

    // ---------------------------------------------------------------- prices

    /** Each fresh answer of the price feed: alerts whose line the price crossed, once per crossing. */
    fun onPrice(p: Prefs, m: MarketData): List<Alert> {
        val c = config(p)
        if (c.prices.isEmpty()) return emptyList()
        val st = state(p)
        val out = ArrayList<Alert>()
        var changed = false
        for (a in c.prices) {
            val now = m.xbtIn(a.unit) ?: continue
            when (priceStep(a, now, a.id in st.priceFired)) {
                PriceStep.FIRE -> { st.priceFired += a.id; changed = true; out += priceAlert(a, now) }
                PriceStep.REARM -> { st.priceFired -= a.id; changed = true }
                PriceStep.NONE -> Unit
            }
        }
        if (changed) saveState(p, st)
        return out
    }

    enum class PriceStep { NONE, FIRE, REARM }

    /**
     * An alert fires when the price is past its line and it had not fired yet; once fired, it
     * fires again only after the price came back 1% across the line (so a price hovering at the
     * line doesn't ring every refresh).
     */
    fun priceStep(a: PriceAlert, now: Double, fired: Boolean): PriceStep {
        val past = if (a.above) now >= a.value else now <= a.value
        if (!fired) return if (past) PriceStep.FIRE else PriceStep.NONE
        val back = if (a.above) now < a.value * 0.99 else now > a.value * 1.01
        return if (back) PriceStep.REARM else PriceStep.NONE
    }

    // ---------------------------------------------------------------- the chain

    /**
     * One look with [client] (connected to the BTC server): new blocks, block heights, the
     * difficulty, transactions and addresses. [feed] fetches the price feed's answer for the new tip
     * (its blocks' pool, fullness and grade), or null when prices are off or it didn't answer;
     * [waitForFeed] lets the every-block notification wait once (22 s) for a feed a block behind.
     * The client's calls block: never on the main thread.
     */
    suspend fun check(p: Prefs, client: ElectrumClient, feed: suspend (Long) -> MarketData?, waitForFeed: Boolean = false): List<Alert> {
        val c = config(p)
        if (!c.watchesChain) return emptyList()
        val st = state(p)
        val tipHex = runCatching { client.tipHeaderHex() }.getOrNull()?.takeIf { it.isNotEmpty() }
        val tip = client.blockHeight().toLong()
        val tipBits = tipHex?.let { runCatching { BlockHeader.parse(it).bits }.getOrNull() } ?: 0L
        val out = ArrayList<Alert>()
        val last = st.lastHeight
        if (last == 0L || tip < last - 6) {
            // First look (or the server is on another chain's height): this is where counting starts.
            st.lastHeight = tip; if (tipBits != 0L) st.lastBits = tipBits
        } else if (tip > last) {
            out += newBlocks(p, c, st, client, last, tip, tipHex, feed, waitForFeed)
            st.lastHeight = tip
            if (tipBits != 0L) st.lastBits = tipBits
        }
        saveState(p, st)
        if (c.txs.isNotEmpty()) runCatching { out += checkTxs(p, client, tip) }
        if (c.addresses.isNotEmpty()) runCatching { out += checkAddresses(p, c, client) }
        return out
    }

    private suspend fun newBlocks(p: Prefs, c: Config, st: State, client: ElectrumClient, last: Long, tip: Long, tipHex: String?,
                                  feed: suspend (Long) -> MarketData?, waitForFeed: Boolean): List<Alert> {
        val out = ArrayList<Alert>()
        // Block heights reached.
        val reached = c.heights.filter { it in (last + 1)..tip }
        if (reached.isNotEmpty()) {
            reached.forEach { h -> out += heightReached(h, tip) }
            save(p, config(p).let { cc -> cc.copy(heights = cc.heights - reached.toSet()) })
        }

        // Difficulty: the bits of the new tip against the last ones seen.
        val newBits = tipHex?.let { runCatching { BlockHeader.parse(it).bits }.getOrNull() }
        if (c.difficulty && newBits != null && st.lastBits != 0L && newBits != st.lastBits) {
            val old = explorerDifficulty(st.lastBits); val now = explorerDifficulty(newBits)
            if (old > 0) out += difficultyChanged(old, now, (now / old - 1) * 100, tip)
        }

        // Every block: its pool, how full it is and its grade, from the price feed when it has it.
        if (c.everyBlock != BLOCKS_OFF) {
            var m = try { feed(tip) } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (t: Throwable) { null }
            // The feed learns of a block a few seconds after the Electrum server: with the app open,
            // the notification waits once for its details.
            if (waitForFeed && m?.recentBlocks != null && MarketFeed.newestBlock(m) < tip) {
                kotlinx.coroutines.delay(22_000)
                m = (try { feed(tip) } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (t: Throwable) { null }) ?: m
            }
            val b = m?.recentBlocks?.firstOrNull { it.height == tip }
            val interval = b?.interval ?: runCatching {
                val prev = BlockHeader.parse(client.blockHeader((tip - 1).toInt()))
                tipHex?.let { headerTime(BlockHeader.parse(it).raw) - headerTime(prev.raw) }
            }.getOrNull()
            out += newBlock(tip, (tip - last).toInt(), blockText(b, interval), sound = c.everyBlock == BLOCKS_SOUND)
        }
        return out
    }

    private fun headerTime(raw: ByteArray): Long = (0 until 4).fold(0L) { a, i -> a or ((raw[68 + i].toLong() and 0xff) shl (8 * i)) }

    /** What is known of a block, for its notification: pool, how full, grade, time after the previous one. */
    fun blockText(b: RecentBlock?, interval: Long?): String {
        val parts = mutableListOf<String>()
        b?.pool?.let { parts += it }
        b?.let { parts += "${dec(it.fullPct, 1)}% full" }
        b?.grade?.let { g -> parts += gradeText(g, b.sewagePct) }
        interval?.let { parts += "${interval(it)} after the previous one" }
        return parts.joinToString(" · ")
    }

    /**
     * Difficulty on the explorer's scale (the node's difficulty_blake2b / 2^32, ~6 G), from a
     * header's compact target: 2^224 / target, with target = mantissa · 256^(exponent − 3).
     */
    fun explorerDifficulty(bits: Long): Double {
        val exp = ((bits ushr 24) and 0xff).toInt()
        val mant = (bits and 0x007fffff).toDouble()
        if (mant <= 0.0 || (bits and 0x00800000L) != 0L) return 0.0
        return 2.0.pow(224 - 8 * (exp - 3)) / mant
    }

    private fun checkTxs(p: Prefs, client: ElectrumClient, tip: Long): List<Alert> {
        val c = config(p)
        val st = state(p)
        val out = ArrayList<Alert>()
        var changed = false
        for (w in c.txs) {
            if (w.txid in st.txDone) continue
            val height = runCatching { txHeight(p, client, w.txid) }.getOrNull() ?: continue
            if (height <= 0) continue
            val confs = tip - height + 1
            if (confs >= w.confs) {
                out += txConfirmed(w, confs.toInt(), height.toLong())
                st.txDone += w.txid; changed = true
            }
        }
        if (changed) {
            saveState(p, st)
            // Done: off the list, so the screen shows what is still waited for.
            save(p, config(p).let { cc -> cc.copy(txs = cc.txs.filter { it.txid !in st.txDone }) })
        }
        return out
    }

    /**
     * The block a transaction is in (0 while in the mempool, null if the server doesn't know it).
     * Electrum can't be asked where a txid is: its first output's script is looked up and the txid
     * found in that script's history. The script is kept, so the transaction is fetched once.
     */
    private fun txHeight(p: Prefs, client: ElectrumClient, txid: String): Int? {
        val key = KEY_TXSH + txid
        val sh = p.get(key) ?: run {
            val tx = TxParse.parse(client.transaction(txid))
            val script = tx.outputs.firstOrNull()?.scriptPubKey ?: return null
            Address.electrumScriptHash(script).also { p.put(key, it) }
        }
        return client.history(sh).firstOrNull { it.txid.equals(txid, ignoreCase = true) }?.height
    }

    private fun checkAddresses(p: Prefs, c: Config, client: ElectrumClient): List<Alert> {
        val st = state(p)
        val watched = c.addresses.mapNotNull { a -> scriptHash(a.address)?.let { a to it } }
        if (watched.isEmpty()) return emptyList()
        val out = ArrayList<Alert>()
        // One round trip for all of them.
        val statuses = client.statuses(watched.map { it.second })
        var changed = false
        for ((i, pair) in watched.withIndex()) {
            val (a, sh) = pair
            val status = statuses.getOrNull(i)
            val known = st.addrStatus.containsKey(a.address)
            if (known && a.address !in st.addrMore && st.addrStatus[a.address] == status) continue
            val history = runCatching { client.history(sh) }.getOrNull() ?: continue
            // Keep the silent baseline and subsequent batches in history order, not HashSet order.
            val seen = st.addrTxids.getOrPut(a.address) { LinkedHashSet() }
            val rows = history.distinctBy { it.txid }
            // Saved before 1.8.2 (unordered): a full window may have kept any 500 ids, so what is
            // missing from it can't be told new; start again silently. A partial one held every
            // id seen, so it is only put in history order.
            var restart = false
            if (a.address in st.addrUnordered) {
                if (seen.size >= ADDRESS_WINDOW) restart = true
                else {
                    val ordered = rows.map { it.txid }.filter { it in seen }
                    val gone = seen.filter { it !in ordered }
                    seen.clear(); seen += gone; seen += ordered
                }
                st.addrUnordered -= a.address
            }
            if (!known || restart) {
                seen.clear()
                rows.takeLast(ADDRESS_WINDOW).forEach { seen += it.txid }
                st.addrMore -= a.address
            } else {
                // In a full window, earlier entries before the first retained transaction
                // have aged out. Do not replay them whenever the status changes.
                val start = if (seen.size < ADDRESS_WINDOW) 0 else
                    rows.indexOfFirst { it.txid in seen }.coerceAtLeast(0)
                val next = rows.asSequence().drop(start).filter { it.txid !in seen }
                    .take(ADDRESS_BATCH + 1).toList()
                for (h in next.take(ADDRESS_BATCH)) {
                    val delta = runCatching { amountFor(client, h.txid, Address.decodeToScriptPubKey(a.address)) }.getOrNull()
                    out += addressMoved(a, h.txid, delta, h.height > 0)
                    seen += h.txid
                }
                // Re-read even with unchanged status; never mark the overflow as delivered.
                if (next.size > ADDRESS_BATCH) st.addrMore += a.address else st.addrMore -= a.address
            }
            st.addrStatus[a.address] = status
            changed = true
        }
        if (changed) saveState(p, st)
        return out
    }

    /** What [txid] did to [script]: received minus spent, in sats (inputs looked up one by one, at most 25). */
    private fun amountFor(client: ElectrumClient, txid: String, script: ByteArray): Long? =
        addressDelta(TxParse.parse(client.transaction(txid)), script) { TxParse.parse(client.transaction(it)) }

    internal fun addressDelta(tx: TxParse.Tx, script: ByteArray, previous: (String) -> TxParse.Tx): Long? {
        // A partial sum can turn a debit into an apparent credit. The caller already
        // displays neutral "Address activity" when the amount cannot be resolved.
        if (tx.inputs.size > 25) return null
        val received = tx.outputs.filter { it.scriptPubKey.contentEquals(script) }.sumOf { it.value }
        var spent = 0L
        for (inp in tx.inputs) {
            if (inp.txid == "0".repeat(64) && inp.vout == -1 && tx.inputs.size == 1) continue
            val prev = runCatching { previous(inp.txid) }.getOrNull() ?: return null
            val o = prev.outputs.getOrNull(inp.vout) ?: return null
            if (o.scriptPubKey.contentEquals(script)) spent += o.value
        }
        return received - spent
    }

    // ---------------------------------------------------------------- iOS's background refresh

    /**
     * One background look (BGAppRefreshTask, when iOS decides): the price feed for the price alerts,
     * then the BTC server for the rest, as the app's settings say. [get] is an HTTPS GET (the body of
     * a 200 answer, or null). Not the chain when the server is reached through Tor (an onion, or
     * "Connect to the server through Tor"): Tor doesn't come up in a background refresh's half
     * minute, and nothing goes without it; those alerts then wait for the app to be opened.
     */
    suspend fun inBackground(p: Prefs, transports: com.kilombino.kilowallet.core.chain.TransportFactory,
                             nowMs: Long, get: suspend (String) -> String?): List<Alert> {
        if (!enabled(p)) return emptyList()
        val c = config(p)
        val pricesOn = p.get("fiat") != Fiat.OFF   // WalletModel.K_FIAT
        val out = ArrayList<Alert>()
        suspend fun fetch(url: String): MarketData? {
            val body = get(url) ?: return null
            val m = runCatching { MarketFeed.parse(body, nowMs) }.getOrNull()?.takeIf { it.xbtUsd != null } ?: return null
            p.put("market.json", body); p.put("market.fetched", nowMs.toString())   // WalletModel.K_MARKET, K_MARKET_AT
            return m
        }
        if (pricesOn && c.prices.isNotEmpty()) fetch(MarketFeed.API)?.let { out += onPrice(p, it) }
        if (!c.watchesChain) return out
        val host = p.get("server.host"); val port = p.get("server.port")?.toIntOrNull()
        val endpoint = if (host != null && port != null) com.kilombino.kilowallet.core.chain.NodeEndpoint(host, port, true)
            else com.kilombino.kilowallet.core.chain.NodeEndpoint.DEFAULT
        if (com.kilombino.kilowallet.core.chain.isOnionHost(endpoint.host) || p.get("tor.electrum") == "1") return out
        val client = ElectrumClient(endpoint, p.get("pin.${endpoint.host}:${endpoint.port}"), transports)
        try {
            client.connect()
            out += check(p, client, feed = { tip -> if (pricesOn) fetch(MarketFeed.API + "?tip=$tip") else null })
        } finally { runCatching { client.close() } }
        return out
    }

    // ---------------------------------------------------------------- the notifications (Android's Notifier)

    /** One notification for blocks, replaced by the next: a day of blocks doesn't pile up 144 of them. */
    const val NEW_BLOCK_ID = "kw.block"

    fun priceAlert(a: PriceAlert, now: Double) = Alert("kw.price." + a.id,
        if (a.above) "BTC above ${Fiat.format(a.value, a.unit)}" else "BTC below ${Fiat.format(a.value, a.unit)}",
        "Now ${Fiat.format(now, a.unit)} · ${MarketFeed.SOURCE}")

    fun heightReached(height: Long, tip: Long) = Alert("kw.height.$height", "Block ${grouped(height)} reached",
        if (tip > height) "The chain is at block ${grouped(tip)}." else "It was just mined.")

    fun difficultyChanged(old: Double, now: Double, pct: Double, height: Long) = Alert("kw.difficulty.$height",
        "Difficulty ${pct(pct)}", "${difficulty(old)} → ${difficulty(now)} at block ${grouped(height)}")

    /** [count] blocks since the last one notified (more than one after the phone slept). */
    fun newBlock(height: Long, count: Int, details: String, sound: Boolean, test: Boolean = false): Alert {
        val title = (if (test) "Test · " else "") +
            (if (count > 1) "$count new blocks, up to ${grouped(height)}" else "New block ${grouped(height)}")
        return Alert(NEW_BLOCK_ID, title, details.ifEmpty { "Bitcoin" }, sound)
    }

    fun txConfirmed(w: TxWatch, confs: Int, height: Long) = Alert("kw.txconf." + w.txid,
        if (confs == 1) "Transaction confirmed" else "Transaction confirmed $confs times",
        (if (w.label.isNotBlank()) w.label + " · " else "") + w.txid.take(8) + "…" + w.txid.takeLast(8) + " · block ${grouped(height)}")

    /** [delta]: what the transaction did to the address (null when it could not be worked out). */
    fun addressMoved(a: AddressWatch, txid: String, delta: Long?, confirmed: Boolean): Alert {
        val who = a.label.ifBlank { a.address.take(10) + "…" + a.address.takeLast(6) }
        val title = when {
            delta == null -> "Address activity · $who"
            delta >= 0 -> "Address received · $who"
            else -> "Address sent · $who"
        }
        val amount = when {
            delta == null -> "New transaction"
            delta >= 0 -> "+${formatSats(delta)} sats"
            else -> "−${formatSats(-delta)} sats"
        }
        return Alert("kw.addr." + a.address + "." + txid, title, amount + " · " + (if (confirmed) "confirmed" else "0 conf"))
    }

    /** A sample of what these alerts look like, from the settings screen. */
    fun test(p: Prefs): Alert = newBlock(987_404, 1, "Lazarus · 44.6% full · FOUL 2.3% · 12 min after the previous one",
        sound = config(p).everyBlock == BLOCKS_SOUND, test = true)

    // ---------------------------------------------------------------- formatting (Android's WidgetFormat, the parts used here)

    /** 987404 -> 987,404 (Android's thousands grouping in Locale.US). */
    fun grouped(n: Long): String {
        val d = abs(n).toString()
        val sb = StringBuilder()
        for ((i, ch) in d.withIndex()) { if (i > 0 && (d.length - i) % 3 == 0) sb.append(','); sb.append(ch) }
        return (if (n < 0) "-" else "") + sb
    }

    /** [x] with [places] decimals, rounded half up, a dot as separator (Android's format in Locale.US). */
    fun dec(x: Double, places: Int): String {
        val f = 10.0.pow(places)
        val r = (abs(x) * f).roundToLong()
        val whole = r / f.toLong()
        val frac = (r % f.toLong()).toString().padStart(places, '0')
        return (if (x < 0 && r != 0L) "-" else "") + whole + (if (places > 0) ".$frac" else "")
    }

    private val SI = listOf(1e18 to "E", 1e15 to "P", 1e12 to "T", 1e9 to "G", 1e6 to "M", 1e3 to "k")

    /** A difficulty with a metric prefix: 5086468190 -> 5.09 G. */
    fun difficulty(d: Double): String {
        val (f, u) = SI.firstOrNull { d >= it.first } ?: (1.0 to "")
        val x = d / f
        val num = when { x >= 100 -> dec(x, 0); x >= 10 -> dec(x, 1); else -> dec(x, 2) }
        return if (u.isEmpty()) num else "$num $u"
    }

    /** A change in percent with an arrow, one decimal: 16.592 -> ▲16.6%. */
    fun pct(p: Double): String = (if (p >= 0) "▲" else "▼") + dec(abs(p), 1) + "%"

    /** The grade in capitals and the block's sewage share (FOUL 1.6%); pristine alone. */
    fun gradeText(grade: String, sewagePct: Double?): String {
        val g = grade.uppercase()
        if (grade == "pristine" || sewagePct == null) return g
        return g + " " + (if (sewagePct < 0.1 && sewagePct > 0) "<0.1%" else dec(sewagePct, 1) + "%")
    }

    /** Time between two blocks: 45 s, 12 min, 1 h 05, 2 d 3 h; a dash when negative (clock skew). */
    fun interval(s: Long): String = when {
        s < 0 -> "–"
        s < 60 -> "$s s"
        s < 3600 -> "${s / 60} min"
        s < 86_400 -> "${s / 3600} h ${((s % 3600) / 60).toString().padStart(2, '0')}"
        else -> "${s / 86_400} d ${(s % 86_400) / 3600} h"
    }

}
