package com.kilombino.kilowallet.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import com.kilombino.kilowallet.app.i18n.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.kilombino.kilowallet.app.AppPlatform
import com.kilombino.kilowallet.app.Screen
import com.kilombino.kilowallet.app.WalletModel
import com.kilombino.kilowallet.app.i18n.I18n
import com.kilombino.kilowallet.app.i18n.phoneLanguages

@Composable
fun App(platform: AppPlatform) {
    // Screenshot mode may name a language after the screen: "receive@es".
    val demo = platform.demoScreen?.substringBefore('@')
    remember {
        I18n.init(platform.prefs, phoneLanguages())
        platform.demoScreen?.substringAfter('@', "")?.takeIf { it.isNotEmpty() }?.let { I18n.set(it) }
    }
    val model = remember { WalletModel(platform) }
    val lang = I18n.lang.value
    LaunchedEffect(lang) { I18n.ensure(lang) }
    LaunchedEffect(Unit) {
        demo?.let {
            I18n.ensure(I18n.lang.value) // the screenshot waits for the table, not English first
            model.setUpDemo(it)
        }
    }
    val state by model.state.collectAsState()

    KilowalletTheme {
        Surface(Modifier.fillMaxSize(), color = ScreenBottom) {
            Box(Modifier.fillMaxSize().background(ScreenBrush).windowInsetsPadding(WindowInsets.safeDrawing)) {
                when (val s = state.screen) {
                    Screen.Welcome -> WelcomeScreen(model, state)
                    Screen.Dice -> DiceScreen(model)
                    is Screen.RestoreFile -> RestoreFileScreen(model, s.bytes)
                    Screen.Backup -> BackupScreen(model)
                    Screen.TorLog -> TorLogScreen(model)
                    is Screen.Cpfp -> ReplaceScreen(model, state, platform, s.txid, cancel = false, cpfp = true)
                    is Screen.CreateShow -> CreateShowScreen(model, s.words)
                    is Screen.CreateConfirm -> CreateConfirmScreen(model, s.words, s.positions)
                    Screen.Restore -> RestoreScreen(model)
                    Screen.Watch -> WatchScreen(model, platform)
                    Screen.Home -> HomeScreen(model, state, platform)
                    Screen.Receive -> ReceiveScreen(model, state, platform)
                    Screen.Send -> SendScreen(model, state, platform)
                    Screen.Settings -> SettingsScreen(model, state, platform)
                    Screen.Alerts -> AlertsScreen(model, state)
                    is Screen.Replace -> ReplaceScreen(model, state, platform, s.txid, s.cancel)
                    is Screen.Release -> ReleaseScreen(model, state, platform, s.key)
                    is Screen.ShowWords -> ShowWordsScreen(model, s.words)
                    Screen.Pools -> HomeScreen(model, state, platform)
                    Screen.PoolCreate -> PoolCreateScreen(model, state)
                    is Screen.PoolJoin -> PoolJoinScreen(model, state, s.poolId)
                    Screen.PoolPay -> PoolPayScreen(model, state)
                    Screen.JoinBlaket -> JoinBlaketScreen(model)
                }
            }
            // "One person, one node" when the app opens on Kilombino's server (Android's OwnNodeReminder).
            if (state.remindNode && !state.locked && state.screen == Screen.Home) OwnNodeReminder(model, state, platform)
            // 1.8.11: a Roblosats notice's unlock prompt is up: the loading screen under it.
            if (state.robloOpening && platform.roblo != null) RobloLoading()
            // A payment that just went out: its celebration over everything (1.7.7).
            CelebrationOverlay()
            state.message?.let { msg ->
                KwAlertDialog(
                    onDismissRequest = model::dismissMessage,
                    text = { Text(msg, style = MaterialTheme.typography.bodyMedium) },
                    confirmButton = { TextButton(onClick = model::dismissMessage) { Text("OK", color = Purple) } },
                    containerColor = PanelBg, textContentColor = TextMain,
                )
            }
            state.certChanged?.let { fp ->
                KwAlertDialog(
                    onDismissRequest = {},
                    title = { Text("Server certificate changed", style = MaterialTheme.typography.titleMedium) },
                    text = {
                        Column {
                            Text("${state.endpoint} now shows a different certificate. Nothing was sent to it. " +
                                "If you did not expect this (the server's owner renewed it), someone may be in the middle.",
                                style = MaterialTheme.typography.bodySmall, color = TextSoft)
                            Text("\nNew SHA-256 fingerprint:\n${chunked(fp)}", style = MaterialTheme.typography.bodySmall, color = Warn)
                            state.pinned?.let { Text("\nTrusted until now:\n${chunked(it)}", style = MaterialTheme.typography.bodySmall, color = TextFaint) }
                        }
                    },
                    confirmButton = { TextButton(onClick = model::trustNewCertificate) { Text("TRUST NEW", color = Warn) } },
                    dismissButton = { TextButton(onClick = { model.go(Screen.Settings) ; model.dismissCertificate() }) { Text("NOT NOW", color = TextSoft) } },
                    containerColor = PanelBg, titleContentColor = TextMain,
                )
            }
        }
    }
}

/** Space between screen sections. */
internal val Gap = 14.dp
