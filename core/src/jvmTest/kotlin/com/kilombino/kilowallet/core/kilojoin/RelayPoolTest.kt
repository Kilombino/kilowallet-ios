package com.kilombino.kilowallet.core.kilojoin

import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Kilojoin over several relays (Android's RelayPoolTest): [RelayPool], [KjRelays] and a pool's announced relays. */
class RelayPoolTest {
    /** Each address to its own in-memory relay; any other address can't be reached. */
    private class Router(val relays: Map<String, TestRelay>) : WebSocketFactory {
        override fun open(url: String, listener: WebSocketListener): WebSocket =
            (relays[url] ?: error("no route to $url")).open(url, listener)
    }

    private val saved = Protocol.RELAY to Protocol.RELAYS
    @AfterTest fun restore() { Protocol.RELAY = saved.first; Protocol.RELAYS = saved.second }

    private val p = "ab".repeat(32)
    private fun msg(text: String) = NostrEvent.sign(NostrEvent.newSecret(), Protocol.KIND_MSG, listOf(listOf("p", p)), text)
    private val f = listOf(filter(listOf(Protocol.KIND_MSG), p = p))
    private suspend fun waitFor(ms: Long = 5_000, cond: () -> Boolean): Boolean {
        val until = System.currentTimeMillis() + ms
        while (System.currentTimeMillis() < until) { if (cond()) return true; delay(20) }
        return cond()
    }

    @Test fun publishesOnEveryRelayAndHandsOnEachEventOnce() = runBlocking {
        val a = TestRelay(); val b = TestRelay(); val net = Router(mapOf("ws://127.0.0.1:1" to a, "ws://127.0.0.1:2" to b))
        val got = CopyOnWriteArrayList<String>()
        val reader = RelayPool(listOf("ws://127.0.0.1:1", "ws://127.0.0.1:2"), net, { _, ev -> got += ev.id }); reader.connect(); reader.subscribe("s", f)
        val writer = RelayPool(listOf("ws://127.0.0.1:1", "ws://127.0.0.1:2"), net, { _, _ -> }); writer.connect()
        val ev = msg("hello")
        assertTrue(writer.publish(ev).first)
        assertTrue(waitFor { a.stored.size == 1 && b.stored.size == 1 && got.isNotEmpty() })
        delay(200)
        assertEquals(listOf(ev.id), got.toList())
        reader.close(); writer.close()
    }

    @Test fun twoWalletsThatShareOnlyOneRelayHearEachOther() = runBlocking {
        val a = TestRelay(); val shared = TestRelay(); val c = TestRelay()
        val net = Router(mapOf("ws://127.0.0.1:1" to a, "ws://127.0.0.1:3" to shared, "ws://127.0.0.1:4" to c))
        val got = CopyOnWriteArrayList<String>()
        val reader = RelayPool(listOf("ws://127.0.0.1:4", "ws://127.0.0.1:3"), net, { _, ev -> got += ev.id }); reader.connect(); reader.subscribe("s", f)
        val writer = RelayPool(listOf("ws://127.0.0.1:1", "ws://127.0.0.1:3"), net, { _, _ -> }); writer.connect()
        val ev = msg("through the shared one")
        assertTrue(writer.publish(ev).first)
        assertTrue(waitFor { got.contains(ev.id) })
        reader.close(); writer.close()
    }

    @Test fun aRelayThatIsDownDoesNotStopTheOthers() = runBlocking {
        val a = TestRelay(); val net = Router(mapOf("ws://127.0.0.1:1" to a))
        val r = RelayPool(listOf("ws://127.0.0.1:9", "ws://127.0.0.1:1"), net, { _, _ -> }); r.connect()
        assertTrue(r.connected); assertEquals(listOf("ws://127.0.0.1:1"), r.live)
        assertTrue(r.publish(msg("x")).first)
        r.close()
        val none = RelayPool(listOf("ws://127.0.0.1:9"), net, { _, _ -> })
        assertTrue(runCatching { none.connect() }.isFailure)
    }

    @Test fun aRelayThatDroppedComesBackWithItsSubscriptions() = runBlocking {
        val a = TestRelay(); val b = TestRelay(); val net = Router(mapOf("ws://127.0.0.1:1" to a, "ws://127.0.0.1:2" to b))
        val got = CopyOnWriteArrayList<String>()
        val r = RelayPool(listOf("ws://127.0.0.1:1", "ws://127.0.0.1:2"), net, { _, ev -> got += ev.id }); r.connect(); r.subscribe("s", f)
        a.dropConnections()
        assertTrue(waitFor { r.live == listOf("ws://127.0.0.1:2") })
        r.heal()
        assertTrue(waitFor { r.live.toSet() == setOf("ws://127.0.0.1:1", "ws://127.0.0.1:2") })
        val w = RelayPool(listOf("ws://127.0.0.1:1"), net, { _, _ -> }); w.connect()
        val ev = msg("after the drop"); assertTrue(w.publish(ev).first)
        assertTrue(waitFor { got.contains(ev.id) })
        r.close(); w.close()
    }

    @Test fun checkingARelay() = runBlocking {
        val a = TestRelay(); val net = Router(mapOf("ws://127.0.0.1:1" to a))
        assertEquals(true, withTimeout(10_000) { KjRelays.check("ws://127.0.0.1:1", net) }.ok)
        val bad = KjRelays.check("ws://127.0.0.1:9", net)
        assertEquals(false, bad.ok); assertTrue(bad.error!!.isNotEmpty())
    }

    @Test fun relayAddresses() {
        val onion = "ws://p3xwqgeozjqfi5z4yv3hz4ynioyqorkyv7v4abqozs3s3x7gzdzacbad.onion"
        assertTrue(KjRelays.valid("wss://relay.kilombino.com")); assertTrue(KjRelays.valid(onion))
        assertFalse(KjRelays.valid("ws://relay.kilombino.com")); assertFalse(KjRelays.valid("ws://short.onion"))
        assertEquals("wss://relay.example.org", KjRelays.normalize("  Relay.Example.org/ "))
        assertEquals(onion, KjRelays.normalize("p3xwqgeozjqfi5z4yv3hz4ynioyqorkyv7v4abqozs3s3x7gzdzacbad.onion"))
        assertNull(KjRelays.normalize("not a relay"))
        assertEquals(listOf("wss://a.org", onion), KjRelays.parse("wss://a.org\nbad\n$onion\nwss://a.org"))
        assertNull(KjRelays.encode(KjRelays.DEFAULTS))
        assertEquals("wss://a.org", KjRelays.encode(listOf("wss://a.org", "bad")))
        assertTrue(KjRelays.DEFAULTS.all(KjRelays::valid))
    }

    private fun terms(relays: List<String>, pub: String = "cd".repeat(32)) = Protocol.Terms("pool1", pub, 100_000, 2.0, 5, 2_000_000_000, "open", 1, 1_000,
        version = Protocol.VERSION, maxInputs = 1, relays = relays)

    @Test fun aPoolAnnouncesItsRelaysAndMembersUseTheirsAndItsTogether() {
        Protocol.RELAY = Protocol.DEFAULT_RELAY
        Protocol.RELAYS = listOf("wss://mine.example.org", Protocol.DEFAULT_RELAY)
        val t = terms(listOf("wss://creator.example.org", Protocol.DEFAULT_RELAY))
        assertEquals(listOf("wss://mine.example.org", Protocol.DEFAULT_RELAY, "wss://creator.example.org"), Protocol.relaysFor(t))
        val k = NostrEvent.newSecret()
        val signed = t.copy(poolPub = NostrEvent.pubOf(k))
        val o = J.obj(*(signed.toJson().entries.map { it.key to it.value }.toTypedArray()),
            "relays" to (t.relays + "javascript:alert(1)" + (1..20).map { "wss://r$it.example.org" }))
        val parsed = Protocol.Terms.parse(NostrEvent.sign(k, Protocol.KIND_POOL, listOf(listOf("d", "pool1")), o.toString()))!!
        assertEquals(KjRelays.MAX_POOL, parsed.relays.size); assertEquals(t.relays, parsed.relays.take(2))
        assertFalse(signed.copy(relays = emptyList()).toJson().containsKey("relays"))
        assertEquals(Protocol.termsHash(t), Protocol.termsHash(t.copy(relays = emptyList())))
        Protocol.RELAYS = listOf("wss://mine.example.org")
        assertEquals(listOf("wss://mine.example.org", Protocol.DEFAULT_RELAY), KjRelays.announce())
    }

    @Test fun aTestRelayIsTheOnlyOne() {
        Protocol.RELAY = "ws://127.0.0.1:7"
        Protocol.RELAYS = listOf("wss://mine.example.org")
        assertEquals(listOf("ws://127.0.0.1:7"), Protocol.relays())
        assertEquals(listOf("ws://127.0.0.1:7"), Protocol.relaysFor(terms(listOf("wss://creator.example.org"))))
        assertEquals(emptyList(), KjRelays.announce())
    }
}
