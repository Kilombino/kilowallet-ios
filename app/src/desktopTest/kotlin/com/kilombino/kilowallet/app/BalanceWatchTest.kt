package com.kilombino.kilowallet.app

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class BalanceWatchTest {
    private val old = listOf(BalanceWatch.Entry("a", 10_000, 0), BalanceWatch.Entry("b", 0, 0))

    @Test fun aPaymentInTheMempoolThenConfirmed() {
        val inMempool = mapOf("a" to (10_000L to 0L), "b" to (0L to 5_000L))
        assertEquals(listOf("New incoming payment in the mempool: +5 000 sats"), BalanceWatch.changes(old, inMempool).map { it.replace(' ', ' ').replace(' ', ' ') })
        val after = old.map { BalanceWatch.Entry(it.s, inMempool[it.s]!!.first, inMempool[it.s]!!.second) }
        assertTrue(BalanceWatch.changes(after, mapOf("a" to (10_000L to 0L), "b" to (5_000L to 0L))).single().startsWith("Confirmed: "))
    }

    @Test fun sentAndNothing() {
        assertTrue(BalanceWatch.changes(old, mapOf("a" to (0L to 0L), "b" to (0L to 0L))).single().startsWith("Sent: "))
        assertEquals(emptyList(), BalanceWatch.changes(old, mapOf("a" to (10_000L to 0L))))
    }

    /** 1.8.12b (Kilombino TG 20349): a send says how and where; money in from another wallet of the phone is told once. */
    @Test fun sendsSayHowAndWhereAndThePhonesOwnMoneyInIsToldOnce() {
        val id = { c: Char -> c.toString().repeat(64) }
        val M = com.kilombino.kilowallet.core.wallet.MovementTags
        val src = com.kilombino.kilowallet.core.wallet.MovementTags.Sources(ownTxs = mapOf(M.HOT to mapOf(id('h') to -20_000L),
                M.JAM to mapOf(id('j') to -5_000L), M.WATCH to mapOf(id('w') to 30_000L)),
            ownScripts = mapOf(M.HOT to setOf("h1")),
            pools = setOf(id('p'), id('q')), joinblaket = setOf(id('b')), lightning = setOf(id('l')), lightningScripts = setOf("ln1"),
            dests = mapOf(id('b') to setOf("ln1"), id('q') to setOf("x7")))
        // a kept destination: said
        assertEquals(" · JOINBLAKET · LIGHTNING", BalanceWatch.sendWay(id('b'), 50_000, M.HOT, src))
        assertEquals(" · POOL · EXTERNAL", BalanceWatch.sendWay(id('q'), 50_000, M.HOT, src))
        // no destination kept and no fee or outputs known (a send, or only the fee?): the way, nothing guessed
        assertEquals(" · POOL", BalanceWatch.sendWay(id('p'), 50_000, M.HOT, src))
        assertEquals("", BalanceWatch.sendWay(id('x'), 50_000, M.HOT, src))
        // what the phone's records say: the node's own transaction, another wallet of the phone that got it
        assertEquals(" · LIGHTNING", BalanceWatch.sendWay(id('l'), 50_000, M.HOT, src))
        assertEquals(" · WATCH", BalanceWatch.sendWay(id('w'), 30_200, M.HOT, src))
        // with the data: only the fee left (SELF), or the card's chips
        assertEquals(" · SELF", BalanceWatch.sendWay(id('x'), 209, M.HOT, src, fee = 209, foreignOuts = emptyList()))
        assertEquals(" · POOL · SELF", BalanceWatch.sendWay(id('p'), 1_200, M.HOT, src, fee = 1_200, foreignOuts = listOf("p1")))
        assertEquals(" · EXTERNAL", BalanceWatch.sendWay(id('x'), 50_000, M.HOT, src, fee = 200, foreignOuts = listOf("x9")))
        assertEquals("", BalanceWatch.sendWay(null, 50_000, M.HOT, src))
        val sent = BalanceWatch.changes(old, mapOf("a" to (0L to 0L)), way = { s -> BalanceWatch.sendWay(id('q'), s, M.HOT, src) }).single()
        assertTrue(sent.startsWith("Sent: ") && sent.endsWith(" sats · POOL · EXTERNAL"), sent)
        // money in that the HOT wallet sent: the WATCH wallet says nothing (HOT's own notice said it)
        assertTrue(BalanceWatch.fromThePhone(listOf(id('h')), M.WATCH, src))
        assertEquals(emptyList(), BalanceWatch.changes(old, mapOf("a" to (10_000L to 0L), "b" to (0L to 5_000L)), fromThePhone = true))
        // but from the JoinMarket wallet (outside the phone's wallets), from itself, or unknown: told as usual
        assertFalse(BalanceWatch.fromThePhone(listOf(id('j')), M.WATCH, src))
        assertFalse(BalanceWatch.fromThePhone(listOf(id('h')), M.HOT, src))
        assertFalse(BalanceWatch.fromThePhone(emptyList(), M.WATCH, src))
        assertFalse(BalanceWatch.fromThePhone(listOf(id('h'), id('x')), M.WATCH, src))
        // the words translated as the chips are
        com.kilombino.kilowallet.app.i18n.I18n.loader = { l -> java.io.File("src/commonMain/composeResources/files/i18n/$l.json").takeIf { it.exists() }?.readText() }
        kotlinx.coroutines.runBlocking { com.kilombino.kilowallet.app.i18n.I18n.ensure(com.kilombino.kilowallet.app.i18n.I18n.ES) }
        com.kilombino.kilowallet.app.i18n.I18n.lang.value = com.kilombino.kilowallet.app.i18n.I18n.ES
        try {
            val es = com.kilombino.kilowallet.app.i18n.I18n.tr(sent)
            assertTrue(es.endsWith(" · POOL · EXTERNO") && !es.startsWith("Sent"), es)
            assertTrue(com.kilombino.kilowallet.app.i18n.I18n.tr("Sent: −1 000 sats · JOINBLAKET · PROPIO".replace("PROPIO", "SELF")).endsWith(" · JOINBLAKET · PROPIO"))
        } finally { com.kilombino.kilowallet.app.i18n.I18n.lang.value = com.kilombino.kilowallet.app.i18n.I18n.EN }
    }

    @Test fun theKeptListReadsBack() {
        val l = listOf(BalanceWatch.Entry("ab12", 5, -3), BalanceWatch.Entry("cd34", 0, 7))
        assertEquals(l, BalanceWatch.decode(BalanceWatch.encode(l)))
        assertEquals(emptyList(), BalanceWatch.decode(null))
    }
}
