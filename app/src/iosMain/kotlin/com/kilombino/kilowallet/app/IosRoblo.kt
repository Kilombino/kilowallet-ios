package com.kilombino.kilowallet.app

import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.UIKitInteropInteractionMode
import androidx.compose.ui.viewinterop.UIKitInteropProperties
import androidx.compose.ui.viewinterop.UIKitView
import com.kilombino.kilowallet.core.crypto.Hashes
import com.kilombino.kilowallet.core.crypto.Hashes.toHex
import com.kilombino.kilowallet.core.platform.secureRandomBytes
import com.kilombino.kilowallet.core.roblo.RobloBridge
import com.kilombino.kilowallet.core.roblo.RobloNet
import com.kilombino.kilowallet.core.roblo.RobloStore
import com.kilombino.kilowallet.core.roblo.RobloWatch
import com.kilombino.kilowallet.core.tor.Tor
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import platform.Foundation.NSUserDefaults

/**
 * 🤖 ROBLO on iPhone (Android's `roblo/RobloWeb.kt`): the page (iosApp/iosApp/RobloWeb.swift),
 * made the first time the tab opens and kept while the user moves between HOT, WATCH and ROBLO
 * (an order page keeps its state and connections); ended after [IDLE_MS] off screen, or when iOS
 * ends its web process (a new one then opens with the tab). Its bridge is the shared
 * [RobloBridge]: storage sealed under a Keychain key, every request through Kilowallet's Tor on a
 * circuit per robot (Network.framework through Arti's SOCKS port, iOS 17 or later).
 */
class IosRoblo(private val bridge: IosBridge, private val demo: String?, private val lab: Map<String, String>? = null) : RobloPlatform {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val logs = ArrayDeque<String>()
    private var page: IosRobloPage? = null
    private var robloBridge: RobloBridge? = null
    private var idle: Job? = null
    /** Bumped when the page is ended: the screen makes a new view for the new page. */
    private val generation = mutableIntStateOf(0)

    /** 1.8.11 (Kilombino TG 20308): whether the client has drawn; reset on every (re)load of the page. */
    private val readyWatch = RobloReadyWatch(
        ask = { body, done -> page?.evaluateAsync(body) { r -> scope.launch { done(r) } } ?: done("ERR:no page") },
        later = { ms, block -> scope.launch { delay(ms); block() } },
    )
    override val ready: androidx.compose.runtime.State<Boolean> get() = readyWatch.ready

    override var features: List<String> = RobloBridge.WALLET_FEATURES

    private val kv: RobloStore.KeyValues = if (demo != null) object : RobloStore.KeyValues {
        private val m = HashMap<String, String>()
        override fun get(key: String) = m[key]
        override fun put(key: String, value: String) { m[key] = value }
        override fun remove(key: String) { m.remove(key) }
        override fun keys() = m.keys.toSet()
    } else object : RobloStore.KeyValues {
        private val d = NSUserDefaults.standardUserDefaults
        override fun get(key: String): String? = d.stringForKey("kw.roblo.$key")
        override fun put(key: String, value: String) = d.setObject(value, forKey = "kw.roblo.$key")
        override fun remove(key: String) = d.removeObjectForKey("kw.roblo.$key")
        override fun keys(): Set<String> = d.dictionaryRepresentation().keys.mapNotNull { (it as? String)?.takeIf { k -> k.startsWith("kw.roblo.") }?.removePrefix("kw.roblo.") }.toSet()
    }

    private var demoKey: ByteArray? = null

    /** The store's key: 32 random bytes in the Keychain (this device only, after first unlock, no Face ID). */
    private fun key(): ByteArray? {
        if (demo != null) return demoKey ?: secureRandomBytes(32).also { demoKey = it }
        bridge.secretLoad(KEY)?.let { h -> return runCatching { Hashes.hexToBytes(h) }.getOrNull()?.takeIf { it.size == 32 } }
        val k = secureRandomBytes(32)
        if (bridge.secretSave(KEY, k.toHex()) != null) return null
        return k
    }

    val store = RobloStore(kv, RobloStore.XSealer(::key))

    override val holds = com.kilombino.kilowallet.core.roblo.RobloHolds(kv)

    override fun remind(atEpochSeconds: Long?, title: String, body: String) {
        if (demo != null) return
        bridge.robloRemind(atEpochSeconds ?: 0, title, body)
    }

    private var noticesJob: Job? = null

    /** Background refresh on (iOS decides when), and a look every few minutes while the app is open. */
    override fun scheduleNotices(on: Boolean) {
        bridge.robloNoticesSchedule(on)
        noticesJob?.cancel(); noticesJob = null
        if (!on || demo != null) return
        noticesJob = scope.launch(Dispatchers.Default) {
            delay(20_000)
            while (true) {
                // The page on screen shows its own news; the watcher covers the other tabs.
                if (page == null || !shown) runCatching { lookNow() }
                delay(FOREGROUND_LOOK_MS)
            }
        }
    }

    override fun navigate(navigation: String) {
        pendingNav = navigation
        // The page open already: the client takes it when told (onNavigationIntent, as on Android).
        page?.evaluate("window.__kwNavigate && window.__kwNavigate('" + RobloBridge.encodeForJavaScript(navigation) + "');" +
            "window.AndroidRobosats && window.AndroidRobosats.onNavigationIntent && window.AndroidRobosats.onNavigationIntent()")
    }

    private var pendingNav: String = ""
    private var shown = false

    /** A tapped notice left by iOS (iosApp: the notification delegate), once. */
    override fun takeTapped(): String? = if (demo != null) null else bridge.robloTakeTapped()?.takeIf { it.isNotEmpty() }

    /**
     * One look at the coordinators' relays (blocking, up to [timeoutMs] per relay): the robots' new
     * notices shown as local notifications. Tor is started if needed; without it nothing is asked.
     */
    @OptIn(kotlin.time.ExperimentalTime::class)
    fun lookNow(timeoutMs: Long = 20_000): Int {
        if (!RobloWatch.enabled(store)) return 0
        val port = kotlinx.coroutines.runBlocking { if (!Tor.available) null else Tor.startAndWait(90_000) } ?: return 0
        return RobloWatch.lookOnce(store, kotlin.time.Clock.System.now().epochSeconds, fetch = { relay, request, onMessage ->
            val route = net.route(relay, "anon")
            if (route is RobloNet.Route.Refused) return@lookOnce false
            val done = kotlinx.coroutines.CompletableDeferred<Unit>()
            val ws = runCatching {
                transport.openWs(relay, if (route is RobloNet.Route.Tor) port else 0, (route as? RobloNet.Route.Tor)?.isolation,
                    onText = { m -> if (onMessage(m)) done.complete(Unit) }, onClosed = { done.complete(Unit) })
            }.getOrNull() ?: return@lookOnce false
            ws.send(request)
            kotlinx.coroutines.runBlocking { kotlinx.coroutines.withTimeoutOrNull(timeoutMs) { done.await() } }
            ws.close()
            true
        }) { n -> bridge.robloNotify(n.title, n.body, n.navigation ?: "", n.needsYou) }
    }

    override fun hasRobots(): Boolean = store.hasRobots()

    override fun openExternal(url: String) = bridge.openExternal(url)

    override fun exportData(): kotlinx.serialization.json.JsonObject? = runCatching { store.export() }.getOrNull()
        ?.takeIf { ((it["items"] as? kotlinx.serialization.json.JsonObject)?.size ?: 0) > 0 }

    override fun importData(o: kotlinx.serialization.json.JsonObject) { store.import(o) }

    private fun log(line: String) {
        val l = line.take(400)
        if (demo != null) println("KW roblo: $l")
        if (logs.size >= 300) logs.removeFirst()
        logs.addLast(l)
    }

    private val net = RobloNet(clearnet = { store.clearnet() }, clearnetHosts = { store.clearnetHosts() },
        lab = lab?.let { l -> mapOf((l["kilobot"] ?: "") to (l["onion"] ?: "")) } ?: emptyMap())

    override fun evalAsync(body: String, done: (String) -> Unit) { page?.evaluateAsync(body, done) ?: done("ERR:no page") }

    /** The lab's control (http on its onion, port 8080), through Tor: the screenshot run's lab driver. */
    override fun labHttp(path: String, body: String): String? {
        val onion = lab?.get("onion") ?: return null
        val port = kotlinx.coroutines.runBlocking { Tor.startAndWait(120_000) } ?: return null
        val u = RobloNet.parse("http://$onion:8080$path") ?: return null
        return runCatching {
            val raw = transport.exchange(u, port, "roblo:lab-control",
                com.kilombino.kilowallet.core.roblo.HttpRaw.request("POST", u, mapOf("Content-Type" to "application/json"), body.encodeToByteArray()))
            com.kilombino.kilowallet.core.roblo.HttpRaw.parse(raw).text()
        }.getOrNull()
    }

    private val transport = object : RobloBridge.Transport {
        override suspend fun torPort(): Int? = if (!Tor.available) null else Tor.startAndWait(120_000)

        override fun exchange(u: RobloNet.Url, socksPort: Int, isolation: String?, request: ByteArray): ByteArray {
            val r = bridge.robloExchange(u.host, u.port, u.tls, socksPort, isolation, request.toNSData(), 120_000)
            r.error()?.let { throw IllegalStateException(it) }
            return r.data()?.toBytes() ?: throw IllegalStateException("no answer")
        }

        override fun openWs(url: String, socksPort: Int, isolation: String?, onText: (String) -> Unit, onClosed: (String?) -> Unit): RobloBridge.Socket? {
            val u = RobloNet.parse(url) ?: return null
            val l = object : IosSocketListener {
                override fun onText(text: String) = onText(text)
                override fun onPong() {}
                override fun onClosed(error: String?) = onClosed(error)
            }
            val ws = when {
                u.scheme == "ws" && u.host.endsWith(".onion") && socksPort > 0 -> bridge.openOnionWebSocket(url, l, socksPort, isolation)
                u.scheme == "wss" -> bridge.openWebSocketVia(url, l, socksPort, isolation)
                else -> throw IllegalStateException("only ws:// to an onion, or wss://")
            }
            ws.error()?.let { ws.close(); throw IllegalStateException(it) }
            // Kept alive as Android's (a ping every 20 s): a dead circuit shows up as a failed ping.
            val pinger = scope.launch(Dispatchers.Default) {
                while (true) { delay(20_000); if (!ws.ping()) { ws.close(); break } }
            }
            return object : RobloBridge.Socket {
                override fun send(text: String) = ws.send(text)
                override fun close() { pinger.cancel(); ws.close() }
            }
        }
    }

    private inner class Host : RobloBridge.Host {
        override fun evaluate(js: String) { page?.evaluate(js) }
        override fun copyToClipboard(text: String) = bridge.clipboardSet(text)
        override fun share(text: String) = bridge.shareText(text)
        override fun keepScreenOn(on: Boolean) = bridge.keepScreenOn(on)
        override fun reload() { scope.launch { readyWatch.reset(); page?.reload() } }
        override fun torStatus(): String = when { !Tor.available -> "OFF"; Tor.running -> "ON"; else -> "STARTING" }
        override fun appVersion(): String = bridge.appVersion().substringBefore(' ')
        override fun recentLogs(): String = logs.joinToString("\n")
        override fun log(line: String) = this@IosRoblo.log(line)
        override fun features(): List<String> = this@IosRoblo.features
        override fun takeNavigation(): String = pendingNav.also { pendingNav = "" }
        override fun device(): String = "iPhone"
    }

    private val listener = object : IosRobloListener {
        override fun onMessage(body: String) {
            val b = robloBridge ?: return
            if (!b.dispatch(body)) log("refused a message of the page")
        }
        override fun onLog(line: String) = log(line)
        override fun onExternal(url: String) = bridge.openExternal(url)
        override fun onLoaded() {
            log("client loaded")
            scope.launch { readyWatch.pageLoaded() }
            val d = demo?.substringBefore('@') ?: return
            if (d == "roblo" || d == "roblo-live") scope.launch {
                // The client draws its first screen; the live one waits for the book through Tor.
                delay(if (d == "roblo-live") 150_000 else 8_000)
                bridge.markReady(d)
            }
        }
        override fun onEnded() { scope.launch { end("ended by iOS") } }
    }

    private fun obtain(): IosRobloPage? {
        idle?.cancel(); idle = null
        page?.let { return it }
        if (demo == "roblo-live" || demo == null || lab != null) scope.launch(Dispatchers.Default) { runCatching { Tor.startAndWait(120_000) } }
        val b = RobloBridge(Host(), store, net, transport)
        readyWatch.reset()
        val p = bridge.robloOpen(b.script(), RobloBridge.userAgent(bridge.appVersion().substringBefore(' ')), RobloBridge.CSP, lab != null, listener) ?: return null
        robloBridge = b
        page = p
        return p
    }

    private fun end(why: String) {
        log("page ended: $why")
        robloBridge?.close(); robloBridge = null
        page?.close(); page = null
        readyWatch.reset()
        generation.intValue++
    }

    @OptIn(ExperimentalComposeUiApi::class)
    @Composable
    override fun Page(modifier: Modifier) {
        key(generation.intValue) {
            val p = obtain() ?: return@key
            // 1.8.11: the page stays hidden under "Opening Roblosats…" until the client has drawn.
            val shownNow = readyWatch.ready.value
            UIKitView(
                factory = { p.view().also { it.removeFromSuperview() } },
                modifier = modifier,
                update = { v -> v.hidden = !shownNow },
                properties = UIKitInteropProperties(interactionMode = UIKitInteropInteractionMode.NonCooperative, isNativeAccessibilityEnabled = true),
            )
        }
    }

    override fun onScreen() { shown = true; idle?.cancel(); idle = null }

    /** 1.8.11: a tapped notice loads the client behind the unlock prompt (off screen until the tab shows); once. */
    override fun preload() {
        if (page != null) return
        if (obtain() != null && !shown) offScreen()
    }

    override fun offScreen() {
        shown = false
        idle?.cancel()
        idle = scope.launch { delay(IDLE_MS); end("off screen for ${IDLE_MS / 60_000} min") }
    }

    companion object {
        const val KEY = "roblo.key"
        const val IDLE_MS = 10 * 60_000L
        const val FOREGROUND_LOOK_MS = 5 * 60_000L
    }
}
