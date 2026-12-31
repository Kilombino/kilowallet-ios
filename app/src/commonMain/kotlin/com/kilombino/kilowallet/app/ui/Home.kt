package com.kilombino.kilowallet.app.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import com.kilombino.kilowallet.app.i18n.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.collectAsState
import com.kilombino.kilowallet.core.kilojoin.NostrEvent
import com.kilombino.kilowallet.core.wallet.Scanner
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kilombino.kilowallet.app.AppPlatform
import com.kilombino.kilowallet.app.ScanPhase
import com.kilombino.kilowallet.app.Screen
import com.kilombino.kilowallet.app.Tab
import com.kilombino.kilowallet.app.UiState
import com.kilombino.kilowallet.app.WalletKind
import com.kilombino.kilowallet.app.WalletModel
import com.kilombino.kilowallet.core.market.paymentRequest
import com.kilombino.kilowallet.core.chain.Chain
import com.kilombino.kilowallet.core.market.Fiat
import com.kilombino.kilowallet.core.wallet.TxConf
import com.kilombino.kilowallet.core.wallet.movementAmount
import com.kilombino.kilowallet.core.wallet.formatBtc
import com.kilombino.kilowallet.core.wallet.BalanceUnit
import com.kilombino.kilowallet.core.wallet.formatSats
import kotlinx.coroutines.delay

@Composable
fun HomeScreen(model: WalletModel, state: UiState, platform: AppPlatform) {
    // While the wallet is on screen it refreshes on the interval chosen in settings (Android: 30 s / 1 / 5 min / by hand).
    LaunchedEffect(state.zpub, state.refreshSeconds) {
        if (state.refreshSeconds <= 0) return@LaunchedEffect
        while (true) { model.scheduleRefresh(); delay(state.refreshSeconds * 1000L); model.refresh() }
    }
    if (state.locked) { LockedScreen(model, platform); return }
    if (state.roblo) platform.roblo?.let { RobloScreen(model, state, platform, it); return }
    if (state.jam) { JamScreen(model, state, platform); return }
    val hot = state.kind == WalletKind.HOT
    // A watch-only wallet stays that: no Lightning, no Kilojoin, no Ark (it cannot sign), as on Android.
    val tab = if (hot && !state.simple) state.tab else Tab.BTC

    Column(Modifier.fillMaxSize()) {
        Column(Modifier.padding(start = 16.dp, end = 16.dp, top = 12.dp), verticalArrangement = Arrangement.spacedBy(Gap)) {
            WalletHeader(model, state, platform)
        }
        Box(Modifier.weight(1f)) {
            when {
                state.simple -> SimpleHome(model, state)
                tab == Tab.LIGHTNING -> TabColumn { LightningTab(model, state, platform) }
                tab == Tab.POOLS -> PoolsScreen(model, state, platform, embedded = true)
                tab == Tab.ARK -> TabColumn { ArkTab(model, state, platform) }
                else -> BtcTab(model, state)
            }
        }
        // The sections at the bottom of the screen (1.7.7).
        if (!state.simple) MainTabs(tab, hot, onSettings = { model.go(Screen.Settings) }) { model.selectTab(it) }
    }
}

/** The BTC tab, as Android 1.4.4 lays it out: scan, balance, RECEIVE / SEND, movements, how coins are found. */
@Composable
private fun BtcTab(model: WalletModel, state: UiState) {
    var detail by remember { mutableStateOf<TxConf?>(null) }
    val hot = state.kind == WalletKind.HOT
    TabColumn {
        ScanStatus(model, state)
        BalanceCard(model, state)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            SecondaryButton("RECEIVE", Modifier.weight(1f)) { model.go(Screen.Receive) }
            // Watch-only sends are signed elsewhere (a PSBT); legacy (1…) wallets only watch.
            if (hot || state.scriptType != com.kilombino.kilowallet.core.crypto.ScriptType.P2PKH)
                PrimaryButton("SEND", Modifier.weight(1f), enabled = state.scan is ScanPhase.Done && state.total > 0) { model.go(Screen.Send) }
        }
        if (!hot) Explain("Watch-only: this wallet has no keys. A send is signed elsewhere (SeedSigner, Sparrow…) from a PSBT.")
        // A JoinBlaket payment going (or just ended): where it is, and the way back to its screen.
        if (hot) JoinBlaketBanner(model)

        // ACTIVITY · COINS · MINED · ADDRESSES (Android 1.7.5), ACTIVITY being the movements as before.
        if (state.txs.isNotEmpty() || state.scan is ScanPhase.Done) WalletTabsPanel(model, state) {
            if (state.txs.isEmpty()) {
                Explain("No movements yet. Receive to an address from RECEIVE.")
            } else {
                Explain("tap a movement for its details")
                val im by model.immature.collectAsState()
                // 1.8.9: where each movement went or came from, from what this phone already knows (MovementTags).
                val self = state.kind?.name
                val tagSources = remember(state.txs, state.kind) { model.movementSources() }
                state.txs.take(200).forEach { tx ->
                    MovementRow(tx, state.hidden, immature = im?.let { i -> i.coins.firstOrNull { it.coin.txid == tx.txid }?.let { immatureLine(i, it) } },
                        tags = self?.let { com.kilombino.kilowallet.core.wallet.MovementTags.classify(tx, it, tagSources) } ?: emptyList(),
                        canReplace = hot && tx.pending && (tx.amount ?: 0) < 0,
                        canCpfp = hot && tx.pending && (tx.amount ?: 0) > 0,
                        onCpfp = { model.go(Screen.Cpfp(tx.txid)) },
                        onReplace = { cancel -> model.go(Screen.Replace(tx.txid, cancel)) }) { detail = tx }
                }
            }
        }
        Panel {
            SectionLabel("How your coins are found")
            Explain("Your xpub does not store a list of addresses: it generates them. The app derives " +
                "m/0/0, m/0/1, m/0/2… and asks the server about each. When it finds " +
                "${state.gapLimit} empty in a row, it assumes there are no more and stops. That is " +
                "the «gap limit», and it is what the ring above draws while it scans.")
        }
    }
    // Always the current state of that movement, not the copy taken when it was tapped: it may
    // confirm (or be replaced) while the dialog is open.
    detail?.let { tapped -> state.txs.firstOrNull { it.txid == tapped.txid } ?: tapped }?.let { tx ->
        // Only a send of ours can be replaced: a payment to us isn't ours to take back.
        val replace: ((Boolean) -> Unit)? = if (hot && tx.pending && (tx.amount ?: 0) < 0)
            ({ cancel -> detail = null; model.go(Screen.Replace(tx.txid, cancel)) }) else null
        // A payment to us that is stuck can be pulled along by spending our part of it (CPFP).
        val cpfp: (() -> Unit)? = if (hot && tx.pending && (tx.amount ?: 0) > 0) ({ detail = null; model.go(Screen.Cpfp(tx.txid)) }) else null
        MovementDialog(tx, replace, cpfp) { detail = null }
    }
}

/** How the look is going, right under the tabs and above the balance it explains (Android `ScanStatus`). */
@Composable
private fun ScanStatus(model: WalletModel, state: UiState) {
    Panel {
        when (val s = state.scan) {
            ScanPhase.Idle -> Row(verticalAlignment = Alignment.CenterVertically) {
                PulseDot(Purple); Spacer(Modifier.width(10.dp))
                Column {
                    Text("connecting to ${state.endpoint}", style = MaterialTheme.typography.bodyMedium, color = Purple)
                    Explain("The first connection can take a little while.")
                }
            }
            is ScanPhase.Scanning -> Row(verticalAlignment = Alignment.CenterVertically) {
                GapRing(s.gap, s.gapLimit, Purple)
                Spacer(Modifier.width(14.dp))
                Column(Modifier.weight(1f)) {
                    Text(if (s.path.isEmpty()) "connecting to ${state.endpoint}" else s.path,
                        style = MaterialTheme.typography.bodyMedium, color = Purple)
                    Text(if (s.chainIndex == 0) "receive chain" else "change chain", style = MaterialTheme.typography.bodySmall, color = TextFaint)
                    Text("${s.gap}/${s.gapLimit} empty in a row", style = MaterialTheme.typography.bodySmall, color = TextSoft)
                }
            }
            ScanPhase.Done -> Column {
                // A look that got no answer leaves the figures as they were: said, not a green complete over them.
                val off = state.unreachable != null
                Row(verticalAlignment = Alignment.CenterVertically) {
                    PulseDot(if (off) Warn else Good); Spacer(Modifier.width(10.dp))
                    Text(if (off) "last known · not checked yet" else "scan complete", style = MaterialTheme.typography.bodyMedium, color = if (off) Warn else Good)
                }
                if (off && !state.refreshing) { Spacer(Modifier.height(4.dp)); ServerNotAnswering(state, model.useRpc(), model.utcOffsetSeconds(), detail = true) }
                if (state.refreshing) Text("refreshing…", style = MaterialTheme.typography.bodySmall, color = Purple)
                Spacer(Modifier.height(6.dp))
                Text("server: ${state.endpoint}" + (state.serverVersion?.let { " · $it" } ?: ""),
                    style = MaterialTheme.typography.bodySmall, color = TextSoft)
                state.pinned?.let { Text("pinned fingerprint: ${it.take(16)}…", style = MaterialTheme.typography.bodySmall, color = TextFaint) }
            }
            is ScanPhase.Error -> Column {
                Text("could not complete", style = MaterialTheme.typography.bodyMedium, color = Bad)
                Explain(s.message)
                LinkText("retry", color = Purple) { model.scan() }
            }
        }
    }
}

/** The balance in sats (an exact count), in ₿ and in the chosen currency, as Android's `BalanceCard`. */
@Composable
internal fun BalanceCard(model: WalletModel, state: UiState) {
    var now by remember { mutableStateOf(0L) }
    LaunchedEffect(state.nextRefreshAt) { while (true) { now = nowMillis(); delay(1_000) } }
    Panel {
        Row(verticalAlignment = Alignment.CenterVertically) {
            SectionLabel("BTC balance")
            Spacer(Modifier.weight(1f))
            LinkText(if (state.hidden) "👁 show" else "🙈 hide", color = TextSoft) { model.toggleHidden() }
            if (state.scan is ScanPhase.Done) {
                Spacer(Modifier.width(8.dp))
                val left = ((state.nextRefreshAt - now) / 1000).toInt().coerceAtLeast(0)
                Text(if (state.nextRefreshAt <= 0L) "↻ by hand" else if (left >= 60) "↻ ${left / 60}:${(left % 60).toString().padStart(2, '0')}" else "↻ ${left}s",
                    style = MaterialTheme.typography.bodySmall, color = TextFaint)
                Spacer(Modifier.width(8.dp))
                PulseDot(if (state.unreachable != null) Warn else Good, 7)
            }
        }
        // sats (exact, no decimals) or BTC, as the switch under it says (Android 1.7.0).
        if (state.hidden) Text(MASK, style = MaterialTheme.typography.headlineMedium, color = Purple)
        else Row(verticalAlignment = Alignment.Bottom) {
            val (fig, unit) = BalanceUnit.big(state.total, state.balanceBtc)
            Text(fig, fontSize = if (state.balanceBtc) BigNumber * 0.72f else BigNumber, fontWeight = FontWeight.Bold, color = Purple,
                style = MaterialTheme.typography.displayLarge)
            Text(" $unit", style = MaterialTheme.typography.titleLarge, color = Purple.copy(alpha = 0.7f),
                modifier = Modifier.padding(bottom = 8.dp))
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(if (state.hidden) MASK else BalanceUnit.small(state.total, state.balanceBtc), style = MaterialTheme.typography.bodySmall,
                color = TextFaint, modifier = Modifier.weight(1f))
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                Chip("sats", !state.balanceBtc) { model.setBalanceBtc(false) }
                Chip("BTC", state.balanceBtc) { model.setBalanceBtc(true) }
            }
        }
        if (state.fiat != Fiat.OFF) Row(verticalAlignment = Alignment.CenterVertically) {
            Text(if (state.hidden) "≈ $MASK" else "≈ " + (state.perCoin?.let { Fiat.format(it * state.total / 1e8, state.fiat) } ?: Fiat.missing(state.fiat)),
                style = MaterialTheme.typography.titleLarge, color = TextMain, modifier = Modifier.weight(1f))
            FiatChips(model, state)
        }
        if (state.unconfirmed != 0L && !state.hidden) Text("of which ${formatSats(state.unconfirmed)} sats unconfirmed",
            style = MaterialTheme.typography.bodySmall, color = Warn)
        ImmatureBalanceNote(model, state)
        Spacer(Modifier.height(4.dp))
        Text("${state.rows.count { it.isUsed }} used addresses · height ${state.height}", style = MaterialTheme.typography.bodySmall, color = TextSoft)
        Text(state.scriptType.label, style = MaterialTheme.typography.bodySmall, color = TextFaint)
        Text(state.scriptType.explain, style = MaterialTheme.typography.bodySmall, color = TextFaint)
        Explain("BTC: Bitcoin with BLAKE2b proof of work. 164-byte headers.")
    }
}

/** Roughly the day block [height] comes, from the recent pace (Android's `approxDay`). */
internal fun approxDay(im: Scanner.Immature, height: Int): String =
    civilDay(im.eta(height, NostrEvent.nowSeconds()) / 86400).let { (y, m, d) -> "$y-${m.toString().padStart(2, '0')}-${d.toString().padStart(2, '0')}" }

/** A movement's line when it made a mined reward still locked: from which block it can be spent, and about when. */
internal fun immatureLine(im: Scanner.Immature, c: Scanner.ImmatureCoin): String =
    "⛏ mined reward · matures at block ${c.maturesAt} (~${approxDay(im, c.maturesAt)})"

/**
 * Under the balance: how much of it is mined rewards still locked (the balance counts them, SEND
 * can't spend them yet), and until when. Nothing when there are none. Looked up again when the
 * balance or the tip moves (Android 1.4.0 `ImmatureBalanceNote`).
 */
@Composable
private fun ImmatureBalanceNote(model: WalletModel, state: UiState) {
    LaunchedEffect(state.zpub, state.height, state.total, state.rows.size) { model.refreshImmature() }
    val im by model.immature.collectAsState()
    val i = im ?: return
    if (i.coins.isEmpty() || state.hidden) return
    val first = i.coins.first(); val last = i.coins.last()
    Text(if (first.maturesAt == last.maturesAt)
        "of which ${formatSats(i.total)} sats are mined rewards still locked (until block ${last.maturesAt}, ~${approxDay(i, last.maturesAt)})"
        else "of which ${formatSats(i.total)} sats are mined rewards still locked: the next unlocks at block ${first.maturesAt} " +
            "(~${approxDay(i, first.maturesAt)}), the last at block ${last.maturesAt} (~${approxDay(i, last.maturesAt)})",
        style = MaterialTheme.typography.bodySmall, color = Warn)
}

/** USD · EUR · ▾ by the value, as Android's `FiatPicker` (▾ opens the full list in settings). */
@Composable
private fun FiatChips(model: WalletModel, state: UiState) {
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        Chip("USD", state.fiat == "USD") { model.setFiat("USD") }
        Chip("EUR", state.fiat == "EUR") { model.setFiat("EUR") }
        val other = state.fiat != "USD" && state.fiat != "EUR"
        Chip(if (other) "${state.fiat} ▾" else "▾", other) { model.go(Screen.Settings) }
    }
}

/** What street mode shows in place of an amount. */
internal const val MASK = "••••"

/** The main screen's content: scrolls on its own under the fixed header and tabs. */
@Composable
internal fun TabColumn(content: @Composable () -> Unit) {
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(Gap),
    ) { content(); Spacer(Modifier.height(30.dp)) }
}

@Composable
private fun MovementRow(tx: TxConf, hidden: Boolean, immature: String? = null, tags: List<String> = emptyList(), canReplace: Boolean, onReplace: (cancel: Boolean) -> Unit,
                        canCpfp: Boolean = false, onCpfp: () -> Unit = {}, onClick: () -> Unit) {
    // Each movement its own small card, with ↙ in / ↗ out (1.7.7).
    Row(Modifier.itemCard(onClick), verticalAlignment = Alignment.CenterVertically) {
        tx.amount?.let { DirectionBadge(it >= 0, Purple); Spacer(Modifier.width(10.dp)) }
        Column(Modifier.weight(1f)) {
            val a = tx.amount
            // A send: what went to the recipient with the fee apart (the total alone looked as if all of it was sent).
            Text(if (hidden) MASK else movementAmount(tx) { formatSats(it) } ?: "? sats",
                style = MaterialTheme.typography.bodyLarge, color = if (a != null && a > 0) Good else TextMain)
            Text(shortTxid(tx.txid), style = MaterialTheme.typography.bodySmall, color = TextFaint)
            immature?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = Warn) }
            MovementChips(tags, Purple)
        }
        if (canReplace) {
            // Status above, actions below: side by side they squeezed the amount (Android 1.2.5).
            Column(horizontalAlignment = Alignment.End) {
                ConfBadge(tx)
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    LinkText("⚡ speed up", color = Purple) { onReplace(false) }
                    LinkText("✕ cancel", color = Warn) { onReplace(true) }
                }
            }
        } else if (canCpfp) {
            Column(horizontalAlignment = Alignment.End) {
                ConfBadge(tx)
                LinkText("⚡ speed up", color = Purple) { onCpfp() }
            }
        } else ConfBadge(tx)
    }
}

@Composable
private fun ConfBadge(tx: TxConf) {
    val (text, color) = when {
        tx.pending -> "pending" to Warn
        tx.confirmations < 6 -> "${tx.confirmations} conf" to Warn
        else -> "${formatSats(tx.confirmations.toLong())} conf" to Good
    }
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(text, style = MaterialTheme.typography.bodyMedium, color = color)
        Text(if (tx.pending) "…" else "✓", style = MaterialTheme.typography.bodyLarge, color = color)
    }
}

@Composable
private fun MovementDialog(tx: TxConf, onReplace: ((cancel: Boolean) -> Unit)?, onCpfp: (() -> Unit)? = null, onClose: () -> Unit) {
    val clipboard = LocalClipboardManager.current
    val uri = LocalUriHandler.current
    KwAlertDialog(
        onDismissRequest = onClose,
        title = { Text(tx.amount?.let { (if (it > 0) "+" else "") + formatSats(it) + " sats" } ?: "Movement", style = MaterialTheme.typography.titleMedium) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                KeyValue("status", if (tx.pending) "in the mempool" else "${formatSats(tx.confirmations.toLong())} confirmations")
                if (!tx.pending) KeyValue("block", formatSats(tx.height.toLong()))
                tx.spv?.let {
                    KeyValue("payment proof", if (it) "✓ checked against the block's proof of work" else "✗ did NOT verify",
                        if (it) Good else Bad)
                }
                Text(tx.txid, style = MaterialTheme.typography.bodySmall, color = TextSoft)
                LinkText("copy txid", color = Purple) { clipboard.setText(AnnotatedString(tx.txid)) }
                LinkText("open on ${Chain.EXPLORER.removePrefix("https://")}", color = Purple) {
                    runCatching { uri.openUri("${Chain.EXPLORER}/tx/${tx.txid}") }
                }
                onReplace?.let { r ->
                    LinkText("⚡ SPEED UP (RBF)", color = Purple) { r(false) }
                    LinkText("✕ CANCEL (RBF)", color = Warn) { r(true) }
                }
                onCpfp?.let { c -> LinkText("⚡ SPEED UP (CPFP)", color = Purple) { c() } }
            }
        },
        confirmButton = { TextButton(onClick = onClose) { Text("CLOSE", color = TextSoft) } },
        containerColor = PanelBg, titleContentColor = TextMain, textContentColor = TextMain,
    )
}

/**
 * The next unused address, and ◀ ▶ through every unused one (the ones skipped below the last used
 * address included), as the Android app's `ui/HotWallet.kt` ReceiveSheet does.
 */
@Composable
fun ReceiveScreen(model: WalletModel, state: UiState, platform: AppPlatform) {
    val clipboard = LocalClipboardManager.current
    // A scan that finds newly used addresses works the list (and the address) out again.
    val walletKey = listOf(state.zpub, state.rows.count { it.chainIndex == 0 && it.isUsed })
    val unused = remember(walletKey) { model.unusedReceiveIndexes() }
    // The next unused address, past any that a pool's round already counts on.
    val next = remember(walletKey) { model.nextReceiveIndex().let { n -> unused.firstOrNull { it >= n } ?: n } }
    var index by remember(walletKey) { mutableStateOf(next) }
    val addr = remember(walletKey, index) { model.receiveAddress(index) }
    var copied by remember { mutableStateOf(false) }
    // An optional amount to ask for: the QR and COPY then carry a BIP-21 request (Android 1.2.3).
    var askSats by remember { mutableStateOf("") }
    LaunchedEffect(copied) { if (copied) { delay(2000); copied = false } }
    ScreenColumn {
        BackLink { model.back() }
        Text("Receive ${Chain.COIN}", style = MaterialTheme.typography.titleLarge, color = TextMain)
        if (addr == null) { Explain("No wallet."); return@ScreenColumn }
        val (address, path) = addr
        val request = paymentRequest(address, askSats.toLongOrNull())
        WarnBox(RECEIVE_ONLY_BTC)
        Panel {
            val qr = remember(request) { platform.qrImage(request) }
            if (qr != null) Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                Box(Modifier.clip(RoundedCornerShape(12.dp)).background(Color.White).padding(14.dp)) {
                    Image(qr, contentDescription = "QR code of the address", modifier = Modifier.size(240.dp),
                        contentScale = ContentScale.Fit, filterQuality = FilterQuality.None)
                }
            }
            Text(chunked(address), style = MaterialTheme.typography.titleMedium, color = TextMain,
                modifier = Modifier.fillMaxWidth().padding(top = 8.dp))
            val pos = unused.indexOf(index)
            Text("unused · $path" + (if (pos >= 0) " · ${pos + 1} of ${unused.size}" else ""),
                style = MaterialTheme.typography.bodySmall, color = TextFaint)
        }
        Panel {
            SectionLabel("Amount to ask (optional)")
            AmountFields(askSats, { askSats = it; copied = false }, state)
            if (request != address) Explain("The QR code and COPY carry this amount (a bitcoin: payment request).")
        }
        PrimaryButton(if (copied) "Copied" else if (request != address) "Copy request" else "Copy address", Modifier.fillMaxWidth()) {
            clipboard.setText(AnnotatedString(request)); copied = true
        }
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            val prev = unused.lastOrNull { it < index }
            val after = unused.firstOrNull { it > index } ?: (index + 1)
            SecondaryButton("◀ Previous", Modifier.weight(1f), enabled = prev != null) { prev?.let { index = it; copied = false } }
            SecondaryButton("Next ▶", Modifier.weight(1f)) { index = after; copied = false }
        }
        if (index != next) LinkText("back to the next unused", color = TextFaint) { index = next; copied = false }
        Explain(if (index == next) "This is your next unused address." else "This address has never received anything.")
        Explain("Send only ${Chain.COIN} on the ${Chain.DISPLAY} chain (${Chain.TICKER}) to it. " +
            "A fresh address for every payment keeps your history private; old addresses keep working.")
    }
}

internal val HugeNumber = 40.sp
