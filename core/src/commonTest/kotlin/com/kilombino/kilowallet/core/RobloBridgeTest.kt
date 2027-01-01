package com.kilombino.kilowallet.core

import com.kilombino.kilowallet.core.roblo.RobloBridge
import com.kilombino.kilowallet.core.roblo.RobloNet
import com.kilombino.kilowallet.core.roblo.RobloStore
import com.kilombino.kilowallet.core.roblo.RobloWallet
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** ROBLO's bridge on iPhone: the page's {m, a} messages and what goes back to it (as Android's RobloBridgeTest). */
class RobloBridgeTest {
    private val U = "0f8fad5b-d9cb-469f-a165-70867728950e"

    private class Kv : RobloStore.KeyValues {
        val m = HashMap<String, String>()
        override fun get(key: String) = m[key]; override fun put(key: String, value: String) { m[key] = value }
        override fun remove(key: String) { m.remove(key) }; override fun keys() = m.keys.toSet()
    }

    private class H(val feats: List<String> = RobloBridge.WALLET_FEATURES) : RobloBridge.Host {
        val js = MutableStateFlow<List<String>>(emptyList()); var garage = 0; val copied = ArrayList<String>()
        override fun evaluate(js: String) { this.js.update { it + js } }
        override fun copyToClipboard(text: String) { copied.add(text) }
        override fun share(text: String) {}
        override fun keepScreenOn(on: Boolean) {}
        override fun reload() {}
        override fun torStatus() = "ON"
        override fun appVersion() = "1.0.0"
        override fun recentLogs() = ""
        override fun garageChanged() { garage++ }
        override fun features() = feats
        fun all() = js.value
    }

    private class T : RobloBridge.Transport {
        val seen = ArrayList<Triple<String, Int, String?>>()
        var sock: FakeSock? = null
        val socks = ArrayList<FakeSock>()
        override suspend fun torPort() = 9050
        override fun exchange(u: RobloNet.Url, socksPort: Int, isolation: String?, request: ByteArray): ByteArray {
            seen.add(Triple(request.decodeToString().substringBefore("\r\n"), socksPort, isolation))
            return "HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: 11\r\n\r\n{\"book\":[]}".encodeToByteArray()
        }
        override fun openWs(url: String, socksPort: Int, isolation: String?, onText: (String) -> Unit, onClosed: (String?) -> Unit): RobloBridge.Socket =
            FakeSock(onText, onClosed).also { sock = it; socks.add(it) }
    }

    private class FakeSock(val onText: (String) -> Unit, val onClosed: (String?) -> Unit) : RobloBridge.Socket {
        val sent = ArrayList<String>()
        var closedCount = 0
        override fun send(text: String): Boolean { sent.add(text); return true }
        override fun close() { closedCount++; onClosed(null) }
    }

    private fun bridge(h: H = H(), t: T = T()) = RobloBridge(h, RobloStore(Kv(), RobloStore.XSealer { ByteArray(32) { 1 } }), RobloNet({ false }), t)

    private suspend fun waitFor(h: H, needle: String): String {
        repeat(200) { h.all().firstOrNull { needle in it }?.let { return it }; delay(10) }
        error("never: $needle in ${h.all()}")
    }

    @Test fun storageRoundTripAndGarage() = runBlocking {
        val h = H(); val b = bridge(h)
        assertTrue(b.dispatch("""{"m":"setEncryptedStorage","a":["$U","garage_slots","{\"r\":1}"]}"""))
        assertEquals(1, h.garage)
        assertTrue(b.dispatch("""{"m":"getEncryptedStorage","a":["$U","garage_slots"]}"""))
        assertTrue(h.all().last().contains("onResolvePromise('$U', '{\\\"r\\\":1}')"))
        b.dispatch("""{"m":"getEncryptedStorage","a":["$U","../bad key"]}""")
        assertTrue(h.all().last().contains("onRejectPromise"))
        Unit
    }

    @Test fun closedListAndFeatures() {
        val h = H(feats = listOf("walletPay", "walletAddress")); val b = bridge(h)
        assertFalse(b.dispatch("""{"m":"evalSomething","a":[]}"""))
        assertFalse(b.dispatch("""{"m":"walletPayInvoice","a":["$U","lnbc1xxxxxxxxxxxxxxxxxxxxxx","kilobot/1"]}"""), "no Lightning, no Lightning method")
        assertFalse(b.dispatch("not json"))
        val s = b.script()
        assertTrue("'walletPay'" in s && "'walletPayInvoice'" !in s && "messageHandlers.kwroblo" in s)
        assertTrue("\"features\":[\"walletPay\",\"walletAddress\"]" in b.hostInfo())
        b.dispatch("""{"m":"copyToClipboard","a":["hola"]}""")
        assertEquals(listOf("hola"), h.copied)
    }

    @Test fun requestsGoOverTorWithTheRobotsCircuit() = runBlocking {
        val h = H(); val t = T(); val b = bridge(h, t)
        b.dispatch("""{"m":"sendRequest","a":["$U","GET","http://abc.onion/api/book/","{\"Authorization\":\"Token aa11 | x\"}",""]}""")
        val r = waitFor(h, "onResolvePromise('$U'")
        assertTrue("\\\"json\\\":{\\\"book\\\":[]}" in r, r)
        assertEquals("GET /api/book/ HTTP/1.1", t.seen[0].first)
        assertEquals(9050, t.seen[0].second)
        assertEquals(RobloNet.isolation("robot:aa11"), t.seen[0].third)
        b.dispatch("""{"m":"sendRequest","a":["$U","GET","http://192.168.1.1/x","{}",""]}""")
        waitFor(h, "onRejectPromise('$U', 'Request failed: local")
        assertEquals(1, t.seen.size, "the local address never reached the network")
        Unit
    }

    /** Roblosats 0.9.19's protocol: one native socket per connection id, not per URL. */
    @Test fun webSocketsByConnectionId() = runBlocking {
        val h = H(); val t = T(); val b = bridge(h, t)
        val u1 = U; val u2 = "1b4e28ba-2fa1-11d2-883f-0016d3cca427"
        val url = "ws://abc.onion/ws/chat/1/?token_sha256_hex=ff"
        // two sockets to the same URL
        assertTrue(b.dispatch("""{"m":"openWS","a":["$u1","$url"]}"""))
        waitFor(h, "onResolvePromise('$u1', '$u1')")
        val s1 = t.socks.last()
        b.dispatch("""{"m":"openWS","a":["$u2","$url"]}""")
        waitFor(h, "onResolvePromise('$u2', '$u2')")
        val s2 = t.socks.last()
        assertTrue(s1 !== s2)
        // messages go to each id
        s1.onText("{\"message\":\"hi\"}")
        waitFor(h, "onWSMessage('$u1', '{\\\"message\\\":\\\"hi\\\"}')")
        s2.onText("two")
        waitFor(h, "onWSMessage('$u2', 'two')")
        // a send with two arguments goes on that id's socket only
        b.dispatch("""{"m":"sendWsMessage","a":["$u2","x"]}""")
        repeat(100) { if (s2.sent.isEmpty()) delay(10) }
        assertEquals(listOf("x"), s2.sent)
        assertTrue(s1.sent.isEmpty())
        // closeWS closes only that one, and says nothing back
        val before = h.all().size
        b.dispatch("""{"m":"closeWS","a":["$u1"]}""")
        assertEquals(1, s1.closedCount)
        assertEquals(0, s2.closedCount)
        assertTrue(h.all().drop(before).none { "onWsClose" in it || "onWsError" in it }, h.all().toString())
        // a send to a closed id says so (iPhone: asynchronously, as onWsClose, instead of false)
        b.dispatch("""{"m":"sendWsMessage","a":["$u1","y"]}""")
        waitFor(h, "onWsClose('$u1')")
        assertTrue(s1.sent.isEmpty())
        // a failure after open is reported with the id; a late event of the old socket never reaches the page
        s2.onClosed("reset")
        waitFor(h, "onWsError('$u2')")
        s1.onText("late")
        delay(50)
        assertTrue(h.all().none { "'late'" in it })
        // ids that are not UUIDs never get into the script
        b.dispatch("""{"m":"openWS","a":["');alert(1);//","$url"]}""")
        b.dispatch("""{"m":"closeWS","a":["');alert(1);//"]}""")
        assertTrue(h.all().none { "alert" in it })
        assertTrue("'closeWS'" in b.script())
        b.dispatch("""{"m":"openWS","a":["$u1","$url"]}""")
        waitFor(h, "onResolvePromise('$u1', '$u1')")
        b.dropConnections()
        waitFor(h, "onWsClose('$u1')")
        Unit
    }

    @Test fun walletRequestsWaitForTheSheet() {
        val h = H(); val b = bridge(h)
        // the seller's escrow: a hold invoice the sheet pays with the node, or by hand from another wallet
        b.dispatch("""{"m":"walletPayInvoice","a":["$U","lnbc10u1pjescrowxxxxxxxxxxxx","kilobot/24"]}""")
        val r = RobloWallet.request.value as RobloWallet.Request.PayInvoice
        assertEquals("kilobot/24", r.orderRef)
        b.dispatch("""{"m":"walletAddress","a":["0f8fad5b-d9cb-469f-a165-70867728950f","payout","kilobot/24"]}""")
        assertTrue(h.all().last().contains("'busy'"), "one sheet at a time")
        RobloWallet.finish(r, true, "locked")
        assertNull(RobloWallet.request.value)
        assertTrue(h.all().last().contains("onResolvePromise('$U', 'locked')"))
        b.dispatch("""{"m":"walletPay","a":["$U","bc1qxyz","1000","bad ref",2]}""")
        assertTrue(h.all().last().contains("bad address") || h.all().last().contains("bad order"))
        assertEquals("order #24 · Kilobot", RobloWallet.orderText("kilobot/24"))
        b.close()
    }
}
