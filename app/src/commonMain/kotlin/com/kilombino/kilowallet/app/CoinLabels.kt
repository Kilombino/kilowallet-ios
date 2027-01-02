package com.kilombino.kilowallet.app

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject

/**
 * 1.8.13 (Android's CoinLabels, Kilombino TG 20427): a label on each coin ("txid:vout"), of any wallet
 * of the phone (HOT, WATCH, the Lightning node's on-chain coins): typed once on the coin, shown
 * wherever coins are listed or picked, so each coin says what it is.
 *
 * Kept in the app's settings under Android's key ("coin_labels"), so the encrypted backup file
 * carries them (the same typed entry as Android's, either phone restores it), and exported /
 * imported as BIP-329 (one JSON object per line, `{"type":"output","ref":"txid:vout","label":"…"}`),
 * the format Sparrow and other wallets read.
 */
object CoinLabels {
    const val KEY = "coin_labels"
    /** Long enough for a note, short enough for a row. */
    const val MAX = 80

    private var prefs: Prefs? = null
    private val _all = MutableStateFlow<Map<String, String>>(emptyMap())
    /** Every label, for the screens (they redraw when one changes). */
    val all: StateFlow<Map<String, String>> = _all

    /** Where they are kept (the app's settings); read them now. */
    fun attach(p: Prefs) { prefs = p; _all.value = decode(p.get(KEY)) }

    fun get(outpoint: String): String? = _all.value[outpoint]

    /** Sets [outpoint]'s label; blank removes it. */
    fun set(outpoint: String, label: String) {
        val clean = clean(label)
        save(if (clean.isEmpty()) _all.value - outpoint else _all.value + (outpoint to clean))
    }

    /** All of them at once (a restore: the file's labels take the place of these). */
    fun replaceAll(m: Map<String, String>) = save(m.filter { (k, v) -> isOutpoint(k) && clean(v).isNotEmpty() }.mapValues { clean(it.value) })

    private fun save(m: Map<String, String>) {
        prefs?.put(KEY, if (m.isEmpty()) null else encode(m))
        _all.value = m
    }

    /** One line, trimmed, at most [MAX] characters. */
    fun clean(label: String): String = label.replace(Regex("\\s+"), " ").trim().take(MAX)

    fun isOutpoint(ref: String): Boolean = Regex("^[0-9a-fA-F]{64}:\\d{1,6}$").matches(ref)

    fun encode(m: Map<String, String>): String =
        JsonObject(m.entries.sortedBy { it.key }.associate { it.key to JsonPrimitive(it.value) }).toString()

    fun decode(s: String?): Map<String, String> = runCatching {
        val o = Json.parseToJsonElement(s ?: return emptyMap()).jsonObject
        o.mapNotNull { (k, v) -> (v as? JsonPrimitive)?.contentOrNull?.let { k to it } }.toMap()
            .filter { (k, v) -> isOutpoint(k) && v.isNotBlank() }
    }.getOrDefault(emptyMap())

    /** BIP-329: one `{"type":"output","ref":"txid:vout","label":"…"}` per line, in the BIP's key order. [origin] when known. */
    fun toBip329(m: Map<String, String>, origin: String? = null): String =
        m.entries.sortedBy { it.key }.joinToString("\n", postfix = if (m.isEmpty()) "" else "\n") { (ref, label) ->
            "{\"type\":\"output\",\"ref\":" + JsonPrimitive(ref) + ",\"label\":" + JsonPrimitive(label) +
                (origin?.let { ",\"origin\":" + JsonPrimitive(it) } ?: "") + "}"
        }

    /**
     * The output labels of a BIP-329 file (other records, addresses and transactions, are left: a
     * coin here is an output). Lines that aren't JSON are skipped, as the BIP asks.
     */
    fun fromBip329(text: String): Map<String, String> {
        val out = LinkedHashMap<String, String>()
        for (line in text.lineSequence()) {
            val o = runCatching { Json.parseToJsonElement(line.trim()).jsonObject }.getOrNull() ?: continue
            if ((o["type"] as? JsonPrimitive)?.contentOrNull != "output") continue
            val ref = (o["ref"] as? JsonPrimitive)?.contentOrNull?.lowercase() ?: continue
            val label = clean((o["label"] as? JsonPrimitive)?.contentOrNull ?: "")
            if (isOutpoint(ref) && label.isNotEmpty()) out[ref] = label
        }
        return out
    }

    fun exportBip329(): String = toBip329(_all.value)

    /** Adds (or replaces) the labels of a BIP-329 file; returns how many it had. */
    fun importBip329(text: String): Int {
        val got = fromBip329(text)
        if (got.isNotEmpty()) save(_all.value + got)
        return got.size
    }
}
