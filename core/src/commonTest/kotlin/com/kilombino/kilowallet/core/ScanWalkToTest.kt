package com.kilombino.kilowallet.core

import com.kilombino.kilowallet.core.chain.LineTransport
import com.kilombino.kilowallet.core.chain.NodeEndpoint
import com.kilombino.kilowallet.core.chain.TransportFactory
import com.kilombino.kilowallet.core.crypto.Address
import com.kilombino.kilowallet.core.crypto.Bip32
import com.kilombino.kilowallet.core.wallet.ScanEvent
import com.kilombino.kilowallet.core.wallet.Scanner
import com.kilombino.kilowallet.core.wallet.Signer
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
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
import kotlin.test.assertTrue

/**
 * A look walks past every address the wallet handed out before the gap may end it (Android 1.7.1,
 * #9, ScanWalkToTest): a send's change far past the last used address plus the gap is found.
 */
class ScanWalkToTest {
    private class Server(val used: Set<String>) : LineTransport {
        val asked = mutableListOf<String>()
        private val pending = ArrayDeque<String>()
        override val fingerprint: String? = "ab".repeat(32)
        override fun writeLine(line: String) {
            for (one in line.split('\n').filter { it.isNotBlank() }) {
                val o = Json.parseToJsonElement(one).jsonObject
                val m = o["method"]!!.jsonPrimitive.content
                val p = o["params"]!!.jsonArray
                val r: JsonElement = when (m) {
                    "server.version" -> JsonArray(listOf(JsonPrimitive("Fake 1.0"), JsonPrimitive("1.4")))
                    "blockchain.headers.subscribe" -> buildJsonObject { put("height", 980_000); put("hex", "00".repeat(164)) }
                    "blockchain.scripthash.subscribe" -> { val sh = p[0].jsonPrimitive.content; asked += sh; if (sh in used) JsonPrimitive("aa") else JsonNull }
                    "blockchain.scripthash.get_history" -> buildJsonArray { add(buildJsonObject { put("tx_hash", "11".repeat(32)); put("height", 0) }) }
                    "blockchain.scripthash.get_balance" -> buildJsonObject { put("confirmed", 0); put("unconfirmed", 5000) }
                    else -> JsonNull
                }
                pending += buildJsonObject { put("jsonrpc", "2.0"); put("id", o["id"]!!.jsonPrimitive.int); put("result", r) }.toString()
            }
        }
        override fun readLine(): String? = pending.removeFirstOrNull()
        override fun close() {}
    }

    private val zpub = Signer.accountZpub(List(11) { "abandon" } + "about", "")
    private fun changeHash(i: Int): String {
        val k = Bip32.parseExtendedPubKey(zpub)
        val pub = Bip32.derivePath(k, 1, i).pubkey()
        return Address.scriptHashFor(pub, k.scriptType)
    }

    private fun scan(walkTo: Map<Int, Int>): List<ScanEvent> = runBlocking {
        val server = Server(setOf(changeHash(30)))
        Scanner(TransportFactory { _, _, _, _ -> server }).scan(zpub, NodeEndpoint("example.org", 50002, true), null, 20, walkTo = { walkTo }).toList()
    }

    @Test fun theGapAloneMissesAFarChange() {
        val done = scan(emptyMap()).filterIsInstance<ScanEvent.Done>().single()
        assertTrue(done.rows.none { it.chainIndex == 1 && it.index == 30 })
    }

    @Test fun walkingPastWhatWasHandedOutFindsIt() {
        val done = scan(mapOf(1 to 31)).filterIsInstance<ScanEvent.Done>().single()
        assertEquals(listOf(30), done.rows.filter { it.chainIndex == 1 }.map { it.index })
    }
}
