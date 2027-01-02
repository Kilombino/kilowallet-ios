package com.kilombino.kilowallet.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import kotlinx.coroutines.launch
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.kilombino.kilowallet.app.AppPlatform
import com.kilombino.kilowallet.app.PoolDest
import com.kilombino.kilowallet.app.PoolPayRequest
import com.kilombino.kilowallet.app.PoolsModel
import com.kilombino.kilowallet.app.PoolsUi
import com.kilombino.kilowallet.app.Screen
import com.kilombino.kilowallet.app.Tab
import com.kilombino.kilowallet.app.UiState
import com.kilombino.kilowallet.app.WalletKind
import com.kilombino.kilowallet.app.WalletModel
import com.kilombino.kilowallet.app.i18n.I18n
import com.kilombino.kilowallet.app.i18n.Text
import com.kilombino.kilowallet.core.chain.Chain
import com.kilombino.kilowallet.core.crypto.Address
import com.kilombino.kilowallet.core.kilojoin.NostrEvent
import com.kilombino.kilowallet.core.kilojoin.PoolPayment
import com.kilombino.kilowallet.core.kilojoin.PoolSession
import com.kilombino.kilowallet.core.kilojoin.RoundView
import com.kilombino.kilowallet.core.kilojoin.PoolTx
import com.kilombino.kilowallet.core.kilojoin.Protocol
import com.kilombino.kilowallet.core.wallet.SpendableUtxo
import com.kilombino.kilowallet.core.wallet.formatSats
import kotlinx.coroutines.delay
import kotlin.math.roundToLong

/*
 * KILOJOIN: shared transactions between people, the Android app's COINJOIN tab (1.3.0) for this
 * wallet: pools of one address type (native SegWit) where each person puts in coins and gets back
 * outputs of exactly the pool's amount, all equal, or pays recipients through one (v5). No server
 * holds any coin; each member checks the transaction and signs only its own inputs.
 */

private fun now() = NostrEvent.nowSeconds()

private fun remaining(at: Long): String {
    val s = at - now()
    return when {
        s <= 0 -> I18n.tr("now")
        s < 3600 -> "${s / 60} min"
        else -> "${s / 3600} h ${(s % 3600) / 60} min"
    }
}

private fun rate(r: Double): String {
    val t = (r * 10).roundToLong()
    return if (t % 10 == 0L) "${t / 10}" else "${t / 10}.${t % 10}"
}

/** "2 × 50 000" for several equal outputs each, the plain amount otherwise. */
private fun poolAmount(t: Protocol.Terms): String = if (t.outputs > 1) "${t.outputs} × ${formatSats(t.amount)}" else formatSats(t.amount)

/** What kind of pool it is, in one line (each piece translated on its own). */
private fun poolKind(t: Protocol.Terms): String = listOf(
    if (t.maxInputs > 1) "up to ${t.maxInputs} coins each" else "one coin each",
    when {
        t.v5 && t.outputs > 1 -> "a shared payment: the creator pays ${t.payments.size} recipient(s); you get ${formatSats(t.mixTotal)} back as ${t.outputs} equal outputs"
        t.v5 -> "a shared payment: the creator pays ${t.payments.size} recipient(s); you get ${formatSats(t.mixTotal)} back in one output"
        t.outputs > 1 -> "${t.outputs} equal outputs each"
        else -> "one equal output each"
    },
    // Kilojoin v6 (Android 1.5.0): asynchronous rounds, with their announced windows.
    t.async?.let { a -> "asynchronous (v6): ${a.vote / 60} min to answer, ${a.outputs / 60} for outputs, ${a.sign / 60} to sign" },
).filterNotNull().joinToString(" · ")

/** A reason that may come from another wallet, in this app's words. */
private fun reasonText(r: String): String = I18n.tr(r.replace(OTHER_WORDS, "equal"))

/** Another wallet's word for the equal outputs, in a reason it sent. */
private val OTHER_WORDS = Regex("(?i)\\bmix(ed|ing)?\\b")

private val active = setOf(PoolSession.Phase.JOINING, PoolSession.Phase.OPEN, PoolSession.Phase.VOTING, PoolSession.Phase.CLOSING,
    PoolSession.Phase.SIGNING, PoolSession.Phase.BROADCAST)

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun PoolsScreen(model: WalletModel, state: UiState, platform: AppPlatform, embedded: Boolean = false) {
    val pools = model.pools
    val ui by pools.state.collectAsState()
    // A heartbeat while the screen is open: countdowns move, and the open pools are looked up again every minute.
    var tick by remember { mutableStateOf(0) }
    LaunchedEffect(Unit) { pools.resume(); pools.refreshPools(); while (true) { delay(2_000); tick++; if (tick % 30 == 0) pools.refreshPools() } }
    if (tick < 0) return

    // On the main screen's KILOJOIN tab (Android: COINJOIN) there is no way back to take: the tabs are above.
    val column: @Composable (@Composable () -> Unit) -> Unit = if (embedded) { c -> TabColumn(c) } else { c -> ScreenColumn(c) }
    column {
        if (!embedded) {
            BackLink { model.back() }
            Text("Kilojoin", style = MaterialTheme.typography.titleLarge, color = TextMain)
        }
        if (state.kind != WalletKind.HOT) {
            Panel(accent = Orange) {
                Explain("Kilojoin needs a wallet that can sign: a watch-only wallet has no keys to take part in a pool. " +
                    "A watch-only key can still receive a pool's outputs: set it in a spending wallet's Kilojoin screen.", color = TextSoft)
            }
            WhatItIs()
            return@column
        }
        if (!ui.enabled) { Intro(pools) { if (embedded) model.selectTab(Tab.BTC) else model.back() }; return@column }
        PoolsMessages(pools, ui)
        ForegroundNote()

        val mine = ui.rounds
        // A round freed by hand (FREE MY COIN) is over for the user: HISTORY, though it is still watched (1.7.3).
        // 1.8.1: a held round whose coin was spent (seen in the mempool is enough) leaves the tab at once (spendSeen).
        val going = mine.filter { it.phase in active && !it.inHistory && !it.spendSeen }
        val finished = mine.filter { (it.phase !in active || it.inHistory) && !it.spendSeen }.sortedByDescending { maxOf(it.endedAt, it.sentAt) }
        // POOLS · IN PROGRESS (n) · HISTORY, as Android 1.4.0; a round waiting on you opens IN PROGRESS.
        var tab by remember { mutableStateOf(when {
            platform.demoScreen?.startsWith("pool-history") == true -> 2
            going.any { it.phase == PoolSession.Phase.SIGNING || it.phase == PoolSession.Phase.VOTING } -> 1
            else -> 0
        }) }
        PoolTabs(tab, going.size) { tab = it }
        if (tab == 1) {
            if (going.isEmpty()) Explain("No rounds going. Join a pool, or open your own, in POOLS.")
            going.forEach { RoundCard(model, pools, it, ui.rev, platform) }
            return@column
        }
        if (tab == 2) {
            if (finished.isEmpty()) Explain("Confirmed and cancelled rounds show here until you remove them.")
            else {
                finished.forEach { RoundCard(model, pools, it, ui.rev, platform) }
                LinkText("remove all", color = TextFaint) { pools.removeFinished() }
            }
            return@column
        }
        PrimaryButton("＋  Open a pool", Modifier.fillMaxWidth(), color = PoolBlue) { pools.startPayment(null); model.go(Screen.PoolCreate) }

        Row(verticalAlignment = Alignment.CenterVertically) {
            SectionLabel("Open pools")
            Column(Modifier.weight(1f)) {}
            LinkText(if (ui.loading) "looking…" else "↻ refresh", color = TextSoft) { pools.refreshPools() }
        }
        ui.relayError?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = Warn) }
        // A pool this phone already has a seat in stays listed: joining it again takes another seat.
        val ours = going.map { it.poolId }.toSet()
        val shown = ui.open.orEmpty()
        if (ui.open != null && shown.isEmpty()) Explain("No open pools right now. Open one, and others can join it.")
        if (ui.open == null && ui.loading) Explain("asking the relay…")
        shown.forEach { t -> OpenPoolCard(t, t.id in ours) { model.go(Screen.PoolJoin(t.id)) } }

        WatchKeyPanel(pools, ui)
        HowItGoes()
        WhatItIs()
    }
}

@Composable
private fun PoolsMessages(pools: PoolsModel, ui: PoolsUi) {
    ui.busy?.let { b ->
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            CircularProgressIndicator(color = PoolBlue)
            Text(b, style = MaterialTheme.typography.bodyMedium, color = TextSoft)
        }
    }
    ui.message?.let { m ->
        KwAlertDialog(
            onDismissRequest = pools::dismissMessage,
            text = { Text(reasonText(m), style = MaterialTheme.typography.bodyMedium) },
            confirmButton = { TextButton(onClick = pools::dismissMessage) { Text("OK", color = PoolBlue) } },
            containerColor = PanelBg, textContentColor = TextMain,
        )
    }
}

/** iOS keeps no app running in the background for long: said plainly, where a round is followed. */
@Composable
private fun ForegroundNote() {
    Panel(accent = Warn) {
        SectionLabel("Keep Kilowallet open during a round", Warn)
        Explain("iOS does not let an app run in the background for long. Your rounds run while Kilowallet is on screen, " +
            "and for the short time iOS allows after you leave it; then they pause until you open the app again. " +
            "A round that needs your answer, your outputs or your signature while the app is closed may be cancelled. " +
            "Nothing is lost when that happens: no coin moves until everyone has signed.", color = TextSoft)
        Explain("In an asynchronous pool (Kilojoin v6) you can close the app between steps: your answers are kept, and when " +
            "you open it again the round picks up where it stands.", color = TextSoft)
    }
}

@Composable
private fun Intro(pools: PoolsModel, onDecline: () -> Unit) {
    Panel {
        SectionLabel("Kilojoin: shared transactions")
        Explain("A pool is a transaction made together by several people. Each one puts in coins and gets back outputs " +
            "of exactly the pool's amount, all equal, to fresh addresses of their own, so the chain shows the outputs but not " +
            "which one belongs to whom. You can also pay someone through a pool.", color = TextMain)
        Explain("Nobody holds your coins at any moment: not us, not the relay that carries the messages, not the other members. " +
            "Your wallet checks the whole transaction and you sign only your own inputs, only when your outputs and your " +
            "change are exactly right. There is no fee for this; each person pays their own share of the miners' fee.", color = TextSoft)
        Explain("The messages go through a nostr relay (relay.kilombino.com), encrypted. It sees when you are connected, " +
            "not what is yours.", color = TextSoft)
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            SecondaryButton("Not now", Modifier.weight(1f), color = TextSoft) { onDecline() }
            PrimaryButton("Turn on", Modifier.weight(1f), color = PoolBlue) { pools.setEnabled(true) }
        }
    }
    ForegroundNote()
    HowItGoes()
}

@Composable
private fun HowItGoes() {
    Panel {
        SectionLabel("How a round goes")
        Explain("1. Someone opens a pool with an amount. 2. People join, each proving they own real coins, one seat per coin. " +
            "3. With enough people in, anyone can ask to close it; the others accept or refuse, and whoever does not answer in " +
            "${Protocol.VOTE_SECONDS / 60} minutes is left out. 4. Each wallet hands in its equal outputs with no name on them " +
            "(signed blindly by the pool's creator, so nobody can tell whose they are). 5. Every wallet builds the same " +
            "transaction and checks its own outputs, its change and the fee. 6. You sign; once all have signed, it is sent. " +
            "It is signed so that it is valid on the ${Chain.DISPLAY} chain only, never on Corecoin.")
    }
}

@Composable
private fun WhatItIs() {
    Panel {
        SectionLabel("About Kilojoin")
        Explain("Kilojoin is an open protocol over nostr, the same one Kilowallet for Android and for desktop use, so you can " +
            "be in a pool with people on any of them. A pool is all native SegWit (bc1q) or all Taproot (bc1p); Taproot pools " +
            "show once Taproot is on in Settings. Several seats of yours in one pool count as one person. Pools are open from ${formatSats(Protocol.MIN_AMOUNT)} sats per person, " +
            "${formatSats(Protocol.TEST_MIN_AMOUNT)} sats per output at least.")
    }
}

@Composable
private fun OpenPoolCard(t: Protocol.Terms, seated: Boolean, onJoin: () -> Unit) {
    Panel {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text((if (t.private) "🔒 " else "") + "${poolAmount(t)} sats", style = MaterialTheme.typography.titleMedium, color = TextMain)
                Text(poolKind(t), style = MaterialTheme.typography.bodySmall, color = PoolBlue)
                Text("${t.peers}/${t.maxPeers} people (min ${t.minPeers}) · ${rate(t.feeRate)} sat/vB · closes in ${remaining(t.expiresAt)}",
                    style = MaterialTheme.typography.bodySmall, color = TextSoft)
                val fs = PoolTx.feeShare(t.feeRate, false, 1, t.script, t.outputs)
                Text("your fee share: ${formatSats(PoolTx.feeShare(t.feeRate, true, 1, t.script, t.outputs))} sats with one coin " +
                    "(${formatSats(fs)} with a coin of exactly ${formatSats(t.mixTotal + fs)})",
                    style = MaterialTheme.typography.bodySmall, color = TextFaint)
            }
            TextButton(onClick = onJoin) { Text(if (seated) "Another seat" else "JOIN", color = PoolBlue, style = MaterialTheme.typography.labelLarge) }
        }
    }
}

@Composable
private fun WatchKeyPanel(pools: PoolsModel, ui: PoolsUi) {
    var editing by remember { mutableStateOf(false) }
    var key by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    Panel {
        SectionLabel("Where your equal outputs go")
        Explain(if (ui.watchKey == null) "To fresh addresses of this wallet. You can also send them to a watch-only wallet: " +
            "give its key (a zpub of native SegWit addresses), and each round lets you choose."
            else "This wallet by default, or the watch-only key below, chosen in each round.")
        ui.watchKey?.let { Text(chunked(it.take(24)) + "…", style = MaterialTheme.typography.bodySmall, color = TextMain) }
        if (editing) {
            Field(key, { key = it.trim(); error = null }, "zpub of the watch-only wallet", singleLine = false, minLines = 2)
            error?.let { Text(reasonText(it), style = MaterialTheme.typography.bodySmall, color = Bad) }
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                SecondaryButton("Cancel", Modifier.weight(1f), color = TextSoft) { editing = false; key = "" }
                PrimaryButton("Save", Modifier.weight(1f), enabled = key.isNotBlank(), color = PoolBlue) {
                    error = pools.setWatchKey(key)
                    if (error == null) { editing = false; key = "" }
                }
            }
        } else Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            LinkText(if (ui.watchKey == null) "add a watch-only key" else "change it", color = PoolBlue) { editing = true }
            if (ui.watchKey != null) LinkText("remove it", color = TextFaint) { pools.setWatchKey(null) }
        }
    }
}

/** One of this wallet's rounds: where it stands, what is ours in it, and what it needs from us now. */
@Composable
private fun RoundCard(model: WalletModel, pools: PoolsModel, st: PoolSession.State, rev: Long, platform: AppPlatform) {
    if (rev < 0) return // read, so the card is drawn again when the round changes in place
    val uri = LocalUriHandler.current
    // 1.8.9: done from the first confirmation (the session still waits for DEPTH, see RoundView).
    val shown = RoundView.shown(st)
    val color = when (shown) {
        PoolSession.Phase.CONFIRMED -> Good
        PoolSession.Phase.ABORTED, PoolSession.Phase.REJECTED -> Bad
        PoolSession.Phase.SIGNING, PoolSession.Phase.VOTING -> Warn
        else -> PoolBlue
    }
    val t = st.terms
    // This phone's own seats in the pool count as one person (Android 1.3.6).
    val people = pools.people(st)
    val dest = pools.destOf(st.key)
    Panel(accent = color) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("${poolAmount(t)} sats", style = MaterialTheme.typography.titleMedium, color = TextMain, modifier = Modifier.weight(1f))
            Text((if (t.private) "🔒 " else "") + (if (st.creator) "your pool" else "joined"), style = MaterialTheme.typography.bodySmall, color = TextFaint)
        }
        Text(when (shown) {
            PoolSession.Phase.JOINING -> if (st.joinAfter > NostrEvent.nowSeconds())
                "Joining in ${st.joinAfter - NostrEvent.nowSeconds()} s: a random wait, so your seats don't show up together." else "Asking to join…"
            // The pool's minimum instead of when it closes (1.7.3): what it is waiting for. 1.8.9: numbers
            // first ("2/5 · min 3 people"), so a narrow card never cuts the minimum off.
            PoolSession.Phase.OPEN -> RoundView.peopleLine(people, t.maxPeers, t.minPeers)
            PoolSession.Phase.VOTING -> "Close now with $people people?"
            PoolSession.Phase.CLOSING -> "Closing with $people people · collecting the equal outputs"
            // Android's words (1.7.3), one sentence per case.
            PoolSession.Phase.SIGNING -> if (st.releasing) (if (st.seat.coins.size > 1) "Signed · releasing your coins · ${st.conflictConfs.coerceAtLeast(0)}/${PoolSession.DEPTH}"
                    else "Signed · releasing your coin · ${st.conflictConfs.coerceAtLeast(0)}/${PoolSession.DEPTH}")
                else if (st.freedAt > 0) (if (st.seat.coins.size > 1) "Signed · the round stopped · you freed your coins"
                    else "Signed · the round stopped · you freed your coin")
                else if (st.holdOver(NostrEvent.nowSeconds())) (if (st.seat.coins.size > 1) "Signed · the round stopped · your coins are held"
                    else "Signed · the round stopped · your coin is held")
                else if (pools.session(st.key)?.reserved == true) "Signed · your coins are held until the round resolves"
                else "Ready: check and sign within ${remaining(st.phaseDeadline)}"
            // A round whose broadcast failed goes again (Android 1.5.1). 1.8.9: once in a block it shows as
            // done ("Done · Confirmed · 1 conf"); the session still ends only DEPTH deep.
            PoolSession.Phase.BROADCAST -> if (st.reason.startsWith(PoolSession.NOT_SENT)) "Signed · not sent yet, it goes again"
                else RoundView.AWAITING
            PoolSession.Phase.CONFIRMED -> RoundView.confirmedLabel(st.confs)
            PoolSession.Phase.ABORTED -> "Cancelled: ${reasonText(st.reason)}. Your coins did not move."
            PoolSession.Phase.REJECTED -> "Refused: ${reasonText(st.reason)}"
        }, style = MaterialTheme.typography.bodySmall, color = color)
        val fee = formatSats(st.seat.inputValue - t.mixTotal - st.seat.changeValue)
        val coins = if (st.seat.coins.size > 1) "your ${st.seat.coins.size} coins" else "your coin"
        val out = if (t.v5 && st.creator) "${formatSats(t.mixTotal)} paid to ${t.payments.size} recipient(s)" else "${poolAmount(t)} in equal outputs"
        val inV = formatSats(st.seat.inputValue)
        val ch = formatSats(st.seat.changeValue)
        Text(if (st.seat.changeValue > 0) "$coins: $inV → $out + $ch change · fee $fee" else "$coins: $inV → $out · fee $fee",
            style = MaterialTheme.typography.bodySmall, color = TextFaint)
        timesOf(st)?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = TextSoft) }
        // Where the equal outputs went (Android 1.4.0 HISTORY): the wallet and the address.
        if (st.phase == PoolSession.Phase.BROADCAST || st.phase == PoolSession.Phase.CONFIRMED) {
            val where = when (dest) { PoolDest.WATCH -> "👁 watch-only wallet"; PoolDest.PAY -> "the recipients"; PoolDest.JAM -> "🫙 JoinMarket · Apricot"; else -> "🔥 hot wallet" }
            Text("to $where", style = MaterialTheme.typography.bodySmall, color = PoolBlue)
            if (dest != PoolDest.PAY) pools.outputAddresses(st).forEach { a ->
                Text(shortAddress(a), style = MaterialTheme.typography.bodySmall, color = TextFaint)
            }
        }
        if (dest == PoolDest.WATCH) Text("your equal outputs go to the watch-only wallet", style = MaterialTheme.typography.bodySmall, color = PoolBlue)
        if (dest == PoolDest.PAY) Text("a payment: it goes out only when the pool closes; if it does not fill, nothing is paid",
            style = MaterialTheme.typography.bodySmall, color = PoolBlue)

        var confirmLeave by remember { mutableStateOf(false) }
        if (confirmLeave) KwAlertDialog(
            onDismissRequest = { confirmLeave = false },
            title = { Text(if (st.creator) "Cancel this pool?" else "Leave this pool?") },
            text = { Text(if (st.creator) "The round is cancelled for everyone in it, and they are told so. Nobody loses anything: " +
                "no transaction exists until all have signed, so every coin stays where it is."
                else "Your seat is freed and your coins are yours to spend again. Nothing was signed, so nothing moves.") },
            confirmButton = { TextButton(onClick = { confirmLeave = false; pools.leave(st.key) }) {
                Text(if (st.creator) "CANCEL POOL" else "LEAVE", color = Bad) } },
            dismissButton = { TextButton(onClick = { confirmLeave = false }) { Text("STAY", color = TextSoft) } },
            containerColor = PanelBg, titleContentColor = TextMain, textContentColor = TextSoft,
        )
        when (st.phase) {
            PoolSession.Phase.JOINING -> {
                Explain("Waiting for the pool's creator to let you in. If nobody answers in ${PoolSession.JOIN_TIMEOUT / 60} minutes the request is dropped.")
                SecondaryButton("Cancel", Modifier.fillMaxWidth(), color = TextSoft) { pools.leave(st.key) }
            }
            PoolSession.Phase.OPEN -> {
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    if (people >= t.minPeers) PrimaryButton("Ask to close now", Modifier.weight(1f), color = PoolBlue) { pools.requestClose(st.key) }
                    SecondaryButton(if (st.creator) "Cancel pool" else "Leave", Modifier.weight(1f), color = TextSoft) { confirmLeave = true }
                }
                if (people < t.minPeers) Explain("It can close once ${t.minPeers} people are in.")
            }
            PoolSession.Phase.VOTING -> {
                val iAsked = st.voteBy == st.token?.let { Protocol.tokenHash(it) }
                if ((iAsked || st.votedOn == st.voteId) && t.v6) {
                    // Kilojoin v6: a yes sent is not yet a yes recorded; nobody is left out without being asked again.
                    Text(if (st.voteAcked == st.voteId) "Your yes is recorded by the pool's creator." else "Your yes is sent; waiting for the creator to record it.",
                        style = MaterialTheme.typography.bodySmall, color = if (st.voteAcked == st.voteId) Good else TextSoft)
                    Explain("Waiting for the others to answer, until ${clock(st.voteDeadline)}. You can close the app. If someone doesn't answer, they " +
                        "leave the pool and the rest are asked again: it never closes with fewer people without asking.")
                    SecondaryButton(if (st.creator) "Cancel pool" else "Leave", Modifier.fillMaxWidth(), color = TextSoft) { confirmLeave = true }
                } else if (iAsked || st.votedOn == st.voteId) {
                    Explain("Waiting for the others to answer, until ${clock(st.voteDeadline)}. Whoever has not answered by then is left out; " +
                        "if too few are left, the pool opens again without them.")
                } else {
                    Explain("Someone asked to close the pool now. Answer before ${clock(st.voteDeadline)}: if you accept, the round starts " +
                        "and you will be asked to check and sign it.")
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        PrimaryButton("Accept", Modifier.weight(1f), color = PoolBlue) { pools.vote(st.key, true) }
                        SecondaryButton("Not yet", Modifier.weight(1f), color = TextSoft) { pools.vote(st.key, false) }
                    }
                }
            }
            PoolSession.Phase.CLOSING -> Explain("Each wallet hands in its equal outputs now, each from a key of its own after a random wait. " +
                "Then the transaction is ready to check.")
            PoolSession.Phase.SIGNING -> SignReview(model, pools, st, platform)
            PoolSession.Phase.BROADCAST, PoolSession.Phase.CONFIRMED -> st.txid?.let { txid ->
                Text(shortTxid(txid), style = MaterialTheme.typography.bodySmall, color = TextSoft)
                Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                    LinkText("open in the explorer", color = PoolBlue) { runCatching { uri.openUri("${Chain.EXPLORER}/tx/$txid") } }
                    if (st.phase == PoolSession.Phase.CONFIRMED) LinkText("remove", color = TextFaint) { pools.remove(st.key) }
                }
            }
            PoolSession.Phase.ABORTED, PoolSession.Phase.REJECTED -> LinkText("remove", color = TextFaint) { pools.remove(st.key) }
        }
    }
}

/** POOLS · IN PROGRESS (n) · HISTORY (Android `CoinjoinTabs`). */
@Composable
private fun PoolTabs(tab: Int, inProgress: Int, onTab: (Int) -> Unit) {
    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(PanelBg).padding(4.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        listOf("POOLS", "IN PROGRESS", "HISTORY").forEachIndexed { i, label ->
            val on = i == tab
            Row(Modifier.weight(1f).clip(RoundedCornerShape(10.dp)).background(if (on) PoolBlue else Color.Transparent)
                .clickable { onTab(i) }.padding(vertical = 10.dp),
                horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
                Text(label, style = MaterialTheme.typography.labelMedium, color = if (on) Ink else TextSoft, maxLines = 1)
                if (i == 1 && inProgress > 0) Text(" $inProgress", style = MaterialTheme.typography.labelSmall, color = if (on) Ink else PoolBlue)
            }
        }
    }
}

/**
 * When a round went out and ended, as HISTORY shows it (Android `timesOf`): "📅 Sent 28 Oct 2026, 10:42 ·
 * confirmed 10:51", the day again only when it changed. Times in UTC. Null while it goes on.
 */
private fun timesOf(st: PoolSession.State): String? {
    val months = listOf("Jan", "Feb", "Mar", "Apr", "May", "Jun", "Jul", "Aug", "Sep", "Oct", "Nov", "Dec")
    fun hhmm(at: Long) = "${((at % 86400) / 3600).toString().padStart(2, '0')}:${((at % 3600) / 60).toString().padStart(2, '0')} UTC"
    fun day(at: Long) = civilDay(at / 86400).let { (y, m, d) -> "$d ${months[m - 1]} $y, " } + hhmm(at)
    fun sameDay(a: Long, b: Long) = a / 86400 == b / 86400
    val sent = st.sentAt; val ended = st.endedAt
    return when (RoundView.shown(st)) {
        PoolSession.Phase.BROADCAST -> if (sent > 0) "📅 Sent ${day(sent)}" else null
        PoolSession.Phase.CONFIRMED -> when {
            sent > 0 && ended > 0 -> "📅 Sent ${day(sent)} · confirmed ${if (sameDay(sent, ended)) hhmm(ended) else day(ended)}"
            sent > 0 -> "📅 Sent ${day(sent)}"
            ended > 0 -> "📅 Confirmed ${day(ended)}"
            else -> null
        }
        PoolSession.Phase.ABORTED -> if (ended > 0) "📅 Cancelled ${day(ended)}" else null
        PoolSession.Phase.REJECTED -> if (ended > 0) "📅 Refused ${day(ended)}" else null
        else -> null
    }
}

/** Year, month (1–12) and day of the UTC day [days] after 1970-01-01 (H. Hinnant's civil_from_days). */
internal fun civilDay(days: Long): Triple<Long, Int, Int> {
    val z = days + 719468
    val era = (if (z >= 0) z else z - 146096) / 146097
    val doe = z - era * 146097
    val yoe = (doe - doe / 1460 + doe / 36524 - doe / 146096) / 365
    val doy = doe - (365 * yoe + yoe / 4 - yoe / 100)
    val mp = (5 * doy + 2) / 153
    val d = (doy - (153 * mp + 2) / 5 + 1).toInt()
    val m = (if (mp < 10) mp + 3 else mp - 9).toInt()
    return Triple(yoe + era * 400 + if (m <= 2) 1 else 0, m, d)
}

private fun clock(at: Long): String {
    val m = ((at % 86400) / 60).toInt()
    return "${m / 60}:${(m % 60).toString().padStart(2, '0')} UTC"
}

/** What the transaction gives us, checked before the user signs; the button only when the check passes. */
@Composable
private fun SignReview(model: WalletModel, pools: PoolsModel, st: PoolSession.State, platform: AppPlatform) {
    val session = pools.session(st.key)
    val plan = session?.plan()
    if (session != null && (session.holdOver || session.reserved)) { HeldRound(pools, model, st, plan?.coins?.size); return }
    if (st.postedSig && st.terms.v6) { Explain("Signed, and the relay has your signature: you can close the app. Whoever has every " +
        "signature sends the transaction. (${st.sigs.size}/${plan?.coins?.size ?: "?"} coins)"); return }
    if (st.terms.v6 && session?.signed == true) { Explain("Signed. Sending your signature to the relay…"); return }
    if (st.postedSig) { Explain("Signed. Waiting for the others (${st.sigs.size}/${plan?.coins?.size ?: "?"} coins)…"); return }
    if (plan == null) { Explain("The transaction is not complete yet."); return }
    val problem = session.planProblem()
    val t = st.terms
    Panel(accent = if (problem == null) Good else Bad) {
        SectionLabel("Check before signing", if (problem == null) Good else Bad)
        KeyValue("people", "${st.round.size}")
        KeyValue("coins in it", "${plan.coins.size}")
        val equalCount = plan.outputs.count { it.value == t.amount }
        KeyValue("equal outputs", "$equalCount × ${formatSats(t.amount)} sats")
        val mine = st.mixScripts.mapIndexed { i, sp -> Address.fromScriptPubKey(sp) to (if (t.v5 && st.creator) t.payments[i] else t.amount) }
        mine.forEach { (a, v) -> KeyValue(if (t.v5 && st.creator) "payment" else "yours", "${formatSats(v)} sats → ${shortAddress(a ?: "?")}") }
        KeyValue("your change", if (st.seat.changeValue > 0) "${formatSats(st.seat.changeValue)} sats" else "none (no change)")
        KeyValue("your fee share", "${formatSats(st.seat.inputValue - t.mixTotal - st.seat.changeValue)} sats")
        KeyValue("whole fee", "${formatSats(plan.fee)} sats")
        KeyValue("transaction", shortTxid(PoolTx.txid(plan)))
        if (problem == null) Text("✓ Checked: your outputs, your change and your fee share are exactly right, and every input signs " +
            "this transaction only.", style = MaterialTheme.typography.bodySmall, color = Good)
        else Text("✗ Not signed: ${reasonText(problem)}", style = MaterialTheme.typography.bodySmall, color = Bad)
    }
    PrimaryButton("Sign with ${platform.unlockName}", Modifier.fillMaxWidth(), enabled = problem == null, color = Warn) { pools.sign(st.key, PoolTx.txid(plan)) }
}

// ---------------------------------------------------------------------- coins

@Composable
private fun CoinList(pools: PoolsModel, coins: List<SpendableUtxo>?, chosen: MutableList<SpendableUtxo>, max: Int, exact: Long? = null,
                     minOne: Long = 0) {
    when {
        coins == null -> Explain("reading your coins…")
        coins.isEmpty() -> Text("No confirmed coin to put in.", style = MaterialTheme.typography.bodySmall, color = Warn)
        else -> coins.sortedWith(compareBy({ if (it.value == exact) 0 else 1 }, { -it.value })).forEach { u ->
            val sel = chosen.any { it.txid == u.txid && it.vout == u.vout }
            val usable = max > 1 || u.value >= minOne
            Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp))
                .background(if (sel) PoolBlue.copy(alpha = 0.15f) else PanelBg)
                .clickable(enabled = usable) {
                    if (sel) chosen.removeAll { it.txid == u.txid && it.vout == u.vout }
                    else if (max == 1) { chosen.clear(); chosen.add(u) }
                    else if (chosen.size < max) chosen.add(u)
                }.padding(10.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Row {
                        Text(if (u.value == exact) "${formatSats(u.value)} sats ★ exact" else "${formatSats(u.value)} sats",
                            color = if (!usable) TextFaint else if (u.value == exact) Good else TextMain, style = MaterialTheme.typography.bodyMedium)
                        if (pools.isPooled(u)) Text("  from a pool", color = Warn, style = MaterialTheme.typography.bodySmall)
                    }
                    Text("m/84'/0'/0'/${u.chainIndex}/${u.index}", color = TextFaint, style = MaterialTheme.typography.bodySmall)
                    CoinLabelLine("${u.txid}:${u.vout}")
                }
                if (sel) Text("✓", color = PoolBlue)
            }
        }
    }
    if (chosen.count { pools.isPooled(it) } > 0 && chosen.size > 1)
        Text("A coin from a pool put in together with other coins ties them back together: the round shows they are one person's. " +
            "Put coins from pools in one at a time.", style = MaterialTheme.typography.bodySmall, color = Warn)
}

@Composable
private fun DestChooser(ui: PoolsUi, dest: PoolDest, jam: Boolean = false, onDest: (PoolDest) -> Unit) {
    if (ui.watchKey == null && !jam) return
    SectionLabel("Your equal outputs go to")
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Chip("This wallet", dest == PoolDest.HOT) { onDest(PoolDest.HOT) }
        if (ui.watchKey != null) Chip("Watch-only wallet", dest == PoolDest.WATCH) { onDest(PoolDest.WATCH) }
        if (jam) Chip("JoinMarket · Apricot", dest == PoolDest.JAM, JamTeal) { onDest(PoolDest.JAM) }
    }
    if (dest == PoolDest.WATCH) Explain("Unused receive addresses of the watch-only key, asked to the server; your change stays in this wallet.")
    if (dest == PoolDest.JAM) Explain("Unused receive addresses of your JoinMarket wallet's first jar (Apricot), asked to the server; only native SegWit pools; your change stays in this wallet.")
}

// ---------------------------------------------------------------------- join

@Composable
fun PoolJoinScreen(model: WalletModel, state: UiState, poolId: String) {
    val pools = model.pools
    val ui by pools.state.collectAsState()
    val t = ui.open?.firstOrNull { it.id == poolId }
    var coins by remember { mutableStateOf<List<SpendableUtxo>?>(null) }
    val chosen = remember { mutableStateListOf<SpendableUtxo>() }
    var password by remember { mutableStateOf("") }
    var dest by remember { mutableStateOf(PoolDest.HOT) }
    LaunchedEffect(poolId) {
        coins = runCatching { if (model.isDemo) demoCoins() else pools.poolCoins(t?.script) }.getOrDefault(emptyList())
        // Screenshot mode: the exact coin ticked, to show what joining with it looks like.
        if (model.isDemo && t != null) coins?.firstOrNull { it.value == PoolTx.minimumCoin(t.amount, t.feeRate, t.script, t.outputs) }?.let { chosen.add(it) }
    }
    ScreenColumn {
        BackLink { model.go(Screen.Pools) }
        PoolsMessages(pools, ui)
        if (t == null) { Explain("That pool is no longer open."); return@ScreenColumn }
        Text("Join · ${poolAmount(t)} sats", style = MaterialTheme.typography.titleLarge, color = TextMain)
        if (t.id in pools.busyPools()) Panel(accent = Good) {
            SectionLabel("Another seat", Good)
            Explain("Another seat of yours counts as one more member: the others get less privacy than they see, and spending both results together later links them.")
        }
        Panel {
            Text(poolKind(t), style = MaterialTheme.typography.bodySmall, color = PoolBlue)
            Text("${t.peers}/${t.maxPeers} people (min ${t.minPeers}) · ${rate(t.feeRate)} sat/vB · closes in ${remaining(t.expiresAt)}",
                style = MaterialTheme.typography.bodySmall, color = TextSoft)
        }
        if (t.private) Panel {
            SectionLabel("🔒 Private pool")
            Explain("Its creator shares the password with the people invited. Without it the pool refuses you.")
            Field(password, { password = it }, "pool password")
        }
        val min = PoolTx.minimumCoin(t.amount, t.feeRate, t.script, t.outputs)
        Panel {
            SectionLabel("Your coins")
            Explain(if (t.maxInputs > 1) "Tick up to ${t.maxInputs} confirmed coins that together make at least ${formatSats(t.mixTotal)} sats plus your fee. " +
                "The rest comes back to a fresh change address."
                else "Tick ONE confirmed coin of at least ${formatSats(min)} sats. The rest comes back to a fresh change address.")
            CoinList(pools, coins, chosen, t.maxInputs, exact = min, minOne = min)
            val total = chosen.sumOf { it.value }
            val change = if (chosen.isEmpty()) null else PoolTx.change(total, t.amount, t.feeRate, chosen.size, t.script, t.outputs)
            if (chosen.isNotEmpty()) Text(when {
                change == null -> "${formatSats(total)} sats: ${formatSats(t.mixTotal + PoolTx.feeShare(t.feeRate, false, chosen.size, t.script, t.outputs) - total)} sats short"
                change == 0L -> "→ ${poolAmount(t)} in equal outputs · no change · fee ${formatSats(total - t.mixTotal)} sats"
                else -> "→ ${poolAmount(t)} in equal outputs + ${formatSats(change)} change · fee ${formatSats(total - t.mixTotal - change)} sats"
            }, style = MaterialTheme.typography.bodySmall, color = if (change == null) Warn else Good)
            Explain("A coin of exactly ${formatSats(min)} sats goes in with no change at all: nothing on the chain ties your outputs to it.")
        }
        Panel { DestChooser(ui, dest, jam = pools.jamAvailable() && t.script == com.kilombino.kilowallet.core.kilojoin.PoolType.P2WPKH) { dest = it } ; Explain("Your outputs: ${t.outputs} fresh address(es); nothing about them leaves this phone but the outputs themselves.") }
        val total = chosen.sumOf { it.value }
        val ok = chosen.isNotEmpty() && PoolTx.change(total, t.amount, t.feeRate, chosen.size, t.script, t.outputs) != null &&
            (!t.private || password.isNotEmpty()) && ui.busy == null
        PrimaryButton("Join with ${model.unlockName}", Modifier.fillMaxWidth(), enabled = ok, color = PoolBlue) {
            pools.join(t, chosen.toList(), dest, password) { joined -> if (joined) model.go(Screen.Pools) }
        }
        Explain("Joining signs nothing that can move your coins: it only proves you own them. You sign the round at the end, after checking it.")
    }
}

// ---------------------------------------------------------------------- pay through a pool (from SEND)

@Composable
fun PoolPayScreen(model: WalletModel, state: UiState) {
    val pools = model.pools
    val ui by pools.state.collectAsState()
    val start = ui.pay
    val addrs = remember { mutableStateListOf<String>().also { l -> start?.recipients?.forEach { l += it.first }; if (l.isEmpty()) l += "" } }
    val amounts = remember { mutableStateListOf<String>().also { l -> start?.recipients?.forEach { l += it.second.toString() }; if (l.isEmpty()) l += "" } }
    var rateText by remember { mutableStateOf(start?.feeRate?.let { rate(maxOf(1.0, it)) } ?: "1") }
    val rs = addrs.indices.map { addrs[it].trim() to (amounts[it].filter { c -> c.isDigit() }.toLongOrNull() ?: 0L) }
    val check = PoolPayment.check(rs, taprootOk = state.taprootXpub != null)
    val feeRate = rateText.replace(',', '.').toDoubleOrNull()
    ScreenColumn {
        BackLink { model.go(Screen.Send) }
        Text("Pay through a pool", style = MaterialTheme.typography.titleLarge, color = TextMain)
        Explain("A new pool opens for this payment. When everyone gets the same amount, the payments are equal outputs " +
            "like everyone else's. With different amounts it is a shared payment: the others put in the same total and get it " +
            "back as equal outputs, and the chain shows the payments but not which coins paid them. The payment only goes " +
            "out when the pool closes, which can take hours; if it does not fill, nothing is paid.")
        addrs.indices.forEach { i ->
            Panel {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    SectionLabel("Recipient ${i + 1}")
                    Column(Modifier.weight(1f)) {}
                    if (addrs.size > 1) LinkText("remove", color = TextFaint) { addrs.removeAt(i); amounts.removeAt(i) }
                }
                Field(addrs[i], { addrs[i] = it.trim() }, "bc1q… address", singleLine = false, minLines = 2)
                if (addrs[i].isNotBlank() && !Address.isValid(addrs[i])) Text("Not a valid address.", style = MaterialTheme.typography.bodySmall, color = Bad)
                AmountFields(amounts[i], { amounts[i] = it }, state)
            }
        }
        if (addrs.size < Protocol.MAX_OUTPUTS) LinkText("＋ add a recipient", color = PoolBlue) { addrs += ""; amounts += "" }
        Panel {
            SectionLabel("Fee rate")
            Field(rateText, { rateText = it.filter { c -> c.isDigit() || c == '.' || c == ',' } }, "sat/vB (1 to 500)", keyboard = KeyboardType.Decimal)
        }
        val ready = rs.all { it.first.isNotEmpty() && it.second > 0 }
        val sum = rs.sumOf { it.second }
        if (ready) Text(when {
            check.ok -> "${rs.size} × ${formatSats(check.amount)} sats: equal outputs of a pool of ${formatSats(check.amount)}"
            check.paymentOk -> "${formatSats(sum)} sats to ${rs.size} recipient(s): a shared payment"
            else -> reasonText(check.reason ?: "")
        }, style = MaterialTheme.typography.bodySmall, color = if (check.any) Good else Warn)
        PrimaryButton("Continue", Modifier.fillMaxWidth(), enabled = ready && check.any && feeRate != null && feeRate in 1.0..500.0, color = PoolBlue) {
            pools.startPayment(PoolPayRequest(rs, feeRate!!)); model.go(Screen.PoolCreate)
        }
    }
}

// ---------------------------------------------------------------------- open a pool

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun PoolCreateScreen(model: WalletModel, state: UiState) {
    val pools = model.pools
    val ui by pools.state.collectAsState()
    val pay = ui.pay
    val check = pay?.let { PoolPayment.check(it.recipients, taprootOk = state.taprootXpub != null) }
    val v5 = check != null && !check.ok
    var fromCoins by remember { mutableStateOf(pay == null) }
    var outputsText by remember { mutableStateOf(if (check?.ok == true) check.scripts.size.toString() else "1") }
    var amountText by remember { mutableStateOf("100000") }
    var rateText by remember { mutableStateOf(pay?.let { rate(maxOf(1.0, it.feeRate)) } ?: "1") }
    var peersText by remember { mutableStateOf("5") }
    var minText by remember { mutableStateOf("2") }
    var hoursText by remember { mutableStateOf("6") }
    var inputsText by remember { mutableStateOf("5") }
    var password by remember { mutableStateOf("") }
    var dest by remember { mutableStateOf(PoolDest.HOT) }
    // Kilojoin v6: asynchronous rounds, for people who answer at different times.
    var async by remember { mutableStateOf(model.demoName == "pool-create-v6") }
    var coins by remember { mutableStateOf<List<SpendableUtxo>?>(null) }
    val chosen = remember { mutableStateListOf<SpendableUtxo>() }
    LaunchedEffect(Unit) {
        coins = runCatching { if (model.isDemo) demoCoins() else pools.poolCoins() }.getOrDefault(emptyList())
        if (model.isDemo) coins?.take(2)?.let { chosen.addAll(it) }
    }

    val feeRate = rateText.replace(',', '.').toDoubleOrNull()
    val peers = peersText.toIntOrNull(); val minPeers = minText.toIntOrNull(); val hours = hoursText.toIntOrNull()
    val maxInputs = inputsText.toIntOrNull()
    // A shared payment (v5): the others get the payments' total back, as equal outputs when it splits evenly.
    val split = if (v5) Protocol.v5Split(check!!.amounts.sum(), outputsText.toIntOrNull() ?: 1) else null
    val outputs = when { split != null -> split.second; check != null -> check.scripts.size; else -> outputsText.toIntOrNull() }
    val rateOk = feeRate != null && feeRate in 1.0..500.0
    val outputsOk = outputs != null && outputs in 1..Protocol.MAX_OUTPUTS
    val total = chosen.sumOf { it.value }
    // Our own outputs: the payments (v5), else the equal outputs.
    val ourOuts = if (v5) check!!.amounts.size else outputs ?: 1
    val amount: Long? = when {
        split != null -> split.first
        check != null -> check.amount
        !fromCoins -> amountText.filter { it.isDigit() }.toLongOrNull()
        chosen.isEmpty() || !rateOk || !outputsOk -> null
        else -> PoolTx.noChangeAmount(total, chosen.size, feeRate!!, outputs = outputs!!)
    }
    val ourTotal = if (v5) check!!.amounts.sum() else (amount ?: 0) * (outputs ?: 1)
    val change = if (chosen.isEmpty() || !rateOk) null else PoolTx.changeOf(total, ourTotal, feeRate!!, chosen.size, outputs = ourOuts)
    val error = when {
        !rateOk -> "Fee: 1 to 500 sat/vB."
        !outputsOk -> "Equal outputs per person: 1 to ${Protocol.MAX_OUTPUTS}."
        maxInputs == null || maxInputs !in 1..Protocol.MAX_INPUTS -> "Coins per person: 1 to ${Protocol.MAX_INPUTS}."
        peers == null || peers !in Protocol.MIN_PEERS..Protocol.MAX_PEERS -> "Most people: ${Protocol.MIN_PEERS} to ${Protocol.MAX_PEERS}."
        minPeers == null || minPeers < Protocol.MIN_PEERS || minPeers > peers -> "Fewest people: ${Protocol.MIN_PEERS} to $peers (the most)."
        hours == null || hours !in 1..72 -> "Open for 1 to 72 hours."
        chosen.isEmpty() -> "Tick the coins to put in."
        chosen.size > maxInputs -> "You ticked ${chosen.size} coins: set the most coins per person to at least ${chosen.size}."
        amount == null || amount < Protocol.TEST_MIN_AMOUNT || amount > Protocol.MAX_AMOUNT ->
            "Amount per output: ${formatSats(Protocol.TEST_MIN_AMOUNT)} to ${formatSats(Protocol.MAX_AMOUNT)} sats."
        amount * outputs!! < Protocol.MIN_AMOUNT -> "${formatSats(amount * outputs)} sats per person in all: a pool takes at least ${formatSats(Protocol.MIN_AMOUNT)} each."
        change == null -> "These coins do not cover ${formatSats(ourTotal)} sats plus your fee share."
        else -> null
    }

    ScreenColumn {
        BackLink { model.go(if (pay != null) Screen.PoolPay else Screen.Pools) }
        PoolsMessages(pools, ui)
        Text(if (pay != null) "Pay through a pool" else "Open a pool", style = MaterialTheme.typography.titleLarge, color = TextMain)
        if (pay != null && check != null) Panel {
            if (v5) {
                Text("${formatSats(check.amounts.sum())} sats to ${check.amounts.size} recipient(s) · a shared payment",
                    style = MaterialTheme.typography.titleMedium, color = TextMain)
                pay.recipients.forEach { (a, v) -> Text(shortAddress(a) + " · " + formatSats(v) + " sats", style = MaterialTheme.typography.bodySmall, color = PoolBlue) }
                Explain("Each of the others puts in ${formatSats(check.amounts.sum())} sats too and gets it back as equal outputs, while your " +
                    "outputs are the payments. The chain shows the payments as one person's, but not which coins paid them.")
                Field(outputsText, { outputsText = it.filter { c -> c.isDigit() } }, "equal outputs for each of the others (1–${Protocol.MAX_OUTPUTS})",
                    keyboard = KeyboardType.Number)
                split?.let { (d, k) ->
                    Explain(if (k > 1) "The others get it back as $k × ${formatSats(d)} sats." else "The others get it back as one output.")
                }
            } else {
                Text("${check.scripts.size} × ${formatSats(check.amount)} sats", style = MaterialTheme.typography.titleMedium, color = TextMain)
                pay.recipients.forEach { (a, _) -> Text(shortAddress(a), style = MaterialTheme.typography.bodySmall, color = PoolBlue) }
                Explain("A pool of exactly this amount opens, and its outputs for you go straight to the recipients: on the chain the " +
                    "payment looks like any other output of the round.")
            }
        } else Panel {
            SectionLabel("Pool amount")
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Chip("From your coins, no change", fromCoins) { fromCoins = true }
                Chip("Type the amount", !fromCoins) { fromCoins = false }
            }
            Explain(if (fromCoins) "Tick whole coins below: the pool's amount is worked out from them so they go in with no change " +
                "at all, the best for your privacy." else "The amount of each equal output; your coins below cover it and the rest comes back as change.")
            Field(outputsText, { outputsText = it.filter { c -> c.isDigit() } }, "equal outputs per person (1–${Protocol.MAX_OUTPUTS})", keyboard = KeyboardType.Number)
            if (!fromCoins) Field(amountText, { amountText = it.filter { c -> c.isDigit() } },
                if ((outputs ?: 1) > 1) "amount of each output (sats)" else "amount per person (sats)", keyboard = KeyboardType.Number)
            Explain("Native SegWit (bc1q) coins only: everyone's coins and outputs in the round look the same.")
        }
        Panel {
            SectionLabel("Fee and people")
            Field(rateText, { rateText = it.filter { c -> c.isDigit() || c == '.' || c == ',' } }, "fee rate (sat/vB)", keyboard = KeyboardType.Decimal)
            Field(minText, { minText = it.filter { c -> c.isDigit() } }, "fewest people to close (${Protocol.MIN_PEERS}–${Protocol.MAX_PEERS})", keyboard = KeyboardType.Number)
            Field(peersText, { peersText = it.filter { c -> c.isDigit() } }, "most people (${Protocol.MIN_PEERS}–${Protocol.MAX_PEERS})", keyboard = KeyboardType.Number)
            Field(hoursText, { hoursText = it.filter { c -> c.isDigit() } }, "open for (hours)", keyboard = KeyboardType.Number)
            Field(inputsText, { inputsText = it.filter { c -> c.isDigit() } }, "most coins per person (1–${Protocol.MAX_INPUTS})", keyboard = KeyboardType.Number)
            Field(password, { password = it }, "password (optional: makes it private 🔒)")
            if (password.isNotEmpty()) Explain("Only people you give this password to can join. It is not announced anywhere.")
            // Kilojoin v6: the mark apart from the words, so the words are found in the translations.
            Row(Modifier.fillMaxWidth().clickable { async = !async }.padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(if (async) "●" else "○", color = if (async) PoolBlue else TextMain, style = MaterialTheme.typography.bodySmall)
                Spacer(Modifier.width(6.dp))
                Text("Asynchronous rounds (Kilojoin v6)", color = if (async) PoolBlue else TextMain,
                    style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
            }
            if (async) Explain("For people who answer at different times: up to an hour to answer, 30 minutes for the outputs and two " +
                "hours to sign, with an end time no round goes past. Nobody is left out of a round without being asked again. As its " +
                "creator, this iPhone runs the pool: iOS pauses apps in the background, so keep Kilowallet open until the round is " +
                "done (a Kilojoin node is better at it). Only wallets that know Kilojoin v6 see these pools.")
        }
        Panel {
            SectionLabel("Your coins")
            CoinList(pools, coins, chosen, maxInputs ?: 1)
            if (chosen.isNotEmpty() && amount != null && change != null) Text(
                if (v5) "${chosen.size} coin(s) · ${formatSats(total)} sats → ${formatSats(ourTotal)} paid + ${formatSats(change)} change · fee ${formatSats(total - ourTotal - change)}"
                else "${chosen.size} coin(s) · ${formatSats(total)} sats → ${outputs} × ${formatSats(amount)} + ${formatSats(change)} change · fee ${formatSats(total - ourTotal - change)}",
                style = MaterialTheme.typography.bodySmall, color = Good)
        }
        if (pay == null) Panel { DestChooser(ui, dest, jam = pools.jamAvailable()) { dest = it }; if (ui.watchKey == null && !pools.jamAvailable()) Explain("Your equal outputs go to fresh addresses of this wallet.") }
        error?.let { Text(reasonText(it), style = MaterialTheme.typography.bodySmall, color = Warn) }
        PrimaryButton("Open the pool with ${model.unlockName}", Modifier.fillMaxWidth(), enabled = error == null && ui.busy == null, color = PoolBlue) {
            pools.create(amount!!, feeRate!!, minPeers!!, peers!!, hours!!, maxInputs!!, outputs!!, password, chosen.toList(), dest, pay, async) { ok ->
                if (ok) model.go(Screen.Pools)
            }
        }
        Explain("Opening signs nothing that can move your coins: it only proves you own them. Making the pool's keys takes a few seconds.")
    }
}

/** Screenshot mode: made-up coins, so the pickers have something to show. */
private fun demoCoins(): List<SpendableUtxo> = listOf(
    SpendableUtxo("4f".repeat(32), 0, 100_209, 0, 2, 970_000),
    SpendableUtxo("5e".repeat(32), 1, 61_234, 1, 0, 970_100),
    SpendableUtxo("6d".repeat(32), 0, 250_000, 0, 1, 969_000),
)

/**
 * Kilojoin v6: a round we signed that can no longer finish on time. What happened, how many signatures came in, and
 * that the coins are safe but held. An hour after the time to sign ([PoolSession.State.releasableFrom]) RELEASE MY
 * COIN takes them back (Android 1.8.0): after asking, a send of all of them to a new address of this wallet with the
 * fee the user picks (replaceable). That spend makes the round impossible; it ends once the spend is 6 deep,
 * releasing N/6 meanwhile. The other members' coins are never touched. A round freed earlier without moving
 * anything (FREE MY COIN, 1.7.3) can be moved the same way.
 */
@Composable
private fun HeldRound(pools: PoolsModel, model: WalletModel, st: PoolSession.State, coinsInRound: Int?) {
    val session = pools.session(st.key) ?: return
    val many = st.seat.coins.size > 1
    val freed = st.freedAt > 0
    val pay = st.creator && st.terms.v5
    Explain(if (st.calledOff) "The round was called off after you signed: ${st.reason}."
        else "The time to sign ended before every signature arrived.")
    coinsInRound?.let { Explain("Signatures arrived for ${st.sigs.size} of $it coins in the round.") }
    if (st.releasing) {
        val n = st.conflictConfs.coerceAtLeast(0)
        Explain(if (many) "Releasing your coins: the transaction that moves them back to your wallet has $n of ${PoolSession.DEPTH} confirmations. " +
                "At ${PoolSession.DEPTH} the round can never go out, and it ends."
            else "Releasing your coin: the transaction that moves it back to your wallet has $n of ${PoolSession.DEPTH} confirmations. " +
                "At ${PoolSession.DEPTH} the round can never go out, and it ends.", color = Good)
        return
    }
    Explain(when {
        freed && many -> "You freed your coins: they are in your wallet and you can spend them. If the round's transaction still goes out, it shows here."
        freed -> "You freed your coin: it is in your wallet and you can spend it. If the round's transaction still goes out, it shows here."
        many -> "Your coins are safe in your wallet, but held: the round's transaction can still go out if the missing signatures arrive. " +
            "They are free once it confirms, or once a coin of the round is spent elsewhere."
        else -> "Your coin is safe in your wallet, but held: the round's transaction can still go out if the missing signatures arrive. " +
            "It is free once it confirms, or once a coin of the round is spent elsewhere."
    }, color = if (freed) Good else Warn)
    if (!session.holdOver) return
    val now = com.kilombino.kilowallet.core.kilojoin.NostrEvent.nowSeconds()
    if (!freed && now < st.releasableFrom) {
        Explain(if (many) "You can release them yourself from ${heldTime(st.releasableFrom)}: an hour after the time to sign, in case the last signatures are on their way."
            else "You can release it yourself from ${heldTime(st.releasableFrom)}: an hour after the time to sign, in case the last signatures are on their way.")
        return
    }
    var ask by remember(st.key) { mutableStateOf(false) }
    if (ask) KwAlertDialog(
        onDismissRequest = { ask = false },
        title = { Text(if (many) "Release your coins?" else "Release your coin?", style = MaterialTheme.typography.titleMedium) },
        text = { Text(if (pay) RELEASE_PAY_EXPLAINED else if (many) RELEASE_MANY_EXPLAINED else RELEASE_EXPLAINED,
            style = MaterialTheme.typography.bodySmall) },
        confirmButton = { TextButton(onClick = { ask = false; model.go(Screen.Release(st.key)) }) {
            Text("CONTINUE TO SEND", color = Warn) } },
        dismissButton = { TextButton(onClick = { ask = false }) { Text("KEEP IT HELD", color = TextSoft) } },
    )
    PillAction(if (freed) (if (many) "MOVE MY COINS TO A NEW ADDRESS" else "MOVE MY COIN TO A NEW ADDRESS")
        else if (many) "RELEASE MY COINS" else "RELEASE MY COIN", Warn) { ask = true }
}

/** HH:MM UTC, or the day too when it is not today (as the round cards say times). */
internal fun heldTime(at: Long): String =
    if (at / 86400 == com.kilombino.kilowallet.core.kilojoin.NostrEvent.nowSeconds() / 86400) clock(at)
    else civilDay(at / 86400).let { (y, m, d) -> "$y-${m.toString().padStart(2, '0')}-${d.toString().padStart(2, '0')} " } + clock(at)

/** RELEASE MY COIN, asked before the send opens (whole sentences, as Android translates them). */
const val RELEASE_EXPLAINED = "Your coin goes to a new address of your own, in a transaction of its own: you pick the fee on the " +
    "next screen and review it before anything is signed, and it can be sped up later. That spends the coin the round signed, " +
    "so the round's transaction can never go out. Nobody else's coins are touched; theirs are freed too once yours is 6 blocks deep. " +
    "If the last signatures still arrive before your transaction confirms, either one may go out, never both: you lose nothing."
const val RELEASE_MANY_EXPLAINED = "Your coins go to a new address of your own, in a transaction of their own: you pick the fee on the " +
    "next screen and review it before anything is signed, and it can be sped up later. That spends the coins the round signed, " +
    "so the round's transaction can never go out. Nobody else's coins are touched; theirs are freed too once yours is 6 blocks deep. " +
    "If the last signatures still arrive before your transaction confirms, either one may go out, never both: you lose nothing."
const val RELEASE_PAY_EXPLAINED = "Your coin goes to a new address of your own, in a transaction of its own: you pick the fee on the " +
    "next screen and review it before anything is signed. That spends the coin the round signed, so the payment through this pool " +
    "can never go out: pay it again another way if you still want to. Nobody else's coins are touched. If the last signatures still " +
    "arrive before your transaction confirms, either one may go out, never both."
