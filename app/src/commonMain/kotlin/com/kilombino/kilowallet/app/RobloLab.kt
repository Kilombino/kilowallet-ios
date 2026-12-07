package com.kilombino.kilowallet.app

import com.kilombino.kilowallet.core.ln.Lnd
import com.kilombino.kilowallet.core.platform.ioDispatcher
import com.kilombino.kilowallet.core.roblo.RobloWallet
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put

/**
 * The screenshot run on the Roblosats regtest lab ("roblo-lab", Debug builds with KW_LAB only):
 * the phone's side of a whole trade, driven from the lab. The phone asks the lab's control for the
 * next step (POST /poll with the last result, through Tor) and does it: JavaScript in the client's
 * page (as the desktop lab drives its page), its node's state, and the native sheets (LOCK with the
 * node, or CLOSE when the lab pays the hold invoice by hand from another node). Nothing here exists
 * in a normal run: there is no KW_LAB outside Debug builds.
 */
class RobloLab(private val model: WalletModel, private val platform: AppPlatform) {
    private val roblo = platform.roblo ?: error("no ROBLO")

    private fun out(id: String, result: String) = buildJsonObject { put("id", id); put("result", result) }.toString()

    suspend fun run() {
        var last = buildJsonObject { put("hello", true) }.toString()
        var shots = 0
        while (true) {
            val resp = withContext(ioDispatcher) { roblo.labHttp("/poll", last) }
            if (resp == null) { println("KW roblo-lab: control not reached"); delay(5_000); continue }
            val cmd = runCatching { Json.parseToJsonElement(resp).jsonObject }.getOrNull() ?: run { delay(2_000); continue }
            val id = (cmd["id"] as? JsonPrimitive)?.contentOrNull
            if (id == null) { delay(1_500); last = buildJsonObject { put("idle", true) }.toString(); continue }
            fun s(k: String) = (cmd[k] as? JsonPrimitive)?.contentOrNull
            val result: String = runCatching {
                when (s("op")) {
                    "js" -> evalJs(s("body") ?: "")
                    "ln" -> lnInfo()
                    "connect" -> { Lnd.lab?.let { Lnd.connect(it.coordPubkey, it.coordHost) }; "ok" }
                    "sheet" -> sheet()
                    "lock" -> lock()
                    "close" -> { RobloWallet.request.value?.let { RobloWallet.finish(it, false, "cancelled") }; "ok" }
                    "held" -> model.robloLn?.held()?.joinToString(";") { "${it.order}:${it.sats}:${it.locked}" } ?: ""
                    "shot" -> { shots++; platform.markReady("shot-$shots"); "shot-$shots" }
                    "log" -> { println("KW roblo-lab: ${s("text")}"); "ok" }
                    "done" -> { platform.markReady("roblo-lab"); "bye" }
                    else -> "ERR:unknown op"
                }
            }.getOrElse { "ERR:" + (it.message ?: it.toString()) }
            last = out(id, result)
            if (s("op") == "done") { withContext(ioDispatcher) { roblo.labHttp("/poll", last) }; return }
        }
    }

    private suspend fun evalJs(body: String): String {
        val d = CompletableDeferred<String>()
        withContext(kotlinx.coroutines.Dispatchers.Main) { roblo.evalAsync(body) { d.complete(it) } }
        return withTimeoutOrNull(60_000) { d.await() } ?: "ERR:timeout"
    }

    private suspend fun lnInfo(): String = withContext(ioDispatcher) {
        runCatching { model.lightning.refresh() }
        val st = model.lightning.status.value
        val info = runCatching { Lnd.info() }.getOrNull()
        val ch = runCatching { Lnd.channels() }.getOrDefault(emptyList())
        buildJsonObject {
            put("status", st::class.simpleName ?: "")
            if (st is LightningModel.Status.Failed) put("error", st.message)
            info?.let { put("pubkey", it.pubkey); put("height", it.height); put("synced", it.syncedChain); put("peers", it.peers) }
            put("channels", buildJsonArray { ch.forEach { c -> add(buildJsonObject { put("active", c.active); put("local", c.local); put("remote", c.remote); put("peer", c.peer) }) } })
        }.toString()
    }

    private fun sheet(): String = when (val r = RobloWallet.request.value) {
        null -> "{}"
        is RobloWallet.Request.PayInvoice -> buildJsonObject { put("type", "payInvoice"); put("bolt11", r.bolt11); put("order", r.orderRef) }.toString()
        is RobloWallet.Request.Pay -> buildJsonObject { put("type", "pay"); put("address", r.address); put("sats", r.sats); put("order", r.orderRef) }.toString()
        is RobloWallet.Request.Address -> buildJsonObject { put("type", "address"); put("purpose", r.purpose); put("order", r.orderRef) }.toString()
        is RobloWallet.Request.Invoice -> buildJsonObject { put("type", "invoice"); put("sats", r.sats) }.toString()
    }

    /** The sheet's LOCK, as the button does it after Face ID: the node pays the hold invoice. */
    private suspend fun lock(): String {
        val r = RobloWallet.request.value as? RobloWallet.Request.PayInvoice ?: return "ERR:no hold invoice on screen"
        val ln = model.robloLn ?: return "ERR:no Lightning"
        val d = CompletableDeferred<String>()
        ln.pay(r.bolt11, r.orderRef, onLocked = { RobloWallet.finish(r, true, "locked"); d.complete("locked") }, onFailed = { d.complete("ERR:$it") })
        return withTimeoutOrNull(150_000) { d.await() } ?: "ERR:not locked in 150 s"
    }
}
