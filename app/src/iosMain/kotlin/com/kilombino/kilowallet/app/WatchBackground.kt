package com.kilombino.kilowallet.app

import com.kilombino.kilowallet.app.i18n.I18n
import com.kilombino.kilowallet.app.i18n.phoneLanguages
import com.kilombino.kilowallet.core.tor.Tor
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

private val watchScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

/**
 * iOS's background refresh for balance alerts (BGAppRefreshTask, iosApp/iosApp/BalanceWatch.swift):
 * the kept addresses against the server, one notification per change, in the app's language; then
 * the alerts of Settings → Notifications ([ChainAlerts.inBackground]).
 * Swift: `WatchBackgroundKt.balanceWatchInBackground(bridge:done:)`.
 */
@OptIn(kotlin.time.ExperimentalTime::class)
fun balanceWatchInBackground(bridge: IosBridge, done: (Boolean) -> Unit) {
    watchScope.launch {
        val ok = runCatching {
            val platform = IosPlatform(bridge, null)
            Tor.electrum = platform.prefs.get("tor.electrum") == "1"
            runCatching { I18n.init(platform.prefs, phoneLanguages()); I18n.ensure(I18n.lang.value) }
            val balance = runCatching {
                for (n in BalanceWatch.check(platform)) {
                    val body = BalanceWatch.inUnit(platform.prefs, I18n.tr(n.body))
                    // 1.8.13: a move between the phone's wallets keeps one notification per transaction (its id).
                    if (n.id != null) bridge.alertNotify(n.id, I18n.tr(n.title), body, true) else bridge.watchNotify(I18n.tr(n.title), body)
                }
            }
            // Settings → Notifications (Android 1.7.9): the price feed and the BTC server, one look each.
            val alerts = runCatching {
                val p = platform.prefs
                val now = kotlin.time.Clock.System.now().toEpochMilliseconds()
                val shown = ChainAlerts.inBackground(p, platform.transports, now) { url ->
                    val r = bridge.httpRequest("GET", url, null)
                    if (r.status() == 200) r.body() else null
                }
                for (a in shown) bridge.alertNotify(a.id, BalanceWatch.inUnit(p, I18n.tr(a.title)), BalanceWatch.inUnit(p, I18n.tr(a.body)), a.sound)
            }
            balance.isSuccess && alerts.isSuccess
        }.getOrDefault(false)
        done(ok)
    }
}
