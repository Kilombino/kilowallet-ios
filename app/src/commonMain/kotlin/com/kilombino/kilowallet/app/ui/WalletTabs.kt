package com.kilombino.kilowallet.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.kilombino.kilowallet.app.UiState
import com.kilombino.kilowallet.app.WalletModel
import com.kilombino.kilowallet.app.i18n.Text
import com.kilombino.kilowallet.core.wallet.AddressRow
import com.kilombino.kilowallet.core.wallet.Scanner
import com.kilombino.kilowallet.core.wallet.SpendableUtxo
import com.kilombino.kilowallet.core.wallet.TxConf
import com.kilombino.kilowallet.core.wallet.formatSats

/**
 * ACTIVITY · COINS · MINED · ADDRESSES under RECEIVE and SEND, as Android 1.7.5/1.7.6: the
 * movements, every coin with its address and confirmations (the coins of one address together,
 * ▸ opens them), the mined rewards still maturing (n of M confirmations and a bar), and every
 * address in derivation order with its balance. ACTIVITY, COINS and MINED show their count.
 */
enum class WalletTab(val label: String) { ACTIVITY("ACTIVITY"), COINS("COINS"), MINED("MINED"), ADDRESSES("ADDRESSES") }

private const val PAGE = 50

private fun confText(c: Int) = if (c <= 0) "in mempool · 0 conf" else "$c conf" + if (c >= 6) "  ✓" else ""
private fun confs(height: Int, tip: Int) = if (height <= 0 || tip <= 0) 0 else tip - height + 1
private fun branchName(chainIndex: Int) = if (chainIndex == 0) "receive" else "change"
private fun compactCount(n: Int): String = if (n < 1000) "$n" else "${n / 1000}.${(n % 1000) / 100}k".replace(".0k", "k")

@Composable
fun WalletTabsPanel(model: WalletModel, state: UiState, activity: @Composable () -> Unit) {
    var tab by rememberSaveable { mutableStateOf(WalletTab.ACTIVITY) }
    val coins by model.coins.collectAsState()
    val im by model.immature.collectAsState()
    LaunchedEffect(state.scan, state.txs.size) { model.loadCoins() }
    val counts = mapOf(
        WalletTab.ACTIVITY to state.txs.size,
        WalletTab.COINS to (coins?.size ?: 0),
        WalletTab.MINED to (im?.coins?.size ?: 0),
    )
    Panel {
        // The four tabs, their names over a count badge and the line of the one shown.
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState())) {
            WalletTab.entries.forEach { t ->
                val on = t == tab
                Column(Modifier.widthIn(min = 72.dp).clip(RoundedCornerShape(8.dp)).clickable { tab = t }.padding(horizontal = 4.dp, vertical = 6.dp),
                    horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(t.label, style = MaterialTheme.typography.labelSmall, color = if (on) Purple else TextSoft,
                        fontWeight = if (on) FontWeight.Bold else null, maxLines = 1, softWrap = false)
                    Spacer(Modifier.height(4.dp))
                    Box(Modifier.height(18.dp), contentAlignment = Alignment.Center) {
                        val n = counts[t] ?: 0
                        if (n > 0) androidx.compose.material3.Text(compactCount(n), style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.ExtraBold, color = Ink, maxLines = 1,
                            modifier = Modifier.clip(RoundedCornerShape(50)).background(if (t == WalletTab.MINED) Warn else if (on) Purple else TextSoft)
                                .padding(horizontal = 7.dp, vertical = 1.dp))
                    }
                    Spacer(Modifier.height(6.dp))
                    Box(Modifier.width(48.dp).height(2.dp).background(if (on) Purple else Color.Transparent))
                }
            }
        }
        Box(Modifier.fillMaxWidth().height(1.dp).background(TextFaint.copy(alpha = 0.25f)))
        when (tab) {
            WalletTab.ACTIVITY -> activity()
            WalletTab.COINS -> CoinsTab(state, coins, im)
            WalletTab.MINED -> MinedTab(state, im)
            WalletTab.ADDRESSES -> AddressesTab(state)
        }
    }
}

@Composable
private fun CoinsTab(state: UiState, coins: List<SpendableUtxo>?, im: Scanner.Immature?) {
    if (coins == null) { Explain("looking up your coins…"); return }
    if (coins.isEmpty()) { Explain("No coins yet. Each payment you receive is a coin; it shows here with its address and confirmations."); return }
    Explain("${coins.size} coins")
    val rowOf = remember(state.rows) { state.rows.associateBy { it.chainIndex to it.index } }
    // The coins of one address together (1.7.6), newest first.
    val groups = remember(coins) {
        coins.groupBy { it.chainIndex to it.index }.values.sortedByDescending { g -> g.maxOf { if (it.height <= 0) Int.MAX_VALUE else it.height } }
    }
    var open by remember { mutableStateOf(setOf<Pair<Int, Int>>()) }
    var shown by remember(coins) { mutableIntStateOf(PAGE) }
    // 1.8.13: a coin's label, typed by tapping the coin (an address with one coin, or a coin of an open address).
    val labels = coinLabels()
    var labelling by remember { mutableStateOf<String?>(null) }
    labelling?.let { op -> CoinLabelDialog(op, Purple) { labelling = null } }
    groups.take(shown).forEach { g ->
        val key = g[0].chainIndex to g[0].index
        val row = rowOf[key]
        val total = g.sumOf { it.value }
        val lo = g.minOf { confs(it.height, state.height) }; val hi = g.maxOf { confs(it.height, state.height) }
        Row(Modifier.itemCard { if (g.size > 1) open = if (key in open) open - key else open + key else labelling = "${g[0].txid}:${g[0].vout}" },
            verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                androidx.compose.material3.Text(row?.address?.let { shortAddress(it) } ?: "m/${key.first}/${key.second}",
                    style = MaterialTheme.typography.bodyMedium, fontFamily = FontFamily.Monospace, color = TextMain)
                Text("${row?.path ?: ""}  ·  ${branchName(key.first)}", style = MaterialTheme.typography.bodySmall, color = TextFaint)
                if (g.size > 1) Text((if (key in open) "▾ " else "▸ ") + "${g.size} coins", style = MaterialTheme.typography.bodySmall, color = Purple)
                g.firstNotNullOfOrNull { im?.of(it) }?.let { Text(immatureLine(im!!, it), style = MaterialTheme.typography.bodySmall, color = Warn) }
                // 1.8.13: the labels of its coins, together.
                g.mapNotNull { labels["${it.txid}:${it.vout}"] }.distinct().takeIf { it.isNotEmpty() }?.let {
                    androidx.compose.material3.Text("🏷 " + it.joinToString(" · "), style = MaterialTheme.typography.bodySmall, color = LabelColor, maxLines = 2)
                }
            }
            Spacer(Modifier.width(8.dp))
            Column(horizontalAlignment = Alignment.End) {
                androidx.compose.material3.Text(if (state.hidden) MASK else formatSats(total) + " sats", style = MaterialTheme.typography.bodyMedium,
                    color = Purple, fontWeight = FontWeight.Bold)
                Text(if (lo == hi) confText(lo) else "$lo–$hi conf", style = MaterialTheme.typography.bodySmall,
                    color = if (lo == 0) Warn else if (lo >= 6) Good else TextSoft)
            }
        }
        if (key in open) g.forEach { u ->
            Row(Modifier.padding(start = 16.dp).itemCard { labelling = "${u.txid}:${u.vout}" }, verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    androidx.compose.material3.Text("${u.txid.take(8)}…:${u.vout}", style = MaterialTheme.typography.bodySmall,
                        fontFamily = FontFamily.Monospace, color = TextSoft)
                    CoinLabelLine("${u.txid}:${u.vout}", labels)
                }
                Column(horizontalAlignment = Alignment.End) {
                    androidx.compose.material3.Text(if (state.hidden) MASK else formatSats(u.value) + " sats", style = MaterialTheme.typography.bodySmall, color = TextMain)
                    Text(confText(confs(u.height, state.height)), style = MaterialTheme.typography.bodySmall, color = TextSoft)
                }
            }
        }
    }
    if (groups.size > shown) LinkText("show ${minOf(PAGE, groups.size - shown)} more of ${groups.size - shown}", color = Purple) { shown += PAGE }
}

@Composable
private fun MinedTab(state: UiState, im: Scanner.Immature?) {
    if (im == null) { Explain(if (state.rows.isEmpty()) "No mined rewards." else "looking up your mined rewards…"); return }
    if (im.coins.isEmpty()) { Explain("No mined rewards maturing. A reward of a block mined to this wallet shows here, with its confirmations, until it can be spent."); return }
    val sorted = remember(im) { im.coins.sortedBy { it.maturesAt } }
    Explain("${sorted.size} rewards · ${formatSats(im.total)} sats · the next can be spent from block ${sorted.first().maturesAt} (~${approxDay(im, sorted.first().maturesAt)})")
    var shown by remember(im) { mutableIntStateOf(PAGE) }
    sorted.take(shown).forEach { c ->
        val got = confs(c.coin.height, im.tip)
        val need = Scanner.maturityFor(c.coin.height)
        // The bar always shows what is still to go (Android's barFill: at most 97 % while not mature).
        val fill = (got.toFloat() / need).coerceIn(0f, 0.97f)
        Column(Modifier.itemCard()) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                androidx.compose.material3.Text(if (state.hidden) MASK else formatSats(c.coin.value) + " sats",
                    style = MaterialTheme.typography.bodyMedium, color = TextMain, modifier = Modifier.weight(1f))
                Text("$got of $need confirmations", style = MaterialTheme.typography.bodySmall, color = Warn)
            }
            Spacer(Modifier.height(6.dp))
            Box(Modifier.fillMaxWidth().height(6.dp).clip(RoundedCornerShape(3.dp)).background(TextFaint.copy(alpha = 0.25f))) {
                Box(Modifier.fillMaxWidth(fill).height(6.dp).clip(RoundedCornerShape(3.dp)).background(Warn))
            }
            Spacer(Modifier.height(4.dp))
            Text("spendable from block ${c.maturesAt} (~${approxDay(im, c.maturesAt)})", style = MaterialTheme.typography.bodySmall, color = TextFaint)
        }
    }
    if (sorted.size > shown) LinkText("show ${minOf(PAGE, sorted.size - shown)} more of ${sorted.size - shown}", color = Purple) { shown += PAGE }
}

@Composable
private fun AddressesTab(state: UiState) {
    // Every address in derivation order, used or not, then a few unused ones to receive on.
    val used = remember(state.rows) { state.rows.filter { it.isUsed }.sortedWith(compareBy<AddressRow> { it.chainIndex }.thenBy { it.index }) }
    val fresh = remember(state.rows) { state.rows.filter { !it.isUsed && it.chainIndex == 0 }.sortedBy { it.index }.take(5) }
    if (used.isEmpty() && fresh.isEmpty()) { Explain("No addresses yet."); return }
    var shown by remember(state.rows) { mutableIntStateOf(PAGE) }
    (used + fresh).take(shown).forEach { r ->
        Row(Modifier.itemCard(), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                androidx.compose.material3.Text(shortAddress(r.address), style = MaterialTheme.typography.bodyMedium, fontFamily = FontFamily.Monospace,
                    color = if (r.total > 0) TextMain else TextSoft)
                Text("${r.path}  ·  ${branchName(r.chainIndex)}" + if (!r.isUsed) "  ·  unused" else "", style = MaterialTheme.typography.bodySmall, color = TextFaint)
            }
            androidx.compose.material3.Text(if (state.hidden) MASK else formatSats(r.total) + " sats", style = MaterialTheme.typography.bodyMedium,
                color = if (r.total > 0) Purple else TextFaint)
        }
    }
    val all = used.size + fresh.size
    if (all > shown) LinkText("show ${minOf(PAGE, all - shown)} more of ${all - shown}", color = Purple) { shown += PAGE }
}
