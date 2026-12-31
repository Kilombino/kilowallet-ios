package com.kilombino.kilowallet.app

import com.kilombino.kilowallet.core.chain.ElectrumClient
import com.kilombino.kilowallet.core.chain.NodeEndpoint
import com.kilombino.kilowallet.core.jam.JamWallet
import com.kilombino.kilowallet.core.jam.JoinMarket
import com.kilombino.kilowallet.core.wallet.Scanner
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * 🫙 JM, the third wallet (Android's `ui/JamViewModel.kt` and `data/JamWatch.kt`): a JoinMarket
 * (Jam) wallet watched from Jam's read-only export. Its five jars, their movements and coins, what
 * it earned as a maker, and its fidelity bonds with their state; read through the wallet's
 * Electrum server. No SEND: this wallet has no keys, and spending (bonds included) happens in Jam.
 */
class JamModel(
    private val platform: AppPlatform,
    private val scanner: Scanner,
    private val server: () -> Pair<NodeEndpoint, String?>,
    private val gap: () -> Int,
) {
    data class Ui(
        val export: JoinMarket.Export? = null,
        val look: JamWallet.Look? = null,
        val refreshing: Boolean = false,
        val error: String? = null,
    )

    private val prefs = platform.prefs
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val _state = MutableStateFlow(Ui(export = load(prefs)))
    val state: StateFlow<Ui> = _state.asStateFlow()
    private var job: Job? = null

    /** Imports (or imports again) Jam's export; null when done, else why not. */
    fun import(text: String): String? {
        val e = runCatching { JoinMarket.parse(text, allowTestNetworks = platform.demoScreen != null) }.getOrElse { return it.message ?: "Not a JoinMarket export." }
        prefs.put(KEY_EXPORT, e.encode())
        _state.value = Ui(export = e)
        refresh()
        return null
    }

    /** Only this phone stops watching it: nothing changes in Jam. */
    fun forget() {
        job?.cancel()
        prefs.put(KEY_EXPORT, null)
        BalanceWatch.forget(prefs, "JAM")
        com.kilombino.kilowallet.core.wallet.MovementTags.OwnIndex.forget(com.kilombino.kilowallet.core.wallet.MovementTags.JAM)
        _state.value = Ui()
    }

    fun refresh() {
        val e = _state.value.export ?: return
        if (platform.demoScreen != null && platform.labConfig == null) return
        if (job?.isActive == true) return
        _state.update { it.copy(refreshing = true, error = null) }
        job = scope.launch {
            val (ep, pin) = server()
            runCatching {
                scanner.electrum(ep, pin) { c ->
                    JamWallet.look(c, e, gap(), walkTo = { x, b -> usedTop(prefs, x, b) },
                        confTime = { prefs.get("$KEY_CONF$it")?.toLongOrNull() }, setConfTime = { t, v -> prefs.put("$KEY_CONF$t", v.toString()) })
                }
            }.onSuccess { look ->
                if (_state.value.export != e) return@onSuccess
                noteUsed(e, look)
                _state.update { it.copy(look = look, refreshing = false) }
            }.onFailure { err -> _state.update { it.copy(refreshing = false, error = err.message ?: "Could not reach the server.") } }
        }
    }

    /** Remembers how far each jar's branches are used (the next look walks past them), and its addresses for the background check. */
    private fun noteUsed(e: JoinMarket.Export, look: JamWallet.Look) {
        look.rows.filter { it.isUsed && it.chainIndex in 0..1 }.groupBy { it.jar to it.chainIndex }.forEach { (k, rs) ->
            val top = rs.maxOf { it.index } + 1
            if (top > usedTop(prefs, e.xpubs[k.first], k.second)) prefs.put(usedKey(e.xpubs[k.first], k.second), top.toString())
        }
        BalanceWatch.rememberEntries(prefs, "JAM", look.rows.filter { it.isUsed }.map { BalanceWatch.Entry(it.scriptHash, it.confirmed, it.unconfirmed) })
        // 1.8.9: what the JoinMarket wallet owns, for the other wallets' movement chips (MovementTags).
        com.kilombino.kilowallet.core.wallet.MovementTags.OwnIndex.save(com.kilombino.kilowallet.core.wallet.MovementTags.JAM,
            look.rows.map { it.scriptHash }, look.movements.map { it.txid to it.net })
    }

    /** Screenshot runs: a made-up wallet (two jars with coins, a locked bond, a round as a maker). */
    fun setDemo(look: JamWallet.Look, export: JoinMarket.Export) { _state.value = Ui(export = export, look = look) }

    companion object {
        const val KEY_EXPORT = "jam.export"
        private const val KEY_CONF = "jam.conftime."
        private const val KEY_USED = "jam.used."
        private const val KEY_ALERTED = "jam.alerted."

        fun load(p: Prefs): JoinMarket.Export? = p.get(KEY_EXPORT)?.let { runCatching { JoinMarket.parse(it, allowTestNetworks = true) }.getOrNull() }

        private fun usedKey(xpub: String, branch: Int) = KEY_USED + xpub.takeLast(16) + "." + branch
        fun usedTop(p: Prefs, xpub: String, branch: Int): Int = p.get(usedKey(xpub, branch))?.toIntOrNull() ?: 0

        /**
         * The background check's part for the bonds (blocking, the connection open): each bond's
         * state, and each alert once per bond UTXO, in English (the caller translates).
         */
        fun bondAlerts(p: Prefs, client: ElectrumClient, nowS: Long): List<String> {
            val e = load(p) ?: return emptyList()
            val scripts = JoinMarket.bondScripts(e)
            if (scripts.isEmpty()) return emptyList()
            val states = JamWallet.bondStates(scripts, emptyList(), client.listUnspentMany(scripts.map { it.scriptHash }),
                confTime = { p.get("$KEY_CONF$it")?.toLongOrNull() }, setConfTime = { t, v -> p.put("$KEY_CONF$t", v.toString()) }) { h ->
                runCatching { JamWallet.blockTime(client.blockHeader(h)) }.getOrNull()
            }
            val out = ArrayList<String>()
            JamWallet.alerts(states, nowS, alerted = { p.get(KEY_ALERTED + it) == "1" }, setAlerted = { p.put(KEY_ALERTED + it, "1") }) { a, amount, lock, days ->
                val sats = com.kilombino.kilowallet.core.wallet.formatSats(amount)
                out += when (a) {
                    JoinMarket.Alert.UNLOCKS_SOON -> "Fidelity bond of $sats sats unlocks in $days days (${JoinMarket.date(lock)})"
                    JoinMarket.Alert.UNLOCKED -> "Fidelity bond of $sats sats is unlocked: spend or renew it from Jam"
                    JoinMarket.Alert.VALUE_ZERO -> "Fidelity bond of $sats sats no longer counts for makers: renew it from Jam"
                }
            }
            return out
        }
    }
}
