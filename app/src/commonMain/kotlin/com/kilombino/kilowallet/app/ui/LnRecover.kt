package com.kilombino.kilowallet.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.RadioButtonDefaults
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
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
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.kilombino.kilowallet.app.AppPlatform
import com.kilombino.kilowallet.app.LnRecoverPhase
import com.kilombino.kilowallet.app.WalletModel
import com.kilombino.kilowallet.app.i18n.Text
import com.kilombino.kilowallet.core.crypto.Address
import com.kilombino.kilowallet.core.wallet.formatSats

/** The FUND sheet's warning: this address takes Bitcoin BLAKE2b (BTC) only (Android 1.8.0). */
const val FUND_ONLY_BTC = "Send only Bitcoin BLAKE2b (BTC) here. Coins sent from the other chain (SHA-256) don't reach the node; " +
    "if it happened, use Recover coins sent from the other chain."

/** The wallet's receive screen: which chain the address takes (Android 1.8.0). */
const val RECEIVE_ONLY_BTC = "Send only Bitcoin BLAKE2b (BTC) here. Coins sent from the other chain (SHA-256) don't show in this tab: " +
    "they stay at this same address on that chain, and the same keys can still spend them there."

/** A boxed warning, in the warning colour. */
@Composable
fun WarnBox(text: String) {
    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).background(Warn.copy(alpha = 0.14f)).padding(10.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Text("⚠", color = Warn, style = MaterialTheme.typography.titleMedium)
        Spacer(Modifier.width(10.dp))
        Text(text, color = TextMain, style = MaterialTheme.typography.bodySmall)
    }
}

/**
 * "Recover coins sent from the other chain" (Lightning, under FUND; Android 1.8.0's LnRecover): coins sent on the
 * SHA-256 chain to the node's own addresses, found with the keys from the wallet's words and moved, on that chain
 * only, to the user's wallet there or to an address they give. The node's BTC coins are never touched.
 */
@Composable
fun LnRecoverPanel(model: WalletModel, platform: AppPlatform, accent: Color, onClose: () -> Unit) {
    androidx.compose.runtime.DisposableEffect(model) { onDispose { model.resetLnRecover() } }
    val phase by model.lnRecover.collectAsState()
    var consent by remember { mutableStateOf(model.otherChainConsent) }
    val small = MaterialTheme.typography.bodySmall
    Panel(accent = accent) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            SectionLabel("Recover coins sent from the other chain", accent)
            Spacer(Modifier.weight(1f))
            TextButton(onClick = { model.resetLnRecover(); onClose() }) { Text("✕", color = TextSoft, style = MaterialTheme.typography.titleLarge) }
        }
        when (val p = phase) {
            LnRecoverPhase.Idle, is LnRecoverPhase.Failed -> {
                Explain("Coins sent from the other chain (SHA-256) to the node's FUND address never reach the node, but they are " +
                    "not lost: they sit at the same address on that chain, and the keys come from your recovery words. This looks " +
                    "for them at every address the node uses and moves them, on the other chain only, to an address you choose. " +
                    "The node's Bitcoin BLAKE2b (BTC) coins are not touched.")
                (p as? LnRecoverPhase.Failed)?.let { Text(it.message, color = Bad, style = small) }
                if (!consent) {
                    WarnBox("Looking means asking servers of the other chain (SHA-256) about the node's addresses: they learn them.")
                    SecondaryButton("ALLOW LOOKING AT THE OTHER CHAIN", Modifier.fillMaxWidth(), color = Warn) {
                        model.allowOtherChainLookups(); consent = true
                    }
                } else PrimaryButton("LOOK FOR COINS", Modifier.fillMaxWidth(), color = accent) { model.lnRecoverScan() }
            }
            is LnRecoverPhase.Busy -> Text(p.step, color = TextSoft, style = small)
            is LnRecoverPhase.Sent -> {
                PaymentDone("Sent on the other chain (SHA-256)", "The coins arrive at the address you chose once the transaction confirms on that chain.", accent)
                Text(p.txid, color = TextSoft, style = small)
                PrimaryButton("DONE", Modifier.fillMaxWidth(), color = accent) { model.resetLnRecover(); onClose() }
            }
            is LnRecoverPhase.Review -> androidx.compose.runtime.key(p) { Found(model, platform, p, accent) }
        }
    }
}

@Composable
private fun Found(model: WalletModel, platform: AppPlatform, approved: LnRecoverPhase.Review, accent: Color) {
    val f = approved.found
    val small = MaterialTheme.typography.bodySmall
    // BTC use only widens the search (the gap); what matters here is the other chain's column.
    Text(if (f.usedOnSha == 0) "Checked ${f.scanned} addresses of the node: ${f.usedOnBtc} used on BTC; on the other chain: none."
         else "Checked ${f.scanned} addresses of the node: ${f.usedOnBtc} used on BTC, ${f.usedOnSha} on the other chain.", color = TextFaint, style = small)
    if (f.unconfirmed.isNotEmpty()) Text("${f.unconfirmed.size} coins still unconfirmed on the other chain: look again once they confirm.", color = Warn, style = small)
    if (f.alsoOnBtc.isNotEmpty()) Text("${f.alsoOnBtc.size} coins also exist on Bitcoin BLAKE2b (BTC): they are the node's and are left alone.", color = TextSoft, style = small)
    if (f.coins.isEmpty()) {
        Text("Nothing to recover: no confirmed coins on the other chain (SHA-256) at the node's addresses.", color = TextMain, style = MaterialTheme.typography.bodyMedium)
        TextButton(onClick = { model.lnRecoverScan() }) { Text("LOOK AGAIN", color = accent) }
        return
    }
    Text(formatSats(f.total) + " sats" + " · " + "${f.coins.size} coins on the other chain (SHA-256)", color = Good,
        style = MaterialTheme.typography.titleMedium)
    f.coins.forEach { c ->
        Row(Modifier.fillMaxWidth().padding(vertical = 3.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(shortAddress(c.key.address), color = TextMain, style = MaterialTheme.typography.bodyMedium)
                Text("${c.key.path} · ${c.txid.take(8)}…:${c.vout}", color = TextFaint, style = small)
            }
            Text(formatSats(c.value) + " sats", color = accent, style = MaterialTheme.typography.bodyMedium)
        }
    }
    val own = remember { model.lnRecoverDefaultAddress() }
    var other by remember { mutableStateOf(own == null) }
    var typed by remember { mutableStateOf("") }
    var rate by remember { mutableStateOf("2") }
    var review by remember { mutableStateOf(false) }
    val to = if (other) typed.trim() else own.orEmpty()
    val problem = if (to.isEmpty()) "Enter an address." else runCatching { Address.decodeToScriptPubKey(to); null }
        .getOrElse { "Not a valid mainnet address (bc1…, 1… or 3…)." }
    val r = rate.replace(',', '.').toDoubleOrNull() ?: 0.0
    val feeSats = if (problem == null && r > 0) model.lnRecoverFee(to, r) else null

    if (review && problem == null && feeSats != null) {
        SectionLabel("Check before signing", accent)
        KeyValue("Chain", "the other chain (SHA-256)")
        KeyValue("To", to)
        KeyValue("Amount", formatSats(f.total - feeSats) + " sats")
        KeyValue("Fee", formatSats(feeSats) + " sats" + " · $rate sat/vB · replaceable")
        KeyValue("From", "${f.coins.size} coins at the Lightning node's addresses")
        Explain("Signed for the other chain only. The node's Bitcoin BLAKE2b (BTC) coins are not touched.")
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            SecondaryButton("BACK", Modifier.weight(1f), color = TextSoft) { review = false }
            PrimaryButton("SIGN AND SEND", Modifier.weight(1f), color = Warn) { model.lnRecoverConfirm(approved, to, r) }
        }
        return
    }

    SectionLabel("Where to", accent)
    val rc = RadioButtonDefaults.colors(selectedColor = accent, unselectedColor = TextFaint)
    if (own != null) Row(Modifier.fillMaxWidth().clickable { other = false }, verticalAlignment = Alignment.CenterVertically) {
        RadioButton(selected = !other, onClick = { other = false }, colors = rc)
        Column(Modifier.weight(1f)) {
            Text("My wallet on the other chain (SHA-256) in Kilowallet", color = TextMain, style = MaterialTheme.typography.bodyMedium)
            Text(own, color = TextSoft, style = small)
        }
    }
    Row(Modifier.fillMaxWidth().clickable { other = true }, verticalAlignment = Alignment.CenterVertically) {
        RadioButton(selected = other, onClick = { other = true }, colors = rc)
        Text("Another address (paste or scan)", color = TextMain, style = MaterialTheme.typography.bodyMedium)
    }
    if (other) {
        val clip = LocalClipboardManager.current
        fun take(raw: String) { typed = raw.trim().removePrefix("bitcoin:").substringBefore("?").trim() }
        Field(typed, { typed = it.trim() }, "address on the other chain (SHA-256)")
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            SecondaryButton("PASTE", Modifier.weight(1f), color = accent) { clip.getText()?.text?.let(::take) }
            if (platform.canScanQr) SecondaryButton("SCAN", Modifier.weight(1f), color = accent) { platform.scanQr { it?.let(::take) } }
        }
        if (typed.isNotEmpty() && problem != null) Text(problem, color = Bad, style = small)
    }
    Spacer(Modifier.height(4.dp))
    Field(rate, { rate = it.filter { c -> c.isDigit() || c == '.' || c == ',' } }, "sat/vB", keyboard = KeyboardType.Decimal)
    feeSats?.let { Explain("fee " + formatSats(it) + " sats") }
    PrimaryButton("REVIEW", Modifier.fillMaxWidth(), enabled = problem == null && feeSats != null && f.total - feeSats > 546, color = accent) {
        review = true
    }
}
