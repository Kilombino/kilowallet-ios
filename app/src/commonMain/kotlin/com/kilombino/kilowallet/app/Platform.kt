package com.kilombino.kilowallet.app

import androidx.compose.ui.graphics.ImageBitmap
import com.kilombino.kilowallet.core.ark.ArkEngine
import com.kilombino.kilowallet.core.ark.ArkHost
import com.kilombino.kilowallet.core.chain.TransportFactory
import com.kilombino.kilowallet.core.kilojoin.WebSocketFactory
import com.kilombino.kilowallet.core.ln.LndEngine
import com.kilombino.kilowallet.core.ln.LndHost

/**
 * Where the recovery words live. On iOS: one Keychain item, readable only on this device while it
 * has a passcode, and only after Face ID / Touch ID / the passcode (`iosApp/iosApp/Keychain.swift`).
 * The words are never written anywhere else.
 */
interface SeedStore {
    fun hasSeed(): Boolean
    /** Store [secret]; calls back with an error message, or null on success. */
    fun save(secret: String, done: (String?) -> Unit)
    /** Ask the user to authenticate, then return the secret (or an error message). */
    fun load(reason: String, done: (secret: String?, error: String?) -> Unit)
    fun delete()
}

/** Non-secret settings (the wallet's public key, the server and its certificate pin). */
interface Prefs {
    fun get(key: String): String?
    fun put(key: String, value: String?)
    /** Writes what was put to disk now (a Kilojoin v6 pool this phone runs acknowledges only what is kept). */
    fun flush() {}
}

/**
 * The Lightning node's platform side: the engine (LND linked in as a library), its files and the
 * network, and the password its wallet file is encrypted with (iOS: a Keychain item readable
 * after the first unlock, with no Face ID, so the node can start by itself; it protects the
 * file at rest, the money is in keys that come from the recovery words).
 */
interface LightningPlatform {
    val engine: LndEngine
    val host: LndHost
    fun loadPassword(): String?
    /** Returns an error message, or null when stored. */
    fun savePassword(hex: String): String?
    fun deletePassword()
    /**
     * While a payment is on its way, leaving the app keeps the node running for the little time
     * iOS allows (a background task); [end] gives it back.
     */
    fun beginBackgroundWork(name: String): Any? = null
    fun endBackgroundWork(token: Any?) {}
    /**
     * An HTTP request (blocking) through Tor's SOCKS port [socks] when given (then plain http to a
     * .onion is allowed: the address is the server's key), else https directly: status and body.
     */
    fun request(method: String, url: String, body: String?, socks: Int?): Pair<Int, String> = host.http(method, url, body)
}

/**
 * Ark's platform side: the engine (the Paperclip/bark wallet linked in as a library), its folder,
 * the HTTP client to it and the store of its words (iOS: a Keychain item readable after the first
 * unlock, with no Face ID, so coins can be renewed when the app opens; the words open Ark only).
 */
interface ArkPlatform {
    val engine: ArkEngine
    val host: ArkHost
    /** While Ark works (a payment, a renewal), leaving the app keeps it going the little time iOS allows. */
    fun beginArkWork(name: String): Any? = null
    fun endArkWork(token: Any?) {}
    /**
     * A local notification at [atEpochSeconds] (null: cancel the one set before), to open the app
     * before an Ark coin expires: iOS does not let the wallet stay up to renew it by itself.
     */
    fun remind(atEpochSeconds: Long?, title: String, body: String) {}
    /** Ask iOS for a background run to renew Ark coins (it picks the time, usually while charging). */
    fun scheduleBackgroundRenewal() {}
}

/**
 * 🤖 ROBLO's platform side (iOS: a WKWebView with the bundled Roblosats client, its bridge and
 * Network.framework through Arti): the page, kept while the app runs, and its sealed store.
 */
interface RobloPlatform {
    /** The page (made the first time, kept while the user moves between HOT, WATCH and ROBLO). */
    @androidx.compose.runtime.Composable
    fun Page(modifier: androidx.compose.ui.Modifier)
    fun onScreen() {}
    fun offScreen() {}
    /** 1.8.11: whether the client has drawn its first screen (until then ROBLO shows "Opening Roblosats…"). */
    val ready: androidx.compose.runtime.State<Boolean> get() = RobloReadyWatch.ALWAYS
    /** 1.8.11: starts loading the client off screen (a tapped notice, behind the unlock prompt); nothing if it is loaded. */
    fun preload() {}
    /** A robot or an order is kept on this phone (the backup file then carries Roblosats' data). */
    fun hasRobots(): Boolean = false
    /** The wallet functions the page is offered now (walletPayInvoice and walletInvoice only with Lightning on this phone). */
    var features: List<String>
    /** Opens a link out of the client (Safari, or the wallet a lightning: link names). */
    fun openExternal(url: String) {}
    /** The client's data for the backup file (Android's .kab "roblo" section), or null when there is none. */
    fun exportData(): kotlinx.serialization.json.JsonObject? = null
    /** A backup file's "roblo" section put back (sealed again with this phone's key). */
    fun importData(o: kotlinx.serialization.json.JsonObject) {}
    /** Hold payments paid with the node, kept until they end. */
    val holds: com.kilombino.kilowallet.core.roblo.RobloHolds
    /** A local notification at [atEpochSeconds] about a held payment (null: remove it). */
    fun remind(atEpochSeconds: Long?, title: String, body: String) {}
    /** Roblosats' notices with the app in the background (iOS: a background refresh when iOS decides); asks to notify when turned on. */
    fun scheduleNotices(on: Boolean) {}
    /** A notice tapped: the order the page opens next ({path, robot}). */
    fun navigate(navigation: String) {}
    /** The notice the user tapped to open the app ({path, robot}), once; null when none. */
    fun takeTapped(): String? = null
    /** Screenshot runs on the regtest lab only: [body] as an async function in the page, its result as text. */
    fun evalAsync(body: String, done: (String) -> Unit) = done("ERR:not here")
    /** Screenshot runs on the regtest lab only: a POST to the lab's control, its answer (null: not reached). */
    fun labHttp(path: String, body: String): String? = null
}

interface AppPlatform {
    val seeds: SeedStore
    val prefs: Prefs
    val transports: TransportFactory
    /**
     * A small secret kept apart from the settings (your node's RPC login): iOS keeps it in the
     * Keychain, on this device only, readable after the first unlock. Elsewhere, in [prefs].
     */
    fun secretGet(name: String): String? = prefs.get("secret.$name")
    fun secretPut(name: String, value: String?) = prefs.put("secret.$name", value)
    /** WebSockets to the pools' nostr relay (iOS: URLSessionWebSocketTask, iosApp/iosApp/RelaySocket.swift). */
    val sockets: WebSocketFactory get() = WebSocketFactory { _, _ -> error("no WebSocket on this platform") }
    /** "Face ID", "Touch ID" or "your passcode": what unlocks the words on this device. */
    val unlockName: String
    /** The device's time zone, as seconds east of UTC now (times shown as the user's clock reads them). */
    fun utcOffsetSeconds(): Int = 0
    /** A QR code image for [text], or null if this platform cannot draw one. */
    fun qrImage(text: String): ImageBitmap?
    val canScanQr: Boolean
    /** Open the camera and call back with what the QR code said (null if cancelled). */
    fun scanQr(done: (String?) -> Unit)
    /**
     * Read an animated QR: the camera stays open and every new code goes to [onPart] until it
     * returns true (complete); [onEnd] when the camera closes. Without it, one code per scan.
     */
    fun scanQrParts(onPart: (String) -> Boolean, onEnd: () -> Unit) {
        scanQr { t -> if (t != null) onPart(t); onEnd() }
    }
    /**
     * Play a short sound ([wav]: a payment chime, 1.7.7). iOS: AVAudioPlayer, ambient (it mixes with
     * other audio and follows the silent switch); elsewhere nothing.
     */
    fun playSound(wav: ByteArray) {}
    /** Screenshot mode for CI: which screen to set up with a throwaway demo wallet, or null. */
    val demoScreen: String?
    /** Screenshot mode: tell the CI script the screen has settled. */
    fun markReady(name: String) {}
    val appVersion: String
    /**
     * HTTPS GET of [url] (the price feed only), calling back with the body of a 200 answer, or
     * null. On iOS: URLSession (iosApp/iosApp/Bridge.swift).
     */
    fun httpGet(url: String, done: (String?) -> Unit) = done(null)
    /** Save [data] as [name] where the user chooses; calls back with null when saved, else why not ("cancelled"). */
    fun saveFile(name: String, data: ByteArray, done: (String?) -> Unit) = done("Saving files is not available here.")
    /** Let the user pick a file; calls back with its bytes, or null when cancelled. */
    fun openFile(done: (ByteArray?) -> Unit) = done(null)
    /** The Lightning node, or null where it is not available (desktop, screenshot demos). */
    val lightning: LightningPlatform? get() = null
    /** Ark, or null where it is not available (desktop, screenshot demos). */
    val ark: ArkPlatform? get() = null
    /** A screenshot run on a regtest lab (KW_LAB, Debug builds only): its settings; null in every normal run. */
    val labConfig: Map<String, String>? get() = null
    /** 🤖 ROBLO (the Roblosats client), or null where it is not available (desktop, iOS 16). */
    val roblo: RobloPlatform? get() = null
    /**
     * Turn the background balance check on or off (iOS: BGAppRefreshTask, when iOS decides; asks
     * for permission to notify when turned on).
     */
    fun scheduleBalanceWatch(on: Boolean) {}
    /**
     * Settings → Notifications (Android 1.7.9) on or off: iOS's background refresh is asked for while
     * any alert is set, and permission to notify is asked when the first one is turned on.
     */
    fun scheduleAlerts(on: Boolean) {}
    /**
     * One of those alerts as a local notification now. [id]: the same event replaces the one shown
     * before (one notification for every block); [sound] off shows it quietly.
     */
    fun notifyAlert(id: String, title: String, body: String, sound: Boolean) {}
    /** Calls [action] each time the app comes back to the foreground (iOS: after being suspended). */
    fun onForeground(action: () -> Unit) {}
    /**
     * A JoinBlaket directory connection through Tor's SOCKS port [socksPort]: a plain line stream
     * with no read timeout (the round waits minutes for the user and the makers). iOS:
     * Network.framework through Arti (iOS 17 or later). Null where there is none.
     */
    fun directoryTransport(socksPort: Int): com.kilombino.kilowallet.core.joinblaket.DirectoryTransport? = null
    /**
     * While a JoinBlaket round runs, leaving the app keeps it going the little time iOS allows (a
     * background task). Named apart from LightningPlatform's: Kotlin/Native renames an exported
     * selector two interfaces share.
     */
    fun beginJoinBlaketWork(name: String): Any? = null
    fun endJoinBlaketWork(token: Any?) {}
}
