package com.kilombino.kilowallet.core.roblo

import com.kilombino.kilowallet.core.crypto.XChaCha20Poly1305
import com.kilombino.kilowallet.core.platform.secureRandomBytes
import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

/**
 * What the Roblosats client keeps on the phone (robot tokens, the Garage Key, settings, the
 * on-chain rescue data), as Android's `roblo/RobloStore.kt`: the bridge's encrypted storage, every
 * value sealed ([Sealer]: XChaCha20-Poly1305 under a key kept in the Keychain on iPhone).
 */
class RobloStore(private val prefs: KeyValues, private val sealer: Sealer) {
    interface KeyValues {
        fun get(key: String): String?
        fun put(key: String, value: String)
        fun remove(key: String)
        fun keys(): Set<String>
    }

    interface Sealer {
        fun seal(plain: String): String?
        fun open(sealed: String): String?
    }

    private val cache = HashMap<String, String>()

    fun get(key: String): String {
        require(validKey(key)) { "bad key" }
        cache[key]?.let { return it }
        val v = prefs.get(PREFIX + key)?.let { sealer.open(it) } ?: return ""
        cache[key] = v
        return v
    }

    fun set(key: String, value: String): Boolean {
        require(validKey(key)) { "bad key" }
        require(value.length <= MAX_VALUE) { "value too large" }
        val sealed = sealer.seal(value) ?: return false
        prefs.put(PREFIX + key, sealed)
        cache[key] = value
        return true
    }

    fun delete(key: String) {
        require(validKey(key)) { "bad key" }
        prefs.remove(PREFIX + key); cache.remove(key)
    }

    fun clearnet(): Boolean = runCatching { get(CLEARNET) == "true" }.getOrDefault(false)

    fun clearnetHosts(): Set<String> = runCatching { get(CLEARNET_HOSTS) }.getOrDefault("")
        .split(',').map { it.trim().lowercase() }.filter { it.isNotEmpty() && !it.endsWith(".onion") }.toSet()

    fun hasRobots(): Boolean = runCatching { get("garage_slots").let { it.isNotEmpty() && it != "{}" && it != "[]" } || get("garage_key").isNotEmpty() }.getOrDefault(false)

    /** Everything, opened, for the backup file (itself encrypted): Android's .kab "roblo" section. */
    fun export(): JsonObject {
        val items = buildJsonObject {
            for (k in prefs.keys().filter { it.startsWith(PREFIX) }.sorted()) {
                val key = k.removePrefix(PREFIX)
                if (!validKey(key)) continue
                val v = prefs.get(k)?.let { sealer.open(it) } ?: continue
                put(key, v)
            }
        }
        return buildJsonObject { put("v", VERSION); put("items", items) }
    }

    fun import(o: JsonObject): Int {
        require((o["v"]?.jsonPrimitive?.intOrNull ?: 0) in 1..VERSION) { "Roblosats data from a newer version" }
        val items = o["items"]?.jsonObject ?: return 0
        var n = 0
        for ((key, v) in items) {
            if (!validKey(key)) continue
            val s = (v as? JsonPrimitive)?.contentOrNull ?: continue
            if (s.length > MAX_VALUE) continue
            if (set(key, s)) n++
        }
        return n
    }

    companion object {
        const val VERSION = 1
        private const val PREFIX = "roblo.v:"
        const val USE_PROXY = "settings_use_proxy"
        const val CLEARNET = "settings_clearnet"
        const val CLEARNET_HOSTS = "settings_clearnet_hosts"
        const val MAX_VALUE = 4_000_000
        private val KEY = Regex("^[A-Za-z0-9_.,:;!?()\\[\\]{}\\-]{1,200}$")

        fun validKey(key: String) = KEY.matches(key)
    }

    /** XChaCha20-Poly1305 with a 32-byte key: "1:" + base64(nonce ‖ ciphertext+tag). */
    @OptIn(ExperimentalEncodingApi::class)
    class XSealer(private val key: () -> ByteArray?) : Sealer {
        override fun seal(plain: String): String? {
            val k = key() ?: return null
            val nonce = secureRandomBytes(24)
            return "1:" + Base64.encode(nonce + XChaCha20Poly1305.seal(k, nonce, plain.encodeToByteArray(), AD))
        }
        override fun open(sealed: String): String? = runCatching {
            val k = key() ?: return null
            require(sealed.startsWith("1:"))
            val b = Base64.decode(sealed.removePrefix("1:"))
            XChaCha20Poly1305.open(k, b.copyOfRange(0, 24), b.copyOfRange(24, b.size), AD)?.decodeToString()
        }.getOrNull()
        private companion object { val AD = "kilowallet-roblo".encodeToByteArray() }
    }
}
