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
class IosRoblo(private val bridge: IosBridge, private val demo: String?) : RobloPlatform {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val logs = ArrayDeque<String>()
    private var page: IosRobloPage? = null
    private var robloBridge: RobloBridge? = null
    private var idle: Job? = null
    /** Bumped when the page is ended: the screen makes a new view for the new page. */
    private val generation = mutableIntStateOf(0)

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

    private val net = RobloNet(clearnet = { store.clearnet() }, clearnetHosts = { store.clearnetHosts() })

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
        override fun reload() { scope.launch { page?.reload() } }
        override fun torStatus(): String = when { !Tor.available -> "OFF"; Tor.running -> "ON"; else -> "STARTING" }
        override fun appVersion(): String = bridge.appVersion().substringBefore(' ')
        override fun recentLogs(): String = logs.joinToString("\n")
        override fun log(line: String) = this@IosRoblo.log(line)
        override fun features(): List<String> = this@IosRoblo.features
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
        if (demo == "roblo-live" || demo == null) scope.launch(Dispatchers.Default) { runCatching { Tor.startAndWait(120_000) } }
        val b = RobloBridge(Host(), store, net, transport)
        val p = bridge.robloOpen(b.script(), RobloBridge.userAgent(bridge.appVersion().substringBefore(' ')), RobloBridge.CSP, listener) ?: return null
        robloBridge = b
        page = p
        return p
    }

    private fun end(why: String) {
        log("page ended: $why")
        robloBridge?.close(); robloBridge = null
        page?.close(); page = null
        generation.intValue++
    }

    @OptIn(ExperimentalComposeUiApi::class)
    @Composable
    override fun Page(modifier: Modifier) {
        key(generation.intValue) {
            val p = obtain() ?: return@key
            UIKitView(
                factory = { p.view().also { it.removeFromSuperview() } },
                modifier = modifier,
                properties = UIKitInteropProperties(interactionMode = UIKitInteropInteractionMode.NonCooperative, isNativeAccessibilityEnabled = true),
            )
        }
    }

    override fun onScreen() { idle?.cancel(); idle = null }

    override fun offScreen() {
        idle?.cancel()
        idle = scope.launch { delay(IDLE_MS); end("off screen for ${IDLE_MS / 60_000} min") }
    }

    companion object {
        const val KEY = "roblo.key"
        const val IDLE_MS = 10 * 60_000L
    }
}
