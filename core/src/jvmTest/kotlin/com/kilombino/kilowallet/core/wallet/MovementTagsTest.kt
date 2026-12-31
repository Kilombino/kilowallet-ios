package com.kilombino.kilowallet.core.wallet

import com.kilombino.kilowallet.core.kilojoin.PoolSession
import com.kilombino.kilowallet.core.kilojoin.RoundView
import com.kilombino.kilowallet.core.wallet.MovementTags.ARK
import com.kilombino.kilowallet.core.wallet.MovementTags.EXTERNAL
import com.kilombino.kilowallet.core.wallet.MovementTags.HOT
import com.kilombino.kilowallet.core.wallet.MovementTags.JAM
import com.kilombino.kilowallet.core.wallet.MovementTags.JB
import com.kilombino.kilowallet.core.wallet.MovementTags.LIGHTNING
import com.kilombino.kilowallet.core.wallet.MovementTags.MINING
import com.kilombino.kilowallet.core.wallet.MovementTags.POOL
import com.kilombino.kilowallet.core.wallet.MovementTags.SELF
import com.kilombino.kilowallet.core.wallet.MovementTags.WATCH
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** 1.8.9 (Android's MovementTagsTest, no CJ chip on iOS): the chips on each movement, and the pools shown done from 1 conf. */
class MovementTagsTest {
    private val id = { c: Char -> c.toString().repeat(64) }
    private val src = MovementTags.Sources(
        ownScripts = mapOf(WATCH to setOf("w1", "w2"), JAM to setOf("j1"), HOT to setOf("h1")),
        ownTxs = mapOf(WATCH to mapOf(id('7') to 5_000L), JAM to mapOf(id('8') to -9_000L)),
        lightning = setOf(id('a')), ark = setOf(id('b')), pools = setOf(id('c')), joinblaket = setOf(id('d')),
    )
    private fun send(txid: String, foreign: List<String>?, fee: Long? = 200) = TxConf(txid, 3, false, -10_000, fee = fee, foreignOuts = foreign)
    private fun recv(txid: String, coinbase: Boolean = false) = TxConf(txid, 3, false, 10_000, coinbase = coinbase, foreignOuts = listOf("x"))

    @AfterTest fun noStore() { MovementTags.store = null }

    @Test fun sendsSayWhereTheyWent() {
        assertEquals(listOf(EXTERNAL), MovementTags.classify(send(id('1'), listOf("x9")), HOT, src))
        assertEquals(listOf(SELF), MovementTags.classify(send(id('2'), emptyList()), HOT, src))
        assertEquals(listOf(WATCH), MovementTags.classify(send(id('3'), listOf("w2")), HOT, src))
        assertEquals(listOf(JAM), MovementTags.classify(send(id('3'), listOf("j1")), HOT, src))
        // a payment with change to a watch-only address of the phone and one to an outsider
        assertEquals(listOf(WATCH, EXTERNAL), MovementTags.classify(send(id('3'), listOf("w1", "x")), HOT, src))
        assertEquals(listOf(LIGHTNING), MovementTags.classify(send(id('a'), listOf("ln-node")), HOT, src))
        assertEquals(listOf(ARK), MovementTags.classify(send(id('b'), listOf("ark-board")), HOT, src))
    }

    @Test fun poolsAndJoinBlaketSayTheWayNotTheOtherPeople() {
        // iOS: a send through a pool says POOL (Android's CJ chip is never shown here).
        assertEquals(listOf(POOL), MovementTags.classify(send(id('c'), listOf("p1", "p2")), HOT, src))
        assertEquals(listOf(JB), MovementTags.classify(send(id('d'), listOf("m1", "m2")), HOT, src))
        assertEquals(listOf(WATCH, POOL), MovementTags.classify(send(id('c'), listOf("p1", "w1")), HOT, src))
    }

    @Test fun moneyInSaysWhereItCameFrom() {
        assertEquals(listOf(MINING), MovementTags.classify(recv(id('9'), coinbase = true), HOT, src))
        assertEquals(listOf(POOL), MovementTags.classify(recv(id('c')), HOT, src))
        assertEquals(listOf(LIGHTNING), MovementTags.classify(recv(id('a')), HOT, src))
        assertEquals(listOf(ARK), MovementTags.classify(recv(id('b')), HOT, src))
        assertEquals(listOf(JAM), MovementTags.classify(recv(id('8')), HOT, src))
        assertEquals(listOf(EXTERNAL), MovementTags.classify(recv(id('5')), HOT, src))
    }

    @Test fun theWatchWalletSeesTheHotWalletAndItselfIsNeverATag() {
        assertEquals(listOf(HOT), MovementTags.classify(send(id('3'), listOf("h1")), WATCH, src))
        // its own addresses are not "another wallet"
        assertEquals(listOf(EXTERNAL), MovementTags.classify(send(id('3'), listOf("w1")), WATCH, src))
        // outputs unknown: the same transaction seen as money in by another wallet of the phone
        assertEquals(listOf(WATCH), MovementTags.classify(send(id('7'), null), HOT, src))
        assertTrue(MovementTags.classify(TxConf(id('1'), 0, true, null), HOT, src).isEmpty())
    }

    @Test fun noChipSaysAWordIosNeverShows() {
        val all = listOf(MovementTags.HOT, WATCH, JAM, SELF, EXTERNAL, LIGHTNING, ARK, POOL, MINING, JB)
        val banned = Regex("spam|coin ?join|mix|xbt|^cj$", RegexOption.IGNORE_CASE)
        all.forEach { assertFalse(banned.containsMatchIn(it), it) }
    }

    @Test fun registryAndIndexKeepOnlyIdsInTheStore() {
        val m = HashMap<String, String>()
        MovementTags.store = object : MovementTags.Store {
            override fun get(key: String) = m[key]
            override fun put(key: String, value: String?) { if (value == null) m.remove(key) else m[key] = value }
        }
        MovementTags.Registry.mark(JB, listOf(id('d'), "short"))
        MovementTags.Registry.mark(MovementTags.ARK, listOf(id('b')))
        MovementTags.OwnIndex.save(WATCH, listOf("w1", "w2", "w1"), listOf(id('7') to 5_000L, id('6') to -1L))
        assertEquals(setOf(id('d')), MovementTags.Registry.of(JB))
        val s = MovementTags.gather(pools = listOf(id('c')), lightning = listOf(id('a')))
        assertEquals(setOf("w1", "w2"), s.ownScripts[WATCH])
        assertEquals(mapOf(id('7') to 5_000L, id('6') to -1L), s.ownTxs[WATCH])
        assertEquals(setOf(id('c')), s.pools)
        assertEquals(setOf(id('c')), MovementTags.Registry.of(POOL)) // kept after the round is gone
        assertEquals(setOf(id('a')), s.lightning)
        assertEquals(setOf(id('b')), s.ark)
        assertEquals(listOf(WATCH, JB), MovementTags.classify(send(id('d'), listOf("w2", "maker")), HOT, s))
        MovementTags.OwnIndex.forget(WATCH)
        assertEquals(null, MovementTags.OwnIndex.load(WATCH))
        // No store (a test, a screenshot run): nothing kept, nothing breaks.
        MovementTags.store = null
        MovementTags.Registry.mark(JB, listOf(id('e')))
        assertTrue(MovementTags.Registry.of(JB).isEmpty())
    }

    @Test fun roundsAreDoneFromTheFirstConfirmation() {
        val b = PoolSession.Phase.BROADCAST
        assertFalse(RoundView.done(b, 0, ""))
        assertTrue(RoundView.done(b, 1, ""))
        assertEquals(PoolSession.Phase.CONFIRMED, RoundView.shown(b, 2, ""))
        assertEquals(b, RoundView.shown(b, 3, PoolSession.NOT_SENT + " (x)"))
        assertTrue(RoundView.done(PoolSession.Phase.CONFIRMED, 6, ""))
        assertEquals(PoolSession.Phase.OPEN, RoundView.shown(PoolSession.Phase.OPEN, 0, ""))
        assertEquals(PoolSession.Phase.SIGNING, RoundView.shown(PoolSession.Phase.SIGNING, 3, ""))
        assertEquals("Done · Confirmed · 1 conf", RoundView.confirmedLabel(1))
        assertEquals("Done · Confirmed", RoundView.confirmedLabel(PoolSession.DEPTH))
        // the session itself still waits for 6 (coins reused only then)
        assertEquals(6, PoolSession.DEPTH)
    }

    @Test fun theMinimumIsNeverCutOff() {
        assertEquals("2/5 · min 3 people", RoundView.peopleLine(2, 5, 3))
        assertEquals("2/5 · min 3", RoundView.peopleShort(2, 5, 3))
    }
}
