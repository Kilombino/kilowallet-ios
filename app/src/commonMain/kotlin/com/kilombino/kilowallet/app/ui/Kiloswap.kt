package com.kilombino.kilowallet.app.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.kilombino.kilowallet.app.KiloswapModel
import com.kilombino.kilowallet.app.LightningModel
import com.kilombino.kilowallet.app.i18n.Text
import com.kilombino.kilowallet.core.ln.Kiloswap
import com.kilombino.kilowallet.core.platform.ioDispatcher
import com.kilombino.kilowallet.core.wallet.formatSats
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Moving sats from your channels to on-chain (Kiloswap, Lightning → on-chain), as Android 1.7.0's
 * KiloswapPanel: frees room in the user's own channels and pays the amount, less the fees, to a
 * fresh address of their on-chain wallet. Everything that is checked and why lives in [Kiloswap];
 * this is the form, the confirmation with every figure, and the swaps under way with their timeout block.
 */
@Composable
internal fun KiloswapPanel(ks: KiloswapModel, s: LightningModel.Status.Running, demo: Boolean = false) {
    val scope = rememberCoroutineScope()
    var open by remember { mutableStateOf(demo) }
    var pair by remember { mutableStateOf<Kiloswap.Pair?>(null) }
    var amountText by remember { mutableStateOf(if (demo) "50000" else "") }
    var busy by remember { mutableStateOf(false) }
    var err by remember { mutableStateOf<String?>(null) }
    var confirm by remember { mutableStateOf<Kiloswap.Swap?>(null) }
    val swaps by ks.swaps.collectAsState()
    LaunchedEffect(Unit) { if (!demo) { withContext(ioDispatcher) { ks.load() }; ks.follow() } }
    val canSend = s.channels.sumOf { it.sendable }

    Panel(accent = LnGold) {
        Row(Modifier.fillMaxWidth().clickable { open = !open }, verticalAlignment = Alignment.CenterVertically) {
            Text("Move sats from your channels to on-chain (Kiloswap)", style = MaterialTheme.typography.bodySmall,
                color = TextSoft, modifier = Modifier.weight(1f))
            Text(if (open) "▲" else "▼", color = TextFaint)
        }
        // Swaps under way are always shown, folded or not.
        val now = nowMillis() / 1000
        swaps.filter { it.open || now - it.created < 86400 }.forEach { w -> SwapRow(w) }
        val unreadable by ks.unreadable.collectAsState()
        if (unreadable.isNotEmpty()) Text("${unreadable.size} saved swap(s) can't be read now: this device's keystore refused their secrets. " +
            "They are kept as they are; open the app again later. If it lasts, don't reset the app or its data.",
            style = MaterialTheme.typography.bodySmall, color = Warn)
        if (!open) return@Panel
        LaunchedEffect(Unit) {
            pair = runCatching { withContext(ioDispatcher) { ks.pair() } }.onFailure { err = "Kiloswap does not answer: ${it.message}" }.getOrNull()
        }
        Spacer(Modifier.height(6.dp))
        Explain("Frees room in your own channels so you can receive more over Lightning, and pays it to a new address of your " +
            "on-chain wallet. Your Lightning node pays a held invoice; Kiloswap locks the amount on-chain; only once that is " +
            "confirmed and checked here does the phone claim it with a secret only it knows. If anything goes wrong, the " +
            "Lightning payment comes back by itself.")
        val p = pair
        if (p == null) { if (err == null) Text("Asking Kiloswap…", style = MaterialTheme.typography.bodySmall, color = TextFaint) }
        else {
            val amount = amountText.toLongOrNull() ?: 0
            Text("From ${formatSats(p.minimal)} to ${formatSats(minOf(p.maximal, canSend))} sats · fee ${p.percentage}% + network fees",
                style = MaterialTheme.typography.bodySmall, color = TextSoft)
            Field(amountText, { amountText = it.filter(Char::isDigit).take(9); err = null }, "sats to move", keyboard = KeyboardType.Number)
            if (amount > 0) Text("You receive about ${formatSats(p.receive(amount))} sats on-chain (Kiloswap ${formatSats(p.serviceFee(amount))}, " +
                "lockup ${formatSats(p.lockupFee)}, claim ~${formatSats(p.claimFee)})", style = MaterialTheme.typography.labelSmall, color = TextFaint)
            val ok = amount in p.minimal..p.maximal && amount <= canSend
            if (amount > canSend) Text("Your channels can send ${formatSats(canSend)} sats now.", style = MaterialTheme.typography.bodySmall, color = Warn)
            PrimaryButton(if (busy) "CHECKING…" else "MOVE TO ON-CHAIN", Modifier.fillMaxWidth(), color = LnGold, enabled = ok && !busy && !demo) {
                busy = true; err = null
                scope.launch {
                    runCatching { withContext(ioDispatcher) { ks.prepare(p, amount) } }.onSuccess { confirm = it }.onFailure { err = it.message }
                    busy = false
                }
            }
        }
        err?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = Bad) }
    }

    confirm?.let { w ->
        KwAlertDialog(onDismissRequest = { confirm = null },
            title = { Text("Move ${formatSats(w.amount)} sats to on-chain?") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("Your node pays ${formatSats(w.amount)} sats over Lightning. Kiloswap locks ${formatSats(w.onchainAmount)} sats " +
                        "on-chain; after the claim's network fee they arrive at ${shortAddress(w.toAddress)} (a new address of this wallet).",
                        style = MaterialTheme.typography.bodySmall)
                    Text("Checked here: the lockup address, the invoice (amount and our secret's hash) and the fees.",
                        style = MaterialTheme.typography.bodySmall, color = Good)
                    Text("Timeout: block ${w.timeout}. If the coins are not claimed by then, Kiloswap takes them back and your " +
                        "Lightning payment, never settled, comes back. Keep the app open from time to time until it says done.",
                        style = MaterialTheme.typography.bodySmall, color = Warn)
                    Text("On iPhone the swap only goes on while the app is open.", style = MaterialTheme.typography.bodySmall, color = Warn)
                }
            },
            confirmButton = { TextButton(onClick = { confirm = null; runCatching { ks.pay(w) }.onFailure { err = it.message } }) { Text("PAY AND MOVE", color = LnGold) } },
            dismissButton = { TextButton(onClick = { confirm = null }) { Text("CANCEL") } })
    }
}

@Composable
private fun SwapRow(w: Kiloswap.Swap) {
    val (text, color) = when (w.phase) {
        Kiloswap.Phase.CREATED -> "Not paid (nothing sent)" to TextFaint
        Kiloswap.Phase.PAID -> (if (w.lockupTxid == null) "Paid and held · waiting for Kiloswap's lockup" else "Lockup seen · waiting for it to confirm") to Warn
        Kiloswap.Phase.CLAIMED -> "Claimed · waiting for the claim to confirm" to Warn
        Kiloswap.Phase.DONE -> "✅ Done: ${formatSats(w.onchainAmount)} sats on their way to your wallet" to Good
        Kiloswap.Phase.FAILED -> "Not done: ${w.note ?: "failed"}. The Lightning payment comes back by itself." to Bad
    }
    Column(Modifier.fillMaxWidth()) {
        Text("⇄ ${formatSats(w.amount)} sats · $text", style = MaterialTheme.typography.bodySmall, color = color)
        if (w.open) Text("timeout block ${w.timeout}" + (w.note?.let { " · $it" } ?: ""), style = MaterialTheme.typography.labelSmall, color = TextFaint)
    }
}
