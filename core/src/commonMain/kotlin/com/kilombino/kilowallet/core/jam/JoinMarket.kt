package com.kilombino.kilowallet.core.jam

import com.kilombino.kilowallet.core.crypto.Address
import com.kilombino.kilowallet.core.crypto.Base58
import com.kilombino.kilowallet.core.crypto.Bech32
import com.kilombino.kilowallet.core.crypto.Bip32
import com.kilombino.kilowallet.core.crypto.Hashes
import com.kilombino.kilowallet.core.crypto.Hashes.toHex
import com.kilombino.kilowallet.core.crypto.ScriptType
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlinx.serialization.json.put

/**
 * A JoinMarket (Jam) wallet watched read-only: its five jars and its fidelity bonds (Android's
 * `data/JoinMarket.kt`, 1.7.1). Jam exports it (Settings › View in Kilowallet) as one line:
 *
 *     kilowallet-jm:v1:{"n":"mainnet","x":[zpub0,…,zpub4],"b":[[timenumber,locktime],…]}
 *
 * `x` are the BIP-84 account keys m/84'/0'/N' of mixdepths 0–4 (Apricot … Elderberry), scanned
 * like any account. `b` are the fidelity bonds: the key of a bond is mixdepth 0's branch 2 at the
 * bond's timenumber (months since January 2020), its coins in a P2WSH of
 * `<locktime> OP_CHECKLOCKTIMEVERIFY OP_DROP <pubkey> OP_CHECKSIG`. No private key ever.
 */
object JoinMarket {
    const val PREFIX = "kilowallet-jm:v1:"
    const val MAINNET = "mainnet"
    val JARS = listOf("Apricot", "Blueberry", "Cherry", "Date", "Elderberry")
    const val BOND_BRANCH = 2
    const val TIMENUMBER_COUNT = 960

    data class Bond(val timenumber: Int, val locktime: Long)

    data class Export(val network: String, val xpubs: List<String>, val bonds: List<Bond>, val fingerprint: String? = null) {
        fun encode(): String = PREFIX + buildJsonObject {
            put("n", network)
            put("x", buildJsonArray { xpubs.forEach { add(JsonPrimitive(it)) } })
            put("b", buildJsonArray { bonds.forEach { b -> add(buildJsonArray { add(JsonPrimitive(b.timenumber)); add(JsonPrimitive(b.locktime)) }) } })
            fingerprint?.let { put("f", it) }
        }.toString()

        val coinType: Int get() = if (network == MAINNET) 0 else 1
        val hrp: String get() = when (network) { MAINNET -> "bc"; "regtest" -> "bcrt"; else -> "tb" }
        fun accounts(): List<Bip32.ExtendedPubKey> = xpubs.map { parseKey(it) }
        val id: String get() = Hashes.sha256(xpubs.joinToString(",").encodeToByteArray()).toHex().take(16)
    }

    private const val DAMAGED = "The JoinMarket export is damaged: copy it again."

    /** Reads an export (scanned or pasted); throws with a readable message on anything that is not one. */
    fun parse(text: String, allowTestNetworks: Boolean = false): Export {
        val t = text.trim()
        require(t.startsWith(PREFIX)) {
            if (t.startsWith("kilowallet-jm:")) "This export comes from a newer Jam: update Kilowallet."
            else "Not a JoinMarket export. In Jam: Settings › View in Kilowallet (read-only)."
        }
        val o = runCatching { Json.parseToJsonElement(t.substring(PREFIX.length)).jsonObject }.getOrElse { throw IllegalArgumentException(DAMAGED) }
        val network = (o["n"] as? JsonPrimitive)?.contentOrNull ?: ""
        require(network == MAINNET || allowTestNetworks) { "This export is for $network, not BTC mainnet." }
        val xa = (o["x"] as? JsonArray) ?: throw IllegalArgumentException(DAMAGED)
        val xpubs = xa.map { it.jsonPrimitive.content.trim() }
        require(xpubs.size == JARS.size) { "A JoinMarket export has 5 jar keys, this one has ${xpubs.size}." }
        require(xpubs.toSet().size == xpubs.size) { DAMAGED }
        xpubs.forEach { x ->
            val k = runCatching { parseKey(x) }.getOrElse { throw IllegalArgumentException("A jar key is not valid: ${it.message}") }
            require(k.depth == 3) { "A jar key is not an account key (m/84'/0'/N')." }
        }
        val ba = (o["b"] as? JsonArray) ?: JsonArray(emptyList())
        val bonds = ba.map { e ->
            val a = e.jsonArray
            val tn = a[0].jsonPrimitive.int; val lt = a[1].jsonPrimitive.long
            require(tn in 0 until TIMENUMBER_COUNT && lockTime(tn) == lt) { "A fidelity bond in the export is not valid." }
            Bond(tn, lt)
        }.distinctBy { it.timenumber }.sortedBy { it.timenumber }
        val fp = (o["f"] as? JsonPrimitive)?.contentOrNull?.trim()?.lowercase()?.takeIf { it.isNotEmpty() }
        require(fp == null || (fp.length == 8 && fp.all { it in "0123456789abcdef" })) { DAMAGED }
        return Export(network, xpubs, bonds, fp)
    }

    /** An account key for derivation; a test network's vpub/tpub is read as the same key. Always P2WPKH. */
    fun parseKey(encoded: String): Bip32.ExtendedPubKey {
        val raw = runCatching { Base58.decodeChecked(encoded.trim()) }.getOrNull()
        val version = raw?.takeIf { it.size == 78 }?.let {
            ((it[0].toInt() and 0xff) shl 24) or ((it[1].toInt() and 0xff) shl 16) or ((it[2].toInt() and 0xff) shl 8) or (it[3].toInt() and 0xff)
        }
        val asZpub = if (raw != null && (version == VPUB || version == TPUB)) Base58.encodeChecked(ZPUB_BYTES + raw.copyOfRange(4, 78)) else encoded.trim()
        return Bip32.parseExtendedPubKey(asZpub).withType(ScriptType.P2WPKH)
    }

    private const val VPUB = 0x045f1cf6
    private const val TPUB = 0x043587cf
    private val ZPUB_BYTES = byteArrayOf(0x04, 0xb2.toByte(), 0x47, 0x46)

    // ------------------------------------------------------------------ dates (UTC), without java.time

    /** Days since 1970-01-01 of a civil date (Howard Hinnant's days_from_civil). */
    internal fun daysFromCivil(y0: Int, m: Int, d: Int): Long {
        val y = if (m <= 2) y0 - 1 else y0
        val era = (if (y >= 0) y else y - 399) / 400
        val yoe = y - era * 400
        val doy = (153 * (m + (if (m > 2) -3 else 9)) + 2) / 5 + d - 1
        val doe = yoe * 365 + yoe / 4 - yoe / 100 + doy
        return era * 146097L + doe - 719468
    }

    /** (year, month, day) of a day count since 1970-01-01. */
    internal fun civilFromDays(z0: Long): Triple<Int, Int, Int> {
        val z = z0 + 719468
        val era = (if (z >= 0) z else z - 146096) / 146097
        val doe = (z - era * 146097).toInt()
        val yoe = (doe - doe / 1460 + doe / 36524 - doe / 146096) / 365
        val y = yoe + era.toInt() * 400
        val doy = doe - (365 * yoe + yoe / 4 - yoe / 100)
        val mp = (5 * doy + 2) / 153
        val d = doy - (153 * mp + 2) / 5 + 1
        val m = mp + (if (mp < 10) 3 else -9)
        return Triple(if (m <= 2) y + 1 else y, m, d)
    }

    /** The locktime of [timenumber]: the 1st of its month, 00:00 UTC (jmcore.timenumber). */
    fun lockTime(timenumber: Int): Long {
        require(timenumber in 0 until TIMENUMBER_COUNT) { "timenumber out of range" }
        return daysFromCivil(2020 + timenumber / 12, 1 + timenumber % 12, 1) * 86400
    }

    /** The timenumber of a locktime, or null when it is not the 1st of a month at 00:00 UTC. */
    fun timenumber(locktime: Long): Int? {
        if (locktime < 0) return null
        val (y, m, _) = civilFromDays(locktime / 86400)
        val tn = (y - 2020) * 12 + (m - 1)
        return tn.takeIf { it in 0 until TIMENUMBER_COUNT && lockTime(it) == locktime }
    }

    /** "2026-11-01" (UTC, as Jam shows a locktime). */
    fun date(epochSeconds: Long): String {
        val (y, m, d) = civilFromDays(kotlin.math.floor(epochSeconds / 86400.0).toLong())
        return "$y-${m.toString().padStart(2, '0')}-${d.toString().padStart(2, '0')}"
    }

    // ------------------------------------------------------------------ bonds: keys and scripts

    fun bondPubkey(mixdepth0: Bip32.ExtendedPubKey, timenumber: Int): ByteArray = Bip32.derivePath(mixdepth0, BOND_BRANCH, timenumber).pubkey()

    fun bondScript(pubkey: ByteArray, locktime: Long): ByteArray {
        require(pubkey.size == 33) { "a compressed public key is 33 bytes" }
        return pushNumber(locktime) + byteArrayOf(OP_CLTV, OP_DROP, 33) + pubkey + byteArrayOf(OP_CHECKSIG)
    }

    fun p2wsh(witnessScript: ByteArray): ByteArray = byteArrayOf(0x00, 0x20) + Hashes.sha256(witnessScript)

    fun bondAddress(witnessScript: ByteArray, hrp: String = "bc"): String = Bech32.encodeSegwit(hrp, 0, Hashes.sha256(witnessScript))

    data class BondScript(val bond: Bond, val address: String, val scriptHash: String, val path: String)

    fun bondScripts(export: Export): List<BondScript> {
        val md0 = parseKey(export.xpubs[0])
        return export.bonds.map { b ->
            val ws = bondScript(bondPubkey(md0, b.timenumber), b.locktime)
            BondScript(b, bondAddress(ws, export.hrp), Address.electrumScriptHash(p2wsh(ws)), "m/84'/${export.coinType}'/0'/$BOND_BRANCH/${b.timenumber}")
        }
    }

    /** An address of this export's network as a scriptPubKey (SegWit/Taproot on test networks). */
    fun scriptPubKey(export: Export, address: String): ByteArray {
        val a = address.trim()
        if (export.network == MAINNET) return Address.decodeToScriptPubKey(a)
        val sw = Bech32.decodeSegwit(export.hrp, a) ?: throw IllegalArgumentException("Not a valid ${export.hrp}1 address.")
        val op = if (sw.witnessVersion == 0) 0x00 else (0x50 + sw.witnessVersion)
        return byteArrayOf(op.toByte(), sw.program.size.toByte()) + sw.program
    }

    internal fun pushNumber(v: Long): ByteArray {
        if (v == 0L) return byteArrayOf(0x00)
        if (v in 1..16) return byteArrayOf((0x50 + v).toByte())
        if (v == -1L) return byteArrayOf(0x4f)
        val out = ArrayList<Byte>()
        var a = kotlin.math.abs(v)
        while (a > 0) { out += (a and 0xff).toByte(); a = a ushr 8 }
        if (out.last().toInt() and 0x80 != 0) out += (if (v < 0) 0x80 else 0x00).toByte()
        else if (v < 0) out[out.size - 1] = (out.last().toInt() or 0x80).toByte()
        require(out.size <= 75)
        return byteArrayOf(out.size.toByte()) + out.toByteArray()
    }

    private const val OP_CLTV: Byte = 0xb1.toByte()
    private const val OP_DROP: Byte = 0x75
    private const val OP_CHECKSIG: Byte = 0xac.toByte()

    // ------------------------------------------------------------------ bonds: value and status

    private const val YEAR = 60.0 * 60 * 24 * 365.2425
    const val INTEREST_RATE = 0.015
    const val VALUE_EXPONENT = 1.3

    /** A timelocked bond's value, as jmcore.bond_calc computes it. */
    fun bondValue(utxoValue: Long, confirmationTime: Long, locktime: Long, now: Long,
                  r: Double = INTEREST_RATE, exponent: Double = VALUE_EXPONENT): Long {
        val toMaturity = (locktime - confirmationTime) / YEAR
        val a = max(0.0, min(1.0, exp(r * toMaturity) - 1) - min(1.0, exp(r * max(0.0, now / YEAR - locktime / YEAR)) - 1))
        return (utxoValue * a).pow(exponent).toLong()
    }

    fun valueZeroAt(confirmationTime: Long, locktime: Long): Long = locktime + max(0L, locktime - confirmationTime)

    enum class Status { UNFUNDED, PENDING, LOCKED, UNLOCKED, VALUE_ZERO, SPENT }

    data class BondState(
        val script: BondScript,
        val value: Long? = null,
        val txid: String? = null,
        val height: Int = 0,
        val confirmationTime: Long? = null,
        val extraValue: Long = 0,
        val everUsed: Boolean = false,
    ) {
        val bond: Bond get() = script.bond
        val locktime: Long get() = script.bond.locktime
        fun status(now: Long): Status = when {
            value == null -> if (everUsed) Status.SPENT else Status.UNFUNDED
            height <= 0 || confirmationTime == null -> Status.PENDING
            now < locktime -> Status.LOCKED
            now < valueZeroAt(confirmationTime, locktime) -> Status.UNLOCKED
            else -> Status.VALUE_ZERO
        }
        fun currentValue(now: Long): Long? = if (value == null || confirmationTime == null) null else bondValue(value, confirmationTime, locktime, now)
        val zeroAt: Long? get() = confirmationTime?.let { valueZeroAt(it, locktime) }
    }

    const val UNLOCK_WARNING_S = 7 * 24 * 3600L

    enum class Alert { UNLOCKS_SOON, UNLOCKED, VALUE_ZERO }

    fun alertFor(s: BondState, now: Long): Alert? = when (s.status(now)) {
        Status.LOCKED -> if (s.locktime - now <= UNLOCK_WARNING_S) Alert.UNLOCKS_SOON else null
        Status.UNLOCKED -> Alert.UNLOCKED
        Status.VALUE_ZERO -> Alert.VALUE_ZERO
        else -> null
    }
}
