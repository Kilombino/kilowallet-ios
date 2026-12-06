package com.kilombino.kilowallet.core.ln

import com.kilombino.kilowallet.core.crypto.Bech32
import com.kilombino.kilowallet.core.crypto.Ec
import com.kilombino.kilowallet.core.crypto.Hashes
import com.kilombino.kilowallet.core.crypto.Hashes.toHex
import com.kilombino.kilowallet.core.platform.secureRandomBytes
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put

/**
 * Lightning → on-chain through Kiloswap (swap.kilombino.com, a Boltz v2 backend on Bitcoin
 * BLAKE2b), ported from the Android app's `ln/Kiloswap.kt` (1.7.0): frees room in the user's own
 * channels and pays it to a fresh address of their on-chain wallet. A reverse swap, all of it
 * decided on the phone:
 *
 *  1. the pair's limits and fees (GET /v2/swap/reverse);
 *  2. a preimage and a claim key made here, kept only here (the app keeps them in the Keychain);
 *     the swap is created with the preimage's hash and the claim key's public half;
 *  3. its answer is checked before anything is paid: the lockup address rebuilt from our key, the
 *     server's key, the hash and the timeout ([SwapScript]); the hold invoice for exactly the
 *     amount asked and the hash of our preimage; the on-chain amount what the fees say; enough
 *     blocks to the timeout;
 *  4. the hold invoice is paid from the app's own Lightning node (it stays held: Kiloswap can only
 *     settle it with the preimage, which appears on-chain when we claim);
 *  5. the lockup is found in the transaction Kiloswap sends, checked again (script and amount) and
 *     waited for one confirmation on the wallet's own server or node, and only then the preimage
 *     leaves the phone, inside the claim, by the script path.
 *
 * iPhone difference: Kiloswap is reached over https (App Transport Security refuses the onion's
 * plain http, as for Kilombino's bridge).
 */
object Kiloswap {
    const val API = "https://swap.kilombino.com"

    /** Fewer blocks than this before the timeout and a new swap is refused (time to wait for the lockup and claim). */
    const val MIN_BLOCKS_TO_TIMEOUT = 36

    // ------------------------------------------------------------------ the service

    data class Pair(val hash: String, val minimal: Long, val maximal: Long, val percentage: Double,
                    val lockupFee: Long, val claimFee: Long) {
        /** Kiloswap's fee on [amount] (Boltz rounds the percentage up). */
        fun serviceFee(amount: Long): Long = kotlin.math.ceil(amount * percentage / 100.0).toLong()
        /** What the lockup will hold for an invoice of [amount]. */
        fun onchainAmount(amount: Long): Long = amount - serviceFee(amount) - lockupFee
        /** About what lands in the wallet after the claim's own network fee. */
        fun receive(amount: Long): Long = onchainAmount(amount) - claimFee
    }

    /** The service's answer when a swap is created. */
    data class Created(val id: String, val invoice: String, val lockupAddress: String, val refundPublicKey: String,
                       val timeoutBlockHeight: Int, val onchainAmount: Long, val claimLeaf: String, val refundLeaf: String)

    /** Talking to the service: replaceable in tests and the regtest lab. */
    interface Api {
        suspend fun get(path: String): JsonObject
        suspend fun post(path: String, body: JsonObject): JsonObject
    }

    /** swap.kilombino.com over the platform's https ((method, url, body) → (status, body)). */
    class Http(private val request: suspend (String, String, String?) -> kotlin.Pair<Int, String>) : Api {
        private suspend fun call(method: String, path: String, body: JsonObject?): JsonObject {
            val (code, text) = request(method, API + path, body?.toString())
            val o = runCatching { Json.parseToJsonElement(text.ifBlank { "{}" }).jsonObject }
                .getOrElse { throw IllegalStateException("Kiloswap answered HTTP $code") }
            if (code !in 200..299) throw IllegalStateException(o.str("error") ?: "HTTP $code")
            return o
        }
        override suspend fun get(path: String) = call("GET", path, null)
        override suspend fun post(path: String, body: JsonObject) = call("POST", path, body)
    }

    private fun JsonObject.obj(k: String): JsonObject = this[k]?.jsonObject ?: throw IllegalStateException("Kiloswap: no $k in its answer")
    private fun JsonObject.str(k: String): String? = (this[k] as? JsonPrimitive)?.contentOrNull
    private fun JsonObject.reqStr(k: String): String = str(k) ?: throw IllegalStateException("Kiloswap: no $k in its answer")
    private fun JsonObject.long(k: String): Long = this[k]?.jsonPrimitive?.longOrNull ?: throw IllegalStateException("Kiloswap: no $k in its answer")
    private fun JsonObject.int(k: String): Int = this[k]?.jsonPrimitive?.intOrNull ?: throw IllegalStateException("Kiloswap: no $k in its answer")
    private fun JsonObject.double(k: String): Double = this[k]?.jsonPrimitive?.doubleOrNull ?: throw IllegalStateException("Kiloswap: no $k in its answer")

    suspend fun pair(api: Api): Pair {
        val p = api.get("/v2/swap/reverse").obj("BTC").obj("BTC")
        val lim = p.obj("limits"); val fees = p.obj("fees"); val mf = fees.obj("minerFees")
        return Pair(p.reqStr("hash"), lim.long("minimal"), lim.long("maximal"), fees.double("percentage"), mf.long("lockup"), mf.long("claim"))
    }

    suspend fun create(api: Api, amount: Long, paymentHash: ByteArray, claimPublicKey: ByteArray, pairHash: String): Created {
        val o = api.post("/v2/swap/reverse", buildJsonObject {
            put("from", "BTC"); put("to", "BTC"); put("invoiceAmount", amount)
            put("preimageHash", paymentHash.toHex()); put("claimPublicKey", claimPublicKey.toHex()); put("pairHash", pairHash)
        })
        val tree = o.obj("swapTree")
        return Created(o.reqStr("id"), o.reqStr("invoice"), o.reqStr("lockupAddress"), o.reqStr("refundPublicKey"),
            o.int("timeoutBlockHeight"), o.long("onchainAmount"), tree.obj("claimLeaf").reqStr("output"), tree.obj("refundLeaf").reqStr("output"))
    }

    suspend fun status(api: Api, id: String): String = api.get("/v2/swap/$id").reqStr("status")
    suspend fun lockupHex(api: Api, id: String): String = api.get("/v2/swap/reverse/$id/transaction").reqStr("hex")

    // ------------------------------------------------------------------ checks before paying

    /** The scriptPubKey of a bc1/bcrt1 segwit address (the lockup address the service gave). */
    fun segwitScript(address: String): ByteArray {
        val a = address.trim().lowercase()
        val hrp = a.substringBefore('1')
        require(hrp == "bc" || hrp == "bcrt" || hrp == "tb") { "not a segwit address: $address" }
        val sw = Bech32.decodeSegwit(hrp, a) ?: throw IllegalArgumentException("bad address checksum: $address")
        val op = if (sw.witnessVersion == 0) 0x00 else (0x50 + sw.witnessVersion)
        return byteArrayOf(op.toByte(), sw.program.size.toByte()) + sw.program
    }

    /** The invoice as this phone's own node decodes it. */
    data class Invoice(val hash: String, val sats: Long, val blake2b: Boolean)

    /**
     * Why the swap the service created must not be paid, or null: the lockup address, the claim
     * leaf and the refund leaf are the ones rebuilt here; the invoice pays exactly [amount] for our
     * preimage's hash, on this chain; the lockup amount is what the fees said (one sat of rounding
     * allowed); the timeout leaves time.
     */
    fun mismatch(c: Created, amount: Long, paymentHash: ByteArray, claimPub: ByteArray, pair: Pair, inv: Invoice, tip: Int): String? {
        val server = runCatching { Hashes.hexToBytes(c.refundPublicKey) }.getOrNull()
        if (server == null || server.size != 33) return "the service's key is not a public key"
        val out = runCatching { SwapScript.reverse(server, claimPub, paymentHash, c.timeoutBlockHeight) }.getOrElse { return "the swap can't be rebuilt: ${it.message}" }
        val addr = runCatching { segwitScript(c.lockupAddress) }.getOrElse { return "the lockup address is not valid" }
        return when {
            !addr.contentEquals(out.pkScript) -> "the lockup address is not the one rebuilt from our key, the hash and the timeout"
            c.claimLeaf.lowercase() != out.claimLeaf.toHex() -> "the claim script is not ours"
            c.refundLeaf.lowercase() != out.refundLeaf.toHex() -> "the refund script is not the expected one"
            inv.hash.lowercase() != paymentHash.toHex() -> "the invoice is not for our secret's hash"
            inv.sats != amount -> "the invoice asks for ${inv.sats} sats, not $amount"
            !inv.blake2b -> "the invoice is not a BTC invoice"
            c.onchainAmount < pair.onchainAmount(amount) - 1 -> "the lockup would hold ${c.onchainAmount} sats, the fees said ${pair.onchainAmount(amount)}"
            c.timeoutBlockHeight - tip < MIN_BLOCKS_TO_TIMEOUT -> "the swap's timeout (block ${c.timeoutBlockHeight}) is too close"
            else -> null
        }
    }

    // ------------------------------------------------------------------ a swap and its steps

    enum class Phase { CREATED, PAID, CLAIMED, DONE, FAILED }

    /**
     * One swap as saved. [preimage] and [claimKey] are the secrets (hex), only ever on the phone.
     * [toScript]: the fresh address of the on-chain wallet the claim pays (as its script).
     */
    data class Swap(
        val id: String, val amount: Long, val preimage: String, val claimKey: String,
        val invoice: String, val serverKey: String, val lockupAddress: String, val timeout: Int, val onchainAmount: Long,
        val toScript: String, val toAddress: String, val created: Long,
        val phase: Phase = Phase.CREATED, val claimTxid: String? = null, val lockupTxid: String? = null,
        val note: String? = null, val claimFeeRate: Long = 1,
    ) {
        val paymentHash: ByteArray get() = Hashes.sha256(Hashes.hexToBytes(preimage))
        val claimPub: ByteArray get() = Ec.publicKey(Hashes.hexToBytes(claimKey))
        fun output(): SwapScript.Output = SwapScript.reverse(Hashes.hexToBytes(serverKey), claimPub, paymentHash, timeout)
        val open: Boolean get() = phase == Phase.CREATED || phase == Phase.PAID || phase == Phase.CLAIMED

        /** Everything but the secrets, which the app keeps apart (the Keychain). */
        fun toJson(): JsonObject = buildJsonObject {
            put("id", id); put("amount", amount); put("invoice", invoice); put("serverKey", serverKey)
            put("lockupAddress", lockupAddress); put("timeout", timeout); put("onchainAmount", onchainAmount); put("toScript", toScript)
            put("toAddress", toAddress); put("created", created); put("phase", phase.name)
            put("claimTxid", claimTxid?.let { JsonPrimitive(it) } ?: JsonNull)
            put("lockupTxid", lockupTxid?.let { JsonPrimitive(it) } ?: JsonNull)
            put("note", note?.let { JsonPrimitive(it) } ?: JsonNull)
            put("claimFeeRate", claimFeeRate)
        }

        companion object {
            fun fromJson(o: JsonObject, preimage: String, claimKey: String): Swap {
                fun s(k: String) = (o[k] as? JsonPrimitive)?.contentOrNull
                return Swap(s("id")!!, o["amount"]!!.jsonPrimitive.longOrNull!!, preimage, claimKey, s("invoice")!!, s("serverKey")!!,
                    s("lockupAddress")!!, o["timeout"]!!.jsonPrimitive.intOrNull!!, o["onchainAmount"]!!.jsonPrimitive.longOrNull!!, s("toScript")!!,
                    s("toAddress")!!, o["created"]!!.jsonPrimitive.longOrNull!!, Phase.valueOf(s("phase")!!),
                    s("claimTxid")?.ifEmpty { null }, s("lockupTxid")?.ifEmpty { null }, s("note")?.ifEmpty { null },
                    o["claimFeeRate"]?.jsonPrimitive?.longOrNull ?: 1)
            }
        }
    }

    /** Fresh secrets for a new swap: a 32-byte preimage and a 32-byte claim key, from the system's CSPRNG. */
    fun newSecrets(): kotlin.Pair<ByteArray, ByteArray> {
        val pre = secureRandomBytes(32)
        var k: ByteArray
        do { k = secureRandomBytes(32) } while (!Ec.isValidSecret(k))
        return pre to k
    }

    /** What the wallet around the swap provides: its own server or node. */
    interface Wallet {
        /** The chain tip as the wallet's own server or node sees it. */
        suspend fun tip(): Int
        /** Confirmations of [txid] paying [script], as the wallet's own server or node sees it (0 = mempool or unseen). */
        suspend fun confirmations(txid: String, script: ByteArray): Int
        /** Sends [hex] through the wallet's own server or node; returns the txid. */
        suspend fun broadcast(hex: String): String
    }

    /**
     * One step of an open swap, from what the service, the chain and the wallet say now. Returns the
     * swap as it is after the step (save it), unchanged when there is nothing to do yet.
     */
    suspend fun step(s: Swap, api: Api, w: Wallet): Swap {
        if (!s.open) return s
        val st = runCatching { status(api, s.id) }.getOrNull()
        if (s.phase == Phase.CLAIMED) {
            // The claim is out: done once it confirms (Kiloswap then settles the held payment).
            val c = s.claimTxid ?: return s.copy(phase = Phase.PAID)
            if (runCatching { w.confirmations(c, Hashes.hexToBytes(s.toScript)) }.getOrDefault(0) >= 1 || st == "invoice.settled")
                return s.copy(phase = Phase.DONE, note = null)
            // Not seen yet: send it again (a server that dropped it, a restart before it left).
            runCatching { claimHex(s, lockupHex(api, s.id))?.let { w.broadcast(it) } }
            return s
        }
        when (st) {
            "swap.expired", "invoice.expired", "transaction.failed", "transaction.refunded", "invoice.failedToPay" ->
                return s.copy(phase = Phase.FAILED, note = st)
        }
        if (st != "transaction.mempool" && st != "transaction.confirmed") {
            if (w.tip() >= s.timeout) return s.copy(phase = Phase.FAILED, note = "timeout passed without a lockup")
            return s
        }
        // The lockup is out: check it ourselves before anything leaves the phone.
        val out = s.output()
        val lockup = SwapScript.findLockup(lockupHex(api, s.id), out, s.onchainAmount).getOrElse {
            return s.copy(note = "lockup refused: ${it.message}")
        }
        // One confirmation on our own server/node: a lockup in the mempool could still be double-spent
        // after the preimage is out.
        val conf = runCatching { w.confirmations(lockup.txid, out.pkScript) }.getOrDefault(0)
        if (conf < 1) return s.copy(lockupTxid = lockup.txid, note = "waiting for the lockup to confirm")
        if (w.tip() >= s.timeout - 2) return s.copy(note = "too close to the timeout to claim safely", lockupTxid = lockup.txid)
        val claim = SwapScript.claim(out, lockup, Hashes.hexToBytes(s.preimage), Hashes.hexToBytes(s.claimKey),
            Hashes.hexToBytes(s.toScript), s.claimFeeRate)
        val sent = runCatching { w.broadcast(claim.hex) }
        // Also handed to Kiloswap, which relays it (and settles the held payment from its witness).
        runCatching { api.post("/v2/chain/BTC/transaction", buildJsonObject { put("hex", claim.hex) }) }
        return s.copy(phase = Phase.CLAIMED, claimTxid = claim.txid, lockupTxid = lockup.txid,
            note = sent.exceptionOrNull()?.let { "claim sent to Kiloswap; our server said: ${it.message}" })
    }

    /** The claim of [s] again, to resend it (same txid: the signature is over the same message). */
    fun claimHex(s: Swap, lockupHex: String): String? = runCatching {
        val out = s.output()
        val l = SwapScript.findLockup(lockupHex, out, s.onchainAmount).getOrThrow()
        SwapScript.claim(out, l, Hashes.hexToBytes(s.preimage), Hashes.hexToBytes(s.claimKey), Hashes.hexToBytes(s.toScript), s.claimFeeRate).hex
    }.getOrNull()

    /** The claim's fee rate: within the claim fee the swap set aside, at least 1 sat/vB. */
    fun claimFeeRate(pair: Pair, toScriptLen: Int): Long = maxOf(1L, pair.claimFee / SwapScript.claimVsize(toScriptLen))
}
