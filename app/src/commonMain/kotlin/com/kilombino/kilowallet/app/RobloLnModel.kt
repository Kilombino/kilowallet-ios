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
     * [onFailed] when it never gets there. Then followed to its end, kept across restarts. An invoice this
     * wallet is already paying, with no HTLC of it seen out yet, is never paid again nor reported locked:
     * [onPending] says so, and its follow-up answers [onLocked] or [onFailed] when it knows (Android 1.8.6).
     */
    @OptIn(kotlin.time.ExperimentalTime::class)
    fun pay(bolt11: String, order: String, onLocked: () -> Unit, onFailed: (String) -> Unit, onPending: (String) -> Unit = onFailed) {
        scope.launch {
            val req = runCatching { Lnd.decode(bolt11) }.getOrElse { onFailed("Not a Lightning invoice: ${it.message}"); return@launch }
            if (!req.blake2b) { onFailed("This invoice is not for Bitcoin (BLAKE2b)."); return@launch }
            val owned = holds.owns(req.hash)
            if (owned || req.hash in following.value) {
                if (holds.held().firstOrNull { it.hash == req.hash }?.locked == true) { onLocked(); return@launch }
                waitFor(req.hash, Waiter(onLocked, onFailed))
                onPending(PENDING)
                if (owned && Lnd.running && start(req.hash))
                    scope.launch { ended(req.hash, runCatching { Lnd.trackHold(req.hash) { locked(req.hash) } }.exceptionOrNull()) }
                return@launch
            }
            if (!start(req.hash)) { waitFor(req.hash, Waiter(onLocked, onFailed)); onPending(PENDING); return@launch }
            holds.keep(RobloHolds.Held(req.hash, order, req.sats, nowS(), false))
            reminder()
            val work = platform.lightning?.beginBackgroundWork("Roblosats lock")
            var answered = false
            val r = runCatching {
                Lnd.payHold(bolt11, lightning.feeLimit(req.sats)) {
                    locked(req.hash)
                    platform.lightning?.endBackgroundWork(work)
                    if (!answered) { answered = true; onLocked() }
                }
            }
            platform.lightning?.endBackgroundWork(work)
            r.onFailure { e -> if (!answered) { answered = true; onFailed(Lnd.payError(e)) } }
            ended(req.hash, r.exceptionOrNull())
        }
    }

    /** A sheet waiting on a payment already under way. */
    private class Waiter(val onLocked: () -> Unit, val onFailed: (String) -> Unit)
    private val waiters = kotlinx.coroutines.flow.MutableStateFlow<Map<String, List<Waiter>>>(emptyMap())

    private fun waitFor(hash: String, w: Waiter) {
        while (true) { val cur = waiters.value; if (waiters.compareAndSet(cur, cur + (hash to (cur[hash].orEmpty() + w)))) return }
    }
    private fun takeWaiters(hash: String): List<Waiter> {
        while (true) { val cur = waiters.value; val mine = cur[hash] ?: return emptyList(); if (waiters.compareAndSet(cur, cur - hash)) return mine }
    }

    /** An HTLC of [hash] is out: kept as locked, and whoever waits for it is told. */
    @OptIn(kotlin.time.ExperimentalTime::class)
    private fun locked(hash: String) {
        holds.held().firstOrNull { it.hash == hash }?.let { if (!it.locked) holds.keep(it.copy(locked = true)) }
        takeWaiters(hash).forEach { runCatching { it.onLocked() } }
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
        if (!Lnd.running) return
        for (h in holds.held()) {
            if (!start(h.hash)) continue
            scope.launch { ended(h.hash, runCatching { Lnd.trackHold(h.hash) { locked(h.hash) } }.exceptionOrNull()) }
        }
    }

    /** Settled or finally failed: closed. No outcome (the node stopped): kept, followed again later. */
    private fun ended(hash: String, outcome: Throwable?) {
        stop(hash)
        if (RobloHolds.keepFollowing(outcome)) return
        // Charged (it was locked, then settled) or finally failed (nothing locked any more): a waiting sheet hears which.
        takeWaiters(hash).forEach { w -> runCatching { if (outcome == null) w.onLocked() else w.onFailed(Lnd.payError(outcome)) } }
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

    companion object {
        const val REMIND_S = 6 * 3600L
        /** What the sheet says for an invoice this wallet is already paying, before its HTLC is out. */
        const val PENDING = "This invoice is already being paid from this wallet, and isn't locked yet. Don't pay it again: " +
            "this says so by itself once it is locked, or why not."
    }
}
