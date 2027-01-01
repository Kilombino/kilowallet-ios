package com.kilombino.kilowallet.core.roblo

import com.kilombino.kilowallet.core.platform.ioDispatcher
import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.getAndUpdate
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put

/**
 * The Roblosats client's bridge (window.AndroidAppRobosats) on iPhone, as Android's
 * `roblo/RobloBridge.kt` and the desktop's `RobloShim`: the page posts {m, a} through a
 * WKScriptMessageHandler, [dispatch] calls the method (a closed list, typed arguments), and the
 * answers go back as window.AndroidRobosats.onResolvePromise / onRejectPromise. Storage is
 * [RobloStore] (sealed under a Keychain key), every request goes over [RobloNet] (Kilowallet's Tor,
 * a circuit per robot). The page never gets anything of the wallet (no xpub, words, balances or coins).
 */
class RobloBridge(
    private val host: Host,
    private val store: RobloStore,
    private val net: RobloNet,
    private val transport: Transport,
) {
    interface Host {
        /** Runs [js] in the page (the platform moves it to the main thread). */
        fun evaluate(js: String)
        fun copyToClipboard(text: String)
        fun share(text: String)
        fun keepScreenOn(on: Boolean)
        fun reload()
        /** "ON", "STARTING" or "OFF". */
        fun torStatus(): String
        fun appVersion(): String
        fun recentLogs(): String
        fun log(line: String) {}
        fun garageChanged() {}
        fun explorer(): String = ""
        fun takeNavigation(): String = ""
        fun platform(): String = "ios"
        fun features(): List<String> = WALLET_FEATURES
        fun device(): String = ""
    }

    /** The connections, made by the platform (iOS: Network.framework through Arti's SOCKS port). */
    interface Transport {
        /** Tor's SOCKS port now (null: Tor is not up), starting it if needed. */
        suspend fun torPort(): Int?
        /**
         * Opens [u] (TLS when https), through [socksPort] on the circuit [isolation] (0: directly),
         * writes [request] and returns everything the server sends until it closes. Blocking.
         */
        fun exchange(u: RobloNet.Url, socksPort: Int, isolation: String?, request: ByteArray): ByteArray
        /** A WebSocket to [url] (blocking until open; null and the reason in [onClosed] when not). */
        fun openWs(url: String, socksPort: Int, isolation: String?, onText: (String) -> Unit, onClosed: (String?) -> Unit): Socket?
    }

    interface Socket {
        fun send(text: String): Boolean
        fun close()
    }

    private val scope = CoroutineScope(SupervisorJob() + ioDispatcher)
    private val lock = Mutex()
    private var inFlight = 0
    /** The open WebSockets by the page's connection id (Roblosats 0.9.19: one native socket per connection, not per URL). */
    private val sockets = MutableStateFlow<Map<String, Socket>>(emptyMap())
    /** Connection ids being opened now, and those the page closed (closeWS) before they were open. */
    private val opening = MutableStateFlow<Set<String>>(emptySet())
    private val cancelled = MutableStateFlow<Set<String>>(emptySet())
    @kotlin.concurrent.Volatile private var closed = false

    init {
        RobloWallet.answer = { uuid, ok, value -> if (ok) resolve(uuid, value) else reject(uuid, value) }
    }

    fun hostInfo(): String = buildJsonObject {
        put("host", "kilowallet"); put("version", host.appVersion()); put("clearnet", store.clearnet())
        put("platform", host.platform())
        put("features", buildJsonArray { host.features().filter { it in WALLET_FEATURES }.forEach { add(JsonPrimitive(it)) } })
    }.toString()

    /** The script that becomes window.AndroidAppRobosats ([handler]: the WKScriptMessageHandler's name). */
    fun script(handler: String = HANDLER): String {
        val e = ::encodeForJavaScript
        val features = host.features()
        val methods = (ASYNC + WALLET_FEATURES.filter { it in features }).joinToString(",") { "'$it'" }
        return """(function(){var info=JSON.parse('${e(hostInfo())}');var nav='${e(host.takeNavigation())}';var explorer='${e(host.explorer())}';""" +
            """var post=window.webkit&&window.webkit.messageHandlers&&window.webkit.messageHandlers.$handler;""" +
            """function q(m,a){if(!post){console.error('bridge missing for '+m);return;}post.postMessage(JSON.stringify({m:m,a:a}));}""" +
            """var A={hostInfo:function(){return JSON.stringify(info);},appVersion:function(){return info.version;},isClearnet:function(){return !!info.clearnet;},""" +
            """hostExplorer:function(){return explorer;},takePendingNavigation:function(){var n=nav;nav='';return n;},""" +
            """setNetworkMode:function(p,c,h){info.clearnet=!!c;q('setNetworkMode',[!!p,!!c,String(h==null?'':h)]);}};""" +
            """[$methods].forEach(function(m){A[m]=function(){q(m,Array.prototype.slice.call(arguments));};});""" +
            """Object.defineProperty(window,'AndroidAppRobosats',{value:Object.freeze(A),writable:false,configurable:false});""" +
            """Object.defineProperty(window,'__kwNavigate',{value:function(n){nav=String(n||'');},writable:false,configurable:false});})();"""
    }

    /** One message of the page ({m, a}); false when it was refused. */
    fun dispatch(request: String): Boolean {
        if (request.length > MAX_TEXT * 2) return false
        val o = runCatching { Json.parseToJsonElement(request).jsonObject }.getOrNull() ?: return false
        val a = (o["a"] as? JsonArray) ?: JsonArray(emptyList())
        fun el(i: Int): JsonElement? = a.getOrNull(i)?.takeIf { it !is JsonNull }
        fun s(i: Int): String = when (val v = el(i)) { null -> ""; is JsonPrimitive -> v.content; else -> v.toString() }
        fun d(i: Int): Double = (el(i) as? JsonPrimitive)?.let { it.doubleOrNull ?: it.contentOrNull?.toDoubleOrNull() } ?: Double.NaN
        fun z(i: Int): Boolean = (el(i) as? JsonPrimitive)?.booleanOrNull ?: false
        val features = host.features()
        when ((o["m"] as? JsonPrimitive)?.contentOrNull) {
            "setNetworkMode" -> setNetworkMode(z(1), s(2))
            "generateRoboname", "generateRobohash" -> reject(s(0), "not in this build")
            "copyToClipboard" -> if (s(0).length <= MAX_TEXT) host.copyToClipboard(s(0))
            "shareText" -> if (s(0).length <= MAX_TEXT) host.share(s(0))
            "keepScreenOn" -> host.keepScreenOn(z(0))
            "getTorStatus" -> resolve(s(0), host.torStatus())
            "getRecentLogs" -> resolve(s(0), buildJsonObject {
                put("logs", host.recentLogs()); put("crash", ""); put("version", host.appVersion())
                put("android", ""); put("device", host.device())
            }.toString())
            "restart" -> host.reload()
            "getEncryptedStorage" -> storage(s(0), s(1)) { k -> resolve(s(0), store.get(k)) }
            "setEncryptedStorage" -> storage(s(0), s(1)) { k ->
                if (store.set(k, s(2).trim())) { resolve(s(0), k); if (k == "garage_slots") host.garageChanged() }
                else reject(s(0), "Error writing encrypted storage: $k")
            }
            "deleteEncryptedStorage" -> storage(s(0), s(1)) { k -> store.delete(k); resolve(s(0), k) }
            "sendRequest" -> sendRequest(s(0), s(1), s(2), s(3), s(4))
            "sendBinary" -> sendBinary(s(0), s(1), s(2), s(3))
            "getBinary" -> getBinary(s(0), s(1))
            "sendText" -> sendText(s(0), s(1), s(2), s(3), s(4))
            "openWS" -> openWS(s(0), s(1))
            "sendWsMessage" -> sendWsMessage(s(0), s(1))
            "closeWS" -> closeWS(s(0))
            "walletPay" -> if ("walletPay" in features) walletPay(s(0), s(1), d(2), s(3), d(4)) else return false
            "walletPayInvoice" -> if ("walletPayInvoice" in features) walletPayInvoice(s(0), s(1), s(2)) else return false
            "walletAddress" -> if ("walletAddress" in features) walletAddress(s(0), s(1), s(2)) else return false
            "walletInvoice" -> if ("walletInvoice" in features) walletInvoice(s(0), d(1), s(2)) else return false
            else -> return false
        }
        return true
    }

    private fun setNetworkMode(clearnet: Boolean, hosts: String) {
        val clean = hosts.split(',').map { it.trim().lowercase() }
            .filter { it.matches(Regex("^[a-z0-9.-]{1,253}$")) && !it.endsWith(".onion") }.take(32)
        val changed = store.clearnet() != clearnet
        runCatching {
            store.set(RobloStore.CLEARNET, clearnet.toString())
            store.set(RobloStore.CLEARNET_HOSTS, clean.joinToString(","))
            store.set(RobloStore.USE_PROXY, "true")
        }
        if (changed) dropConnections()
    }

    private inline fun storage(uuid: String, key: String, f: (String) -> Unit) {
        if (!validUuid(uuid)) return
        val k = key.trim()
        if (!RobloStore.validKey(k)) { reject(uuid, "Invalid input parameters"); return }
        runCatching { f(k) }.onFailure { reject(uuid, "Error with encrypted storage: $k") }
    }

    // ---------------------------------------------------------------- wallet (native sheets)

    private fun walletPay(uuid: String, address: String, sats: Double, orderRef: String, feeHint: Double) {
        if (!validUuid(uuid)) return
        val amount = if (sats.isFinite()) sats.toLong() else 0L
        RobloWallet.checkPay(address, amount, orderRef)?.let { reject(uuid, it); return }
        if (!RobloWallet.offer(RobloWallet.Request.Pay(uuid, address.trim(), amount, orderRef, if (feeHint.isFinite()) feeHint else 0.0)))
            reject(uuid, "busy")
    }

    private fun walletPayInvoice(uuid: String, bolt11: String, orderRef: String) {
        if (!validUuid(uuid)) return
        RobloWallet.checkInvoice(bolt11, orderRef)?.let { reject(uuid, it); return }
        if (!RobloWallet.offer(RobloWallet.Request.PayInvoice(uuid, bolt11.trim(), orderRef))) reject(uuid, "busy")
    }

    private fun walletAddress(uuid: String, purpose: String, orderRef: String) {
        if (!validUuid(uuid)) return
        RobloWallet.checkAddress(purpose, orderRef)?.let { reject(uuid, it); return }
        if (!RobloWallet.offer(RobloWallet.Request.Address(uuid, purpose, orderRef))) reject(uuid, "busy")
    }

    private fun walletInvoice(uuid: String, sats: Double, memo: String) {
        if (!validUuid(uuid)) return
        val amount = if (sats.isFinite()) sats.toLong() else 0L
        if (amount !in 1..RobloWallet.MAX_SATS) { reject(uuid, "bad amount"); return }
        if (!RobloWallet.offer(RobloWallet.Request.Invoice(uuid, amount, memo.take(100)))) reject(uuid, "busy")
    }

    // ---------------------------------------------------------------- HTTP

    @OptIn(ExperimentalEncodingApi::class)
    private fun sendRequest(uuid: String, action: String, url: String, headers: String, body: String) {
        if (!validUuid(uuid)) return
        val method = if (action in setOf("GET", "POST", "PUT", "DELETE")) action else "GET"
        val hs = parseHeaders(headers) ?: run { reject(uuid, "Invalid headers"); return }
        submit(uuid) {
            val bytes = if (method == "POST" || method == "PUT") body.encodeToByteArray() else null
            val h = if (bytes != null && hs.keys.none { it.equals("Content-Type", true) }) hs + ("Content-Type" to "application/json; charset=utf-8") else hs
            val r = http(method, url, h, bytes)
            wrapJson(r.text(), r.headers)
        }
    }

    @OptIn(ExperimentalEncodingApi::class)
    private fun sendBinary(uuid: String, url: String, headers: String, base64Data: String) {
        if (!validUuid(uuid)) return
        val hs = parseHeaders(headers) ?: run { reject(uuid, "Invalid headers"); return }
        submit(uuid) {
            val data = Base64.Mime.decode(base64Data)
            val h = if (hs.keys.none { it.equals("Content-Type", true) }) hs + ("Content-Type" to "application/octet-stream") else hs
            http("PUT", url, h, data).text()
        }
    }

    @OptIn(ExperimentalEncodingApi::class)
    private fun getBinary(uuid: String, url: String) {
        if (!validUuid(uuid)) return
        submit(uuid) { Base64.encode(http("GET", url, emptyMap(), null).body) }
    }

    /** The on-chain rescue's explorer (one the user picks; it may be their own node at home). */
    @OptIn(ExperimentalEncodingApi::class)
    private fun sendText(uuid: String, method: String, url: String, contentType: String, body: String) {
        if (!validUuid(uuid)) return
        if (method != "GET" && method != "POST") { reject(uuid, "Invalid request"); return }
        submit(uuid) {
            val bytes = if (method == "POST") body.encodeToByteArray() else null
            val h = if (bytes != null) mapOf("Content-Type" to contentType.ifBlank { "text/plain" }) else emptyMap()
            val r = http(method, url, h, bytes, userChosen = true)
            "{\"status\":${r.code},\"body\":\"${Base64.encode(r.body)}\"}"
        }
    }

    private suspend fun http(method: String, original: String, headers: Map<String, String>, body: ByteArray?, userChosen: Boolean = false): HttpRaw.Response {
        val url = net.rewrite(original)
        val route = net.route(url, RobloNet.isolationKey(url, headers), userChosen)
        if (route is RobloNet.Route.Refused) error(route.why)
        val u = RobloNet.parse(url) ?: error("bad address")
        val (port, iso) = socks(route)
        val raw = transport.exchange(u, port, iso, HttpRaw.request(method, u, headers, body))
        val r = HttpRaw.parse(raw)
        host.log("$method ${u.host}${u.path.substringBefore('?')} ${if (route is RobloNet.Route.Tor) "tor" else "direct"} ${r.code}")
        return r
    }

    private suspend fun socks(route: RobloNet.Route): Pair<Int, String?> = when (route) {
        is RobloNet.Route.Tor -> (transport.torPort() ?: error("Tor is not connected")) to route.isolation
        else -> 0 to null
    }

    private fun submit(uuid: String, work: suspend () -> String) {
        if (closed) { reject(uuid, "closed"); return }
        scope.launch {
            val ok = lock.withLock { if (inFlight >= MAX_IN_FLIGHT) false else { inFlight++; true } }
            if (!ok) { reject(uuid, "Too many requests"); return@launch }
            try { resolve(uuid, work()) }
            catch (e: Throwable) { host.log("request failed: ${e.message}"); reject(uuid, "Request failed: ${e.message}") }
            finally { lock.withLock { inFlight-- } }
        }
    }

    // ---------------------------------------------------------------- WebSocket

    /**
     * The WebSocket protocol of the Roblosats client since 0.9.19 (roblosats a8cdecdf, as RoboSats
     * 98766cdb): the page opens each connection with a fresh [connectionId] (a UUID, also the id of
     * the promise answered once it is open); messages, closes and failures are reported with that id,
     * so two sockets to the same relay never step on each other and a late event of an old socket
     * can't reach the new one.
     */
    private fun openWS(connectionId: String, path: String) {
        if (!validUuid(connectionId)) return
        val target = net.rewrite(path)
        val route = net.route(target, RobloNet.isolationKey(target, emptyMap()))
        if (route is RobloNet.Route.Refused) { reject(connectionId, "Invalid URL"); return }
        if (connectionId in sockets.value || connectionId in opening.value) { reject(connectionId, "Connection id in use"); return }
        if (sockets.value.size + opening.value.size >= MAX_SOCKETS) { reject(connectionId, "Too many connections"); return }
        opening.update { it + connectionId }
        scope.launch {
            var me: Socket? = null
            try {
                val (port, iso) = socks(route)
                val s = transport.openWs(target, port, iso,
                    onText = { m -> if (current(connectionId) === me) onWs("onWSMessage", connectionId, m) },
                    onClosed = { err ->
                        // Only the socket still current for its id removes itself and tells the page.
                        if (removeIf(connectionId, me)) onWs(if (err != null) "onWsError" else "onWsClose", connectionId, null)
                    }) ?: error("WebSocket did not open")
                me = s
                val dropped = connectionId in cancelled.value
                if (closed || dropped) { s.close(); return@launch }
                put(connectionId, s)?.takeIf { it !== s }?.close()
                host.log("WS ${RobloNet.parse(path)?.host} ${if (route is RobloNet.Route.Tor) "tor" else "direct"} open")
                resolve(connectionId, connectionId)
            } catch (e: Throwable) {
                host.log("WebSocket failed: ${e.message}")
                reject(connectionId, "false")
            } finally {
                opening.update { it - connectionId }
                cancelled.update { it - connectionId }
            }
        }
    }

    /**
     * Sends [message] on the connection [connectionId]. The client's sendWsMessage(connectionId,
     * message) answers true/false synchronously on Android (false: no socket for that id, so the
     * page closes its connection and the pool reconnects). A WKWebView message handler can't answer
     * synchronously, so on iPhone the call returns undefined (the page treats only `=== false` as
     * closed) and the same thing is said asynchronously instead: no socket for the id, or a send that
     * failed, reports onWsClose / onWsError for that id, which closes the page's connection.
     */
    private fun sendWsMessage(connectionId: String, message: String) {
        if (!validUuid(connectionId)) return
        val s = current(connectionId)
        if (s == null) { if (connectionId !in opening.value) onWs("onWsClose", connectionId, null); return }
        scope.launch {
            if (!s.send(message) && removeIf(connectionId, s)) {
                runCatching { s.close() }
                onWs("onWsError", connectionId, null)
            }
        }
    }

    /** The page closed its connection [connectionId]: its native socket closes too (nothing is reported back). */
    private fun closeWS(connectionId: String) {
        if (!validUuid(connectionId)) return
        var s: Socket? = null
        sockets.update { m -> s = m[connectionId]; m - connectionId }
        if (s != null) { runCatching { s?.close() }; return }
        // Still opening: it is closed as soon as it opens.
        if (connectionId in opening.value) cancelled.update { if (it.size < MAX_SOCKETS * 2) it + connectionId else it }
    }

    private fun current(id: String) = sockets.value[id]
    private fun put(id: String, s: Socket): Socket? {
        var old: Socket? = null
        sockets.update { m -> old = m[id]; m + (id to s) }
        return old
    }
    private fun removeIf(id: String, s: Socket?): Boolean {
        var removed = false
        sockets.update { m -> if (s != null && m[id] === s) { removed = true; m - id } else { removed = false; m } }
        return removed
    }

    /** [connectionId] is always a checked UUID here: nothing of the page's but the id goes back into the script. */
    private fun onWs(fn: String, connectionId: String, message: String?) {
        if (!validUuid(connectionId) || closed) return
        val args = if (message == null) "'$connectionId'" else "'$connectionId', '${encodeForJavaScript(message)}'"
        host.evaluate("window.AndroidRobosats && window.AndroidRobosats.$fn($args)")
    }

    /** Every WebSocket ends now with an error (network lost, Clearnet mode changed): the page reconnects. */
    fun dropConnections() {
        sockets.value.values.forEach { runCatching { it.close() } }
    }

    /** The page goes away: every connection closes, nothing more is answered. */
    fun close() {
        closed = true
        RobloWallet.request.value?.let { RobloWallet.request.value = null }
        val all = sockets.getAndUpdate { emptyMap() }.values
        all.forEach { runCatching { it.close() } }
        scope.cancel()
    }

    private fun resolve(uuid: String, result: String) {
        if (!validUuid(uuid) || closed) return
        host.evaluate("window.AndroidRobosats && window.AndroidRobosats.onResolvePromise('$uuid', '${encodeForJavaScript(result)}')")
    }

    private fun reject(uuid: String, error: String) {
        if (!validUuid(uuid) || closed) return
        host.evaluate("window.AndroidRobosats && window.AndroidRobosats.onRejectPromise('$uuid', '${encodeForJavaScript(error)}')")
    }

    companion object {
        const val HANDLER = "kwroblo"
        val WALLET_FEATURES = listOf("walletPay", "walletPayInvoice", "walletAddress", "walletInvoice")
        val ASYNC = listOf("generateRoboname", "generateRobohash", "copyToClipboard", "shareText", "keepScreenOn", "getTorStatus",
            "getRecentLogs", "restart", "getEncryptedStorage", "setEncryptedStorage", "deleteEncryptedStorage", "sendRequest", "sendBinary",
            "getBinary", "sendText", "openWS", "sendWsMessage", "closeWS")
        const val MAX_IN_FLIGHT = 48
        const val MAX_SOCKETS = 32
        const val MAX_TEXT = 1_000_000
        /** Same as Android's WebView: "AndroidRobosats" picks the bridge clients, "Kilowallet/" the host. */
        fun userAgent(version: String) = "Mozilla/5.0 (iPhone) AndroidRobosats Kilowallet/$version (iOS)"
        const val CSP = "default-src 'self'; script-src 'self' 'unsafe-inline' 'wasm-unsafe-eval'; " +
            "style-src 'self' 'unsafe-inline'; img-src 'self' data: blob:; media-src 'self' data: blob:; " +
            "font-src 'self' data:; connect-src 'self' data: blob:; worker-src 'self' blob:; " +
            "object-src 'none'; base-uri 'self'; form-action 'none'; frame-src 'none'"
        private val UUID = Regex("^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$")

        fun validUuid(s: String?) = s != null && UUID.matches(s)

        fun encodeForJavaScript(input: String?): String {
            if (input == null) return ""
            val sb = StringBuilder(input.length + 16)
            for (c in input) when (c) {
                '\\' -> sb.append("\\\\"); '\'' -> sb.append("\\'"); '"' -> sb.append("\\\"")
                '\n' -> sb.append("\\n"); '\r' -> sb.append("\\r"); '\t' -> sb.append("\\t")
                '<' -> sb.append("\\u003C"); '>' -> sb.append("\\u003E"); '&' -> sb.append("\\u0026")
                '\u0000' -> {}
                ' ' -> sb.append("\\u2028"); ' ' -> sb.append("\\u2029")
                else -> sb.append(c)
            }
            return sb.toString()
        }

        fun parseHeaders(json: String): Map<String, String>? = runCatching {
            val o = Json.parseToJsonElement(json.ifBlank { "{}" }).jsonObject
            o.mapValues { (_, v) -> (v as? JsonPrimitive)?.content ?: v.toString() }
        }.getOrNull()

        /** {"json": <the answer>, "headers": {...}} as the client parses it; a non-JSON answer as a string. */
        fun wrapJson(body: String, headers: Map<String, String>): String {
            val t = body.trim()
            val json = if (t.isEmpty()) "null" else runCatching { Json.parseToJsonElement(t).toString() }.getOrElse { JsonPrimitive(body).toString() }
            val hs = JsonObject(headers.mapValues { JsonPrimitive(it.value) })
            return "{\"json\":$json, \"headers\": $hs}"
        }
    }
}
