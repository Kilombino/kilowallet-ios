package com.kilombino.kilowallet.app

import com.kilombino.kilowallet.core.wallet.MovementTags
import com.kilombino.kilowallet.core.wallet.MovementTags.EXTERNAL
import com.kilombino.kilowallet.core.wallet.MovementTags.HOT
import com.kilombino.kilowallet.core.wallet.MovementTags.JAM
import com.kilombino.kilowallet.core.wallet.MovementTags.JB
import com.kilombino.kilowallet.core.wallet.MovementTags.LIGHTNING
import com.kilombino.kilowallet.core.wallet.MovementTags.POOL
import com.kilombino.kilowallet.core.wallet.MovementTags.SELF
import com.kilombino.kilowallet.core.wallet.MovementTags.WATCH
import com.kilombino.kilowallet.core.wallet.TxConf
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** 1.8.13 (Android's OwnMovesTest, Kilombino TG 20427): a move between two wallets of the phone is one notification. */
class OwnMovesTest {
    private val src = MovementTags.Sources(
        ownScripts = mapOf(HOT to setOf("h1", "h2"), WATCH to setOf("w1", "w2"), JAM to setOf("j1")),
        lightningScripts = setOf("ln1"),
    )
    private val tx = "f".repeat(64)

    private class MemPrefs : Prefs {
        val m = HashMap<String, String>()
        override fun get(key: String) = m[key]
        override fun put(key: String, value: String?) { if (value == null) m.remove(key) else m[key] = value }
    }

    @Test fun aSendThatStayedOnThePhone() {
        assertEquals(listOf(HOT), OwnMoves.outgoing(listOf(HOT), WATCH))
        assertEquals(listOf(WATCH), OwnMoves.outgoing(listOf(WATCH), HOT))
        assertEquals(listOf(LIGHTNING), OwnMoves.outgoing(listOf(LIGHTNING), HOT))
        assertEquals(listOf(HOT, LIGHTNING), OwnMoves.outgoing(listOf(HOT, LIGHTNING), WATCH))
        // any of it outside, or through a pool / JoinBlaket (they tell those), or only within itself: a plain send
        assertNull(OwnMoves.outgoing(listOf(HOT, EXTERNAL), WATCH))
        assertNull(OwnMoves.outgoing(listOf(POOL, HOT), WATCH))
        assertNull(OwnMoves.outgoing(listOf(JB, LIGHTNING), HOT))
        assertNull(OwnMoves.outgoing(listOf(SELF), HOT))
        assertNull(OwnMoves.outgoing(emptyList(), HOT))
    }

    @Test fun whichWalletPaidIt() {
        assertEquals(WATCH, OwnMoves.sourceOf(listOf("w1", "w2"), HOT, src))
        assertEquals(HOT, OwnMoves.sourceOf(listOf("h1"), LIGHTNING, src))
        assertEquals(HOT, OwnMoves.sourceOf(listOf("h2"), WATCH, src))
        assertEquals(LIGHTNING, OwnMoves.sourceOf(listOf("ln1"), HOT, src))
        // a stranger's coin among them, an input not on the phone, two wallets, JoinBlaket's wallet: from outside
        assertNull(OwnMoves.sourceOf(listOf("w1", "x"), HOT, src))
        assertNull(OwnMoves.sourceOf(listOf("w1", null), HOT, src))
        assertNull(OwnMoves.sourceOf(listOf("w1", "h1"), LIGHTNING, src))
        assertNull(OwnMoves.sourceOf(listOf("j1"), HOT, src))
        assertNull(OwnMoves.sourceOf(emptyList(), HOT, src))
        assertNull(OwnMoves.sourceOf(listOf("h1"), HOT, src))
    }

    @Test fun watchToHotSaysHotOnTheWayOut() {
        // the WATCH send to a fresh HOT address (in HOT's saved look, gap included): the chip is HOT, not EXTERNAL
        val t = TxConf(tx, 0, true, -150_000_209, fee = 209, foreignOuts = listOf("h2"))
        val chips = MovementTags.classify(t, WATCH, src)
        assertEquals(listOf(HOT), chips)
        assertEquals(listOf(HOT), OwnMoves.outgoing(chips, WATCH))
        assertEquals(150_000_000L, t.sent)
    }

    @Test fun titleAndText() {
        assertEquals("WATCH → HOT", OwnMoves.title(WATCH, listOf(HOT)))
        assertEquals("HOT → LIGHTNING", OwnMoves.title(HOT, listOf(LIGHTNING)))
        val text = OwnMoves.text(150_000, 209, true).replace(' ', ' ').replace(' ', ' ')
        assertEquals("Bitcoin · 150 000 sats · fee 209 sats · 1 conf", text)
        assertEquals("Bitcoin · 5 sats · 0 conf", OwnMoves.text(5, null, false))
    }

    /** The background look: told once by whichever wallet sees it first, once more when it confirms; the plain notices quiet. */
    @Test fun oneNoticePerMove() {
        val p = MemPrefs()
        OwnMoves.noteSend(p, OwnMoves.Sent(tx, WATCH, listOf(HOT), 150_000, 209))
        assertEquals(OwnMoves.Sent(tx, WATCH, listOf(HOT), 150_000, 209), OwnMoves.sent(p, tx))
        // HOT sees the coin come in, unconfirmed
        val (n1, e1) = BalanceWatch.moves(p, HOT, mapOf(tx to false), 0)
        assertEquals(1, n1.size); assertEquals("ownmove.$tx", n1[0].id); assertEquals("WATCH → HOT", n1[0].title)
        assertTrue(n1[0].body.endsWith("0 conf")); assertEquals(setOf(tx), e1)
        // WATCH's change in the same transaction: quiet, the move was told
        val (n2, e2) = BalanceWatch.moves(p, WATCH, mapOf(tx to false), 150_209)
        assertTrue(n2.isEmpty()); assertEquals(setOf(tx), e2)
        // it confirms: the same notice again, ✅, once
        val (n3, _) = BalanceWatch.moves(p, HOT, mapOf(tx to true), 0)
        assertEquals("WATCH → HOT ✅", n3.single().title); assertEquals("ownmove.$tx", n3.single().id)
        assertTrue(BalanceWatch.moves(p, WATCH, mapOf(tx to true), 0).first.isEmpty())
        // a transaction the app never saw stay on the phone: nothing is told as a move
        val (n4, e4) = BalanceWatch.moves(p, HOT, mapOf("e".repeat(64) to false), 0)
        assertTrue(n4.isEmpty() && e4.isEmpty())
    }

    @Test fun aSendWithNoChangeIsKnownByItsExactAmount() {
        val p = MemPrefs()
        OwnMoves.noteSend(p, OwnMoves.Sent(tx, HOT, listOf(LIGHTNING), 100_000, 300))
        // HOT lost something else: not this move
        assertTrue(BalanceWatch.moves(p, HOT, emptyMap(), 99_000).first.isEmpty())
        val (n, e) = BalanceWatch.moves(p, HOT, emptyMap(), 100_300)
        assertEquals("HOT → LIGHTNING", n.single().title); assertEquals(setOf(tx), e)
        // the node's wallet is not looked at in the background: no second notice from anywhere
        assertTrue(BalanceWatch.moves(p, HOT, emptyMap(), 100_300).first.isEmpty())
    }
}
