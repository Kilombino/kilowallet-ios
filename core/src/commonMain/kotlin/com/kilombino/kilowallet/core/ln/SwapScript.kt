package com.kilombino.kilowallet.core.ln

import com.kilombino.kilowallet.core.crypto.ByteWriter
import com.kilombino.kilowallet.core.crypto.Ec
import com.kilombino.kilowallet.core.crypto.Hashes
import com.kilombino.kilowallet.core.crypto.Hashes.toHex
import com.kilombino.kilowallet.core.crypto.Ripemd160
import com.kilombino.kilowallet.core.crypto.TxParse
import fr.acinq.secp256k1.Secp256k1

/**
 * A Boltz v2 (taproot) reverse swap's output, rebuilt on the phone from data it checks, and the
 * script-path claim that spends it: the Android app's `ln/SwapScript.kt` (1.7.0), with the curve
 * arithmetic on libsecp256k1 (ACINQ's secp256k1-kmp) instead of Android's BigInteger code. Same
 * construction as Kiloswap's guard (boltz-core):
 *
 *   internal key  MuSig2 KeyAgg (BIP-327) of [server, user], unsorted
 *   claim leaf    OP_SIZE 32 OP_EQUALVERIFY OP_HASH160 <ripemd160(paymentHash)> OP_EQUALVERIFY <user x-only> OP_CHECKSIG
 *   refund leaf   <server x-only> OP_CHECKSIGVERIFY <timeout> OP_CHECKLOCKTIMEVERIFY
 *
 * Kiloswap signs nothing cooperatively, so the claim always goes by the script path: witness
 * [signature, preimage, claim leaf, control block], BIP-341/342 with SIGHASH_DEFAULT.
 */
object SwapScript {
    private const val LEAF_VERSION = 0xc0

    class Output(
        val claimLeaf: ByteArray,
        val refundLeaf: ByteArray,
        /** x-only internal key (the MuSig2 aggregate). */
        val internalKey: ByteArray,
        /** x-only output key, and whether its point has an odd y (the control block's parity bit). */
        val outputKey: ByteArray,
        val outputOddY: Boolean,
    ) {
        val pkScript: ByteArray get() = byteArrayOf(0x51, 0x20) + outputKey
        val claimLeafHash: ByteArray get() = leafHash(claimLeaf)
        /** Spending through the claim leaf: the refund leaf is its only sibling. */
        val claimControlBlock: ByteArray get() =
            byteArrayOf((LEAF_VERSION or if (outputOddY) 1 else 0).toByte()) + internalKey + leafHash(refundLeaf)
    }

    // ---------------------------------------------------------------- building

    /** The reverse swap's output for [server]'s and [user]'s 33-byte keys, the payment hash and the timeout height. */
    fun reverse(server: ByteArray, user: ByteArray, paymentHash: ByteArray, timeout: Int): Output {
        require(server.size == 33 && user.size == 33) { "33-byte compressed keys" }
        require(paymentHash.size == 32) { "a 32-byte payment hash" }
        require(timeout in 1 until 500_000_000) { "the timeout must be a block height" }
        val claim = byteArrayOf(0x82.toByte(), 0x01, 0x20, 0x88.toByte(), 0xa9.toByte(), 0x14) + Ripemd160.digest(paymentHash) +
            byteArrayOf(0x88.toByte(), 0x20) + xOnly(user) + byteArrayOf(0xac.toByte())
        val refund = byteArrayOf(0x20) + xOnly(server) + byteArrayOf(0xad.toByte()) + scriptNum(timeout.toLong()) + byteArrayOf(0xb1.toByte())
        val agg = keyAgg(listOf(server, user))
        val internalX = agg.copyOfRange(1, 33)
        val root = branch(leafHash(claim), leafHash(refund))
        val t = Hashes.taggedHash("TapTweak", internalX + root)
        require(Ec.lessThanN(t)) { "tweak out of range" }
        // The internal key as BIP-341 takes it: the even-y point of its x.
        val q = Secp256k1.pubKeyCompress(Secp256k1.pubKeyTweakAdd(Secp256k1.pubkeyParse(byteArrayOf(0x02) + internalX), t))
        return Output(claim, refund, internalX, q.copyOfRange(1, 33), q[0] == 0x03.toByte())
    }

    /** BIP-327 KeyAgg, keys in the order given (boltz-core does not sort): the aggregate point, compressed. */
    fun keyAgg(keys: List<ByteArray>): ByteArray {
        val l = Hashes.taggedHash("KeyAgg list", keys.fold(ByteArray(0)) { a, k -> a + k })
        val second = keys.firstOrNull { !it.contentEquals(keys[0]) }
        val terms = keys.map { k ->
            val p = Secp256k1.pubkeyParse(Ec.parsePublicKey(k))
            if (second != null && k.contentEquals(second)) p
            else Secp256k1.pubKeyTweakMul(p, modN(Hashes.taggedHash("KeyAgg coefficient", l + k)))
        }
        val sum = runCatching { if (terms.size == 1) terms[0] else Secp256k1.pubKeyCombine(terms.toTypedArray()) }
            .getOrElse { throw IllegalArgumentException("the keys add up to nothing") }
        return Secp256k1.pubKeyCompress(sum)
    }

    /** [x] mod N for a 32-byte big-endian number (a hash is at most a few units of N away). */
    private fun modN(x: ByteArray): ByteArray {
        var v = x.copyOf()
        while (!Ec.lessThanN(v)) {
            val out = ByteArray(32); var borrow = 0
            for (i in 31 downTo 0) {
                val d = (v[i].toInt() and 0xff) - (Ec.N[i].toInt() and 0xff) - borrow
                borrow = if (d < 0) 1 else 0
                out[i] = (d and 0xff).toByte()
            }
            v = out
        }
        return v
    }

    fun leafHash(script: ByteArray): ByteArray =
        Hashes.taggedHash("TapLeaf", byteArrayOf(LEAF_VERSION.toByte()) + compactSize(script.size.toLong()) + script)

    private fun branch(a: ByteArray, b: ByteArray): ByteArray {
        val (x, y) = if (compare(a, b) <= 0) a to b else b to a
        return Hashes.taggedHash("TapBranch", x + y)
    }

    private fun compare(a: ByteArray, b: ByteArray): Int {
        for (i in a.indices) { val d = (a[i].toInt() and 0xff) - (b[i].toInt() and 0xff); if (d != 0) return d }
        return 0
    }

    private fun xOnly(k: ByteArray) = k.copyOfRange(1, 33)

    /** A minimal script number push (as btcd's AddInt64 / bitcoinjs' script.number.encode). */
    internal fun scriptNum(n: Long): ByteArray {
        if (n == 0L) return byteArrayOf(0x00)
        if (n in 1..16) return byteArrayOf((0x50 + n).toByte())
        val out = ArrayList<Byte>()
        var v = n
        while (v > 0) { out.add((v and 0xff).toByte()); v = v ushr 8 }
        if (out.last().toInt() and 0x80 != 0) out.add(0)
        return byteArrayOf(out.size.toByte()) + out.toByteArray()
    }

    // ---------------------------------------------------------------- checking the lockup

    /** Where the swap's coins are: the one output paying the swap's script. */
    class Lockup(val txid: String, val vout: Int, val value: Long)

    /**
     * Why the lockup transaction is not the one the swap promised, or the lockup itself: one output
     * whose script is the rebuilt [output] and whose value is at least [expected] sats. Checked
     * before the preimage leaves the phone.
     */
    fun findLockup(lockupHex: String, output: Output, expected: Long): Result<Lockup> = runCatching {
        val tx = TxParse.parse(lockupHex)
        val hits = tx.outputs.withIndex().filter { it.value.scriptPubKey.contentEquals(output.pkScript) }
        require(hits.isNotEmpty()) { "the lockup transaction does not pay the swap's address (rebuilt here)" }
        require(hits.size == 1) { "the lockup transaction pays the swap's address more than once" }
        val o = hits[0]
        require(o.value.value >= expected) { "the lockup holds ${o.value.value} sats, the swap promised $expected" }
        Lockup(TxParse.txid(tx), o.index, o.value.value)
    }

    // ---------------------------------------------------------------- claiming

    /** The claim's virtual size (one script-path input, one output of [outScriptLen] bytes), for its fee. */
    fun claimVsize(outScriptLen: Int): Int {
        val base = 4 + 1 + 36 + 1 + 4 + 1 + 8 + 1 + outScriptLen + 4
        val wit = 2 + 1 + 65 + 33 + (1 + 73) + (1 + 65)
        return (base * 4 + wit + 3) / 4
    }

    class Claim(val hex: String, val txid: String, val fee: Long, val value: Long)

    /**
     * The claim transaction: [lockup] spent through the claim leaf to [toScript], paying [feeRate]
     * sat/vB. [claimKey] is the swap's 32-byte claim private key, [preimage] the secret behind the invoice.
     */
    fun claim(output: Output, lockup: Lockup, preimage: ByteArray, claimKey: ByteArray, toScript: ByteArray,
              feeRate: Long, auxRand: ByteArray? = null): Claim {
        require(preimage.size == 32) { "a 32-byte preimage" }
        val fee = feeRate * claimVsize(toScript.size)
        val value = lockup.value - fee
        require(value >= 330) { "after the network fee (${fee} sats) the claim would be dust" }
        val version = 2L; val locktime = 0L; val sequence = 0xfffffffdL
        val outpoint = Hashes.hexToBytes(lockup.txid).reversedArray() + u32le(lockup.vout.toLong())
        val sighash = scriptPathSighash(version, locktime, outpoint, lockup.value, output.pkScript, sequence,
            listOf(toScript to value), output.claimLeafHash)
        val sig = if (auxRand != null) Ec.schnorrSign(claimKey, sighash, auxRand) else Ec.schnorrSign(claimKey, sighash)
        val base = ByteWriter().apply {
            write(u32le(version)); write(1); write(outpoint); write(0); write(u32le(sequence))
            write(1); write(u64le(value)); write(compactSize(toScript.size.toLong())); write(toScript); write(u32le(locktime))
        }.toByteArray()
        val witness = listOf(sig, preimage, output.claimLeaf, output.claimControlBlock)
        val full = ByteWriter().apply {
            write(u32le(version)); write(0); write(1)
            write(1); write(outpoint); write(0); write(u32le(sequence))
            write(1); write(u64le(value)); write(compactSize(toScript.size.toLong())); write(toScript)
            write(compactSize(witness.size.toLong())); witness.forEach { write(compactSize(it.size.toLong())); write(it) }
            write(u32le(locktime))
        }.toByteArray()
        val txid = Hashes.doubleSha256(base).reversedArray().toHex()
        return Claim(full.toHex(), txid, fee, value)
    }

    /** BIP-341 signature message for a script-path spend of the only input (ext_flag 1, no annex), hashed. */
    internal fun scriptPathSighash(version: Long, locktime: Long, outpoint: ByteArray, amount: Long, spentScript: ByteArray,
                                   sequence: Long, outputs: List<Pair<ByteArray, Long>>, leafHash: ByteArray): ByteArray {
        val m = ByteWriter()
        m.write(0x00)
        m.write(0x00)
        m.write(u32le(version)); m.write(u32le(locktime))
        m.write(Hashes.sha256(outpoint))
        m.write(Hashes.sha256(u64le(amount)))
        m.write(Hashes.sha256(compactSize(spentScript.size.toLong()) + spentScript))
        m.write(Hashes.sha256(u32le(sequence)))
        val o = ByteWriter(); outputs.forEach { (s, v) -> o.write(u64le(v)); o.write(compactSize(s.size.toLong())); o.write(s) }
        m.write(Hashes.sha256(o.toByteArray()))
        m.write(0x02)
        m.write(u32le(0))
        m.write(leafHash)
        m.write(0x00)
        m.write(u32le(0xffffffffL))
        return Hashes.taggedHash("TapSighash", m.toByteArray())
    }

    private fun u32le(v: Long) = byteArrayOf(v.toByte(), (v ushr 8).toByte(), (v ushr 16).toByte(), (v ushr 24).toByte())
    private fun u64le(v: Long) = ByteArray(8) { ((v ushr (8 * it)) and 0xFF).toByte() }
    private fun compactSize(n: Long): ByteArray = when {
        n < 0xfd -> byteArrayOf(n.toByte())
        n <= 0xffff -> byteArrayOf(0xfd.toByte(), n.toByte(), (n ushr 8).toByte())
        else -> byteArrayOf(0xfe.toByte()) + u32le(n)
    }
}
