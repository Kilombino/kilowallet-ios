package com.kilombino.kilowallet.app

import com.kilombino.kilowallet.app.i18n.I18n
import com.kilombino.kilowallet.core.wallet.MovementTags

/**
 * 1.8.13 (Android's OwnMoves, Kilombino TG 20427): money moved from one wallet of this phone to another
 * (WATCH → HOT, HOT → WATCH, either → the Lightning node's on-chain wallet) is ONE notification,
 * "WATCH → HOT", not a send to somewhere else from one wallet and a payment in from the other.
 *
 * On iPhone the notifications come from the background look (BalanceWatch.check), which sees only what
 * each address holds, never a transaction's outputs or inputs. So a move is known from what the app
 * itself saw: after each look of a wallet in the app (its transactions with their outputs), a send
 * whose every output stayed on the phone ([outgoing], from the movement's chips) is noted
 * ([noteSend]) with where it went, what reached there and its fee. The background look then tells it
 * once, when it finds that transaction among the coins that came in to either wallet
 * ([BalanceWatch.check]), and both wallets' plain "sent" / "received" notices for it stay quiet.
 * A move the app never saw is told as before (a send and a payment in): nothing is guessed.
 */
object OwnMoves {
    private const val KEY_SENT = "own_moves.sent"
    private const val KEY_TOLD = "own_moves.told"
    private const val KEEP = 300

    /** The wallets a move can be between (the JoinMarket wallet is JoinBlaket's, outside: 1.8.12). */
    val WALLETS = setOf(MovementTags.HOT, MovementTags.WATCH, MovementTags.LIGHTNING)

    /**
     * Where a send of [self] went, when all of it stayed on the phone: the other wallets its [chips]
     * name (as the movement's card shows them). Null when any of it went outside (EXTERNAL) or through
     * a pool or JoinBlaket (their own notices tell those), or when it only moved within [self] (SELF).
     */
    fun outgoing(chips: List<String>, self: String): List<String>? {
        if (chips.isEmpty()) return null
        if (chips.any { it == MovementTags.EXTERNAL || it == MovementTags.JB || it == MovementTags.POOL ||
                it == MovementTags.ARK || it == MovementTags.MINING }) return null
        val to = chips.filter { it in WALLETS && it != self }
        return to.ifEmpty { null }
    }

    /** The wallet of the phone (not [self]) a script hash is, when it is one. */
    fun owner(scriptHash: String, self: String, src: MovementTags.Sources): String? = when {
        scriptHash in src.lightningScripts && self != MovementTags.LIGHTNING -> MovementTags.LIGHTNING
        else -> src.ownScripts.entries.firstOrNull { (w, s) -> w != self && w in WALLETS && scriptHash in s }?.key
    }

    /**
     * Which other wallet of the phone paid an incoming transaction, from the script hashes of the coins
     * it spent (null for an input not known on the phone). All of the inputs must be that one wallet's:
     * a payment with other people's coins among its inputs is a payment from outside.
     */
    fun sourceOf(inputScripts: List<String?>, self: String, src: MovementTags.Sources): String? {
        if (inputScripts.isEmpty() || inputScripts.any { it == null }) return null
        val owners = inputScripts.map { owner(it!!, self, src) }
        val first = owners.first() ?: return null
        return first.takeIf { owners.all { it == first } }
    }

    /** A send the app saw stay on the phone: [from] to [to], [sent] what reached there (fee apart), [fee] when known. */
    data class Sent(val txid: String, val from: String, val to: List<String>, val sent: Long, val fee: Long?)

    fun encode(s: Sent): String = "${s.txid}|${s.from}|${s.to.joinToString("+")}|${s.sent}|${s.fee ?: ""}"
    fun decode(e: String): Sent? {
        val f = e.split('|'); if (f.size != 5 || f[0].length != 64) return null
        val to = f[2].split('+').filter { it in WALLETS }.ifEmpty { return null }
        return Sent(f[0], f[1].takeIf { it in WALLETS } ?: return null, to, f[3].toLongOrNull() ?: return null, f[4].toLongOrNull())
    }

    fun noteSend(p: Prefs, s: Sent) {
        val l = list(p, KEY_SENT)
        if (l.any { it.startsWith(s.txid + "|") }) return
        p.put(KEY_SENT, (l + encode(s)).takeLast(KEEP).joinToString(","))
    }

    fun sent(p: Prefs, txid: String): Sent? = list(p, KEY_SENT).firstOrNull { it.startsWith("$txid|") }?.let(::decode)

    /** The noted sends of [from] not told yet. */
    fun pendingFrom(p: Prefs, from: String): List<Sent> =
        list(p, KEY_SENT).mapNotNull(::decode).filter { it.from == from && told(p, it.txid) == null }

    /** How far [txid]'s move was told: null not yet, false in the mempool, true confirmed. */
    fun told(p: Prefs, txid: String): Boolean? =
        list(p, KEY_TOLD).firstOrNull { it.startsWith("$txid|") }?.substringAfter('|')?.let { it == "1" }

    fun markTold(p: Prefs, txid: String, confirmed: Boolean) {
        val l = list(p, KEY_TOLD).filterNot { it.startsWith("$txid|") }
        p.put(KEY_TOLD, (l + "$txid|${if (confirmed) "1" else "0"}").takeLast(KEEP).joinToString(","))
    }

    private fun list(p: Prefs, key: String): List<String> = p.get(key).orEmpty().split(',').filter { it.isNotEmpty() }

    /** What the notification's title says: "WATCH → HOT" (the chips' words, translated as the chips are). */
    fun title(from: String, to: List<String>): String =
        I18n.tr(MovementTags.label(from)) + " → " + to.joinToString(" + ") { I18n.tr(MovementTags.label(it)) }

    /** The notification's text: "Bitcoin · 150 000 sats · fee 209 sats · 1 conf" (English: translated when shown). */
    fun text(amount: Long, fee: Long?, confirmed: Boolean): String =
        "Bitcoin · ${com.kilombino.kilowallet.core.wallet.formatSats(amount)} sats" +
            (fee?.takeIf { it > 0 }?.let { " · fee ${com.kilombino.kilowallet.core.wallet.formatSats(it)} sats" } ?: "") +
            " · " + (if (confirmed) "1 conf" else "0 conf")
}
