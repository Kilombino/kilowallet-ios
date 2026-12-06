package com.kilombino.kilowallet.core

import com.kilombino.kilowallet.core.crypto.Hashes
import com.kilombino.kilowallet.core.crypto.Hashes.toHex
import com.kilombino.kilowallet.core.crypto.XChaCha20Poly1305
import com.kilombino.kilowallet.core.roblo.HttpRaw
import com.kilombino.kilowallet.core.roblo.RobloNet
import com.kilombino.kilowallet.core.roblo.RobloStore
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** ROBLO's shared pieces on iPhone: the store's sealing, the network routes, HTTP as bytes. */
class RobloCoreTest {
    @Test fun xchachaSealsAsTheDraftsVector() {
        // draft-irtf-cfrg-xchacha-03, A.3.1
        val key = ByteArray(32) { (0x80 + it).toByte() }
        val nonce = ByteArray(24) { (0x40 + it).toByte() }
        val ad = Hashes.hexToBytes("50515253c0c1c2c3c4c5c6c7")
        val pt = "Ladies and Gentlemen of the class of '99: If I could offer you only one tip for the future, sunscreen would be it.".encodeToByteArray()
        val out = XChaCha20Poly1305.seal(key, nonce, pt, ad)
        assertEquals("bd6d179d3e83d43b9576579493c0e939572a1700252bfaccbed2902c21396cbb731c7f1b0b4aa6440bf3a82f4eda7e39ae64c6708c54c216cb96b72e1213b4522f8c9ba40db5d945b11b69b982c1bb9e3f3fac2bc369488f76b2383565d3fff921f9664c97637da9768812f615c68b13b52e" +
            "c0875924c1c7987947deafd8780acf49", out.toHex())
        assertEquals(pt.decodeToString(), XChaCha20Poly1305.open(key, nonce, out, ad)!!.decodeToString())
        out[3] = (out[3].toInt() xor 1).toByte()
        assertNull(XChaCha20Poly1305.open(key, nonce, out, ad))
    }

    private class Mem : RobloStore.KeyValues {
        val m = HashMap<String, String>()
        override fun get(key: String) = m[key]; override fun put(key: String, value: String) { m[key] = value }
        override fun remove(key: String) { m.remove(key) }; override fun keys() = m.keys.toSet()
    }

    @Test fun theStoreIsSealedAndAnotherKeyReadsNothing() {
        val kv = Mem(); val key = ByteArray(32) { 7 }
        val s = RobloStore(kv, RobloStore.XSealer { key })
        assertTrue(s.set("garage_slots", "{\"token\":\"secret-robot-token\"}"))
        assertFalse(kv.m.values.any { "secret-robot-token" in it })
        assertEquals("{\"token\":\"secret-robot-token\"}", RobloStore(kv, RobloStore.XSealer { key }).get("garage_slots"))
        assertEquals("", RobloStore(kv, RobloStore.XSealer { ByteArray(32) { 8 } }).get("garage_slots"))
        assertFalse(RobloStore(kv, RobloStore.XSealer { null }).set("x", "y"), "no key, nothing written")
        assertTrue(s.hasRobots())
        val back = RobloStore(Mem(), RobloStore.XSealer { key }).apply { import(s.export()) }
        assertEquals(s.get("garage_slots"), back.get("garage_slots"))
    }

    @Test fun routes() {
        val net = RobloNet({ false })
        assertTrue(net.route("http://abc.onion/api/", "anon") is RobloNet.Route.Tor)
        assertTrue(net.route("https://kilobot.kilombino.com/api/", "anon") is RobloNet.Route.Tor)
        for (u in listOf("http://127.0.0.1:8080/", "http://192.168.1.2/", "http://localhost/", "http://[::1]/", "http://10.0.0.1/"))
            assertTrue(net.route(u, "anon") is RobloNet.Route.Refused, u)
        assertTrue(net.route("http://192.168.1.2/", "anon", userChosen = true) is RobloNet.Route.Direct)
        assertTrue(net.route("file:///etc/passwd", "anon") is RobloNet.Route.Refused)
        val clear = RobloNet({ true }, { setOf("kilobot.kilombino.com") })
        assertTrue(clear.route("https://kilobot.kilombino.com/x", "anon") is RobloNet.Route.Direct)
        assertTrue(clear.route("https://other.example/x", "anon") is RobloNet.Route.Tor)
        val a = RobloNet.isolationKey("http://x.onion/", mapOf("Authorization" to "Token abc123 | Public x"))
        assertEquals("robot:abc123", a)
        assertEquals("robot:ff", RobloNet.isolationKey("ws://x.onion/ws/chat/1/?token_sha256_hex=ff", emptyMap()))
        assertTrue(RobloNet.isolation(a).startsWith("roblo:") && RobloNet.isolation(a) != RobloNet.isolation("anon"))
    }

    @Test fun httpAsBytes() {
        val u = RobloNet.parse("http://abc.onion:8080/api/info/?x=1")!!
        assertEquals(8080, u.port); assertEquals("/api/info/?x=1", u.path)
        val req = HttpRaw.request("POST", u, mapOf("Authorization" to "Token t"), "{}".encodeToByteArray()).decodeToString()
        assertTrue(req.startsWith("POST /api/info/?x=1 HTTP/1.1\r\nHost: abc.onion:8080\r\n"))
        assertTrue("Content-Length: 2\r\n" in req && req.endsWith("\r\n\r\n{}"))
        val r = HttpRaw.parse("HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nTransfer-Encoding: chunked\r\n\r\n4\r\n{\"a\"\r\n3\r\n:1}\r\n0\r\n\r\n".encodeToByteArray())
        assertEquals(200, r.code); assertEquals("{\"a\":1}", r.text())
        assertEquals("ok", HttpRaw.parse("HTTP/1.1 404 Not Found\r\nContent-Length: 2\r\n\r\nokEXTRA".encodeToByteArray()).text())
    }
}
