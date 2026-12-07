package com.kilombino.kilowallet.core.roblo

import com.kilombino.kilowallet.core.crypto.Hashes
import com.kilombino.kilowallet.core.crypto.Hashes.toHex

/**
 * Where each request of the Roblosats client goes (Android's `roblo/RobloNet.kt`): Kilowallet's
 * Tor by default, with a circuit of its own per robot (SOCKS username "roblo:<hash>"), so the
 * coordinator can't tie two robots of this phone together by their Tor circuit. A .onion always
 * through Tor. Clearnet only when chosen in Roblosats' own settings, and then only for the
 * coordinators' own clearnet hosts. Addresses on this phone or its local network are refused
 * (the page must not reach the phone's other services), except the rescue explorer the user
 * types, and a lab build reaches nothing but the lab.
 */
class RobloNet(
    /** Clearnet mode chosen in Roblosats' settings. */
    private val clearnet: () -> Boolean,
    /** In Clearnet mode only these hosts (the coordinators' clearnet addresses) go direct. */
    private val clearnetHosts: () -> Set<String> = { emptySet() },
    /** A test build against the regtest lab: nothing but the lab (this machine or its network) is reachable. */
    private val labOnly: Boolean = false,
    /**
     * The regtest lab of a screenshot build (KW_LAB): a coordinator's host → the lab's onion. The
     * client's requests to that coordinator go to the lab instead, and nothing else is reachable.
     */
    private val lab: Map<String, String> = emptyMap(),
) {
    /** [url] with a lab coordinator's host replaced by the lab's onion (unchanged outside the lab). */
    fun rewrite(url: String): String {
        if (lab.isEmpty()) return url
        val u = parse(url) ?: return url
        val to = lab[u.host] ?: return url
        return url.replaceFirst(u.host, to)
    }

    sealed class Route {
        object Direct : Route()
        data class Tor(val isolation: String) : Route()
        data class Refused(val why: String) : Route()
    }

    /** A URL's parts: scheme, host (lowercase, no brackets), port, path with query. */
    data class Url(val scheme: String, val host: String, val port: Int, val path: String) {
        val tls: Boolean get() = scheme == "https" || scheme == "wss"
    }

    fun route(url: String, isolationKey: String, userChosen: Boolean = false): Route {
        val u = parse(url) ?: return Route.Refused("bad address")
        if (u.scheme !in setOf("http", "https", "ws", "wss")) return Route.Refused("only http(s) and ws(s)")
        if (labOnly) return if (isLocal(u.host)) Route.Direct else Route.Refused("lab build: only the lab is reachable")
        if (lab.isNotEmpty()) return if (u.host in lab.values) Route.Tor(isolation(isolationKey)) else Route.Refused("lab build: only the lab is reachable")
        if (u.host.endsWith(".onion")) return Route.Tor(isolation(isolationKey))
        if (isLocal(u.host)) return if (userChosen) Route.Direct else Route.Refused("local addresses are not reachable from Roblosats")
        return if (clearnet() && u.host in clearnetHosts()) Route.Direct else Route.Tor(isolation(isolationKey))
    }

    companion object {
        /** "roblo:" + 16 hex of SHA-256(key): Tor's circuit for this robot. */
        fun isolation(key: String): String = "roblo:" + Hashes.sha256(key.encodeToByteArray()).copyOfRange(0, 8).toHex()

        /**
         * What identifies the robot in a request: the token hash in its Authorization header
         * ("Token <sha256> | …") or in a chat WebSocket's address (?token_sha256_hex=…).
         * Requests of no robot (the book, coordinator info, relays) share one.
         */
        fun isolationKey(url: String, headers: Map<String, String>): String {
            headers.entries.firstOrNull { it.key.equals("Authorization", true) }?.value
                ?.let { Regex("Token\\s+([^\\s|]+)").find(it)?.groupValues?.get(1) }
                ?.let { return "robot:$it" }
            Regex("[?&]token_sha256_hex=([0-9A-Za-z]+)").find(url)?.groupValues?.get(1)?.let { return "robot:$it" }
            return "anon"
        }

        fun parse(url: String): Url? {
            val m = Regex("^([a-zA-Z][a-zA-Z0-9+.-]*)://(\\[[^\\]]+\\]|[^/:?#]+)(?::(\\d{1,5}))?([^#]*)").find(url.trim()) ?: return null
            val scheme = m.groupValues[1].lowercase()
            val host = m.groupValues[2].lowercase().trim('[', ']')
            if (host.isEmpty()) return null
            val port = m.groupValues[3].toIntOrNull() ?: when (scheme) { "https", "wss" -> 443; else -> 80 }
            if (port !in 1..65535) return null
            val path = m.groupValues[4].ifEmpty { "/" }.let { if (it.startsWith("/")) it else "/$it" }
            return Url(scheme, host, port, path)
        }

        /** This phone or the local network: loopback, private, link-local, unique-local, "localhost". */
        fun isLocal(host: String): Boolean {
            val h = host.lowercase().trim('[', ']')
            if (h == "localhost" || h.endsWith(".localhost") || h == "0.0.0.0" || h == "::" || h == "::1") return true
            val v4 = Regex("^(\\d{1,3})\\.(\\d{1,3})\\.(\\d{1,3})\\.(\\d{1,3})$").find(h)
            if (v4 != null) {
                val a = v4.groupValues[1].toInt(); val b = v4.groupValues[2].toInt()
                return a == 127 || a == 10 || a == 0 || (a == 172 && b in 16..31) || (a == 192 && b == 168) || (a == 169 && b == 254) || (a == 100 && b in 64..127)
            }
            if (':' in h) return h.startsWith("fc") || h.startsWith("fd") || h.startsWith("fe8") || h.startsWith("fe9") ||
                h.startsWith("fea") || h.startsWith("feb") || h.startsWith("::ffff:")
            return false
        }
    }
}
