package com.kilombino.kilowallet.app.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.kilombino.kilowallet.app.AppPlatform
import com.kilombino.kilowallet.app.LightningModel
import com.kilombino.kilowallet.app.RobloPlatform
import com.kilombino.kilowallet.app.SendPhase
import com.kilombino.kilowallet.app.UiState
import com.kilombino.kilowallet.app.WalletKind
import com.kilombino.kilowallet.app.WalletModel
import com.kilombino.kilowallet.app.i18n.Text
import com.kilombino.kilowallet.core.ln.Lnd
import com.kilombino.kilowallet.core.platform.ioDispatcher
import com.kilombino.kilowallet.core.roblo.RobloWallet
import com.kilombino.kilowallet.core.wallet.formatSats
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.flow.first

/** Roblosats' colour for the tab (the ROBLO segment of the switch), as Android's. */
val RobloAccent = Color(0xFF8E7CF0)

/**
 * 🤖 ROBLO: the Roblosats client (robots, offers, orders, chat, disputes) inside Kilowallet, under
 * the same bar as the wallets (Android's `roblo/RobloScreen.kt`). The page is the platform's web
 * view, kept while the app runs; Roblosats has its own settings inside it.
 */
@Composable
fun RobloScreen(model: WalletModel, state: UiState, platform: AppPlatform, roblo: RobloPlatform) {
    DisposableEffect(Unit) {
        roblo.features = robloFeatures(model)
        roblo.onScreen()
        onDispose { roblo.offScreen() }
    }
    // What the page asked of the wallet: its own sheet (pay, receive, Lightning).
    RobloWalletSheets(model, state, platform, roblo)
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.weight(1f)) {
                WalletSwitch(state, roblo = true, onRoblo = {}, onWallet = { k -> model.closeRoblo(if (state.hotZpub != null && state.watchKey != null) k else null) },
                    onJam = { model.closeRoblo(); model.openJam() }) {}
            }
            Spacer(Modifier.width(4.dp))
            Logo(34)
        }
        // 1.8.11 (Kilombino TG 20308): until the client has drawn, a loading screen, not a dark empty page.
        Box(Modifier.fillMaxSize()) {
            roblo.Page(Modifier.fillMaxSize())
            if (!roblo.ready.value) RobloLoading()
        }
    }
}

/**
 * 1.8.11 (Android's RobloLoading): what ROBLO shows while the client loads (a cold start from a
 * notice takes seconds): the logo, a spinner and "Opening Roblosats…", on the page's own
 * background. Also shown while the unlock prompt of a Roblosats notice is up.
 */
@Composable
fun RobloLoading() {
    Box(Modifier.fillMaxSize().background(Color(0xFF0B0B10)), contentAlignment = Alignment.Center) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Logo(64)
            Spacer(Modifier.size(20.dp))
            androidx.compose.material3.CircularProgressIndicator(color = RobloAccent)
            Spacer(Modifier.size(16.dp))
            Text("Opening Roblosats…", color = Color(0xFFCCCCCC))
        }
    }
}

/** The wallet functions offered to the page: Lightning ones only where this phone has the engine. */
fun robloFeatures(model: WalletModel): List<String> = buildList {
    add("walletPay"); add("walletAddress")
    if (model.lightning.available || model.isDemo) { add("walletPayInvoice"); add("walletInvoice") }
}

private val sheetScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

/** The sheet for whatever the client asked of the wallet ([RobloWallet.request]). */
@Composable
fun RobloWalletSheets(model: WalletModel, state: UiState, platform: AppPlatform, roblo: RobloPlatform) {
    val req by RobloWallet.request.collectAsState()
    when (val r = req) {
        is RobloWallet.Request.Pay -> PaySheet(r, model, state)
        is RobloWallet.Request.Address -> AddressSheet(r, model, state)
        is RobloWallet.Request.PayInvoice -> LnPaySheet(r, model, platform, roblo)
        is RobloWallet.Request.Invoice -> LnInvoiceSheet(r, model)
        null -> {}
    }
}

@Composable
private fun Sheet(title: String, onDismiss: () -> Unit, content: @Composable () -> Unit, buttons: @Composable () -> Unit) {
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(dismissOnClickOutside = false, usePlatformDefaultWidth = false)) {
        Surface(color = PanelBg, shape = RoundedCornerShape(16.dp), modifier = Modifier.fillMaxWidth(0.94f)) {
            Column(Modifier.verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(title, style = MaterialTheme.typography.titleMedium, color = TextMain)
                content()
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End), verticalAlignment = Alignment.CenterVertically) { buttons() }
            }
        }
    }
}

private fun orderText(ref: String) = RobloWallet.orderText(ref)

/**
 * On-chain payment from the hot wallet: the coordinator's address and amount fixed, the fee as in
 * SEND, the review checked against them, signed with Face ID; the txid goes back.
 */
@Composable
private fun PaySheet(r: RobloWallet.Request.Pay, model: WalletModel, state: UiState) {
    var fee by remember(r) { mutableStateOf(((maxOf(r.feeHint, 1.0) * 10).toLong() / 10.0).toString()) }
    var error by remember(r) { mutableStateOf<String?>(null) }
    LaunchedEffect(r) { if (state.send !is SendPhase.Signing) model.editSend() }
    fun close(ok: Boolean, value: String) { RobloWallet.finish(r, ok, value); model.editSend() }
    val phase = state.send
    LaunchedEffect(phase) { if (phase is SendPhase.Sent) close(true, phase.txid) }
    Sheet("Pay from Kilowallet · " + orderText(r.orderRef), onDismiss = { if (phase !is SendPhase.Signing) close(false, "cancelled") }, content = {
        Text("To (the coordinator's address, fixed)", style = MaterialTheme.typography.bodySmall, color = TextFaint)
        Text(chunked(r.address), fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall, color = TextMain)
        Text("Amount: ${formatSats(r.sats)} sats (fixed)", style = MaterialTheme.typography.bodyMedium, color = TextMain)
        if (state.kind != WalletKind.HOT) {
            Text("It is paid from your hot wallet: switch to 🔥 HOT first.", style = MaterialTheme.typography.bodySmall, color = TextSoft)
            return@Sheet
        }
        when (phase) {
            is SendPhase.Review -> {
                val d = phase.draft
                if (!robloDraftMatches(r, d)) Text("The prepared payment does not match the order: nothing will be signed.", color = Bad, style = MaterialTheme.typography.bodySmall)
                Text("Fee: ${formatSats(d.fee)} sats · coins: ${d.inputs.size}" + (if (d.change > 0) " · change ${formatSats(d.change)} sats back to you" else ""),
                    style = MaterialTheme.typography.bodySmall, color = TextSoft)
            }
            SendPhase.Preparing -> Text("Preparing…", color = TextSoft, style = MaterialTheme.typography.bodySmall)
            SendPhase.Signing -> Text("Signing and sending…", color = TextSoft, style = MaterialTheme.typography.bodySmall)
            is SendPhase.Failed -> Text(phase.message, color = Bad, style = MaterialTheme.typography.bodySmall)
            else -> Field(fee, { fee = it.filter { c -> c.isDigit() || c == '.' } }, "fee rate, sat/vB",
                keyboard = androidx.compose.ui.text.input.KeyboardType.Decimal)
        }
        error?.let { Text(it, color = Bad, style = MaterialTheme.typography.bodySmall) }
    }, buttons = {
        if (phase !is SendPhase.Signing) LinkText("CANCEL", color = TextSoft) { close(false, "cancelled") }
        if (state.kind != WalletKind.HOT) return@Sheet
        when (phase) {
            is SendPhase.Review -> if (robloDraftMatches(r, phase.draft)) LinkText("CONFIRM & SIGN", color = RobloAccent) { model.confirmSend() }
            SendPhase.Preparing, SendPhase.Signing, is SendPhase.Sent -> {}
            else -> LinkText("REVIEW", color = RobloAccent) {
                error = null
                val rate = fee.toDoubleOrNull()?.takeIf { it >= 0.1 }
                if (rate == null) error = "Enter a fee rate." else model.prepareSend(r.address, r.sats, rate, sendAll = false)
            }
        }
    })
}

/** The draft pays exactly the order: its address, its amount, one recipient (and change back). */
internal fun robloDraftMatches(r: RobloWallet.Request.Pay, d: com.kilombino.kilowallet.core.wallet.SendDraft): Boolean =
    d.replaces == null && !d.cancels && d.cpfpParent == null &&
        RobloWallet.draftMatches(r, d.to, d.amount, d.outputs.size - 1 - (if (d.change > 0) 1 else 0))

/**
 * Receiving: one of the wallet's unused addresses, picked here and accepted in a dialog that shows
 * its derivation path, before it goes to the order.
 */
@Composable
private fun AddressSheet(r: RobloWallet.Request.Address, model: WalletModel, state: UiState) {
    val walletKey = listOf(state.zpub, state.rows.count { it.chainIndex == 0 && it.isUsed })
    val choices = remember(walletKey) {
        val next = model.nextReceiveIndex()
        model.unusedReceiveIndexes().filter { it >= next }.take(5).mapNotNull { model.receiveAddress(it) }
    }
    var chosen by remember(r) { mutableStateOf<Pair<String, String>?>(null) }
    val purpose = when (r.purpose) { "payout" -> "where you receive the sats"; "refund" -> "your bond and refunds back"; else -> "your bond back" }
    Sheet("Use a Kilowallet address · " + orderText(r.orderRef), onDismiss = { RobloWallet.finish(r, false, "cancelled") }, content = {
        Text(purpose, style = MaterialTheme.typography.bodySmall, color = TextSoft)
        val c = chosen
        if (c == null) {
            if (choices.isEmpty()) Text("No address yet: let the wallet finish its scan.", style = MaterialTheme.typography.bodySmall, color = Warn)
            choices.forEach { (a, path) ->
                Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(PanelSoft)
                    .padding(10.dp)) {
                    LinkText(shortAddress(a), color = TextMain) { chosen = a to path }
                    Text(path, style = MaterialTheme.typography.labelSmall, color = TextFaint)
                }
            }
        } else {
            Text("Use this address for Roblosats?", style = MaterialTheme.typography.titleSmall, color = TextMain)
            Text(chunked(c.first), fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall, color = TextMain)
            Text("Derivation: ${c.second} · " + (if (state.kind == WalletKind.HOT) "hot wallet" else "watch-only wallet"),
                style = MaterialTheme.typography.bodySmall, color = TextSoft)
        }
    }, buttons = {
        val c = chosen
        if (c == null) LinkText("CANCEL", color = TextSoft) { RobloWallet.finish(r, false, "cancelled") }
        else {
            LinkText("BACK", color = TextSoft) { chosen = null }
            LinkText("ACCEPT", color = RobloAccent) { RobloWallet.finish(r, true, c.first) }
        }
    })
}

/**
 * The node up for a sheet that needs it (Android's RobloLn.awaitReady): started if Lightning is on
 * but the node is not running yet, then waited for. Null when it is ready, else why not.
 */
internal suspend fun robloLnReady(model: WalletModel, timeoutMs: Long = 180_000): String? {
    val ln = model.lightning
    if (!ln.available) return "This Kilowallet has no Lightning node."
    if (!ln.enabled()) return "Lightning is off in this Kilowallet (turn it on in the LIGHTNING tab)."
    if (ln.status.value !is LightningModel.Status.Running) ln.resume()
    // The status moves on only when the node is read again (the LIGHTNING tab does it while shown;
    // ROBLO may be open without it): read every 2 s while waiting (Android's awaitReady).
    val st = withTimeoutOrNull(timeoutMs) {
        var s = ln.status.value
        while (s !is LightningModel.Status.Running && s !is LightningModel.Status.Failed) {
            runCatching { ln.refresh() }
            delay(2_000)
            s = ln.status.value
        }
        s
    }
    return when (st) {
        is LightningModel.Status.Running -> null
        is LightningModel.Status.Failed -> st.message
        else -> "Your Lightning node did not start in time."
    }
}

/**
 * Locking a hold invoice (the bond, or the seller's trade escrow) with Kilowallet's Lightning
 * node, or by hand from another Lightning wallet: its QR, COPY and OPEN IN A WALLET. Paid
 * elsewhere, the page sees it locked by itself (the coordinator says so); this sheet just closes.
 */
@Composable
private fun LnPaySheet(r: RobloWallet.Request.PayInvoice, model: WalletModel, platform: AppPlatform, roblo: RobloPlatform) {
    val clipboard = LocalClipboardManager.current
    var info by remember(r) { mutableStateOf<Lnd.PayReq?>(null) }
    var error by remember(r) { mutableStateOf<String?>(null) }
    var starting by remember(r) { mutableStateOf(!model.isDemo) }
    var busy by remember(r) { mutableStateOf(false) }
    var byHand by remember(r) { mutableStateOf(!model.isDemo && !model.lightning.available) }
    var copied by remember(r) { mutableStateOf(false) }
    // Already being paid from here, not locked yet: no second payment, no paying by hand either.
    var pending by remember(r) { mutableStateOf<String?>(null) }
    LaunchedEffect(r) {
        if (model.isDemo) {
            // Screenshots: a made-up escrow of 120,000 sats (nothing is decoded or paid).
            info = Lnd.PayReq("02" + "cd".repeat(32), "aa".repeat(32), 120_000, "Roblosats escrow", 86_400, 1_791_978_000L, cltv = 144)
            byHand = model.demoName == "roblo-escrow-hand"
            return@LaunchedEffect
        }
        error = robloLnReady(model); starting = false
        if (error == null) runCatching { withContext(ioDispatcher) { Lnd.decode(r.bolt11) } }.onSuccess { info = it }.onFailure { error = it.message }
        if (error != null) byHand = true
    }
    Sheet("Lock with Lightning · " + orderText(r.orderRef), onDismiss = { if (!busy) RobloWallet.finish(r, false, "cancelled") }, content = {
        info?.let {
            Text("${formatSats(it.sats)} sats from your Lightning channels", style = MaterialTheme.typography.bodyMedium, color = TextMain)
            Text("A hold invoice: it stays locked in your channel until the trade ends, and is charged only if you lose the bond " +
                "(or, for the seller, when the trade completes). Keep Kilowallet able to run while it is locked " +
                "(up to ${it.cltv} blocks).", style = MaterialTheme.typography.bodySmall, color = TextSoft)
        }
        if (starting) Text("Starting your Lightning node…", color = TextSoft, style = MaterialTheme.typography.bodySmall)
        if (busy && pending == null) Text("Sending the payment…", color = TextSoft, style = MaterialTheme.typography.bodySmall)
        pending?.let { Text(it, color = Warn, style = MaterialTheme.typography.bodySmall) }
        error?.let { Text(it, color = Bad, style = MaterialTheme.typography.bodySmall) }
        // By hand, from any other Lightning wallet: the bond and the escrow alike.
        if (byHand) {
            Text("Pay it from another Lightning wallet", style = MaterialTheme.typography.titleSmall, color = TextMain)
            Text("Scan this hold invoice with the other wallet, or copy it there. Roblosats sees it locked by itself; " +
                "you can close this window once the other wallet shows the payment as pending.",
                style = MaterialTheme.typography.bodySmall, color = TextSoft)
            val qr = remember(r) { platform.qrImage("lightning:" + r.bolt11.uppercase()) }
            qr?.let {
                Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                    Image(it, contentDescription = null, modifier = Modifier.size(220.dp).clip(RoundedCornerShape(8.dp)).background(Color.White).padding(8.dp))
                }
            }
            Text(shortAddress(r.bolt11), fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall, color = TextFaint)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                SecondaryButton(if (copied) "COPIED" else "COPY", Modifier.weight(1f), color = RobloAccent) {
                    clipboard.setText(AnnotatedString(r.bolt11)); copied = true
                }
                SecondaryButton("OPEN IN A WALLET", Modifier.weight(1f), color = RobloAccent) { roblo.openExternal("lightning:" + r.bolt11) }
            }
        } else if (!busy && pending == null) {
            LinkText("Pay it from another Lightning wallet instead", color = RobloAccent) { byHand = true }
        }
    }, buttons = {
        if (!busy || pending != null) LinkText(if (byHand || pending != null) "CLOSE" else "CANCEL", color = TextSoft) { RobloWallet.finish(r, false, "cancelled") }
        if (info != null && error == null && !busy && !byHand) LinkText("LOCK", color = RobloAccent) {
            platform.seeds.load("Lock · " + orderText(r.orderRef)) { secret, e ->
                if (secret == null) { error = e ?: "Not unlocked."; return@load }
                busy = true
                val ln = model.robloLn
                if (ln == null) { busy = false; error = "This Kilowallet has no Lightning node."; return@load }
                ln.pay(r.bolt11, r.orderRef,
                    // Only for the request still on screen: a sheet closed meanwhile has had its answer.
                    onLocked = { sheetScope.launch { if (RobloWallet.request.value === r) RobloWallet.finish(r, true, "locked") } },
                    onFailed = { why -> sheetScope.launch { if (RobloWallet.request.value === r) { busy = false; pending = null; error = why; byHand = true } } },
                    onPending = { why -> sheetScope.launch { if (RobloWallet.request.value === r) pending = why } })
            }
        }
    })
}

/** The Lightning payout: an invoice from the node, for exactly what the coordinator will pay. */
@Composable
private fun LnInvoiceSheet(r: RobloWallet.Request.Invoice, model: WalletModel) {
    var error by remember(r) { mutableStateOf<String?>(null) }
    var starting by remember(r) { mutableStateOf(true) }
    LaunchedEffect(r) { error = robloLnReady(model); starting = false }
    Sheet("Invoice from your Lightning node", onDismiss = { RobloWallet.finish(r, false, "cancelled") }, content = {
        Text("${formatSats(r.sats)} sats · ${r.memo}", style = MaterialTheme.typography.bodyMedium, color = TextMain)
        Text("Your channels need room to receive it (inbound liquidity).", style = MaterialTheme.typography.bodySmall, color = TextSoft)
        if (starting) Text("Starting your Lightning node…", color = TextSoft, style = MaterialTheme.typography.bodySmall)
        error?.let { Text(it, color = Bad, style = MaterialTheme.typography.bodySmall) }
    }, buttons = {
        LinkText("CANCEL", color = TextSoft) { RobloWallet.finish(r, false, "cancelled") }
        if (error == null && !starting) LinkText("CREATE", color = Good) {
            sheetScope.launch {
                runCatching { withContext(ioDispatcher) { Lnd.addInvoice(r.sats, r.memo) } }
                    .onSuccess { RobloWallet.finish(r, true, it) }.onFailure { error = it.message ?: "No invoice" }
            }
        }
    })
}
