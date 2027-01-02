package com.kilombino.kilowallet.app.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.RadioButtonDefaults
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.kilombino.kilowallet.app.AppPlatform
import com.kilombino.kilowallet.app.LightningModel
import com.kilombino.kilowallet.app.UiState
import com.kilombino.kilowallet.app.WalletModel
import com.kilombino.kilowallet.app.i18n.Text
import com.kilombino.kilowallet.core.ln.Inbound
import com.kilombino.kilowallet.core.ln.Kilombino
import com.kilombino.kilowallet.core.ln.Lnd
import com.kilombino.kilowallet.core.ln.Liquidity
import com.kilombino.kilowallet.core.ln.PayReview
import androidx.compose.foundation.layout.fillMaxHeight
import com.kilombino.kilowallet.core.platform.ioDispatcher
import com.kilombino.kilowallet.core.wallet.formatSats
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * The LIGHTNING tab, as Android 1.4.4's `ui/LightningScreen.kt`: the intro and its warnings while
 * the node is off, the steps while it starts, and the node itself (balances, FUND / CHANNEL /
 * INVOICE / PAY, channels, inbound liquidity from Kilombino's node). iPhone notes on top: the node
 * runs only with the app open, and the watchtower can't be reached yet without Tor.
 */
@Composable
fun LightningTab(model: WalletModel, state: UiState, platform: AppPlatform) {
    val ln = model.lightning
    val status by ln.status.collectAsState()
    DisposableEffect(Unit) { ln.watch(true); onDispose { ln.watch(false) } }
    when (val s = status) {
        LightningModel.Status.Off -> { LnIntro(ln) { model.enableLightning() }; if (ln.available || platform.demoScreen == "ln-move") MoveInPanel(ln, platform) }
        is LightningModel.Status.Starting -> LnStarting(s, ln)
        is LightningModel.Status.Failed -> LnFailed(s, ln)
        is LightningModel.Status.Running -> LnNode(s, ln, state, platform, model)
    }
}

/** What iOS does not let the node do: it is said once, plainly, wherever the node is shown. */
@Composable
private fun IphoneLimits(ln: LightningModel) {
    Panel(accent = Warn) {
        SectionLabel("On iPhone", Warn)
        listOf(
            "The node runs only while Kilowallet is open. iOS stops apps in the background.",
            "To receive, keep the app open until you are paid. A reusable offer works whenever the app is open.",
            "If you leave the app while paying, iOS gives it about 30 seconds more; a payment still on its way is followed again when you come back.",
            ln.towerNote,
        ).forEach { Text("• $it", style = MaterialTheme.typography.bodySmall, color = TextSoft) }
    }
}

@Composable
private fun LnIntro(ln: LightningModel, onTurnOn: () -> Unit) {
    var agreed by remember { mutableStateOf(false) }
    var alias by remember { mutableStateOf(ln.alias()) }
    Panel(accent = LnGold) {
        SectionLabel("Lightning · beta", LnGold)
        Text("Your own Lightning node, on this phone", style = MaterialTheme.typography.titleMedium, color = TextMain)
        Explain("It runs LND for the BLAKE2b chain with neutrino: it follows the chain itself from compact block filters, checks the proof of work, and keeps the channels and their keys here. Nobody holds your money. The keys come from your recovery words.")
    }
    Panel(accent = Warn) {
        SectionLabel("Before you turn it on", Warn)
        listOf(
            "BETA. Put in only what you can afford to lose.",
            "NEVER run Lightning with these words on two phones or profiles at once. Two nodes with the same keys break the channels and can lose their money. (Ark can be copied back; Lightning cannot.)",
            "To receive, the phone must be online with the app open. Paying needs a channel with enough balance.",
            "Opening and closing a channel are on-chain transactions with their fees.",
            "The first start downloads a few hundred MB.",
        ).forEach { Text("• $it", style = MaterialTheme.typography.bodySmall, color = TextSoft) }
        Spacer(Modifier.height(6.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Checkbox(checked = agreed, onCheckedChange = { agreed = it },
                colors = CheckboxDefaults.colors(checkedColor = LnGold, uncheckedColor = TextFaint, checkmarkColor = Ink))
            Text("I understand, it is a beta", style = MaterialTheme.typography.bodySmall, color = TextMain)
        }
        Field(alias, { alias = it.take(32) }, "Your node's name (peers see it)")
        if (!ln.available) Text("This build has no Lightning engine.", style = MaterialTheme.typography.bodySmall, color = Warn)
        PrimaryButton("TURN ON LIGHTNING", Modifier.fillMaxWidth(), enabled = agreed && ln.available, color = LnGold) {
            ln.setAlias(alias); onTurnOn()
        }
    }
    IphoneLimits(ln)
}

@Composable
private fun LnStarting(s: LightningModel.Status.Starting, ln: LightningModel) {
    Panel(accent = LnGold) {
        SectionLabel("Lightning · beta", LnGold)
        Row(verticalAlignment = Alignment.CenterVertically) {
            PulseDot(Warn); Spacer(Modifier.width(8.dp))
            Text(s.step.replaceFirstChar { it.uppercase() } + "…", style = MaterialTheme.typography.titleMedium, color = TextMain)
        }
        val tip = ln.chainTip
        s.height?.let { h ->
            Text(if (tip > h) "block ${formatSats(h.toLong())} of ${formatSats(tip.toLong())}" else "block ${formatSats(h.toLong())}",
                style = MaterialTheme.typography.bodySmall, color = TextSoft)
        }
        Explain("The first start downloads the chain's block headers and filters: it takes a while. Keep the app open.")
    }
    IphoneLimits(ln)
}

@Composable
private fun LnFailed(s: LightningModel.Status.Failed, ln: LightningModel) {
    val clipboard = LocalClipboardManager.current
    Panel(accent = Bad) {
        SectionLabel("Lightning did not start", Bad)
        Text(s.message, style = MaterialTheme.typography.bodySmall, color = TextMain)
        PrimaryButton("TRY AGAIN", Modifier.fillMaxWidth(), color = LnGold) { ln.resume() }
        ln.logTail()?.let { log ->
            SecondaryButton("COPY NODE LOG", Modifier.fillMaxWidth(), color = LnGold) { clipboard.setText(AnnotatedString(log)) }
            Explain("The log names peers and channels, never keys.")
        }
    }
}

internal enum class LnSheet { None, Fund, Open, Receive, Pay }

/** FUND / CHANNEL / RECEIVE / PAY, styled as the HOT wallet's RECEIVE and SEND (1.8.13, Android's LnActions). */
@Composable
internal fun LnActions(sheet: LnSheet, onPick: (LnSheet) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            for ((label, v) in listOf("RECEIVE" to LnSheet.Receive, "PAY" to LnSheet.Pay)) {
                val open = sheet == v
                // PAY is the main action (as SEND): filled; RECEIVE on the soft panel colour (as RECEIVE).
                val filled = open || (v == LnSheet.Pay && sheet == LnSheet.None)
                androidx.compose.material3.Button(onClick = { onPick(v) }, modifier = Modifier.weight(1f).height(52.dp), shape = PillShape,
                    colors = androidx.compose.material3.ButtonDefaults.buttonColors(containerColor = if (filled) LnGold else PanelSoft,
                        contentColor = if (filled) Ink else LnGold),
                    border = if (open) androidx.compose.foundation.BorderStroke(2.dp, TextMain.copy(alpha = 0.7f)) else null) {
                    Text(label, style = MaterialTheme.typography.titleMedium, maxLines = 1, softWrap = false)
                }
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            for ((label, v) in listOf("FUND" to LnSheet.Fund, "CHANNEL" to LnSheet.Open)) {
                val open = sheet == v
                androidx.compose.material3.OutlinedButton(onClick = { onPick(v) }, modifier = Modifier.weight(1f), shape = PillShape,
                    colors = androidx.compose.material3.ButtonDefaults.outlinedButtonColors(
                        containerColor = if (open) LnGold.copy(alpha = 0.22f) else Color.Transparent, contentColor = LnGold),
                    border = androidx.compose.foundation.BorderStroke(if (open) 2.dp else 1.dp, LnGold.copy(alpha = if (open) 1f else 0.55f))) {
                    Text(label, style = MaterialTheme.typography.titleSmall, maxLines = 1, softWrap = false)
                }
            }
        }
    }
}

@Composable
private fun LnNode(s: LightningModel.Status.Running, ln: LightningModel, state: UiState, platform: AppPlatform, model: WalletModel) {
    var sheet by remember { mutableStateOf(if (ln.demoBridge != null || ln.demoPay != null) LnSheet.Pay else LnSheet.None) }
    var closing by remember { mutableStateOf<Lnd.Channel?>(null) }
    var resizing by remember { mutableStateOf<Lnd.Channel?>(null) }
    var speeding by remember { mutableStateOf<Lnd.Closing?>(null) }
    // 1.8.10: a transaction of the node (a channel's funding, a FUND movement), in a dialog of its own.
    var showTx by remember { mutableStateOf<Pair<String, String>?>(null) }
    val i = s.info
    val b = s.balances
    val hide = { t: String -> if (state.hidden) MASK else t }
    val received by ln.received.collectAsState()
    received?.let { (memo, sats) ->
        KwAlertDialog(onDismissRequest = { ln.clearReceived() },
            title = { Text("⚡ Received ${formatSats(sats)} sats", style = MaterialTheme.typography.titleMedium) },
            text = { if (memo.isNotBlank()) Text("“$memo”", style = MaterialTheme.typography.bodySmall) },
            confirmButton = { TextButton(onClick = { ln.clearReceived() }) { Text("OK", color = LnGold) } },
            containerColor = PanelBg, titleContentColor = TextMain, textContentColor = TextSoft)
    }
    closing?.let { c -> CloseChannelDialog(c, ln) { closing = null } }
    resizing?.let { c -> ResizeChannelDialog(c, ln) { resizing = null } }
    speeding?.let { c -> SpeedUpCloseDialog(c, ln) { speeding = null } }
    showTx?.let { (t, id) -> TxDialog(t, id) { showTx = null } }

    Panel(accent = LnGold) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            PulseDot(if (i.syncedChain) Good else Warn); Spacer(Modifier.width(8.dp))
            val atTip = s.tip > 0 && i.height >= s.tip
            val sync = when { i.syncedChain -> "Synced"; atTip -> "Checking the wallet's coins"; else -> "Syncing" }
            val tip = maxOf(s.tip, i.height)
            val h = if (tip > 0 && !i.syncedChain && !atTip) "block ${formatSats(i.height.toLong())} of ${formatSats(tip.toLong())}" else "block ${formatSats(i.height.toLong())}"
            Text("$sync · $h · ${i.peers} peer" + (if (i.peers == 1) "" else "s"), style = MaterialTheme.typography.bodySmall,
                color = TextSoft, modifier = Modifier.weight(1f))
        }
        Spacer(Modifier.height(10.dp))
        val lnSats = b?.channels ?: 0
        val chain = (b?.onchainConfirmed ?: 0) + (b?.onchainUnconfirmed ?: 0)
        val closingSats = s.closing.sumOf { it.limbo }
        val known = i.syncedChain
        Text(if (known) hide("${formatSats(lnSats + chain + closingSats + (b?.pendingOpen ?: 0))} sats") else "– sats",
            style = MaterialTheme.typography.headlineMedium, color = LnGold)
        Text("in the Lightning node", style = MaterialTheme.typography.bodySmall, color = TextFaint)
        Spacer(Modifier.height(8.dp))
        BalanceLine("⚡ Lightning (in channels)", lnSats, TextMain, hide)
        BalanceLine("⛓ On-chain in the node", b?.onchainConfirmed ?: 0, TextSoft, hide,
            (b?.onchainUnconfirmed ?: 0).takeIf { it > 0 && known }?.let { "+" + hide(formatSats(it)) + " unconfirmed" }, known = known)
        if ((b?.pendingOpen ?: 0) > 0) BalanceLine("⏳ Opening channels", b!!.pendingOpen, Warn, hide)
        if (closingSats > 0) BalanceLine("⏳ Closing channels", closingSats, Warn, hide)
    }

    // 1.8.13 (Android's LnActions, Kilombino TG 20427): the HOT wallet's buttons. RECEIVE and PAY as its
    // RECEIVE and SEND (pills, PAY filled), FUND and CHANNEL under them as quieter outlined pills.
    LnActions(sheet) { v -> sheet = if (sheet == v) LnSheet.None else v }

    val book = remember(s) { ledger(s) }
    when (sheet) {
        LnSheet.Fund -> FundSheet(ln, platform, model, state.hidden) { showTx = "On-chain transaction" to it }
        LnSheet.Open -> OpenSheet(ln, b?.onchainConfirmed ?: 0)
        LnSheet.Receive -> {
            ReceiveLn(ln, platform, i.syncedChain && s.channels.any { it.active }, s.channels)
            ReusableOffer(ln, platform)
            KeysendPanel(i.pubkey)
            Movements(model, book.filter { it.delta > 0 }, "Invoices paid to you", hide)
        }
        LnSheet.Pay -> { PayLn(ln, platform, s.channels); Movements(model, book.filter { it.delta < 0 }, "Payments you made", hide) }
        LnSheet.None -> {}
    }

    if (s.pending.isNotEmpty() || s.channels.isNotEmpty() || s.closing.isNotEmpty()) Panel(accent = LnGold) {
        SectionLabel("Channels (${s.channels.size}" + (if (s.pending.isNotEmpty()) " · ${s.pending.size} opening" else "") +
            (if (s.closing.isNotEmpty()) " · ${s.closing.size} closing" else "") + ")", LnGold)
        if (s.channels.isNotEmpty()) LiquidityTotals(s.channels, hide)
        s.pending.forEach { p ->
            Text(p.peer.take(16) + "…  " + hide(formatSats(p.capacity)) + " sats", style = MaterialTheme.typography.bodySmall, color = TextMain)
            Text("opening" + (if (p.confirmationsLeft > 0) " · ${p.confirmationsLeft} confirmations left" else " · waiting for the first confirmation"),
                style = MaterialTheme.typography.bodySmall, color = Warn)
            CardActions(listOf("VIEW FUNDING TX" to { showTx = "Funding transaction" to p.point.substringBefore(':') }))
        }
        s.channels.forEach { c ->
            Spacer(Modifier.height(4.dp))
            val name = c.peerAlias.ifBlank { c.peer.take(16) + "…" }
            Text(name + "  " + hide(formatSats(c.capacity)) + " sats", style = MaterialTheme.typography.bodySmall, color = TextMain)
            LiquidityBar(c)
            Text("${if (c.active) "active" else "offline"} · can send ${hide(formatSats(c.sendable))} · can receive ${hide(formatSats(c.receivable))}",
                style = MaterialTheme.typography.bodySmall, color = if (c.active) TextSoft else Warn)
            if (c.localReserve > 0 || c.remoteReserve > 0)
                Text("yours ${hide(formatSats(c.local))} · reserve kept in the channel: ${hide(formatSats(c.localReserve))} yours, " +
                    "${hide(formatSats(c.remoteReserve))} theirs", style = MaterialTheme.typography.labelSmall, color = TextFaint)
            if (!c.active && c.peer == Kilombino.NODE) ln.linkError?.let { e ->
                val starting = e.lines().all { "still in the process of starting" in it || "starting" in it }
                Text(if (starting) "The node is still starting: it connects by itself in a minute or two."
                     else "Cannot reach it yet; it keeps trying. " + e.lines().first().substringAfter("desc = "),
                    style = MaterialTheme.typography.labelSmall, color = TextFaint)
            }
            // The resize's depth as the wallet's own server sees it: the node (neutrino) can't look it up.
            val onChain = c.splice?.takeIf { !it.dead && it.txid.isNotEmpty() }?.let { sp ->
                androidx.compose.runtime.produceState<Int?>(null, sp.txid, s.channels) { value = model.chainConfirmations(sp.txid, sp.newVout) }.value
            }
            c.splice?.let { sp -> SpliceStatus(sp, onChain) }
            CardActions(buildList {
                add("VIEW FUNDING TX" to { showTx = "Funding transaction" to c.point.substringBefore(':') })
                if (c.splice == null) add("RESIZE" to { resizing = c })
                add("CLOSE CHANNEL" to { closing = c })
            })
        }
        s.closing.forEach { c ->
            Text(c.peer.take(16) + "…  " + hide(formatSats(c.capacity)) + " sats", style = MaterialTheme.typography.bodySmall, color = TextMain)
            Text(c.note + " · yours " + hide(formatSats(c.limbo)), style = MaterialTheme.typography.bodySmall, color = Warn)
            if (c.waiting && c.txid.isNotEmpty()) CardActions(listOf("SPEED UP" to { speeding = c }))
        }
    }

    InboundPanel(ln, s)
    if (s.channels.isNotEmpty()) KiloswapPanel(model.kiloswap, s, demo = platform.demoScreen?.startsWith("ln-kiloswap") == true)
    if ((b?.onchainConfirmed ?: 0) + (b?.onchainUnconfirmed ?: 0) > 0) PayOnchainPanel(ln)
    ChannelBackupPanel(model, ln, platform)
    MoveOutPanel(ln, platform)
    LnSettingsPanels(ln, i.alias)
    SignMessagePanel(i.pubkey)
    IphoneLimits(ln)
    Panel(accent = Warn) {
        Explain("Beta. Never run Lightning with these words on another phone or profile at the same time. Node: ${i.pubkey.take(20)}…")
    }
}

@Composable
private fun BalanceLine(label: String, sats: Long, color: Color, hide: (String) -> String, note: String? = null, known: Boolean = true) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(label, style = MaterialTheme.typography.bodySmall, color = color, modifier = Modifier.weight(1f))
        Text((if (known) hide(formatSats(sats)) else "–") + " sats", style = MaterialTheme.typography.bodySmall, color = color)
    }
    note?.let { Text(it, style = MaterialTheme.typography.labelSmall, color = TextFaint) }
}

/**
 * A QR code on white, tappable to copy what it says. A Lightning invoice or offer that doesn't hold
 * together (Android 1.7.9, #7: [com.kilombino.kilowallet.core.ln.PayCode]) is neither shown nor
 * copied: nobody could pay it, and the screen says so instead.
 */
@Composable
private fun LnQr(platform: AppPlatform, text: String, copy: String = text, size: Int = 240) {
    val refused = remember(copy) { com.kilombino.kilowallet.core.ln.PayCode.copyRefusal(copy) }
    if (refused != null) { Text(refused, style = MaterialTheme.typography.bodySmall, color = Bad); return }
    val clipboard = LocalClipboardManager.current
    var copied by remember(copy) { mutableStateOf(false) }
    LaunchedEffect(copied) { if (copied) { delay(2000); copied = false } }
    val qr = remember(text) { platform.qrImage(text) }
    Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
        if (qr != null) Box(Modifier.clip(RoundedCornerShape(12.dp)).background(Color.White).padding(12.dp)
            .clickable { clipboard.setText(AnnotatedString(copy)); copied = true }) {
            Image(qr, contentDescription = "QR code", modifier = Modifier.size(size.dp), contentScale = ContentScale.Fit, filterQuality = FilterQuality.None)
        }
        Text(if (copy.length > 44) copy.take(40) + "…" else copy, style = MaterialTheme.typography.bodySmall, color = TextSoft)
        TextButton(onClick = { clipboard.setText(AnnotatedString(copy)); copied = true }) {
            Text(if (copied) "COPIED ✓" else "COPY", color = if (copied) Good else LnGold)
        }
    }
}

@Composable
private fun FundSheet(ln: LightningModel, platform: AppPlatform, model: WalletModel, hidden: Boolean, onTx: (String) -> Unit) {
    var recover by remember { mutableStateOf(false) }
    var addr by remember { mutableStateOf<String?>(null) }
    var err by remember { mutableStateOf<String?>(null) }
    var coins by remember { mutableStateOf<List<Lnd.Utxo>>(emptyList()) }
    // 1.8.10 (as Android): the node's on-chain movements, asked of the node on this phone only.
    var txs by remember { mutableStateOf<List<Lnd.ChainTx>>(emptyList()) }
    LaunchedEffect(Unit) {
        runCatching { withContext(ioDispatcher) { Lnd.newAddress() } }
            .onSuccess { addr = it; ln.rememberFundAddress(it) }.onFailure { err = it.message }
        while (true) {
            coins = runCatching { withContext(ioDispatcher) { Lnd.utxos() } }.getOrDefault(coins)
            txs = runCatching { withContext(ioDispatcher) { Lnd.transactions() } }.getOrDefault(txs)
            delay(15_000)
        }
    }
    // The chips, from what this phone already knows (MovementTags); nothing asked to a server.
    val tagSources = remember(txs.size) { model.movementSources() }
    Panel(accent = LnGold) {
        SectionLabel("Fund the node", LnGold)
        Explain("Channels are opened from the node's own on-chain coins. Send to this address from the BTC tab (or anywhere), then open a channel once it confirms.")
        WarnBox(FUND_ONLY_BTC)
        addr?.let { LnQr(platform, "bitcoin:$it", it, 200) }
        err?.let { Text(it, color = Bad, style = MaterialTheme.typography.bodySmall) }
        // Android 1.8.0: coins sent to these addresses from the other chain, found and moved out on that chain.
        if (!recover) LinkText("Recover coins sent from the other chain ›", color = LnGold) { recover = true }
    }
    if (recover) LnRecoverPanel(model, platform, LnGold) { recover = false }
    val incoming = ln.incoming
    if (coins.isNotEmpty()) Panel(accent = LnGold) {
        SectionLabel("Coins in the node (${coins.size})", LnGold)
        coins.forEach { u ->
            Text(formatSats(u.sats) + " sats", style = MaterialTheme.typography.bodySmall, color = TextMain)
            Text(u.outpoint.take(12) + "…:" + u.outpoint.substringAfter(':') + " · " +
                (if (u.confirmations > 0) "${u.confirmations} conf" else "unconfirmed"), style = MaterialTheme.typography.labelSmall, color = TextFaint)
            // 1.8.13: its label, and the button to add or change it.
            CoinLabelLine(u.outpoint)
            CoinLabelButton(u.outpoint, LnGold)
        }
    }
    val known = txs.map { it.txid }.toSet()
    val shown = incoming.filter { it.txid !in known } + txs
    if (shown.isNotEmpty()) Panel(accent = LnGold) {
        SectionLabel("On-chain movements", LnGold)
        // What was left on-chain in the node after each movement, worked back from now.
        var running = coins.sumOf { it.sats } + shown.filter { it.label == "incoming" }.sumOf { it.sats }
        val lefts = shown.map { t -> running.also { running -= t.sats } }
        LnChainRows(shown.take(30), lefts, tagSources, hidden, onTx)
    }
}

/** 1.8.10 (as Android): the node's on-chain movements (FUND) as the HOT wallet's cards: arrow, amount, chips. */
@Composable
private fun LnChainRows(txs: List<Lnd.ChainTx>, lefts: List<Long>, tagSources: com.kilombino.kilowallet.core.wallet.MovementTags.Sources,
                        hidden: Boolean, onTx: (String) -> Unit) {
    val hide = { t: String -> if (hidden) MASK else t }
    txs.forEachIndexed { idx, t ->
        val out = t.label == "external-close" || t.sats < 0
        val shown = if (t.label == "external-close") t.fee else t.sats
        MovementCard(!out, LnGold, (if (out) "−" else "+") + hide(formatSats(kotlin.math.abs(shown))) + " sats",
            if (out) TextMain else Good,
            listOf(txKind(t) to TextSoft,
                ((if (t.time > 0) dayTime(t.time) + " · " else "") + "left ${hide(formatSats(lefts[idx]))}") to TextFaint,
                shortTxid(t.txid) to TextFaint),
            com.kilombino.kilowallet.core.wallet.MovementTags.lightningChain(t.txid, t.sats, t.label, tagSources),
            onClick = { onTx(t.txid) }) {
            Text(if (t.confirmations > 0) "${t.confirmations} conf" + (if (t.confirmations >= 6) "  ✓" else "") else "in mempool · 0 conf",
                style = MaterialTheme.typography.bodySmall,
                color = if (t.confirmations >= 6) Good else if (t.confirmations > 0) TextSoft else Warn)
        }
    }
}

/** What an on-chain movement of the node was, from LND's label and its amount (Android's txKind). */
private fun txKind(t: Lnd.ChainTx): String {
    val l = t.label.lowercase()
    return when {
        "openchannel" in l -> "channel opened"
        l == "external-close" -> "channel closed · sent to another address (from the channel)"
        l == "incoming" -> "incoming · in the mempool"
        ("closechannel" in l || "close" in l) && t.sats == 0L -> "channel closed · sent to another address"
        "closechannel" in l || "close" in l -> "channel closed"
        "sweep" in l -> "swept back"
        t.sats >= 0 -> "received"
        else -> "sent"
    }
}

@Composable
private fun OpenSheet(ln: LightningModel, onchain: Long) {
    val scope = rememberCoroutineScope()
    var custom by remember { mutableStateOf(false) }
    var node by remember { mutableStateOf("") }
    var amount by remember { mutableStateOf("") }
    var fee by remember { mutableStateOf("1") }
    var busy by remember { mutableStateOf(false) }
    var msg by remember { mutableStateOf<Pair<String, Boolean>?>(null) }
    Panel(accent = LnGold) {
        SectionLabel("Open a channel", LnGold)
        Explain("A channel locks some of the node's on-chain coins with one peer; what you pay goes out through it. Kilombino's node is suggested because it is well connected on this chain; any node works.")
        Row(verticalAlignment = Alignment.CenterVertically) {
            val rc = RadioButtonDefaults.colors(selectedColor = LnGold, unselectedColor = TextFaint)
            RadioButton(selected = !custom, onClick = { custom = false }, colors = rc); Text("Kilombino", style = MaterialTheme.typography.bodySmall, color = TextMain)
            Spacer(Modifier.width(12.dp))
            RadioButton(selected = custom, onClick = { custom = true }, colors = rc); Text("Another node", style = MaterialTheme.typography.bodySmall, color = TextMain)
        }
        if (custom) Field(node, { node = it.trim() }, "pubkey@host:port")
        Field(amount, { amount = it.filter(Char::isDigit) }, "Sats (available " + formatSats(onchain) + ")", keyboard = KeyboardType.Number)
        Field(fee, { fee = it.filter(Char::isDigit) }, "Fee rate (sat/vB)", keyboard = KeyboardType.Number)
        Explain("Minimum 20,000 sats. Leave some sats on-chain: closing and fee bumps need them. The channel is private: it is not announced and nobody routes other people's payments through your phone.")
        val doOpen: () -> Unit = {
            busy = true; msg = null
            com.kilombino.kilowallet.core.wallet.SpendGuard.launch(scope, "ln-open") {
                runCatching {
                    withContext(ioDispatcher) {
                        val (pk, hosts) = if (custom) node.substringBefore('@') to listOf(node.substringAfter('@', "")).filter { it.isNotEmpty() }
                                          else Kilombino.NODE to Kilombino.HOSTS
                        require(pk.length == 66) { "The node must be pubkey@host:port" }
                        if (hosts.isNotEmpty()) {
                            var last: Throwable? = null; var ok = false
                            for (t in Lnd.resolved(hosts)) { val r = runCatching { Lnd.connect(pk, t) }; if (r.isSuccess) { ok = true; break }; last = r.exceptionOrNull() }
                            if (!ok) throw last ?: IllegalStateException("could not reach the node")
                        }
                        Lnd.openChannel(pk, amount.toLong(), (fee.toLongOrNull() ?: 1).coerceAtLeast(1))
                    }
                }.onSuccess {
                    msg = "Opening: usable once it confirms (the peer decides how many blocks, usually 1 to 3)." to true
                    amount = ""; ln.refresh()
                }.onFailure { msg = (it.message ?: "could not open the channel") to false }
                busy = false
            }
        }
        // 1.8.10 (as Android): OPEN CHANNEL first shows what will happen; only ACCEPT opens it.
        var confirming by remember { mutableStateOf(false) }
        PrimaryButton(if (busy) "OPENING…" else "OPEN CHANNEL", Modifier.fillMaxWidth(), color = LnGold,
            enabled = !busy && (amount.toLongOrNull() ?: 0) >= 20_000) { confirming = true }
        if (confirming) {
            val rate = (fee.toLongOrNull() ?: 1).coerceAtLeast(1)
            // The node's confirmed coins, asked of the node on this phone: the node chooses among them.
            val coins = androidx.compose.runtime.produceState<List<Lnd.Utxo>?>(null) {
                value = runCatching { withContext(ioDispatcher) { Lnd.utxos() } }.getOrDefault(emptyList())
            }.value
            if (coins != null) {
                val plan = remember(coins, amount, rate) {
                    com.kilombino.kilowallet.core.ln.OpenPlan.of(amount.toLongOrNull() ?: 0, emptyList(),
                        coins.filter { it.confirmations > 0 }.map { it.sats to it.address }, rate)
                }
                OpenConfirmDialog(if (custom) node else "Kilombino (${Kilombino.NODE.take(12)}…)", plan, rate,
                    onAccept = { confirming = false; doOpen() }, onCancel = { confirming = false })
            }
        }
        msg?.let { (t, ok) -> Text(t, color = if (ok) Good else Bad, style = MaterialTheme.typography.bodySmall) }
    }
}

/**
 * 1.8.10 (as Android): what opening the channel will do, before it is opened: the peer, the channel's
 * size, the coins it spends and the change that comes back, the mining fee (estimated here; the node
 * signs the real one), private, and the total that leaves the node's on-chain wallet. ACCEPT opens it.
 */
@Composable
private fun OpenConfirmDialog(peer: String, plan: com.kilombino.kilowallet.core.ln.OpenPlan, rate: Long,
                              onAccept: () -> Unit, onCancel: () -> Unit) {
    KwAlertDialog(onDismissRequest = onCancel, accent = LnGold,
        title = { Text("Open this channel?", style = MaterialTheme.typography.titleMedium) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.verticalScroll(androidx.compose.foundation.rememberScrollState())) {
                ConfirmLine("Peer", peer)
                ConfirmLine("Channel", "${formatSats(plan.channel)} sats")
                val n = plan.inputs.size; val each = plan.inputs.joinToString(" + ", transform = ::formatSats)
                ConfirmLine("Coins used", "chosen by the node (about $n: $each sats)")
                if (plan.change > 0) ConfirmLine("Change", "${formatSats(plan.change)} sats back to the node as one coin (the coins consolidate)")
                ConfirmLine("Mining fee", "about ${formatSats(plan.fee)} sats · $rate sat/vB · ~${plan.vsize} vB")
                ConfirmLine("Visibility", "Private: not announced, nobody routes payments through it")
                Spacer(Modifier.height(4.dp))
                Text("Leaves the node's on-chain wallet: ${formatSats(plan.leaving)} sats",
                    style = MaterialTheme.typography.titleSmall, color = TextMain)
            }
        },
        stackedButtons = true,
        confirmButton = { TextButton(onClick = onAccept, modifier = Modifier.fillMaxWidth()) { Text("ACCEPT · OPEN CHANNEL", color = LnGold, maxLines = 1, softWrap = false) } },
        dismissButton = { StackedAction("CANCEL", TextSoft, onCancel) },
        containerColor = PanelBg, titleContentColor = TextMain, textContentColor = TextSoft)
}

/** A fixed BOLT 12 offer to share: paid many times, each payer choosing the amount. */
@Composable
private fun ReusableOffer(ln: LightningModel, platform: AppPlatform) {
    val scope = rememberCoroutineScope()
    var offer by remember { mutableStateOf<String?>(null) }
    var err by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    Panel(accent = LnGold) {
        SectionLabel("Reusable offer (BOLT 12)", LnGold)
        Explain("One code you can share and be paid on many times; each payer chooses the amount. " +
            "It is paid only while this app has Lightning running, and only up to what your channels can receive.")
        if (offer == null) PrimaryButton(if (busy) "CREATING…" else "SHOW MY OFFER", Modifier.fillMaxWidth(), enabled = !busy, color = LnGold) {
            err = null; busy = true
            scope.launch {
                runCatching { withContext(ioDispatcher) { Lnd.reusableOffer(ln.alias()) } }
                    .onSuccess { offer = it }.onFailure { err = "Could not create it: " + (it.message ?: "the node refused") }
                busy = false
            }
        }
        err?.let { Text(it, color = Bad, style = MaterialTheme.typography.bodySmall) }
        offer?.let { o -> LnQr(platform, o.uppercase(), o) }
    }
}

@Composable
private fun ReceiveLn(ln: LightningModel, platform: AppPlatform, ready: Boolean, channels: List<Lnd.Channel> = emptyList()) {
    val scope = rememberCoroutineScope()
    var amount by remember { mutableStateOf("") }
    var memo by remember { mutableStateOf("") }
    var invoice by remember { mutableStateOf<String?>(null) }
    var hash by remember { mutableStateOf<String?>(null) }
    var paid by remember { mutableStateOf<Long?>(null) }
    var err by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    LaunchedEffect(hash) {
        val h = hash ?: return@LaunchedEffect
        while (true) {
            delay(2_000)
            val st = runCatching { withContext(ioDispatcher) { Lnd.invoiceState(h) } }.getOrNull()
            if (st == 1) { paid = amount.toLongOrNull(); invoice = null; hash = null; ln.refresh(); break }
            if (st == 2) { invoice = null; hash = null; break }
        }
    }
    LaunchedEffect(paid) { if (paid != null) { delay(4_000); paid = null; amount = ""; memo = "" } }
    Panel(accent = LnGold) {
        SectionLabel("Invoice", LnGold)
        paid?.let { Text("⚡✅ Paid! " + formatSats(it) + " sats", style = MaterialTheme.typography.titleLarge, color = Good) }
        if (!ready) Explain("You need an active channel, and can receive only up to what the other side holds in it (\"can receive\" under Channels). A new channel you opened starts with everything on your side.")
        val t = Liquidity.totals(channels)
        if (ready) Text("You can receive up to ${formatSats(t.canReceive)} sats; at most ${formatSats(t.maxReceivePerPayment)} in one payment.",
            style = MaterialTheme.typography.bodySmall, color = TextSoft)
        Field(amount, { amount = it.filter(Char::isDigit) }, "Sats", keyboard = KeyboardType.Number)
        val want = amount.toLongOrNull() ?: 0L
        if (ready && want > 0) when {
            want > t.canReceive -> Text("More than your channels can receive (${formatSats(t.canReceive)} sats): the payment would fail.",
                style = MaterialTheme.typography.bodySmall, color = Warn)
            want > t.maxReceivePerPayment -> Text("More than one channel can take (${formatSats(t.maxReceivePerPayment)} sats): it arrives only if the payer splits it over several channels.",
                style = MaterialTheme.typography.bodySmall, color = Warn)
        }
        Field(memo, { memo = it }, "Note (optional, the payer sees it)")
        PrimaryButton(if (busy) "CREATING…" else "CREATE INVOICE", Modifier.fillMaxWidth(), color = LnGold,
            enabled = !busy && (amount.toLongOrNull() ?: 0) > 0) {
            err = null; invoice = null; busy = true
            scope.launch {
                runCatching { withContext(ioDispatcher) { Lnd.addInvoiceWithHash(amount.toLong(), memo) } }
                    .onSuccess { invoice = it.first; hash = it.second; paid = null }
                    .onFailure { err = "Could not create it: " + (it.message ?: "the node refused") }
                busy = false
            }
        }
        err?.let { Text(it, color = Bad, style = MaterialTheme.typography.bodySmall) }
        invoice?.let { inv ->
            LnQr(platform, inv.uppercase(), inv)
            Explain("Keep the app open until it is paid. Valid for one hour.")
        }
    }
}

@Composable
private fun PayLn(ln: LightningModel, platform: AppPlatform, channels: List<Lnd.Channel>) {
    val scope = rememberCoroutineScope()
    val clipboard = LocalClipboardManager.current
    var text by remember { mutableStateOf(ln.demoPay ?: "") }
    // What the dialog shows, frozen when it was read: the payment is made from it, never from the field.
    var req by remember { mutableStateOf<PayReview?>(null) }
    // A READ whose answer comes back after the field changed (or after a newer READ) is dropped.
    val reads = remember { com.kilombino.kilowallet.core.ln.ReadGate() }
    var busy by remember { mutableStateOf(false) }
    var msg by remember { mutableStateOf<Pair<String, Boolean>?>(null) }
    var paidSats by remember { mutableStateOf<Long?>(null) }
    // A SHA-256 invoice the bridge offered to pay: the exact code read, what it says, and the bridge's price.
    var viaBridge by remember { mutableStateOf(ln.demoBridge?.let { (sha, est) -> Triple(ln.demoPay ?: "", sha, est) }) }
    fun setText(t: String) { text = t; req = null; msg = null; reads.invalidate() }
    // Screenshots: the damaged invoice read as READ INVOICE reads it.
    LaunchedEffect(Unit) { ln.demoPay?.let { d -> com.kilombino.kilowallet.core.ln.PayCode.payRefusal(d)?.let { msg = it to false } } }
    LaunchedEffect(paidSats) { if (paidSats != null) { delay(4_000); paidSats = null } }
    val paying by ln.paying.collectAsState()
    val payResult by ln.payResult.collectAsState()
    LaunchedEffect(payResult) {
        payResult?.let { (why, sats, ok) ->
            if (ok) { paidSats = sats; msg = null; text = ""; reads.invalidate() } else msg = why to false
            req = null; ln.clearPayResult()
        }
    }
    Panel(accent = LnGold) {
        SectionLabel("Pay a Lightning invoice or offer", LnGold)
        paidSats?.let { Text("⚡📤 Paid! " + formatSats(it) + " sats", style = MaterialTheme.typography.titleLarge, color = Good) }
        paying.forEach { p ->
            Text("⏳ Paying ${formatSats(p.sats)} sats: on its way. If it fails, the sats come back to your channel.",
                color = TextSoft, style = MaterialTheme.typography.bodySmall)
        }
        Field(text, { setText(it.trim()) }, "Invoice (lnbc…) or offer (lno1…)", singleLine = false, minLines = 2)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            SecondaryButton("PASTE", Modifier.weight(1f), color = LnGold) {
                clipboard.getText()?.text?.trim()?.let { setText(it) }
            }
            if (platform.canScanQr) SecondaryButton("SCAN", Modifier.weight(1f), color = LnGold) {
                platform.scanQr { it?.let { t -> setText(t.trim()) } }
            }
        }
        PrimaryButton(if (busy) "READING…" else "READ INVOICE", Modifier.fillMaxWidth(), color = LnGold, enabled = text.length > 20 && !busy) {
            // The code is taken once, here: everything below reads this copy, not the field.
            val inv = text.removePrefix("lightning:").removePrefix("LIGHTNING:")
            val ticket = reads.next()
            scope.launch {
                busy = true
                try {
                    // A BOLT 12 offer whole: a long one can come split in parts joined by '+', and is
                    // never read by its first part alone.
                    val offer = PayReview.offerIn(inv)
                    // A damaged code says so here (Android 1.7.9, #7): LND's decode lets a broken offer through,
                    // and only the payment then fails (with an invalid incomplete group).
                    com.kilombino.kilowallet.core.ln.PayCode.payRefusal(offer ?: inv)?.let { msg = it to false; return@launch }
                    val node = (ln.status.value as? LightningModel.Status.Running)?.info?.pubkey ?: ""
                    val code = offer ?: inv
                    runCatching { withContext(ioDispatcher) { if (offer != null) Lnd.decodeOffer(code) else Lnd.decode(code) } }
                        .onSuccess { r ->
                            if (!reads.current(ticket)) return@onSuccess
                            // An invoice (or offer) already expired is not offered for paying.
                            PayReview.expired(r, Lnd.host.nowSeconds())?.let { msg = it to false; return@onSuccess }
                            // Nor an invoice whose amount would show rounded (a fraction of a sat).
                            PayReview.amountProblem(r)?.let { msg = it to false; return@onSuccess }
                            if (offer != null || r.blake2b) { req = PayReview(code, r, node); msg = null; return@onSuccess }
                            // A SHA-256 invoice: Kilombino's bridge can pay it, with its price first (Android 1.1.3).
                            val B = com.kilombino.kilowallet.core.ln.Bridge
                            if (r.sats <= 0L) { msg = B.text("no_amount") to false; return@onSuccess }
                            msg = "Asking Kilombino's bridge for the price…" to true
                            runCatching { withContext(ioDispatcher) { B.check(code) } }
                                .onSuccess { e ->
                                    if (!reads.current(ticket)) return@onSuccess
                                    // The bridge's price must be for this invoice's amount.
                                    if (e.sat != r.sats) { msg = PayReview.NOT_SHOWN_AMOUNT to false; return@onSuccess }
                                    msg = null; viaBridge = Triple(code, r, e)
                                }
                                .onFailure { e -> if (reads.current(ticket)) msg = (e.message ?: "the bridge did not answer") to false }
                        }
                        .onFailure { if (reads.current(ticket)) msg = (it.message ?: "not a valid invoice") to false }
                } finally { busy = false }
            }
        }
        msg?.let { (t, ok) -> Text(t, color = if (ok) Good else Bad, style = MaterialTheme.typography.bodySmall) }
    }
    viaBridge?.let { (code, sha, est) ->
        BridgePay(ln, code, sha, est,
            onPaid = { s -> viaBridge = null; paidSats = s; text = ""; reads.invalidate(); scope.launch { runCatching { ln.refresh() } }
                // 1.8.13 (Kilombino TG 20427): the bridge's own celebration, drawing and fanfare.
                val invoiced = formatSats(sha.sats); val paid = formatSats(s)
                Celebrate.fire(platform, Celebrate.Kind.BRIDGE, com.kilombino.kilowallet.app.i18n.I18n.tr("$invoiced sats on SHA-256 · $paid sats paid")) },
            onFailed = { m -> viaBridge = null; msg = m to false },
            onCancel = { viaBridge = null })
    }
    req?.let { review ->
        val r = review.req
        var askedText by remember(review) { mutableStateOf("") }
        val payAmount = if (r.sats > 0) r.sats else askedText.toLongOrNull()?.takeIf { it > 0 } ?: 0L
        val feeLimit = ln.feeLimit(payAmount)
        val key = review.key
        val inFlight = paying.any { it.key == key }
        // Single use: once PAY is pressed this review never pays again (a new READ makes a new one).
        var sent by remember(review) { mutableStateOf(false) }
        KwAlertDialog(onDismissRequest = { req = null },
            title = { Text(if (r.sats > 0) "Pay ${formatSats(r.sats)} sats?" else if (r.offer != null) "Pay this offer?" else "Pay this invoice?",
                style = MaterialTheme.typography.titleMedium) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    if (r.description.isNotBlank()) Text("“${r.description}”", style = MaterialTheme.typography.bodySmall)
                    if (r.offer != null) Text("To ${r.destination} · BOLT 12 offer", style = MaterialTheme.typography.bodySmall, color = TextSoft)
                    else Text("To ${r.destination.take(20)}…", style = MaterialTheme.typography.bodySmall, color = TextSoft)
                    Text("Routing fee at most ${formatSats(feeLimit)} sats.", style = MaterialTheme.typography.bodySmall, color = TextSoft)
                    if (inFlight) Text("On its way… You can hide this: the payment goes on while the app is open.",
                        style = MaterialTheme.typography.bodySmall, color = TextSoft)
                    if (r.sats == 0L) {
                        Text(if (r.offer != null) "This offer has no amount: say how much to pay." else "This invoice has no amount: say how much to pay.",
                            style = MaterialTheme.typography.bodySmall, color = TextSoft)
                        Field(askedText, { askedText = it.filter(Char::isDigit) }, "Sats", keyboard = KeyboardType.Number)
                    }
                    if (channels.none { it.active && it.sendable >= payAmount }) Text("No active channel has that much on your side.",
                        style = MaterialTheme.typography.bodySmall, color = Warn)
                }
            },
            confirmButton = {
                TextButton(enabled = !inFlight && !sent && payAmount > 0, onClick = {
                    if (!review.claim()) return@TextButton
                    sent = true
                    // Everything the payment uses, as shown now: the review read with the dialog, the amount and the fee limit.
                    val amount = if (r.sats > 0) null else payAmount
                    val expect = PayReview.expectedMsat(r, amount)
                    ln.startPayment(key, payAmount) {
                        review.recheck((ln.status.value as? LightningModel.Status.Running)?.info?.pubkey, Lnd.host.nowSeconds())
                        val o = r.offer
                        if (o != null) Lnd.payOffer(review.code, feeLimit, amountSats = amount, expectMsat = expect,
                            approved = { PayReview.nodeMismatch(review.node, (ln.status.value as? LightningModel.Status.Running)?.info?.pubkey) == null })
                        else Lnd.pay(review.code, feeLimit, amountSats = amount)
                    }
                }) { Text(if (inFlight || sent) "PAYING…" else "PAY", color = LnGold) }
            },
            dismissButton = { TextButton(onClick = { req = null }) { Text(if (inFlight) "HIDE" else "CANCEL", color = TextSoft) } },
            containerColor = PanelBg, titleContentColor = TextMain, textContentColor = TextSoft)
    }
}

/**
 * Pays a SHA-256 invoice with BTC through Kilombino's bridge once its price is accepted (Android's
 * BridgePay): the hold invoice is checked on this phone's own node before a sat leaves, and the
 * preimage that comes back is checked against the invoice's hash.
 */
@Composable
private fun BridgePay(ln: LightningModel, invoice: String, sha: Lnd.PayReq, est: com.kilombino.kilowallet.core.ln.Bridge.Estimate,
                      onPaid: (Long) -> Unit, onFailed: (String) -> Unit, onCancel: () -> Unit) {
    val B = com.kilombino.kilowallet.core.ln.Bridge
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    var step by remember { mutableStateOf("") }
    var wait by remember { mutableStateOf(est.waitSeconds) }
    LaunchedEffect(Unit) { while (wait > 0) { delay(1_000); wait-- } }
    val feeLimit = ln.feeLimit(est.maxPaySat)
    val pct = ((est.spread * 10_000).toLong() / 100.0).toString()
    KwAlertDialog(onDismissRequest = { if (!busy) onCancel() },
        title = { Text("Pay this SHA-256 invoice with BTC?", style = MaterialTheme.typography.titleMedium) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("This invoice is for Lightning on the SHA-256 chain. Kilombino's bridge can pay it for you: " +
                    "you pay in BTC, and it pays the invoice.", style = MaterialTheme.typography.bodySmall)
                if (sha.description.isNotBlank()) Text("“${sha.description}”", style = MaterialTheme.typography.bodySmall, color = TextSoft)
                Text("Invoice: ${formatSats(sha.sats)} sats SHA-256", style = MaterialTheme.typography.bodyMedium, color = TextMain)
                Text("You pay about ${formatSats(est.paySat)} sats BTC", style = MaterialTheme.typography.titleMedium, color = LnGold)
                Text("Bridge fee $pct %, at the market price. If the price moves before paying, at most " +
                    "${formatSats(est.maxPaySat)} sats; above that nothing is paid. Plus the routing fee to the bridge, at most ${formatSats(feeLimit)} sats.",
                    style = MaterialTheme.typography.bodySmall, color = TextSoft)
                Text("Nobody holds your money: your payment is held and the bridge can only collect it by paying this invoice. " +
                    "If it can't, your BTC comes back by itself.", style = MaterialTheme.typography.bodySmall, color = TextSoft)
                if (wait > 0) Text("Wait $wait s before asking the bridge for a new price for this invoice.", color = Bad, style = MaterialTheme.typography.bodySmall)
                if (step.isNotBlank()) Text(step, style = MaterialTheme.typography.bodySmall, color = LnGold)
            }
        },
        confirmButton = {
            TextButton(enabled = !busy && wait == 0, onClick = {
                busy = true
                com.kilombino.kilowallet.core.wallet.SpendGuard.launch(scope, "ln-bridge") {
                    val result = runCatching {
                        withContext(ioDispatcher) {
                            // The invoice the bridge would pay must still be payable (its own expiry).
                            PayReview.expired(sha, Lnd.host.nowSeconds(), marginSec = 60)?.let { throw IllegalStateException(it) }
                            step = "Getting the final price (after a small proof of work, a few seconds)…"
                            val q = B.quote(invoice, sha.hash)
                            // The final price must be for this invoice's amount, as the estimate was.
                            if (q.sat != sha.sats) throw IllegalStateException(PayReview.NOT_SHOWN_AMOUNT)
                            val hold = Lnd.decode(q.holdInvoice)
                            B.mismatch(hold, hold.msat, sha, q, est.maxPaySat, Lnd.host.nowSeconds())
                                ?.let { throw IllegalStateException("Not paid: $it.") }
                            step = "Paying ${formatSats(B.ceilSat(hold.msat))} sats BTC… the bridge pays the invoice and then collects."
                            val preimage = try {
                                Lnd.pay(q.holdInvoice, ln.feeLimit(B.ceilSat(hold.msat)), timeoutSeconds = 60)
                            } catch (e: Exception) {
                                throw IllegalStateException(B.afterFailure(B.state(q.hash), Lnd.payError(e)))
                            }
                            if (!B.proves(preimage, sha.hash)) throw IllegalStateException(
                                "Paid, but the proof does not match the invoice: tell Kilombino, with the payment hash ${sha.hash}.")
                            B.ceilSat(hold.msat)
                        }
                    }
                    busy = false
                    result.onSuccess { onPaid(it) }.onFailure { onFailed(it.message ?: "Not paid.") }
                }
            }) { Text(if (busy) "PAYING…" else "PAY ${formatSats(est.paySat)} SATS", color = LnGold) }
        },
        dismissButton = { TextButton(enabled = !busy, onClick = onCancel) { Text("CANCEL", color = TextSoft) } },
        containerColor = PanelBg, titleContentColor = TextMain, textContentColor = TextSoft)
}

/** [delta] is what the channels lost or gained, routing fee included; [fee] is that fee, shown apart. */
private data class LnEntry(val time: Long, val delta: Long, val label: String, val left: Long, val fee: Long = 0, val hash: String? = null)

/** Received invoices and sent payments, newest first, with what was left in the channels after each (Android's ledger). */
private fun ledger(s: LightningModel.Status.Running): List<LnEntry> {
    data class E(val time: Long, val delta: Long, val label: String, val fee: Long = 0, val hash: String? = null)
    val events = s.invoices.filter { it.state == 1 && it.paid > 0 }
        .map { E(it.settled, it.paid, lnLabel(it), if (it.sats in 1 until it.paid) it.paid - it.sats else 0) } +
        s.payments.filter { it.status == 2 }.map { E(it.timeSec, -(it.sats + it.fee), "payment", it.fee, it.hash) }
    var running = s.balances?.channels ?: 0L
    return events.sortedByDescending { it.time }.map { e -> LnEntry(e.time, e.delta, e.label, running, e.fee, e.hash).also { running -= e.delta } }
}

@Composable
private fun Movements(model: WalletModel, moves: List<LnEntry>, title: String, hide: (String) -> String) {
    if (moves.isEmpty()) return
    // 1.8.10 (as Android): chips from this phone's own records (Kiloswap swaps, the wallets' addresses); no lookups.
    val tagSources = remember(moves.size) { model.movementSources() }
    val swapTo = remember(moves.size) {
        runCatching {
            model.kiloswap.swaps.value.mapNotNull { sw ->
                com.kilombino.kilowallet.core.wallet.MovementTags.scriptHashOf(sw.toAddress)?.let { with(com.kilombino.kilowallet.core.crypto.Hashes) { sw.paymentHash.toHex() } to it }
            }.toMap()
        }.getOrDefault(emptyMap())
    }
    Panel(accent = LnGold) {
        SectionLabel(title, LnGold)
        moves.take(20).forEach { m ->
            // The same card as the HOT wallet's movements: arrow, amount (what was paid; the routing fee apart), chips.
            MovementCard(m.delta > 0, LnGold,
                (if (m.delta > 0) "+" else "−") + hide(formatSats(kotlin.math.abs(m.delta) - m.fee)) + " sats" +
                    (if (m.fee > 0) " · fee " + hide(formatSats(m.fee)) else ""),
                if (m.delta > 0) Good else TextMain,
                listOf(m.label to TextSoft, (dayTime(m.time) + " · left " + hide(formatSats(m.left))) to TextFaint),
                com.kilombino.kilowallet.core.wallet.MovementTags.lightningPayment(m.hash, tagSources, swapTo))
        }
    }
}

/** "31 Oct 23:15", in UTC (no time zone database in the shared code). */
private fun dayTime(sec: Long): String {
    val days = sec / 86_400; val m = (sec % 86_400) / 60
    // Civil date from days since 1970-01-01 (Howard Hinnant's algorithm).
    val z = days + 719_468; val era = (if (z >= 0) z else z - 146_096) / 146_097
    val doe = z - era * 146_097; val yoe = (doe - doe / 1460 + doe / 36_524 - doe / 146_096) / 365
    val doy = doe - (365 * yoe + yoe / 4 - yoe / 100); val mp = (5 * doy + 2) / 153
    val d = doy - (153 * mp + 2) / 5 + 1; val month = if (mp < 10) mp + 3 else mp - 9
    val names = listOf("Jan", "Feb", "Mar", "Apr", "May", "Jun", "Jul", "Aug", "Sep", "Oct", "Nov", "Dec")
    return "$d ${names[(month - 1).toInt()]} ${m / 60}:${(m % 60).toString().padStart(2, '0')}"
}

@Composable
private fun InboundPanel(ln: LightningModel, s: LightningModel.Status.Running) {
    val scope = rememberCoroutineScope()
    var open by remember { mutableStateOf(false) }
    var info by remember { mutableStateOf<Inbound.Info?>(null) }
    var millions by remember { mutableStateOf(1) }
    var quote by remember { mutableStateOf<Inbound.Quote?>(null) }
    var status by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var err by remember { mutableStateOf<String?>(null) }
    var orderId by remember { mutableStateOf<String?>(null) }
    // An order the service stopped for the operator to check (needs_operator): its id and reason.
    var review by remember { mutableStateOf<Pair<String, String?>?>(null) }
    val canPay = s.channels.any { it.active && it.local > 0 }
    LaunchedEffect(orderId) {
        val id = orderId ?: return@LaunchedEffect
        while (true) {
            delay(4_000)
            val o = runCatching { withContext(ioDispatcher) { Inbound.order(id) } }.getOrNull() ?: continue
            when (Inbound.phase(o.status)) {
                Inbound.Phase.OPENED -> { status = "✅ Channel on its way: usable once it confirms."; ln.refresh(); orderId = null; break }
                Inbound.Phase.FAILED -> { status = null; err = "Not opened: " + (o.reason ?: "unknown") + ". The fee comes back by itself."; orderId = null; break }
                Inbound.Phase.EXPIRED -> { status = null; err = "The request expired without being paid."; orderId = null; break }
                // Stopped for a check by hand: not in progress any more, nothing for the app to wait for.
                Inbound.Phase.OPERATOR -> { status = null; review = id to o.reason; orderId = null; break }
                Inbound.Phase.IN_PROGRESS -> {}
            }
        }
    }
    Panel(accent = LnGold) {
        Row(Modifier.fillMaxWidth().clickable { open = !open }, verticalAlignment = Alignment.CenterVertically) {
            Text("Need to receive more? Inbound channel from Kilombino's node", style = MaterialTheme.typography.bodySmall,
                color = TextSoft, modifier = Modifier.weight(1f))
            Text(if (open) "▲" else "▼", color = TextFaint)
        }
        if (!open) return@Panel
        LaunchedEffect(Unit) {
            info = runCatching { withContext(ioDispatcher) { Inbound.info() } }.onFailure { err = "The service does not answer: " + it.message }.getOrNull()
        }
        Explain("You can only receive up to what the other side holds in your channels. Kilombino's node can open a private channel towards yours, with the sats on its side, so you can receive that much. It is not a deposit: those sats are not yours until someone pays you.")
        val i = info
        if (i == null) { if (err == null) Text("Asking the service…", style = MaterialTheme.typography.bodySmall, color = TextFaint) }
        else {
            val maxM = (minOf(i.maxSats, i.availableSats) / 1_000_000).toInt()
            Text("Fee: " + formatSats(i.feePerMillion) + " sats per million · kept open at least ${i.minDays} days, longer while it is used · private",
                style = MaterialTheme.typography.bodySmall, color = TextSoft)
            if (maxM < 1) Text("No liquidity free right now: try again later.", style = MaterialTheme.typography.bodySmall, color = Warn)
            else {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    TextButton(enabled = millions > 1, onClick = { millions-- }) { Text("−", color = LnGold) }
                    Text("$millions million sats", style = MaterialTheme.typography.titleMedium, color = TextMain)
                    TextButton(enabled = millions < maxM, onClick = { millions++ }) { Text("+", color = LnGold) }
                }
                Text("Fee " + formatSats(i.feePerMillion * millions) + " sats · up to $maxM million now", style = MaterialTheme.typography.labelSmall, color = TextFaint)
                if (!canPay) Text("The fee is paid over Lightning: you need an active channel with some sats on your side first.",
                    style = MaterialTheme.typography.bodySmall, color = Warn)
                PrimaryButton(if (busy) "ASKING…" else "ASK FOR $millions MILLION", Modifier.fillMaxWidth(), color = LnGold,
                    enabled = !busy && orderId == null && canPay) {
                    busy = true; err = null; status = null; review = null
                    scope.launch {
                        runCatching {
                            withContext(ioDispatcher) {
                                if (!ln.connectKilombino()) throw IllegalStateException("Cannot reach Kilombino's node: " + (ln.linkError ?: "no answer"))
                                Inbound.quote(s.info.pubkey, millions * 1_000_000L)
                            }
                        }.onSuccess { quote = it }.onFailure { err = it.message }
                        busy = false
                    }
                }
            }
        }
        status?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = Good) }
        review?.let { (id, reason) ->
            Text("⏸ Being reviewed by the operator", style = MaterialTheme.typography.bodyMedium, color = Warn)
            Text("Something unusual stopped this request and Kilombino checks it by hand. Your fee is held, not lost: " +
                "it either becomes the channel or comes back. Nothing to do here; if you write to Kilombino, give this " +
                "request's number: $id.", style = MaterialTheme.typography.bodySmall, color = TextSoft)
            reason?.let { Text("The service says: $it", style = MaterialTheme.typography.bodySmall, color = TextFaint) }
        }
        err?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = Bad) }
    }
    quote?.let { q ->
        KwAlertDialog(onDismissRequest = { quote = null },
            title = { Text("Pay ${formatSats(q.fee)} sats for an inbound channel of ${formatSats(q.sats)}?", style = MaterialTheme.typography.titleMedium) },
            text = {
                Text("Kilombino's node opens a private channel of ${formatSats(q.sats)} sats towards yours, kept open at least ${info?.minDays ?: 90} days. " +
                    "The fee is held, not taken, until the channel's transaction is out; if it cannot be opened, it comes back by itself. " +
                    "This offer lasts 10 minutes.", style = MaterialTheme.typography.bodySmall)
            },
            confirmButton = {
                TextButton(onClick = {
                    quote = null; orderId = q.id; status = "Paying the fee and waiting for the channel…"
                    com.kilombino.kilowallet.core.wallet.SpendGuard.launch(scope, "ln-inbound") {
                        runCatching {
                            withContext(ioDispatcher) {
                                Inbound.mismatch(q, millions * 1_000_000L, info?.feePerMillion ?: -1)?.let { throw IllegalStateException(it) }
                                Lnd.pay(q.invoice, ln.feeLimit(q.fee), 120)
                            }
                        }.onFailure { e -> if (orderId != null) { err = "The fee was not paid: " + (e.message ?: "failed"); status = null } }
                    }
                }) { Text("PAY AND OPEN", color = LnGold) }
            },
            dismissButton = { TextButton(onClick = { quote = null }) { Text("CANCEL", color = TextSoft) } },
            containerColor = PanelBg, titleContentColor = TextMain, textContentColor = TextSoft)
    }
}

/**
 * One channel's liquidity: what this side can send (gold), the two reserves nobody can pay out
 * (faint, each on its own side) and what it can receive (green). Offline channels draw greyed.
 */
@Composable
internal fun LiquidityBar(c: Lnd.Channel) {
    // Offline, the bar still shows how the channel stands (greyed): what it could send and receive once back.
    val live = if (c.active) c else c.copy(active = true)
    val send = live.sendable.coerceAtLeast(0); val recv = live.receivable.coerceAtLeast(0)
    val mine = (c.local - send).coerceAtLeast(0)
    val theirs = (c.remote - recv).coerceAtLeast(0)
    val parts = listOf(send to LnGold, mine to TextFaint.copy(alpha = 0.45f), theirs to TextFaint.copy(alpha = 0.3f), recv to Good)
        .filter { it.first > 0 }
    val dim = if (c.active) 1f else 0.4f
    Row(Modifier.fillMaxWidth().padding(vertical = 3.dp).height(8.dp).clip(RoundedCornerShape(4.dp))
        .background(TextFaint.copy(alpha = 0.15f))) {
        parts.forEach { (v, col) -> Box(Modifier.weight(v.toFloat()).fillMaxHeight().background(col.copy(alpha = col.alpha * dim))) }
    }
}

/** Over every channel: how much can come in (and the most in one payment) and how much can go out. */
@Composable
private fun LiquidityTotals(channels: List<Lnd.Channel>, hide: (String) -> String) {
    val t = Liquidity.totals(channels)
    Text("Can send ${hide(formatSats(t.canSend))} · can receive ${hide(formatSats(t.canReceive))} sats",
        style = MaterialTheme.typography.bodySmall, color = TextMain)
    Text("Max per payment: send ${hide(formatSats(t.maxSendPerPayment))} · receive ${hide(formatSats(t.maxReceivePerPayment))}",
        style = MaterialTheme.typography.labelSmall, color = TextFaint)
}
