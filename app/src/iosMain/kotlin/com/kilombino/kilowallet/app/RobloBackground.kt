package com.kilombino.kilowallet.app

import com.kilombino.kilowallet.app.i18n.I18n
import com.kilombino.kilowallet.app.i18n.phoneLanguages
import com.kilombino.kilowallet.core.ln.Lnd
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

private val robloBackground = CoroutineScope(SupervisorJob() + Dispatchers.Default)

/**
 * iOS's background refresh for Roblosats' notices (BGAppRefreshTask, iosApp/iosApp/RobloWeb.swift):
 * one look at the coordinators' relays through Tor, each new notice of the robots shown once.
 * Swift: `RobloBackgroundKt.robloNoticesInBackground(bridge:done:)`.
 */
fun robloNoticesInBackground(bridge: IosBridge, done: (Boolean) -> Unit) {
    robloBackground.launch {
        val ok = runCatching {
            val platform = IosPlatform(bridge, null)
            val roblo = platform.roblo as? IosRoblo ?: return@runCatching true
            runCatching { I18n.init(platform.prefs, phoneLanguages()); I18n.ensure(I18n.lang.value) }
            roblo.lookNow(timeoutMs = 12_000)
            true
        }.getOrDefault(false)
        done(ok)
    }
}

/**
 * iOS's background run while a Roblosats payment is held in a channel (BGProcessingTask): the node
 * started (when it is not running already in this process) and each held payment followed for up
 * to [waitS] seconds, so the node answers its peer when the coordinator settles or returns it.
 * True when no payment is held any more. Swift: `RobloBackgroundKt.robloHoldInBackground(bridge:waitS:done:)`.
 */
fun robloHoldInBackground(bridge: IosBridge, waitS: Int, done: (Boolean) -> Unit) {
    robloBackground.launch {
        val ok = runCatching {
            val platform = IosPlatform(bridge, null)
            val roblo = platform.roblo ?: return@runCatching true
            if (!roblo.holds.live()) return@runCatching true
            val ln = LightningModel(platform)
            if (!Lnd.running) ln.resume()
            val up = withTimeoutOrNull(waitS * 600L) { ln.status.first { it is LightningModel.Status.Running || it is LightningModel.Status.Failed } }
            if (up !is LightningModel.Status.Running) return@runCatching false
            val r = RobloLnModel(platform, ln, roblo.holds)
            r.resume()
            val until = waitS * 1000L
            var waited = 0L
            while (waited < until && r.live()) { delay(5_000); waited += 5_000 }
            r.reminder()
            !r.live()
        }.getOrDefault(false)
        done(ok)
    }
}
