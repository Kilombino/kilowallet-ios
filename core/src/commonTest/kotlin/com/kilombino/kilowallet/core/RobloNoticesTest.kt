package com.kilombino.kilowallet.core

import com.kilombino.kilowallet.core.kilojoin.NostrEvent
import com.kilombino.kilowallet.core.ln.HoldUnknown
import com.kilombino.kilowallet.core.ln.LndError
import com.kilombino.kilowallet.core.roblo.GiftWrap
import com.kilombino.kilowallet.core.roblo.RobloGarage
import com.kilombino.kilowallet.core.roblo.RobloHolds
import com.kilombino.kilowallet.core.roblo.RobloStore
import com.kilombino.kilowallet.core.roblo.RobloWatch
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** ROBLO's notices on iPhone (Android's RobloWatchTest): gift wraps to the robots, each shown once; held Lightning payments. */
class RobloNoticesTest {
    private class Kv : RobloStore.KeyValues {
        val m = HashMap<String, String>()
        override fun get(key: String) = m[key]; override fun put(key: String, value: String) { m[key] = value }
        override fun remove(key: String) { m.remove(key) }; override fun keys() = m.keys.toSet()
    }

    private val token = "rKaWfY5vYcGxm8iQ5Y3cT2WuXzJZ3Lq9pP8nN7mM6bB"
    private val coord = NostrEvent.newSecret()

    private fun store(): RobloStore {
        val s = RobloStore(Kv(), RobloStore.XSealer { ByteArray(32) { 3 } })
        val pub = NostrEvent.pubOf(RobloGarage.secretOf(token))
        s.set("garage_slots", """{"a":{"token":"$token","nostrPubKey":"$pub","hashId":"h","activeOrder":{"shortAlias":"kilobot","id":24,"status":6}},"b":{"token":"null"}}""")
        s.set("federation_relays", """["ws://abc.onion/relay/","https://not-a-relay"]""")
        s.set("federation_pubkeys", "[\"${NostrEvent.pubOf(coord)}\"]")
        return s
    }

    @Test fun garageAndLiveOrder() {
        val robots = RobloGarage.robots(store().get("garage_slots"))
        assertEquals(1, robots.size)
        assertEquals("kilobot/24", RobloGarage.liveOrder(robots)?.path)
        assertEquals(listOf("ws://abc.onion/relay/"), RobloGarage.relays(store().get("federation_relays")))
        assertTrue(RobloGarage.robots("""{"x":{"token":"$token","nostrPubKey":"${"00".repeat(32)}"}}""").isEmpty(), "another key than the token's")
    }

    @Test fun aNoticeIsUnwrappedAndShownOnce() {
        val s = store()
        val robot = RobloGarage.robots(s.get("garage_slots")).single()
        val now = 1_791_978_000L
        val wrap = GiftWrap.wrap(coord, robot.pubkey, "Your order needs you: lock the escrow", listOf(listOf("order_id", "kilobot/24"), listOf("action", "1")), now - 100)
        val r = GiftWrap.unwrap(wrap, robot.secret)
        assertNotNull(r); assertEquals("kilobot/24", r.tag("order_id"))
        assertNull(GiftWrap.unwrap(wrap, NostrEvent.newSecret()), "not for another key")
        val shown = ArrayList<RobloWatch.Notice>()
        val n = RobloWatch.lookOnce(s, now, { relay, req, onMessage ->
            assertEquals("ws://abc.onion/relay/", relay)
            assertTrue("\"#p\":[\"${robot.pubkey}\"]" in req && "\"kinds\":[1059]" in req)
            onMessage(JsonArray(listOf(JsonPrimitive("EVENT"), JsonPrimitive("kw-roblo"), wrap)).toString())
            onMessage(JsonArray(listOf(JsonPrimitive("EVENT"), JsonPrimitive("kw-roblo"), wrap)).toString())
            onMessage("[\"EOSE\",\"kw-roblo\"]")
            true
        }) { shown.add(it) }
        assertEquals(1, n)
        assertEquals("🤖 Kilobot #24", shown[0].title)
        assertTrue(shown[0].needsYou && shown[0].navigation!!.contains("\"path\":\"kilobot/24\""))
        assertEquals(now.toString(), s.get(RobloWatch.LAST_LOOK))
        // The next look: the same wrap again, nothing shown; a relay not reached keeps the last look.
        assertEquals(0, RobloWatch.lookOnce(s, now + 600, { _, _, on -> on(JsonArray(listOf(JsonPrimitive("EVENT"), JsonPrimitive("x"), wrap)).toString()); true }) { shown.add(it) })
        assertEquals(0, RobloWatch.lookOnce(s, now + 1200, { _, _, _ -> false }) {})
        assertEquals((now + 600).toString(), s.get(RobloWatch.LAST_LOOK))
        // Not from the federation: ignored.
        val stranger = GiftWrap.wrap(NostrEvent.newSecret(), robot.pubkey, "spam", emptyList(), now)
        assertEquals(0, RobloWatch.lookOnce(s, now + 1800, { _, _, on -> on(JsonArray(listOf(JsonPrimitive("EVENT"), JsonPrimitive("x"), stranger)).toString()); true }) {})
        s.set("settings_notifications", "false")
        assertFalse(RobloWatch.enabled(s))
    }

    @Test fun heldPayments() {
        val h = RobloHolds(Kv())
        h.keep(RobloHolds.Held("ab".repeat(32), "kilobot/24", 120_000, 1, false))
        h.keep(RobloHolds.Held("ab".repeat(32), "kilobot/24", 120_000, 1, true))
        assertEquals(1, h.held().size); assertTrue(h.held()[0].locked && h.live())
        assertTrue(RobloHolds.keepFollowing(HoldUnknown("EOF")))
        assertFalse(RobloHolds.keepFollowing(HoldUnknown("payment isn't initiated: not found")))
        assertFalse(RobloHolds.keepFollowing(LndError("the payment was cancelled")))
        h.drop("ab".repeat(32)); assertFalse(h.live())
        assertEquals(1_791_978_000L - RobloWatch.FIRST_WINDOW - RobloWatch.WRAP_SLACK, RobloWatch.since(null, 1_791_978_000L))
    }
}
