package com.kilombino.kilowallet.core.kilojoin

import com.kilombino.kilowallet.core.platform.ioDispatcher
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonObject
import kotlin.concurrent.Volatile

/**
 * Several Kilojoin relays used as one (Android's `coinjoin/RelayPool.kt`): the same calls as
 * [RelayClient], over every relay of [urls].
 *
 * - [connect] opens them all at once and returns when every one has answered, or [GRACE_MS] after
 *   the first is up (a slow .onion goes on connecting and joins when it can). It throws only when
 *   none could be reached.
 * - [publish] sends to every connected relay and counts as accepted when one accepted it.
 * - [subscribe] asks every relay; an event that several relays deliver is handed on once.
 * - [heal] (and [ping]) reconnect a relay that dropped out and ask it again for every open
 *   subscription; the others carry on meanwhile. [onClosed] runs only when none is left.
 */
class RelayPool(
    urls: List<String>,
    private val sockets: WebSocketFactory,
    private val onEvent: suspend (subId: String, event: NostrEvent) -> Unit,
    private val onClosed: (String?) -> Unit = {},
    private val isolation: String? = null,
) {
    private val urls = urls.distinct().ifEmpty { listOf(Protocol.RELAY) }
    private val scope = CoroutineScope(SupervisorJob() + ioDispatcher)
    private val lock = Mutex()
    private val members = HashMap<String, RelayClient>()
    private val connecting = HashSet<String>()
    private val subs = LinkedHashMap<String, List<JsonObject>>()
    private val seen = LinkedHashSet<String>()
    @Volatile private var closed = false
    @Volatile private var lastError: String? = null

    private fun snapshot(): List<RelayClient> = members.values.toList()
    val connected: Boolean get() = snapshot().any { it.connected }
    val lastHeard: Long get() = snapshot().maxOfOrNull { it.lastHeard } ?: 0L
    val live: List<String> get() = members.filter { it.value.connected }.keys.toList()

    private suspend fun firstTime(id: String): Boolean = lock.withLock {
        if (!seen.add(id)) return@withLock false
        if (seen.size > SEEN_MAX) seen.remove(seen.first())
        true
    }

    suspend fun connect() {
        closed = false
        val first = CompletableDeferred<Unit>()
        val all = urls.map { u -> scope.async { open(u); if (members[u]?.connected == true) first.complete(Unit) } }
        val done = scope.launch { all.awaitAll() }
        // Every relay answered, or the first is up and the rest had GRACE_MS more.
        withTimeoutOrNull(CONNECT_MS) {
            kotlinx.coroutines.selects.select<Unit> { done.onJoin {}; first.onAwait {} }
        }
        if (!done.isCompleted && first.isCompleted) withTimeoutOrNull(GRACE_MS) { done.join() }
        if (!connected) throw IllegalStateException(lastError ?: "no Kilojoin relay could be reached")
    }

    /** Opens [url] if it is not open (or opening) now; asks it for every open subscription. */
    private suspend fun open(url: String) {
        val go = lock.withLock { !closed && members[url]?.connected != true && connecting.add(url) }
        if (!go) return
        try {
            val r = RelayClient(url, sockets, { sub, ev -> if (firstTime(ev.id)) onEvent(sub, ev) }, { e -> dropped(url, e) }, isolation)
            r.connect()
            if (closed) { r.close(); return }
            val now = lock.withLock { members[url] = r; subs.toList() }
            now.forEach { (id, f) -> runCatching { r.subscribe(id, f) } }
        } catch (e: Throwable) {
            lastError = e.message ?: e::class.simpleName
        } finally { lock.withLock { connecting.remove(url) } }
    }

    private fun dropped(url: String, error: String?) {
        scope.launch {
            val none = lock.withLock {
                members.remove(url)
                if (error != null) lastError = error
                members.values.none { it.connected } && connecting.isEmpty()
            }
            if (!closed && none) onClosed(error)
        }
    }

    suspend fun publish(ev: NostrEvent, timeoutSec: Long = 15): Pair<Boolean, String> {
        val live = snapshot().filter { it.connected }
        if (live.isEmpty()) return false to "disconnected"
        val res = live.map { r -> scope.async { runCatching { r.publish(ev, timeoutSec) }.getOrElse { false to (it.message ?: "error") } } }.awaitAll()
        return res.firstOrNull { it.first } ?: res.first()
    }

    /** Asks every relay; true when one said it had sent everything stored (or [waitEose] is false). */
    suspend fun subscribe(subId: String, filters: List<JsonObject>, waitEose: Boolean = true, timeoutSec: Long = 15): Boolean {
        lock.withLock { subs[subId] = filters }
        val live = snapshot().filter { it.connected }
        return live.map { r -> scope.async { runCatching { r.subscribe(subId, filters, waitEose, timeoutSec) }.getOrDefault(false) } }
            .awaitAll().any { it } || (!waitEose && live.isNotEmpty())
    }

    fun unsubscribe(subId: String) {
        scope.launch { lock.withLock { subs.remove(subId) } }
        snapshot().forEach { runCatching { it.unsubscribe(subId) } }
    }

    /** Reconnects, in the background, every relay of [urls] that is down now. */
    fun heal() {
        if (closed) return
        urls.filter { members[it]?.connected != true && it !in connecting }.forEach { u -> scope.launch { open(u) } }
    }

    /** Pings every connected relay (and [heal]s the others); true when at least one ping went out. */
    fun ping(): Boolean {
        heal()
        return snapshot().filter { it.connected }.map { it.ping() }.any { it }
    }

    fun close() {
        closed = true
        snapshot().forEach { runCatching { it.close() } }
        members.clear()
    }

    companion object {
        const val CONNECT_MS = 75_000L
        const val GRACE_MS = 15_000L
        const val SEEN_MAX = 5_000
    }
}
