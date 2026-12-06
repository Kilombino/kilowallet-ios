package com.kilombino.kilowallet.core.roblo

import kotlinx.coroutines.flow.MutableStateFlow

/**
 * What the Roblosats client asks of Kilowallet's wallet (bridge: walletPay, walletPayInvoice,
 * walletAddress, walletInvoice), as Android's `roblo/RobloWallet.kt`. Each request waits for a
 * native sheet on the ROBLO screen: the amount and the address come from the coordinator and are
 * fixed there; the user chooses the fee and confirms with Face ID as in SEND. The page only gets
 * the txid, "locked", the address picked or the invoice. One request at a time; a sheet closed
 * without paying answers "cancelled".
 */
object RobloWallet {
    sealed class Request(val uuid: String, val orderRef: String) {
        class Pay(uuid: String, val address: String, val sats: Long, orderRef: String, val feeHint: Double) : Request(uuid, orderRef)
        class PayInvoice(uuid: String, val bolt11: String, orderRef: String) : Request(uuid, orderRef)
        class Address(uuid: String, val purpose: String, orderRef: String) : Request(uuid, orderRef)
        class Invoice(uuid: String, val sats: Long, val memo: String) : Request(uuid, "")
    }

    /** The request on screen, until its sheet answers. */
    val request = MutableStateFlow<Request?>(null)

    /** Set by the bridge: the answer for the page (ok + value, or the reason). */
    var answer: ((uuid: String, ok: Boolean, value: String) -> Unit)? = null

    private val ORDER = Regex("^[A-Za-z0-9_-]{1,64}/[0-9]{1,12}$")
    private val PURPOSES = setOf("payout", "refund", "bond_return")
    const val MAX_SATS = 2_100_000_000_000_000L

    fun checkPay(address: String, sats: Long, orderRef: String): String? = when {
        address.length !in 14..100 || address.any { it.isWhitespace() } -> "bad address"
        sats !in 1..MAX_SATS -> "bad amount"
        !ORDER.matches(orderRef) -> "bad order"
        else -> null
    }

    fun checkInvoice(bolt11: String, orderRef: String): String? = when {
        bolt11.length !in 20..2000 || !bolt11.lowercase().startsWith("ln") || bolt11.any { it.isWhitespace() } -> "bad invoice"
        !ORDER.matches(orderRef) -> "bad order"
        else -> null
    }

    /** A bond return address may be asked from the maker form, before the order exists (orderRef ""). */
    fun checkAddress(purpose: String, orderRef: String): String? = when {
        purpose !in PURPOSES -> "bad purpose"
        orderRef.isEmpty() && purpose == "bond_return" -> null
        !ORDER.matches(orderRef) -> "bad order"
        else -> null
    }

    /** Queues [r] for the screen; false when another one is still open. */
    fun offer(r: Request): Boolean = request.compareAndSet(null, r)

    /** The sheet for [r] is done. */
    fun finish(r: Request, ok: Boolean, value: String) {
        request.compareAndSet(r, null)
        answer?.invoke(r.uuid, ok, value)
    }

    /** The draft a SEND prepared really pays [req]: the same address and exactly the amount, to one output. */
    fun draftMatches(req: Request.Pay, draftAddress: String, draftAmount: Long, extraRecipients: Int): Boolean =
        extraRecipients == 0 && draftAmount == req.sats &&
            draftAddress.trim().equals(req.address.trim(), ignoreCase = draftAddress.trim().lowercase().startsWith("bc1"))

    /** "kilobot/24" → "order #24 · Kilobot". */
    fun orderText(ref: String) = if (ref.isEmpty()) "new order" else ref.split('/').let {
        "order #${it.getOrElse(1) { "?" }} · ${it[0].replaceFirstChar { c -> c.uppercase() }}"
    }
}
