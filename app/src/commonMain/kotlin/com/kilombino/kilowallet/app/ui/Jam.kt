package com.kilombino.kilowallet.app.ui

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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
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
import androidx.compose.ui.unit.dp
import com.kilombino.kilowallet.app.AppPlatform
import com.kilombino.kilowallet.app.UiState
import com.kilombino.kilowallet.app.WalletKind
import com.kilombino.kilowallet.app.WalletModel
import com.kilombino.kilowallet.app.i18n.Text
import com.kilombino.kilowallet.core.jam.JamWallet
import com.kilombino.kilowallet.core.jam.JoinMarket
import com.kilombino.kilowallet.core.wallet.formatSats
import kotlinx.coroutines.delay

/** The JoinMarket wallet's colour: Jam's jars, as Android's (between the watch-only orange and the BTC purple). */
val JamTeal = Color(0xFF2EC4B6)

/**
 * 🫙 JM, the third wallet (Android's `ui/JamScreen.kt`): a JoinMarket (Jam) wallet watched from
 * Jam's read-only export. Its five jars with their balances (an open jar shows its coins), its
 * movements, what it earned as a maker, and its fidelity bonds with their state. No SEND, on
 * purpose: this wallet has no keys, and spending (bonds included) happens in Jam.
 */
@Composable
fun JamScreen(model: WalletModel, state: UiState, platform: AppPlatform) {
    val js by model.jam.state.collectAsState()
    val accent = JamTeal
    var showSettings by remember { mutableStateOf(false) }
    var importing by remember { mutableStateOf(js.export == null) }
    var askForget by remember { mutableStateOf(false) }
    var openJars by remember { mutableStateOf<Set<Int>>(emptySet()) }
    // While on screen it refreshes on the wallet's interval.
    LaunchedEffect(js.export, state.refreshSeconds) {
        if (js.export == null || state.refreshSeconds <= 0) return@LaunchedEffect
        while (true) { delay(state.refreshSeconds * 1000L); model.jam.refresh() }
    }
    if (importing) JamImportDialog(model, platform, accent, onClose = { importing = false; if (model.jam.state.value.export == null) model.closeJam() })
    if (askForget) KwAlertDialog(
        onDismissRequest = { askForget = false },
        title = { Text("Forget the JoinMarket wallet?", style = MaterialTheme.typography.titleMedium) },
        text = { Text("Only this phone stops watching it. Nothing changes in Jam, and the coins stay where they are. " +
            "You can import it again from Jam at any time.", style = MaterialTheme.typography.bodySmall) },
        confirmButton = { TextButton(onClick = { askForget = false; model.jam.forget(); model.closeJam() }) { Text("FORGET", color = Bad) } },
        dismissButton = { TextButton(onClick = { askForget = false }) { Text("CANCEL", color = TextSoft) } },
        containerColor = PanelBg, titleContentColor = TextMain, textContentColor = TextSoft,
    )
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 30.dp),
        verticalArrangement = Arrangement.spacedBy(Gap)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.weight(1f)) {
                WalletSwitch(state, roblo = platform.roblo != null, onRoblo = { model.closeJam(); model.openRoblo() },
                    onWallet = { k -> model.closeJam(if (state.hotZpub != null && state.watchKey != null) k else null) }, onJam = {}) {}
            }
            LinkText("↻", color = TextSoft) { model.jam.refresh() }
            LinkText(if (showSettings) "✕" else "⚙", color = TextSoft) { showSettings = !showSettings }
            Spacer(Modifier.width(4.dp))
            Logo(34)
        }
        val e = js.export
        if (showSettings || e == null) {
            Panel(accent = accent) {
                SectionLabel("JoinMarket wallet", accent)
                Explain("Watched from Jam's export: the account keys of the five jars and your fidelity bonds, no private key. " +
                    "Created a new bond? In Jam open Settings › View in Kilowallet (read-only) again and import it here: " +
                    "it replaces this import with the full current set.")
                LinkText(if (e == null) "IMPORT FROM JAM" else "IMPORT AGAIN FROM JAM", color = accent) { importing = true }
                Spacer(Modifier.height(10.dp))
                SectionLabel("Node", accent)
                Explain("Read through your Electrum server ${state.endpoint.host}:${state.endpoint.port}, the same as the BTC wallet " +
                    "(change it in the BTC wallet's settings).")
                Explain("Notifications (with the balance alerts on): movements like the watch-only wallet, plus a warning 7 days before a bond " +
                    "unlocks, when it unlocks and when it no longer counts.")
                if (e != null) LinkText("FORGET THE JOINMARKET WALLET", color = Bad) { askForget = true }
            }
            return@Column
        }
        Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(accent.copy(alpha = 0.14f)).padding(10.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Text("👁", style = MaterialTheme.typography.titleMedium)
            Spacer(Modifier.width(10.dp))
            Column {
                Text("JOINMARKET · READ-ONLY", style = MaterialTheme.typography.labelSmall, color = accent)
                Text("This wallet has no keys: to spend, bonds included, use Jam.", style = MaterialTheme.typography.bodySmall, color = TextSoft)
            }
        }
        js.error?.let { Explain(it, color = Bad) }
        val look = js.look
        if (look == null) {
            Explain(if (js.refreshing) "Reading the jars and the bonds…" else "Not read yet: ↻ reads it.")
            return@Column
        }
        val hide = { t: String -> if (state.hidden) "••••" else t }
        Panel(accent = accent) {
            SectionLabel("JoinMarket wallet · total", accent)
            Text(hide("${formatSats(look.total + look.bondsTotal)} sats"), style = MaterialTheme.typography.headlineMedium, color = TextMain)
            val unconf = look.rows.sumOf { it.unconfirmed }
            if (unconf != 0L) Text(hide("${formatSats(unconf)} sats in the mempool (0 conf)"), style = MaterialTheme.typography.bodySmall, color = Warn)
            Text(hide("in the jars: ${formatSats(look.total)} sats · in fidelity bonds: ${formatSats(look.bondsTotal)} sats"),
                style = MaterialTheme.typography.bodySmall, color = TextSoft)
        }
        Panel(accent = accent) {
            SectionLabel("Jars", accent)
            JoinMarket.JARS.forEachIndexed { jar, name ->
                Row(Modifier.fillMaxWidth().clickable { openJars = if (jar in openJars) openJars - jar else openJars + jar }.padding(vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    Text(if (jar in openJars) "▾" else "▸", color = TextFaint, style = MaterialTheme.typography.bodySmall)
                    Spacer(Modifier.width(8.dp))
                    Column(Modifier.weight(1f)) {
                        // JoinMarket's own names for the jars: never translated (Jam shows them as they are).
                        androidx.compose.material3.Text(name, style = MaterialTheme.typography.bodyLarge, color = TextMain)
                        Text("jar #$jar · m/84'/${e.coinType}'/$jar'", style = MaterialTheme.typography.bodySmall, color = TextFaint)
                    }
                    Text(hide("${formatSats(look.jarTotal(jar))} sats"), style = MaterialTheme.typography.bodyMedium,
                        color = if (look.jarTotal(jar) > 0) TextMain else TextFaint)
                }
                if (jar in openJars) Column(Modifier.padding(start = 20.dp, bottom = 6.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    val coins = look.coins.filter { it.jar == jar && !it.bond }
                    if (coins.isEmpty()) Text("No coins in this jar.", style = MaterialTheme.typography.bodySmall, color = TextFaint)
                    coins.forEach { c ->
                        // 1.8.13: tap a coin for its label.
                        var labelling by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf(false) }
                        if (labelling) CoinLabelDialog("${c.txid}:${c.vout}", accent) { labelling = false }
                        Row(Modifier.clickable { labelling = true }, verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text(hide("${formatSats(c.value)} sats"), style = MaterialTheme.typography.bodyMedium, color = TextMain)
                                Text("${shortAddress(c.address)}  ·  ${c.path}", style = MaterialTheme.typography.bodySmall, color = TextFaint)
                                CoinLabelLine("${c.txid}:${c.vout}")
                            }
                            Text(if (c.pending) "in mempool · 0 conf" else "${c.confirmations} conf",
                                style = MaterialTheme.typography.bodySmall, color = if (c.pending) Warn else TextSoft)
                        }
                    }
                    if (!look.coinsComplete) Text("Not every transaction is at hand yet: ↻ to read it again.", style = MaterialTheme.typography.bodySmall, color = Warn)
                    val earned = look.earnings.forJar(jar)
                    if (earned.count > 0) Text(hide("+${formatSats(earned.total)} sats") + " · " +
                        if (earned.count == 1) "1 round as a maker" else "${earned.count} rounds as a maker",
                        style = MaterialTheme.typography.bodySmall, color = Good)
                }
            }
        }
        Panel(accent = accent) {
            SectionLabel(if (openJars.isEmpty()) "Movements" else "Movements · " + openJars.sorted().joinToString(", ") { com.kilombino.kilowallet.app.i18n.I18n.keep(JoinMarket.JARS[it]) }, accent)
            val moves = look.movements.filter { m -> openJars.isEmpty() || m.jarNets.keys.any { it in openJars } }
            if (moves.isEmpty()) Text("No movements yet.", style = MaterialTheme.typography.bodySmall, color = TextFaint)
            // 1.8.9: where each movement went or came from, from what this phone already knows (MovementTags).
            val tagSources = androidx.compose.runtime.remember(look) { model.movementSources() }
            moves.take(30).forEach { m ->
                val net = if (openJars.isEmpty()) m.net else m.jarNets.filterKeys { it in openJars }.values.sum()
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(hide((if (net >= 0) "+" else "−") + formatSats(kotlin.math.abs(net)) + " sats"), style = MaterialTheme.typography.bodyMedium,
                            color = if (net >= 0) Good else TextMain)
                        Text(shortTxid(m.txid) + "  ·  " + m.jarNets.keys.sorted().joinToString(", ") { com.kilombino.kilowallet.app.i18n.I18n.keep(JoinMarket.JARS[it]) },
                            style = MaterialTheme.typography.bodySmall, color = TextFaint)
                        MovementChips(com.kilombino.kilowallet.core.wallet.MovementTags.classify(
                            com.kilombino.kilowallet.core.wallet.TxConf(m.txid, m.confirmations, m.pending, m.net, coinbase = m.coinbase, foreignOuts = m.foreignOuts),
                            com.kilombino.kilowallet.core.wallet.MovementTags.JAM, tagSources), accent)
                    }
                    Text(if (m.pending) "in mempool · 0 conf" else "${m.confirmations} conf", style = MaterialTheme.typography.bodySmall,
                        color = if (m.pending) Warn else TextSoft)
                }
            }
        }
        Panel(accent = accent) {
            SectionLabel("Earns", accent)
            val earn = look.earnings
            if (earn.count == 0) Text("-", style = MaterialTheme.typography.headlineMedium, color = TextFaint)
            else {
                Text(hide("+${formatSats(earn.total)} sats"), style = MaterialTheme.typography.headlineMedium, color = Good)
                Text(if (earn.count == 1) "1 round as a maker" else "${earn.count} rounds as a maker", style = MaterialTheme.typography.bodySmall, color = TextSoft)
                Explain("In each JoinMarket round where you were a maker: what came back to you over what you put in " +
                    "(the maker's fee less your part of the mining fee). Each one counts in the jar its coins came from.")
            }
        }
        BondsPanel(e, look, accent, hide, nowSeconds())
    }
}

@OptIn(kotlin.time.ExperimentalTime::class)
private fun nowSeconds(): Long = kotlin.time.Clock.System.now().epochSeconds

@Composable
private fun BondsPanel(e: JoinMarket.Export, look: JamWallet.Look, accent: Color, hide: (String) -> String, now: Long) {
    Panel(accent = accent) {
        SectionLabel("Fidelity bonds", accent)
        if (e.bonds.isEmpty()) { Explain("No fidelity bonds in this export. Bonds are created in Jam (Earn); import the export again afterwards."); return@Panel }
        val states = look.bonds.associateBy { it.bond.timenumber }
        JoinMarket.bondScripts(e).forEachIndexed { i, s ->
            if (i > 0) Spacer(Modifier.height(10.dp))
            val st = states[s.bond.timenumber]
            val status = st?.status(now)
            val date = JoinMarket.date(s.bond.locktime)
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(st?.value?.let { hide("${formatSats(it)} sats") } ?: "—", style = MaterialTheme.typography.bodyLarge, color = TextMain, modifier = Modifier.weight(1f))
                Text(date, style = MaterialTheme.typography.bodySmall, color = TextSoft)
            }
            val (text, color) = when (status) {
                null -> "Not checked yet" to TextFaint
                JoinMarket.Status.UNFUNDED -> "Not funded yet: no coins at this bond's address." to TextFaint
                JoinMarket.Status.PENDING -> "Waiting for its first confirmation; locked until $date" to Warn
                JoinMarket.Status.LOCKED -> "🔒 Locked until $date (in ${(s.bond.locktime - now + 86_399) / 86_400} days)" to TextMain
                JoinMarket.Status.UNLOCKED -> "🔓 Unlocked: spend or renew it from Jam." to Warn
                JoinMarket.Status.VALUE_ZERO -> "Its value is now zero: renew it from Jam to keep being picked as a maker." to Bad
                JoinMarket.Status.SPENT -> "Spent: these coins left the bond." to TextFaint
            }
            Text(text, style = MaterialTheme.typography.bodySmall, color = color)
            if (status == JoinMarket.Status.LOCKED || status == JoinMarket.Status.UNLOCKED) {
                st?.zeroAt?.let { Text("Counts for makers until ${JoinMarket.date(it)}", style = MaterialTheme.typography.bodySmall, color = TextFaint) }
                st?.currentValue(now)?.let { Text("Bond value now: ${formatSats(it)}", style = MaterialTheme.typography.bodySmall, color = TextFaint) }
            }
            if ((st?.extraValue ?: 0) > 0) Text(hide("Plus ${formatSats(st!!.extraValue)} sats sent again to the same address: locked too, but they add nothing to the bond."),
                style = MaterialTheme.typography.bodySmall, color = Warn)
            Text("${shortAddress(s.address)}  ·  ${s.path}", style = MaterialTheme.typography.bodySmall, color = TextFaint)
        }
    }
}

/** Import (or import again) Jam's export: scan its QR or paste the text. */
@Composable
private fun JamImportDialog(model: WalletModel, platform: AppPlatform, accent: Color, onClose: () -> Unit) {
    var text by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    KwAlertDialog(
        onDismissRequest = onClose,
        title = { Text("Watch a JoinMarket wallet", style = MaterialTheme.typography.titleMedium) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("A THIRD wallet, apart from the hot and the watch-only ones: your Jam (JoinMarket) wallet, read-only. " +
                    "You see its five jars, their movements and your fidelity bonds, and you are told when a bond unlocks. " +
                    "It cannot send: spending, bonds included, stays in Jam.", style = MaterialTheme.typography.bodySmall)
                Text("In Jam: Settings › View in Kilowallet (read-only). Scan the QR code or paste the text. " +
                    "Importing again replaces the previous JoinMarket wallet.", style = MaterialTheme.typography.bodySmall, color = TextFaint)
                Field(text, { text = it; error = null }, "kilowallet-jm:v1:…", singleLine = false, minLines = 3)
                error?.let { Text(it, color = Bad, style = MaterialTheme.typography.bodySmall) }
                if (platform.canScanQr) LinkText("📷  Scan a QR", color = accent) { platform.scanQr { r -> if (r != null) { text = r.trim(); error = null } } }
            }
        },
        confirmButton = {
            TextButton(enabled = text.isNotBlank(), onClick = { error = model.jam.import(text); if (error == null) onClose() }) { Text("WATCH IT", color = accent) }
        },
        dismissButton = { TextButton(onClick = onClose) { Text("CANCEL", color = TextSoft) } },
        containerColor = PanelBg, titleContentColor = TextMain, textContentColor = TextSoft,
    )
}
