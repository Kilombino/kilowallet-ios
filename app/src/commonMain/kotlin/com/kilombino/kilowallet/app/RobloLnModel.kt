package com.kilombino.kilowallet.app

import com.kilombino.kilowallet.core.ln.Lnd
import com.kilombino.kilowallet.core.platform.ioDispatcher
import com.kilombino.kilowallet.core.roblo.RobloHolds
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * Roblosats' hold invoices paid with the node (Android's `roblo/RobloLn.kt`): each one is kept
 * ([RobloHolds]) from the moment it is sent until it ends: charged (the coordinator settled it) or
 * returned (cancelled: the bond came back). After a restart, or when the node is up again, each one
 * is followed again (LND kept it in flight). While one is held the node is started whenever the app
 * opens, and iOS is asked for its little background time while the lock is being sent; with the
 * app closed a reminder asks to open it now and then.
 */
class RobloLnModel(private val platform: AppPlatform, private val lightning: LightningModel, private val holds: RobloHolds) {
    private val scope = CoroutineScope(SupervisorJob() + ioDispatcher)
    private val following = kotlinx.coroutines.flow.MutableStateFlow<Set<String>>(emptySet())

    fun held() = holds.held()
    fun live() = holds.live()

    @OptIn(kotlin.time.ExperimentalTime::class)
    private fun nowS() = kotlin.time.Clock.System.now().epochSeconds

    /**
     * Pays [bolt11] for [order]: [onLocked] once its HTLC is out (the coordinator sees it locked),
     * [onFailed] when it never gets there. Then followed to its end, kept across restarts.
     */
    @OptIn(kotlin.time.ExperimentalTime::class)
    fun pay(bolt11: String, order: String, onLocked: () -> Unit, onFailed: (String) -> Unit) {
        scope.launch {
            val req = runCatching { Lnd.decode(bolt11) }.getOrElse { onFailed("Not a Lightning invoice: ${it.message}"); return@launch }
            if (!req.blake2b) { onFailed("This invoice is not for Bitcoin (BLAKE2b)."); return@launch }
            if (holds.owns(req.hash) || !start(req.hash)) { onLocked(); return@launch }
            holds.keep(RobloHolds.Held(req.hash, order, req.sats, nowS(), false))
            reminder()
            val work = platform.lightning?.beginBackgroundWork("Roblosats lock")
            var answered = false
            val r = runCatching {
                Lnd.payHold(bolt11, lightning.feeLimit(req.sats)) {
                    holds.keep(RobloHolds.Held(req.hash, order, req.sats, nowS(), true))
                    platform.lightning?.endBackgroundWork(work)
                    if (!answered) { answered = true; onLocked() }
                }
            }
            platform.lightning?.endBackgroundWork(work)
            r.onFailure { e -> if (!answered) { answered = true; onFailed(Lnd.payError(e)) } }
            ended(req.hash, r.exceptionOrNull())
        }
    }

    /** True when [hash] was not followed yet (now it is). */
    private fun start(hash: String): Boolean {
        while (true) {
            val cur = following.value
            if (hash in cur) return false
            if (following.compareAndSet(cur, cur + hash)) return true
        }
    }
    private fun stop(hash: String) { while (true) { val cur = following.value; if (following.compareAndSet(cur, cur - hash)) return } }

    /** The node is up: each held payment not followed yet is followed to its end. */
    @OptIn(kotlin.time.ExperimentalTime::class)
    fun resume() {
        if (lightning.status.value !is LightningModel.Status.Running) return
        for (h in holds.held()) {
            if (!start(h.hash)) continue
            scope.launch { ended(h.hash, runCatching { Lnd.trackHold(h.hash) }.exceptionOrNull()) }
        }
    }

    /** Settled or finally failed: closed. No outcome (the node stopped): kept, followed again later. */
    private fun ended(hash: String, outcome: Throwable?) {
        stop(hash)
        if (RobloHolds.keepFollowing(outcome)) return
        holds.drop(hash)
        reminder()
        scope.launch { runCatching { lightning.refresh() } }
    }

    /** With a payment held, the app closed: a reminder to open it (the node follows the lock only while it runs). */
    @OptIn(kotlin.time.ExperimentalTime::class)
    fun reminder() {
        val r = platform.roblo ?: return
        if (holds.live()) r.remind(nowS() + REMIND_S, "Kilowallet · Roblosats",
            com.kilombino.kilowallet.app.i18n.I18n.tr("A Roblosats payment is locked in your Lightning channel: open Kilowallet so your node can follow it."))
        else r.remind(null, "", "")
    }

    companion object { const val REMIND_S = 6 * 3600L }
}
