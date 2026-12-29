package com.kilombino.kilowallet.app

import androidx.compose.ui.graphics.ImageBitmap
import com.kilombino.kilowallet.app.ui.ServerStatus
import com.kilombino.kilowallet.app.ui.spliceLines
import com.kilombino.kilowallet.app.ui.spliceUnconfirmed
import com.kilombino.kilowallet.core.chain.NodeEndpoint
import com.kilombino.kilowallet.core.ln.Kiloswap
import com.kilombino.kilowallet.core.ln.Lnd
import com.kilombino.kilowallet.core.chain.TransportFactory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Android 1.8.6 on the iPhone: the server's state said truthfully, resizes counted from the wallet's server, Kiloswap's secrets. */
class Release186Test {

    /** A platform whose Keychain can be made to refuse (save fails) or to forget (load gives nothing). */
    private class Plat : AppPlatform {
        val mem = java.util.concurrent.ConcurrentHashMap<String, String>()
        val secrets = java.util.concurrent.ConcurrentHashMap<String, String>()
        @Volatile var refuseSave = false
        @Volatile var refuseLoad = false
        override val seeds = object : SeedStore {
            override fun hasSeed() = false
            override fun save(secret: String, done: (String?) -> Unit) = done(null)
            override fun load(reason: String, done: (String?, String?) -> Unit) = done(null, "no")
            override fun delete() {}
        }
        override val prefs = object : Prefs {
            override fun get(key: String) = mem[key]
            override fun put(key: String, value: String?) { if (value == null) mem.remove(key) else mem[key] = value }
        }
        override val transports = TransportFactory { _, _, _, _ -> error("no network in this test") }
        override val unlockName = "test"
        override fun qrImage(text: String): ImageBitmap? = null
        override val canScanQr = false
        override fun scanQr(done: (String?) -> Unit) = done(null)
        override val demoScreen: String? = null
        override val appVersion = "test"
        // As IosPlatform: a Keychain that doesn't keep it throws.
        override fun secretGet(name: String): String? = if (refuseLoad) null else secrets[name]
        override fun secretPut(name: String, value: String?) {
            if (value == null) { secrets.remove(name); return }
            if (refuseSave) throw IllegalStateException("The Keychain did not keep a secret: -25308")
            secrets[name] = value
        }
    }

    private fun swap(id: String) = Kiloswap.Swap(id, 50_000, "11".repeat(32), "22".repeat(32), "lnbc1", "03" + "33".repeat(32),
        "bc1qlockup", 990_000, 49_000, "0014" + "44".repeat(20), "bc1qto", 1_798_000_000)

    private fun model(p: Plat) = KiloswapModel(p, LightningModel(p), object : Kiloswap.Wallet {
        override suspend fun tip(): Int = 988_000
        override suspend fun confirmations(txid: String, script: ByteArray): Int = 0
        override suspend fun broadcast(hex: String): String = error("no")
    }, { null })

    /** The report's case: a Keychain that refuses makes the swap fail before it is shown, so it can never be paid. */
    @Test fun aSwapWhoseSecretsTheKeychainRefusesIsNeitherSavedNorPaid() {
        val p = Plat().apply { refuseSave = true }
        val ks = model(p)
        assertFailsWith<IllegalStateException> { ks.save(swap("a")) }
        assertNull(p.prefs.get(KiloswapModel.K_LIST))
        assertFailsWith<IllegalStateException> { ks.pay(swap("a")) }
    }

    /** A swap whose secrets can't be read now is kept on disk as it was, through later saves, and named. */
    @Test fun aSwapWhoseSecretsCantBeReadIsKeptAndNamed() {
        val p = Plat()
        model(p).save(swap("a"))
        p.refuseLoad = true
        val ks = model(p)
        assertTrue(ks.load().isEmpty())
        assertEquals(listOf("a"), ks.unreadable.value)
        p.refuseLoad = false

        ks.save(swap("b").copy(preimage = "55".repeat(32), claimKey = "66".repeat(32)))
        // "a" was not erased by the write of "b": once the Keychain answers again, both are there.
        val back = model(p).load()
        assertEquals(setOf("a", "b"), back.map { it.id }.toSet())
        assertEquals("11".repeat(32), back.first { it.id == "a" }.preimage)
    }

    private fun splice(state: String, confs: Int = 0, we: Boolean = false, dead: Boolean = false) =
        Lnd.Splice(state, 748_816, "40".repeat(32), confs, 6, dead, "in_mempool", 1_348_816, 478, we, false, "40".repeat(32) + ":0")

    @Test fun aResizeConfirmedOnChainIsNotShownAsWaiting() {
        val sp = splice("broadcast")
        assertTrue(spliceUnconfirmed(sp, null))
        assertEquals("Waiting for its first confirmation. The channel works meanwhile.", spliceLines(sp, 0).second)
        assertFalse(spliceUnconfirmed(sp, 4))
        assertEquals("4/6 confirmations. The channel works meanwhile.", spliceLines(sp, 4).second)
        assertEquals("17 confirmations. Waiting for both nodes to lock it in; the channel works meanwhile.", spliceLines(sp, 17).second)
        assertEquals("Confirmed. Waiting for the other node to lock it in (it may wait for more confirmations).",
            spliceLines(splice("confirmed", we = true), 9).second)
        assertFalse(spliceUnconfirmed(splice("broadcast", dead = true), null))
    }

    @Test fun whichServerIsNotAnsweringAndSince() {
        assertEquals("Your Electrum server 192.168.1.20:50001 isn't answering.",
            ServerStatus.notAnswering(NodeEndpoint("192.168.1.20", 50001, true), byRpc = false))
        assertEquals("Your node isn't answering.", ServerStatus.notAnswering(NodeEndpoint.DEFAULT, byRpc = true))
        // 2026-12-29 18:36:34 UTC, read in UTC+1.
        assertEquals("19:36", ServerStatus.clock(1_798_569_394_000, 3600))
        assertNull(ServerStatus.clock(0, 0))
        assertEquals("Not answering now: the balance shown is the last one seen.", ServerStatus.answered(UiState(unreachable = "timeout"), 0))
        assertNull(ServerStatus.answered(UiState(), 0))
    }
}
