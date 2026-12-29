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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.foundation.border
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.kilombino.kilowallet.app.AppPlatform
import com.kilombino.kilowallet.app.ScanPhase
import com.kilombino.kilowallet.app.Screen
import com.kilombino.kilowallet.app.Tab
import com.kilombino.kilowallet.app.UiState
import com.kilombino.kilowallet.app.WalletKind
import com.kilombino.kilowallet.app.WalletModel
import com.kilombino.kilowallet.app.i18n.Text

/**
 * The bar over every tab, as Android 1.4.4's: the wallet switch (🔥 HOT | 👁 WATCH), "simple",
 * ⚙ settings, ⏻ and the logo. On iPhone ⏻ locks the wallet on screen: iOS apps do not quit
 * themselves.
 */
@Composable
fun WalletHeader(model: WalletModel, state: UiState, platform: AppPlatform) {
    var askLock by remember { mutableStateOf(false) }
    var askSwitch by remember { mutableStateOf(false) }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.weight(1f)) {
            WalletSwitch(state, roblo = platform.roblo != null, onRoblo = { model.openRoblo() }, onJam = { model.openJam() }) {
                val other = if (state.kind == WalletKind.HOT) WalletKind.WATCH else WalletKind.HOT
                if (state.hasBoth) model.switchWallet(other) else askSwitch = true
            }
        }
        LinkText(if (state.simple) "advanced" else "simple", color = TextSoft) { model.setSimple(!state.simple) }
        // Advanced has Settings in the bar at the bottom; simple mode keeps the gear here.
        if (state.simple) LinkText("⚙", color = TextSoft) { model.go(Screen.Settings) }
        Box(Modifier.size(30.dp).clip(CircleShape).clickable { askLock = true }, contentAlignment = Alignment.Center) {
            Text("⏻", style = MaterialTheme.typography.titleLarge, color = TextSoft)
        }
        Spacer(Modifier.width(4.dp))
        Logo(34)
    }
    if (askLock) KwAlertDialog(
        onDismissRequest = { askLock = false },
        title = { Text("Lock Kilowallet?", style = MaterialTheme.typography.titleMedium) },
        text = {
            Text("The wallet is hidden until you unlock it again with ${platform.unlockName}. A Kilojoin round still " +
                "going waits for you to open the app.", style = MaterialTheme.typography.bodySmall)
        },
        confirmButton = { TextButton(onClick = { askLock = false; model.lock() }) { Text("LOCK", color = Purple) } },
        dismissButton = { TextButton(onClick = { askLock = false }) { Text("CANCEL", color = TextSoft) } },
        containerColor = PanelBg, titleContentColor = TextMain, textContentColor = TextSoft,
    )
    if (askSwitch) KwAlertDialog(
        onDismissRequest = { askSwitch = false },
        title = { Text(if (state.kind == WalletKind.HOT) "Add a watch-only wallet" else "Add a spending wallet", style = MaterialTheme.typography.titleMedium) },
        text = {
            Text(if (state.kind == WalletKind.HOT) "Watch another wallet next to this one with its public key (zpub / xpub): " +
                "it can receive and show its coins, never spend. The switch then moves between the two."
                else "Create or restore a wallet you can spend from, next to this watch-only one. The switch then moves between the two.",
                style = MaterialTheme.typography.bodySmall)
        },
        confirmButton = { TextButton(onClick = { askSwitch = false; model.go(if (state.kind == WalletKind.HOT) Screen.Watch else Screen.Welcome) }) {
            Text("ADD", color = Purple) } },
        dismissButton = { TextButton(onClick = { askSwitch = false }) { Text("CANCEL", color = TextSoft) } },
        containerColor = PanelBg, titleContentColor = TextMain, textContentColor = TextSoft,
    )
}

/**
 * 🔥 HOT | 👁 WATCH | 🫙 JM (| 🤖 ROBLO): the one on screen says its name, the others only their emoji
 * (Android `WalletModeSwitch`). [onOther]: the other wallet; from ROBLO, back to the wallet tapped.
 */
@Composable
internal fun WalletSwitch(state: UiState, roblo: Boolean = false, onRoblo: () -> Unit = {}, onWallet: ((WalletKind) -> Unit)? = null,
                          onJam: (() -> Unit)? = null, onOther: () -> Unit) {
    val hotOn = !state.roblo && !state.jam && state.kind == WalletKind.HOT
    val watchOn = !state.roblo && !state.jam && state.kind != WalletKind.HOT
    Row(Modifier.clip(RoundedCornerShape(10.dp)).background(PanelSoft).padding(3.dp),
        horizontalArrangement = Arrangement.spacedBy(2.dp)) {
        @Composable fun seg(label: String, on: Boolean, color: Color, tap: () -> Unit) = Text(if (on) label else label.substringBefore(' '),
            style = MaterialTheme.typography.labelSmall, color = if (on) Ink else TextFaint,
            maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.clip(RoundedCornerShape(8.dp)).background(if (on) color else Color.Transparent)
                .clickable { if (!on) tap() }.padding(horizontal = 8.dp, vertical = 6.dp))
        val wallet = { k: WalletKind -> if (onWallet != null) onWallet(k) else onOther() }
        seg("🔥 HOT", hotOn, Purple) { wallet(WalletKind.HOT) }
        seg("👁 WATCH", watchOn, Purple) { wallet(WalletKind.WATCH) }
        if (onJam != null) seg("🫙 JM", state.jam && !state.roblo, JamTeal) { onJam() }
        if (roblo) seg("🤖 ROBLO", state.roblo, RobloAccent) { onRoblo() }
    }
}

/** BTC | LIGHTNING | KILOJOIN | ARK, each its symbol over its name and its own colour (Android `AdvancedTabs`). */
@Composable
fun MainTabs(tab: Tab, hot: Boolean, onSettings: (() -> Unit)? = null, onSelect: (Tab) -> Unit) {
    // The bar at the bottom (1.7.7, Kilombino's mock-ups): HOT (or WATCH) · Lightning · Pools · Ark · Settings,
    // a floating pill; the one shown sits in a pill of its colour.
    Row(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 8.dp)
            .shadow(16.dp, PillShape).clip(PillShape).background(Color(0xFF141D2F))
            .border(1.dp, Color.White.copy(alpha = 0.07f), PillShape).padding(6.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        val tabs = buildList<Triple<Tab?, Pair<String, String>, Color>> {
            add(Triple(Tab.BTC, if (hot) "🔥" to "HOT" else "👁" to "WATCH", Orange))
            if (hot) {
                add(Triple(Tab.LIGHTNING, "⚡" to "Lightning", LnGold))
                add(Triple(Tab.POOLS, "🌀" to "Pools", PoolBlue))
                add(Triple(Tab.ARK, "⛵" to "Ark", ArkRed))
            }
            if (onSettings != null) add(Triple(null, "⚙" to "Settings", Purple))
        }
        tabs.forEach { (t, label, color) ->
            val active = t == tab
            Column(
                Modifier.weight(1f).clip(PillShape).background(if (active) color.copy(alpha = 0.2f) else Color.Transparent)
                    .clickable { if (t == null) onSettings?.invoke() else onSelect(t) }.padding(vertical = 7.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                androidx.compose.material3.Text(label.first, style = MaterialTheme.typography.titleMedium, maxLines = 1)
                Text(label.second, style = MaterialTheme.typography.labelSmall, color = if (active) color else TextFaint,
                    maxLines = 1, softWrap = false)
            }
        }
    }
}

/** Simple mode: the balance and RECEIVE / SEND, nothing else ("advanced" in the bar brings the tabs back). */
@Composable
fun SimpleHome(model: WalletModel, state: UiState) {
    val hot = state.kind == WalletKind.HOT
    TabColumn {
        BalanceCard(model, state)
        if (state.unreachable != null && !state.refreshing && state.scan is ScanPhase.Done) ServerNotAnswering(state, model.useRpc(), model.utcOffsetSeconds())
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            SecondaryButton("RECEIVE", Modifier.weight(1f)) { model.go(Screen.Receive) }
            if (hot) PrimaryButton("SEND", Modifier.weight(1f), enabled = state.scan is ScanPhase.Done && state.total > 0) { model.go(Screen.Send) }
        }
    }
}

/** Locked with ⏻: only the logo and the way back in. */
@Composable
fun LockedScreen(model: WalletModel, platform: AppPlatform) {
    Column(Modifier.fillMaxSize().padding(24.dp), verticalArrangement = Arrangement.spacedBy(Gap, Alignment.CenterVertically),
        horizontalAlignment = Alignment.CenterHorizontally) {
        Logo(120)
        Text("Kilowallet", style = MaterialTheme.typography.displayLarge, color = Purple)
        Text("Locked", style = MaterialTheme.typography.titleMedium, color = TextSoft)
        PrimaryButton("UNLOCK WITH ${platform.unlockName.uppercase()}", Modifier.fillMaxWidth()) { model.unlock() }
    }
}

@OptIn(kotlin.time.ExperimentalTime::class)
internal fun nowMillis(): Long = kotlin.time.Clock.System.now().toEpochMilliseconds()
