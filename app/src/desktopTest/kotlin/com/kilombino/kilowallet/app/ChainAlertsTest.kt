package com.kilombino.kilowallet.app

import com.kilombino.kilowallet.core.chain.ElectrumClient
import com.kilombino.kilowallet.core.chain.LineTransport
import com.kilombino.kilowallet.core.chain.NodeEndpoint
import com.kilombino.kilowallet.core.chain.TransportFactory
import com.kilombino.kilowallet.core.market.MarketData
import com.kilombino.kilowallet.core.market.MarketFeed
import com.kilombino.kilowallet.core.market.RecentBlock
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Settings → Notifications (Android 1.7.9's ChainAlertsTest, and the looks at a scripted server iOS makes instead of a live connection). */
class ChainAlertsTest {
    private class MapPrefs : Prefs {
        val m = HashMap<String, String>()
        override fun get(key: String) = m[key]
        override fun put(key: String, value: String?) { if (value == null) m.remove(key) else m[key] = value }
    }

    private val above = ChainAlerts.PriceAlert("a", "USD", true, 250.0)
    private val below = ChainAlerts.PriceAlert("b", "USD", false, 200.0)

    @Test fun priceFiresOncePerCrossing() {
        assertEquals(ChainAlerts.PriceStep.NONE, ChainAlerts.priceStep(above, 249.0, fired = false))
        assertEquals(ChainAlerts.PriceStep.FIRE, ChainAlerts.priceStep(above, 250.0, fired = false))
        // Still above, or just under: nothing again.
        assertEquals(ChainAlerts.PriceStep.NONE, ChainAlerts.priceStep(above, 260.0, fired = true))
        assertEquals(ChainAlerts.PriceStep.NONE, ChainAlerts.priceStep(above, 248.0, fired = true))
        // 1% back under the line: armed again.
        assertEquals(ChainAlerts.PriceStep.REARM, ChainAlerts.priceStep(above, 247.0, fired = true))
        assertEquals(ChainAlerts.PriceStep.FIRE, ChainAlerts.priceStep(below, 199.9, fired = false))
        assertEquals(ChainAlerts.PriceStep.REARM, ChainAlerts.priceStep(below, 203.0, fired = true))
    }

    @Test fun priceAlertsFromTheFeed() {
        val p = MapPrefs()
        ChainAlerts.save(p, ChainAlerts.Config(prices = listOf(above, ChainAlerts.PriceAlert("e", "EUR", false, 300.0))))
        assertTrue(ChainAlerts.enabled(p))
        val m = MarketData(260.0, 230.0, null, 1)
        val fired = ChainAlerts.onPrice(p, m)
        assertEquals(listOf("BTC above $250.00", "BTC below €300.00"), fired.map { it.title })
        assertEquals("Now $260.00 · mempool.kilombino.com", fired[0].body)
        // The same price again: nothing.
        assertEquals(emptyList(), ChainAlerts.onPrice(p, m))
    }

    /** Bits 1900b636 (block 987,403) is the explorer's 6.03 G (difficulty_blake2b 2.5917e19 / 2^32). */
    @Test fun difficultyFromBits() {
        val d = ChainAlerts.explorerDifficulty(0x1900b636L)
        assertEquals(2.591703081967648e19 / 4294967296.0, d, 1e3)
        assertEquals("6.03 G", ChainAlerts.difficulty(d))
        assertEquals("▲16.6%", ChainAlerts.pct(16.592))
        assertEquals("▼3.0%", ChainAlerts.pct(-2.96))
    }

    @Test fun configRoundTrip() {
        val c = ChainAlerts.Config(
            prices = listOf(above, ChainAlerts.PriceAlert("c", "EUR", false, 400.5)),
            heights = listOf(990_000L),
            txs = listOf(ChainAlerts.TxWatch("ab".repeat(32), 3)),
            addresses = listOf(ChainAlerts.AddressWatch("bc1qar0srrr7xfkvy5l643lydnw9re59gtzzwf5mdq")),
            difficulty = true, everyBlock = ChainAlerts.BLOCKS_SOUND)
        val back = ChainAlerts.fromJson(Json.parseToJsonElement(ChainAlerts.toJson(c).toString()).jsonObject)
        assertEquals(c, back)
        assertTrue(back.watchesChain)
        assertEquals(7, back.count)
        assertFalse(ChainAlerts.Config(prices = listOf(above)).watchesChain)
        assertTrue(ChainAlerts.Config(prices = listOf(above)).any)
    }

    @Test fun badEntriesAreDropped() {
        val c = ChainAlerts.fromJson(Json.parseToJsonElement("""{"txs":[{"txid":"nothex","confs":1}],"heights":[0,-3,5],"everyBlock":9}""").jsonObject)
        assertTrue(c.txs.isEmpty())
        assertEquals(listOf(5L), c.heights)
        assertEquals(ChainAlerts.BLOCKS_SOUND, c.everyBlock)
    }

    @Test fun addressesAreChecked() {
        assertTrue(ChainAlerts.scriptHash("bc1qar0srrr7xfkvy5l643lydnw9re59gtzzwf5mdq") != null)
        assertEquals(null, ChainAlerts.scriptHash("bc1qnotanaddress"))
    }

    @Test fun blockNotificationText() {
        val b = RecentBlock(987403, 1203, 356842, 44.6, "XGLL_GSZB", "foul", 2.28)
        assertEquals("XGLL_GSZB · 44.6% full · FOUL 2.3% · 20 min after the previous one", ChainAlerts.blockText(b, 1203))
        assertEquals("12 min after the previous one", ChainAlerts.blockText(null, 720))
        assertEquals("1 h 05", ChainAlerts.interval(3_900))
        assertEquals("987,404", ChainAlerts.grouped(987_404))
    }

    @Test fun theFeedsBlocksAreRead() {
        val m = MarketFeed.parse("""{"xbtUsd":360,"height":987404,"recentBlocks":[{"height":987404,"weight":356842,"interval":720,
            "fullPct":44.6,"pool":"Lazarus","grade":"FOUL","sewagePct":2.28},{"height":987403,"weight":1000,"grade":"nonsense"}]}""", 0)
        assertEquals(987404L, MarketFeed.newestBlock(m))
        val b = m.recentBlocks!!
        assertEquals("Lazarus · 44.6% full · FOUL 2.3% · 12 min after the previous one", ChainAlerts.blockText(b[0], b[0].interval))
        assertEquals(null, b[1].grade)
    }

    // ---------------------------------------------------------------- one look at a scripted server

    /** Answers like an Electrum server whose tip is [tip] (a 164-byte header with [bits]); [history] per scripthash. */
    private class FakeServer(var tip: Int, var bits: Long, val history: MutableMap<String, List<Pair<String, Int>>> = HashMap()) : LineTransport {
        private val pending = ArrayDeque<String>()
        override val fingerprint: String? = "ab".repeat(32)
        fun header(time: Long): String {
            val b = ByteArray(164)
            b[3] = 0x80.toByte() // extended version: a BLAKE2b header
            for (i in 0 until 4) { b[68 + i] = ((time ushr (8 * i)) and 0xff).toByte(); b[72 + i] = ((bits ushr (8 * i)) and 0xff).toByte() }
            return b.joinToString("") { (it.toInt() and 0xff).toString(16).padStart(2, '0') }
        }
        override fun writeLine(line: String) {
            for (one in line.split('\n').filter { it.isNotBlank() }) {
                val o = Json.parseToJsonElement(one).jsonObject
                val params = o["params"]!!.jsonArray
                val result: JsonElement = when (o["method"]!!.jsonPrimitive.content) {
                    "server.version" -> JsonArray(listOf(JsonPrimitive("Fake"), JsonPrimitive("1.4")))
                    "blockchain.headers.subscribe" -> buildJsonObject { put("height", tip); put("hex", header(1_000_000L + tip * 600L)) }
                    "blockchain.block.header" -> JsonPrimitive(header(1_000_000L + params[0].jsonPrimitive.int * 600L))
                    "blockchain.scripthash.subscribe" -> history[params[0].jsonPrimitive.content]?.let { JsonPrimitive("st" + it.size) } ?: JsonNull
                    "blockchain.scripthash.get_history" -> buildJsonArray {
                        history[params[0].jsonPrimitive.content].orEmpty().forEach { (t, h) -> add(buildJsonObject { put("tx_hash", t); put("height", h) }) }
                    }
                    else -> JsonNull
                }
                pending += buildJsonObject { put("jsonrpc", "2.0"); put("id", o["id"]!!.jsonPrimitive.int); put("result", result) }.toString()
            }
        }
        override fun readLine(): String? = pending.removeFirstOrNull()
        override fun close() {}
    }

    private fun look(p: Prefs, s: FakeServer, feed: suspend (Long) -> MarketData? = { null }): List<ChainAlerts.Alert> {
        val c = ElectrumClient(NodeEndpoint("fake", 1, true), null, TransportFactory { _, _, _, _ -> s })
        c.connect()
        return kotlinx.coroutines.runBlocking { ChainAlerts.check(p, c, feed) }
    }

    @Test fun blocksHeightsAndDifficultyAtTheNextLook() {
        val p = MapPrefs()
        ChainAlerts.save(p, ChainAlerts.Config(heights = listOf(987_405L), difficulty = true, everyBlock = ChainAlerts.BLOCKS_QUIET))
        val s = FakeServer(987_403, 0x1900b636L)
        // The first look only says where counting starts.
        assertEquals(emptyList(), look(p, s))
        s.tip = 987_404
        val one = look(p, s)
        assertEquals(listOf("New block 987,404"), one.map { it.title })
        assertEquals("10 min after the previous one", one.single().body)
        assertFalse(one.single().sound)
        // Two blocks while the phone slept, the height reached, a retarget.
        s.tip = 987_406; s.bits = 0x1900a000L
        val more = look(p, s)
        assertEquals(listOf("Block 987,405 reached", "Difficulty ▲13.9%", "2 new blocks, up to 987,406"), more.map { it.title })
        assertEquals("The chain is at block 987,406.", more[0].body)
        assertEquals(ChainAlerts.NEW_BLOCK_ID, more[2].id)
        // The height is done: off the list. A second look at the same tip says nothing.
        assertEquals(emptyList(), ChainAlerts.config(p).heights)
        assertEquals(emptyList(), look(p, s))
    }

    @Test fun theFeedGivesTheBlocksDetails() {
        val p = MapPrefs()
        ChainAlerts.save(p, ChainAlerts.Config(everyBlock = ChainAlerts.BLOCKS_SOUND))
        val s = FakeServer(100, 0x1900b636L)
        look(p, s)
        s.tip = 101
        val feed: suspend (Long) -> MarketData? = { tip -> MarketData(1.0, null, null, 0, recentBlocks = listOf(RecentBlock(tip, 1203, 356842, 44.6, "Lazarus", "pristine", null))) }
        val a = look(p, s, feed).single()
        assertEquals("Lazarus · 44.6% full · PRISTINE · 20 min after the previous one", a.body)
        assertTrue(a.sound)
    }

    private val watchedAddress = "bc1qar0srrr7xfkvy5l643lydnw9re59gtzzwf5mdq"
    private val watch = ChainAlerts.Config(addresses = listOf(ChainAlerts.AddressWatch(watchedAddress)))
    private fun entry(n: Int) = n.toString(16).padStart(64, '0') to 90
    private fun FakeServer.setHistory(ids: IntRange) {
        history[ChainAlerts.scriptHash(watchedAddress)!!] = ids.map(::entry)
    }
    private fun batch(p: Prefs, s: FakeServer) = look(p, s).map { it.id.substringAfterLast('.').toInt(16) }

    @Test fun addressBurstDrainsEvenIfStatusStopsChanging() {
        val p = MapPrefs()
        ChainAlerts.save(p, watch)
        val s = FakeServer(100, 0x1900b636L)
        assertEquals(emptyList(), batch(p, s))
        s.setHistory(1..12)
        assertEquals((1..5).toList(), batch(p, s))
        val restarted = MapPrefs().also { it.m.putAll(p.m) }
        assertEquals((6..10).toList(), batch(restarted, s))
        assertEquals(listOf(11, 12), batch(restarted, s))
        assertEquals(emptyList(), batch(restarted, s))
    }

    @Test fun addressBurstKeepsNewArrivalsAndForgetsRemovedWatches() {
        val p = MapPrefs()
        val s = FakeServer(100, 0x1900b636L)
        ChainAlerts.save(p, watch)
        s.setHistory(1..4)
        assertEquals(emptyList(), batch(p, s))
        s.setHistory(1..11)
        assertEquals((5..9).toList(), batch(p, s))
        s.setHistory(1..16)
        assertEquals((10..14).toList(), batch(p, s))
        ChainAlerts.save(p, ChainAlerts.Config())
        ChainAlerts.save(p, watch)
        assertEquals(emptyList(), batch(p, s))
        s.setHistory(1..17)
        assertEquals(listOf(17), batch(p, s))
    }

    @Test fun longAddressHistoryDoesNotReplayEvictedTransactions() {
        val p = MapPrefs()
        val s = FakeServer(100, 0x1900b636L)
        ChainAlerts.save(p, watch)
        s.setHistory(1..620)
        assertEquals(emptyList(), batch(p, s))
        s.setHistory(1..627)
        assertEquals((621..625).toList(), batch(p, s))
        assertEquals(listOf(626, 627), batch(p, s))
        assertEquals(emptyList(), batch(p, s))
    }

    @Test fun repeatedHistoryRowsCountOnlyOnce() {
        val p = MapPrefs()
        val s = FakeServer(100, 0x1900b636L)
        ChainAlerts.save(p, watch)
        assertEquals(emptyList(), batch(p, s))
        s.history[ChainAlerts.scriptHash(watchedAddress)!!] = listOf(entry(1), entry(1), entry(2))
        assertEquals(listOf(1, 2), batch(p, s))
        assertEquals(emptyList(), batch(p, s))
    }

    @Test fun anAddressNotifiesOnlyWhatIsNew() {
        val p = MapPrefs()
        val addr = "bc1qar0srrr7xfkvy5l643lydnw9re59gtzzwf5mdq"
        val sh = ChainAlerts.scriptHash(addr)!!
        ChainAlerts.save(p, ChainAlerts.Config(addresses = listOf(ChainAlerts.AddressWatch(addr))))
        val s = FakeServer(100, 0x1900b636L, mutableMapOf(sh to listOf("aa".repeat(32) to 90)))
        // What it already had is not news.
        assertEquals(emptyList(), look(p, s))
        s.history[sh] = listOf("aa".repeat(32) to 90, "bb".repeat(32) to 0)
        val a = look(p, s).single()
        // The server didn't give the transaction: no amount, still said.
        assertEquals("Address activity · bc1qar0srr…wf5mdq", a.title)
        assertEquals("New transaction · 0 conf", a.body)
        assertEquals(emptyList(), look(p, s))
    }

    /** As saved before 1.8.2: no order marker, the address's ids in HashSet order ([ids], shuffled here). */
    private fun makeLegacy(p: MapPrefs, ids: List<Int>) {
        val o = Json.parseToJsonElement(p.m["alerts.state"]!!).jsonObject.toMutableMap()
        o.remove("addrOrdered"); o.remove("addrUnordered"); o.remove("addrMore")
        o["addrTxids"] = buildJsonObject {
            put(watchedAddress, buildJsonArray { ids.shuffled(kotlin.random.Random(7)).forEach { add(JsonPrimitive(entry(it).first)) } })
        }
        p.m["alerts.state"] = JsonObject(o).toString()
    }

    @Test fun aPartialLegacyCacheIsPutInOrderAndLosesNothing() {
        val p = MapPrefs()
        val s = FakeServer(100, 0x1900b636L)
        ChainAlerts.save(p, watch)
        s.setHistory(1..10)
        assertEquals(emptyList(), batch(p, s))
        makeLegacy(p, (1..10).toList())
        s.setHistory(1..13)
        assertEquals(listOf(11, 12, 13), batch(p, s))
        assertEquals(emptyList(), batch(p, s))
    }

    @Test fun aFullLegacyCacheStartsAgainSilentlyInsteadOfReplayingOldOnes() {
        val p = MapPrefs()
        val s = FakeServer(100, 0x1900b636L)
        ChainAlerts.save(p, watch)
        s.setHistory(1..620)
        assertEquals(emptyList(), batch(p, s))
        // Any 500 of the 620, as a HashSet's takeLast(500) kept them.
        makeLegacy(p, (1..620).shuffled(kotlin.random.Random(3)).take(500))
        s.setHistory(1..622)
        assertEquals(emptyList(), batch(p, s))
        s.setHistory(1..623)
        assertEquals(listOf(623), batch(p, s))
        assertEquals(emptyList(), batch(p, s))
    }
}
