package com.kilombino.kilowallet.core.kilojoin

import kotlin.time.TimeSource

/**
 * The Kilojoin relays this wallet uses, in the user's order (Settings → Kilojoin relays), as on
 * Android (`coinjoin/KjRelays.kt`): the first is the preferred one, and every relay of the list
 * carries every pool and message ([RelayPool]). The app keeps the list (its own storage) and sets
 * [Protocol.RELAYS] from it at start and on every change.
 */
object KjRelays {
    val DEFAULTS = listOf(
        Protocol.DEFAULT_RELAY,
        "ws://p3xwqgeozjqfi5z4yv3hz4ynioyqorkyv7v4abqozs3s3x7gzdzacbad.onion",
    )
    /** Most relays in a user's list. */
    const val MAX_LIST = 10
    /** Most relays one pool is carried on (its creator's and a member's own, together). */
    const val MAX_POOL = 12

    private val ONION = Regex("ws://[a-z2-7]{56}\\.onion(:[0-9]{1,5})?(/[A-Za-z0-9._~/-]*)?")
    private val WSS = Regex("wss://[A-Za-z0-9]([A-Za-z0-9-]{0,61}[A-Za-z0-9])?(\\.[A-Za-z0-9]([A-Za-z0-9-]{0,61}[A-Za-z0-9])?)+(:[0-9]{1,5})?(/[A-Za-z0-9._~/-]*)?")

    /** A relay address Kilowallet can use: wss:// to a host name, or ws:// to a v3 .onion. */
    fun valid(url: String): Boolean = url.length <= 200 && (ONION.matches(url) || WSS.matches(url))

    /** What the user typed, tidied: trimmed, lower-case host, no trailing slash; null if not [valid]. */
    fun normalize(raw: String): String? {
        var u = raw.trim().removeSuffix("/")
        if (!u.contains("://")) u = if (u.substringBefore('/').substringBefore(':').endsWith(".onion")) "ws://$u" else "wss://$u"
        val scheme = u.substringBefore("://").lowercase()
        val rest = u.substringAfter("://")
        val host = rest.substringBefore('/').lowercase()
        val path = rest.substringAfter('/', "").let { if (it.isEmpty()) "" else "/$it" }
        return "$scheme://$host$path".takeIf(::valid)
    }

    /** A stored list (one address per line): the valid ones, in order; null when none. */
    fun parse(raw: String?): List<String>? =
        raw?.lines()?.map { it.trim() }?.filter(::valid)?.distinct()?.take(MAX_LIST)?.takeIf { it.isNotEmpty() }

    /** How [list] is stored: one address per line; null for the defaults (nothing stored). */
    fun encode(list: List<String>): String? {
        val clean = list.filter(::valid).distinct().take(MAX_LIST)
        require(clean.isNotEmpty()) { "at least one relay" }
        return if (clean == DEFAULTS) null else clean.joinToString("\n")
    }

    /** The list in use now, in order. */
    fun current(): List<String> = Protocol.RELAYS?.takeIf { it.isNotEmpty() } ?: DEFAULTS

    /** Makes [list] the one in use (the app stores [encode] of it). */
    fun use(list: List<String>?) { Protocol.RELAYS = list?.filter(::valid)?.distinct()?.take(MAX_LIST)?.takeIf { it.isNotEmpty() && it != DEFAULTS } }

    /**
     * What a new pool announces: this wallet's list, plus Kilowallet's relay if the user took it
     * out, since wallets before the relay lists (1.7.7 and older) only look there. Nothing in a
     * test on its own relay.
     */
    fun announce(): List<String> =
        if (Protocol.RELAY != Protocol.DEFAULT_RELAY) emptyList()
        else (current() + Protocol.DEFAULT_RELAY).distinct().take(MAX_POOL)

    /** What [check] found: [ok] null while checking. */
    data class Check(val ok: Boolean?, val seconds: Double = 0.0, val error: String? = null)

    /** Connects to [url] on its own and asks it for Kilojoin pools, as the wallet would. */
    suspend fun check(url: String, sockets: WebSocketFactory): Check {
        val t0 = TimeSource.Monotonic.markNow()
        val r = RelayClient(url, sockets, { _, _ -> })
        return try {
            kotlinx.coroutines.withContext(com.kilombino.kilowallet.core.platform.ioDispatcher) { r.connect() }
            val answered = r.subscribe("check", listOf(J.obj("kinds" to listOf(Protocol.KIND_POOL), "#t" to listOf(Protocol.TAG), "limit" to 1)), true, 60)
            if (!answered) Check(false, error = "connected, but it did not answer a request for pools")
            else Check(true, t0.elapsedNow().inWholeMilliseconds / 1000.0)
        } catch (e: Exception) {
            Check(false, error = (e.message ?: e::class.simpleName ?: "error").take(120))
        } finally { runCatching { r.close() } }
    }
}
