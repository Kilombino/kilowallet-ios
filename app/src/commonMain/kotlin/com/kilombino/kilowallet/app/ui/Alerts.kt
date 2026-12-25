package com.kilombino.kilowallet.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.kilombino.kilowallet.app.ChainAlerts
import com.kilombino.kilowallet.app.ChainAlerts.Config
import com.kilombino.kilowallet.app.UiState
import com.kilombino.kilowallet.app.WalletModel
import com.kilombino.kilowallet.app.i18n.Text
import com.kilombino.kilowallet.core.market.Fiat
import com.kilombino.kilowallet.core.market.MarketFeed

/** Settings' row for the alerts (Android 1.7.9); its screen is [AlertsScreen]. */
@Composable
internal fun AlertsSettingsRow(model: WalletModel) {
    val c = remember { model.alertsConfig() }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f).padding(end = 10.dp)) {
            Text("Notifications", style = MaterialTheme.typography.bodyMedium, color = TextMain)
            Explain(alertsSummary(c))
        }
        LinkText("OPEN", color = Purple) { model.go(com.kilombino.kilowallet.app.Screen.Alerts) }
    }
}

private fun alertsSummary(c: Config): String = when (val n = c.count) {
    0 -> "Price, block height, a transaction, any address, difficulty, every block: none set."
    1 -> "1 alert set."
    else -> "$n alerts set."
}

/**
 * Settings → Notifications: each alert optional, kept in the app's settings ([ChainAlerts]). On
 * iPhone they are looked at in iOS's background refresh (when iOS decides) and every minute while
 * the app is open; each one is a local notification.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun AlertsScreen(model: WalletModel, state: UiState) {
    var c by remember { mutableStateOf(model.alertsConfig()) }
    fun save(n: Config) { model.saveAlerts(n); c = model.alertsConfig() }

    ScreenColumn {
        BackLink("← back to settings") { model.go(com.kilombino.kilowallet.app.Screen.Settings) }
        Panel {
            SectionLabel("Notifications")
            Explain(model.alertsWhen(), color = TextSoft)

            // ---- every block
            Text("Every block", style = MaterialTheme.typography.bodyMedium, color = TextMain)
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                listOf(ChainAlerts.BLOCKS_OFF to "off", ChainAlerts.BLOCKS_QUIET to "notification",
                    ChainAlerts.BLOCKS_SOUND to "with sound").forEach { (v, l) ->
                    Chip(l, c.everyBlock == v) { save(c.copy(everyBlock = v)) }
                }
            }
            Explain("One notification, replaced at each block: its pool, how full it is and its sewage grade from cesspool.lol.")

            // ---- difficulty
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f).padding(end = 10.dp)) {
                    Text("Difficulty change", style = MaterialTheme.typography.bodyMedium, color = TextMain)
                    Explain("When the difficulty retargets: old → new and the change in percent.")
                }
                Switch(checked = c.difficulty, onCheckedChange = { save(c.copy(difficulty = it)) })
            }

            // ---- price
            Text("Price", style = MaterialTheme.typography.bodyMedium, color = TextMain)
            c.prices.forEach { p ->
                ItemRow(if (p.above) "above ${Fiat.format(p.value, p.unit)}" else "below ${Fiat.format(p.value, p.unit)}") { save(c.copy(prices = c.prices - p)) }
            }
            if (state.fiat == Fiat.OFF) Explain("Prices are off (Settings → Currency): no price alert is looked at until a currency is on.", color = Warn)
            PriceAdder(if (state.fiat == Fiat.OFF) "USD" else state.fiat) { p -> save(c.copy(prices = c.prices + p)) }
            Explain("From the price feed (${MarketFeed.SOURCE}): looked at each time the app fetches the price, every few minutes while it is open, and in iOS's background checks.")

            // ---- block height
            Text("Block height", style = MaterialTheme.typography.bodyMedium, color = TextMain)
            c.heights.sorted().forEach { h ->
                ItemRow("block ${ChainAlerts.grouped(h)}") { save(c.copy(heights = c.heights - h)) }
            }
            OneField("Height, e.g. 990000", KeyboardType.Number) { s ->
                val h = s.filter { it.isDigit() }.toLongOrNull()
                when {
                    h == null || h <= 0 -> "Not a block height."
                    h in c.heights -> "Already in the list."
                    else -> { save(c.copy(heights = c.heights + h)); null }
                }
            }

            // ---- transaction
            Text("Transaction confirmed", style = MaterialTheme.typography.bodyMedium, color = TextMain)
            c.txs.forEach { t ->
                ItemRow(t.txid.take(10) + "…" + t.txid.takeLast(6) + " · " +
                    (if (t.confs == 1) "1 confirmation" else "${t.confs} confirmations"), mono = true) {
                    save(c.copy(txs = c.txs - t))
                }
            }
            TxAdder { txid, confs ->
                when {
                    !ChainAlerts.isTxid(txid) -> "Not a transaction id (64 hex characters)."
                    c.txs.any { it.txid == txid.lowercase() } -> "Already in the list."
                    else -> { save(c.copy(txs = c.txs + ChainAlerts.TxWatch(txid.lowercase(), confs))); null }
                }
            }

            // ---- address
            Text("Address sends or receives", style = MaterialTheme.typography.bodyMedium, color = TextMain)
            c.addresses.forEach { a -> ItemRow(a.address, mono = true) { save(c.copy(addresses = c.addresses - a)) } }
            OneField("Any BTC address", KeyboardType.Ascii) { s ->
                val a = s.trim()
                when {
                    ChainAlerts.scriptHash(a) == null -> "Not a valid address."
                    c.addresses.any { it.address == a } -> "Already in the list."
                    else -> { save(c.copy(addresses = c.addresses + ChainAlerts.AddressWatch(a))); null }
                }
            }
            Explain("Any address, not only the wallet's: the app asks your BTC server about it, as it does for the wallet's own.")

            SecondaryButton("SEND A TEST NOTIFICATION", Modifier.fillMaxWidth()) { model.sendTestAlert() }
        }
    }
}

@Composable
private fun ItemRow(text: String, mono: Boolean = false, onRemove: () -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(text, style = MaterialTheme.typography.bodySmall, color = TextMain, maxLines = 2, overflow = TextOverflow.Ellipsis,
            fontFamily = if (mono) FontFamily.Monospace else null, modifier = Modifier.weight(1f))
        LinkText("✕", color = Bad, modifier = Modifier.padding(start = 10.dp)) { onRemove() }
    }
}

/** A text field and ADD; [add] returns an error to show, or null when it took the value. */
@Composable
private fun OneField(hint: String, type: KeyboardType, add: (String) -> String?) {
    var typed by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Field(typed, { typed = it; error = null }, hint, modifier = Modifier.weight(1f), keyboard = type)
        LinkText("ADD", color = Purple) { error = add(typed); if (error == null) typed = "" }
    }
    error?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = Warn) }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PriceAdder(fiat: String, add: (ChainAlerts.PriceAlert) -> Unit) {
    var above by remember { mutableStateOf(true) }
    val units = listOf("USD") + (if (fiat != "USD") listOf(fiat) else emptyList())
    var unit by remember { mutableStateOf("USD") }
    var typed by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Chip("above", above) { above = true }
        Chip("below", !above) { above = false }
        units.forEach { u -> Chip(u, unit == u) { unit = u } }
    }
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Field(typed, { typed = it; error = null }, "Price of 1 BTC in $unit", modifier = Modifier.weight(1f), keyboard = KeyboardType.Decimal)
        LinkText("ADD", color = Purple) {
            val v = typed.replace(',', '.').filter { it.isDigit() || it == '.' }.toDoubleOrNull()
            if (v == null || v <= 0) error = "Not a price."
            else { add(ChainAlerts.PriceAlert("p" + nowMillis(), unit, above, v)); typed = "" }
        }
    }
    error?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = Warn) }
}

@Composable
private fun TxAdder(add: (String, Int) -> String?) {
    var typed by remember { mutableStateOf("") }
    var confs by remember { mutableStateOf("1") }
    var error by remember { mutableStateOf<String?>(null) }
    Field(typed, { typed = it.trim(); error = null }, "Transaction id (txid)")
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Field(confs, { confs = it.filter { ch -> ch.isDigit() }.take(3); error = null }, "Confirmations",
            modifier = Modifier.weight(1f), keyboard = KeyboardType.Number)
        LinkText("ADD", color = Purple) {
            error = add(typed, (confs.toIntOrNull() ?: 1).coerceIn(1, 100))
            if (error == null) { typed = ""; confs = "1" }
        }
    }
    error?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = Warn) }
}
