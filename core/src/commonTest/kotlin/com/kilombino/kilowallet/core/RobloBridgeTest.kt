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
        override suspend fun torPort() = 9050
        override fun exchange(u: RobloNet.Url, socksPort: Int, isolation: String?, request: ByteArray): ByteArray {
            seen.add(Triple(request.decodeToString().substringBefore("\r\n"), socksPort, isolation))
            return "HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: 11\r\n\r\n{\"book\":[]}".encodeToByteArray()
        }
        override fun openWs(url: String, socksPort: Int, isolation: String?, onText: (String) -> Unit, onClosed: (String?) -> Unit): RobloBridge.Socket =
            FakeSock(onText, onClosed).also { sock = it }
    }

    private class FakeSock(val onText: (String) -> Unit, val onClosed: (String?) -> Unit) : RobloBridge.Socket {
        val sent = ArrayList<String>()
        override fun send(text: String): Boolean { sent.add(text); return true }
        override fun close() { onClosed(null) }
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

    @Test fun webSocketMessagesAndClose() = runBlocking {
        val h = H(); val t = T(); val b = bridge(h, t)
        b.dispatch("""{"m":"openWS","a":["$U","ws://abc.onion/ws/chat/1/?token_sha256_hex=ff"]}""")
        waitFor(h, "onResolvePromise('$U', 'ws://abc.onion/ws/chat/1/?token_sha256_hex=ff')")
        t.sock!!.onText("{\"message\":\"hi\"}")
        waitFor(h, "onWSMessage('ws://abc.onion/ws/chat/1/?token_sha256_hex=ff', '{\\\"message\\\":\\\"hi\\\"}')")
        b.dispatch("""{"m":"sendWsMessage","a":["$U","ws://abc.onion/ws/chat/1/?token_sha256_hex=ff","x"]}""")
        waitFor(h, "onResolvePromise('$U', 'true')")
        assertEquals(listOf("x"), t.sock!!.sent)
        b.dropConnections()
        waitFor(h, "onWsClose(")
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
