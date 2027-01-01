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
        // 1.8.12: always a destination too (no destination kept, more than the fee left: EXTERNAL)
        assertEquals(listOf(EXTERNAL, POOL), MovementTags.classify(send(id('c'), listOf("p1", "p2")), HOT, src))
        assertEquals(listOf(EXTERNAL, JB), MovementTags.classify(send(id('d'), listOf("m1", "m2")), HOT, src))
        assertEquals(listOf(WATCH, POOL), MovementTags.classify(send(id('c'), listOf("p1", "w1")), HOT, src))
    }

    /**
     * 1.8.10 (Android's test; POOL is the way here, no CJ chip): a send through a pool or JoinBlaket
     * says where it went (the destination) and the way, together.
     */
    @Test fun sharedSendsSayTheDestinationAndTheWay() {
        val d = src.copy(
            lightningScripts = setOf("ln1"),
            dests = mapOf(id('d') to setOf("ln1"), id('c') to setOf("h1"), id('e') to setOf("j1"), id('f') to setOf("w2"), id('g') to setOf("x7")),
            joinblaket = setOf(id('d'), id('e'), id('f'), id('g')), pools = setOf(id('c'), id('e')),
        )
        // HOT -> LIGHTNING through JoinBlaket (Kilombino's case): LIGHTNING and JB, not JB alone
        assertEquals(listOf(LIGHTNING, JB), MovementTags.classify(send(id('d'), listOf("m1", "ln1", "m2")), HOT, d))
        // a pool back into the same wallet
        assertEquals(listOf(SELF, POOL), MovementTags.classify(send(id('c'), listOf("p1", "p2")), HOT, d))
        assertEquals(listOf(JAM, JB), MovementTags.classify(send(id('e'), listOf("m1")), HOT, d.copy(pools = emptySet())))
        assertEquals(listOf(WATCH, JB), MovementTags.classify(send(id('f'), listOf("m1", "w2")), HOT, d))
        // to an outsider through JoinBlaket: EXTERNAL and JB
        assertEquals(listOf(EXTERNAL, JB), MovementTags.classify(send(id('g'), listOf("m1", "x7")), HOT, d))
        // ARK seen by the Ark wallet, through JoinBlaket
        val ark = d.copy(ark = setOf(id('g')))
        assertEquals(listOf(ARK, JB), MovementTags.classify(send(id('g'), listOf("m1", "x7")), HOT, ark))
        // with no destination kept (made before 1.8.10), the Lightning FUND address among the outputs is enough
        val old = src.copy(lightningScripts = setOf("ln1"))
        assertEquals(listOf(LIGHTNING, JB), MovementTags.classify(send(id('d'), listOf("m1", "ln1")), HOT, old))
        // and a plain send to the node's FUND address, before the Lightning tab looked
        assertEquals(listOf(LIGHTNING), MovementTags.classify(send(id('1'), listOf("ln1")), HOT, old))
    }

    @Test fun sharedMoneyInSaysWhereItCameFromAndTheWay() {
        val d = src.copy(joinblaket = setOf(id('d'), id('8')))
        // into JAM from HOT through JoinBlaket: HOT and JB
        val hotSent = d.copy(ownTxs = mapOf(HOT to mapOf(id('8') to -9_000L)))
        assertEquals(listOf(HOT, JB), MovementTags.classify(recv(id('8')), JAM, hotSent))
        // from outside the phone through JoinBlaket
        assertEquals(listOf(EXTERNAL, JB), MovementTags.classify(recv(id('d')), JAM, d))
        // a pool's coin in: POOL (the way and where it came from, one chip)
        assertEquals(listOf(POOL), MovementTags.classify(recv(id('c')), HOT, d))
    }

    /** 1.8.10: the Lightning tab's FUND list (the node's on-chain wallet) and PAY/INVOICE lists get chips too. */
    @Test fun lightningListsSayWhereMoneyCameFromAndWent() {
        val d = src.copy(ownTxs = mapOf(HOT to mapOf(id('1') to -50_000L, id('2') to 30_000L), JAM to mapOf(id('3') to -20_000L)),
            joinblaket = setOf(id('3')), pools = setOf(id('4')), ark = setOf(id('5')))
        assertEquals(listOf(HOT), MovementTags.lightningChain(id('1'), 49_800, "", d))
        assertEquals(listOf(HOT), MovementTags.lightningChain(id('2'), -30_200, "", d))
        assertEquals(listOf(JAM, JB), MovementTags.lightningChain(id('3'), 19_000, "", d))
        assertEquals(listOf(POOL), MovementTags.lightningChain(id('4'), 10_000, "", d))
        assertEquals(listOf(ARK), MovementTags.lightningChain(id('5'), -8_000, "", d))
        assertEquals(listOf(EXTERNAL), MovementTags.lightningChain(id('6'), 7_000, "", d))
        assertEquals(listOf(SELF), MovementTags.lightningChain(id('7'), -100_000, "0:openchannel:shortchanid-0", d))
        assertEquals(listOf(SELF), MovementTags.lightningChain(id('8'), 99_000, "0:closechannel:shortchanid-1", d))
        assertEquals(listOf(EXTERNAL), MovementTags.lightningChain(id('9'), 0, "external-close", d))
        // payments: a Kiloswap swap to the hot wallet's address says HOT; anything else is outside
        assertEquals(listOf(HOT, LIGHTNING), MovementTags.lightningPayment("ab", src, mapOf("ab" to "h1")))
        assertEquals(listOf(EXTERNAL, LIGHTNING), MovementTags.lightningPayment("cd", src, mapOf("ab" to "h1")))
        assertEquals(listOf(EXTERNAL, LIGHTNING), MovementTags.lightningPayment(null, src))
    }

    /** 1.8.10: the destinations kept in the store, and the FUND addresses turned into script hashes. */
    @Test fun destinationsAndFundAddressesAreKeptLocally() {
        val m = HashMap<String, String>()
        MovementTags.store = object : MovementTags.Store {
            override fun get(key: String) = m[key]
            override fun put(key: String, value: String?) { if (value == null) m.remove(key) else m[key] = value }
        }
        MovementTags.Registry.markDest(id('d'), listOf("s1"))
        MovementTags.Registry.markDest(id('d'), listOf("s2"))
        MovementTags.Registry.markDest(id('c'), listOf("s3", "s4"))
        MovementTags.Registry.markDest("short", listOf("s5"))
        MovementTags.Registry.markDest(id('e'), emptyList())
        assertEquals(mapOf(id('d') to setOf("s1", "s2"), id('c') to setOf("s3", "s4")), MovementTags.Registry.dests())
        val fund = "bc1qw508d6qejxtdg4y5r3zarvary0c5xw7kv8f3t4"
        val sh = com.kilombino.kilowallet.core.crypto.Address.electrumScriptHash(
            com.kilombino.kilowallet.core.crypto.Address.decodeToScriptPubKey(fund))
        val s = MovementTags.gather(lightningAddresses = listOf(fund, "not an address"))
        assertEquals(setOf(sh), s.lightningScripts)
        assertEquals(setOf("s3", "s4"), s.dests[id('c')])
        MovementTags.store = null
        MovementTags.Registry.markDest(id('f'), listOf("s6"))
        assertTrue(MovementTags.Registry.dests().isEmpty())
    }

    /** 1.8.12 (Android's poolAndJoinBlaketChipsAndAlwaysADestination, POOL as the way here): Kilombino TG 20335. */
    @Test fun poolAndJoinBlaketChipsAndAlwaysADestination() {
        assertEquals("POOL", MovementTags.label(POOL))
        assertEquals("JOINBLAKET", MovementTags.label(JB))
        assertEquals("EXTERNAL", MovementTags.label(EXTERNAL))
        assertEquals(0xFF278BF5, MovementTags.colorOf(POOL))   // Kilojoin's blue
        assertEquals(0xFF34D399, MovementTags.colorOf(JB))     // JoinBlaket's green
        assertEquals(0xFF2EC4B6, MovementTags.colorOf(JAM))
        assertEquals(0xFFF5B83D, MovementTags.colorOf(LIGHTNING))
        assertEquals(0xFFF7931A, MovementTags.colorOf(HOT))
        assertEquals(0xFFB39DDB, MovementTags.colorOf(WATCH))
        assertEquals(0xFFE5484D, MovementTags.colorOf(ARK))
        assertEquals(0xFFFFC53D, MovementTags.colorOf(MINING))
        assertEquals(0xFFE4EAF4, MovementTags.colorOf(SELF))
        assertEquals(0xFFA7B4C8, MovementTags.colorOf(EXTERNAL))
        // every chip its own colour
        val all = listOf(HOT, WATCH, JAM, SELF, EXTERNAL, LIGHTNING, ARK, MINING, POOL, JB)
        assertEquals(all.size, all.map(MovementTags::colorOf).toSet().size)
        // a pool that only cost the fee (its equal outputs came back): SELF + POOL, even with no destination kept
        val feeOnly = TxConf(id('c'), 3, false, -1_200, fee = 1_200, foreignOuts = listOf("p1", "p2"))
        assertEquals(listOf(SELF, POOL), MovementTags.classify(feeOnly, HOT, src))
        // what Kilombino saw: a round from HOT into the JM wallet
        val toJam = src.copy(dests = mapOf(id('c') to setOf("j1")))
        assertEquals(listOf(JAM, POOL), MovementTags.classify(send(id('c'), listOf("p1")), HOT, toJam))
        assertEquals(listOf("JAM", "POOL"), MovementTags.classify(send(id('c'), listOf("p1")), HOT, toJam).map(MovementTags::label))
        // JoinBlaket in full
        assertEquals(listOf("EXTERNAL", "JOINBLAKET"), MovementTags.classify(send(id('d'), listOf("m1")), HOT, src).map(MovementTags::label))
        // a pool's output paid for by another wallet of the phone says that wallet, and POOL (never POOL POOL)
        val fromJam = src.copy(ownTxs = mapOf(JAM to mapOf(id('c') to -50_000L)))
        assertEquals(listOf(JAM, POOL), MovementTags.classify(recv(id('c')), HOT, fromJam))
        assertEquals(listOf(POOL), MovementTags.classify(recv(id('c')), HOT, src))
        // no send of the HOT wallet is left without a destination chip
        for (t in listOf(send(id('c'), listOf("p1")), send(id('d'), listOf("m1")), send(id('d'), null), feeOnly)) {
            val tags = MovementTags.classify(t, HOT, src)
            assertTrue(tags.any { it != POOL && it != JB }, tags.toString())
        }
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
