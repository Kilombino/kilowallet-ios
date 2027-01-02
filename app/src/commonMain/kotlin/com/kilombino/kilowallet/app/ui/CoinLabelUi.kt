package com.kilombino.kilowallet.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.kilombino.kilowallet.app.AppPlatform
import com.kilombino.kilowallet.app.CoinLabels
import com.kilombino.kilowallet.app.i18n.Text

// 1.8.13 (Android's CoinLabelUi, Kilombino TG 20427): a coin's label under it wherever coins are
// listed or picked, the dialog to add, change or remove it, and the BIP-329 file in settings.

/** The colour of a coin's label: the label chip's lilac, readable on the dark cards. */
internal val LabelColor = Color(0xFFCDB8FF)

/** The labels, followed (a label typed anywhere shows everywhere at once). */
@Composable
internal fun coinLabels(): Map<String, String> {
    val all by CoinLabels.all.collectAsState()
    return all
}

/** "🏷 label" under a coin, when it has one ([outpoint]: "txid:vout"). */
@Composable
internal fun CoinLabelLine(outpoint: String, labels: Map<String, String> = coinLabels()) {
    val l = labels[outpoint] ?: return
    androidx.compose.material3.Text("🏷 $l", style = MaterialTheme.typography.bodySmall, color = LabelColor,
        maxLines = 2, overflow = TextOverflow.Ellipsis)
}

/** A button to add or change [outpoint]'s label, and its dialog. */
@Composable
internal fun CoinLabelButton(outpoint: String, accent: Color) {
    val labels = coinLabels()
    var editing by remember { mutableStateOf(false) }
    LinkText(if (labels[outpoint] == null) "🏷 ADD LABEL" else "🏷 EDIT LABEL", color = accent) { editing = true }
    if (editing) CoinLabelDialog(outpoint, accent) { editing = false }
}

@Composable
internal fun CoinLabelDialog(outpoint: String, accent: Color, onClose: () -> Unit) {
    val had = remember { CoinLabels.get(outpoint) }
    var text by remember { mutableStateOf(had ?: "") }
    KwAlertDialog(
        onDismissRequest = onClose, accent = accent,
        title = { Text("Coin label", style = MaterialTheme.typography.titleMedium) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("A note only for you, kept on this device and in the backup file. It shows wherever you pick coins.",
                    style = MaterialTheme.typography.bodySmall, color = TextSoft)
                androidx.compose.material3.Text("${outpoint.take(12)}…:${outpoint.substringAfter(':')}",
                    style = MaterialTheme.typography.bodySmall, color = TextFaint)
                Field(text, { text = it.replace('\n', ' ').take(CoinLabels.MAX) }, "Label")
            }
        },
        confirmButton = { TextButton(onClick = { CoinLabels.set(outpoint, text); onClose() }) { Text("SAVE", color = accent) } },
        dismissButton = {
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                if (had != null) TextButton(onClick = { CoinLabels.set(outpoint, ""); onClose() }) { Text("REMOVE", color = Warn) }
                TextButton(onClick = onClose) { Text("CANCEL", color = TextSoft) }
            }
        },
        containerColor = PanelBg, titleContentColor = TextMain, textContentColor = TextSoft,
    )
}

/** Settings: the labels out to a BIP-329 file and back in (Sparrow and other wallets read the format). */
@Composable
internal fun CoinLabelsPanel(platform: AppPlatform) {
    val labels = coinLabels()
    var msg by remember { mutableStateOf<Pair<String, Boolean>?>(null) }
    Panel(accent = Purple) {
        val title = "Coin labels (${labels.size})"
        SectionLabel(title, Purple)
        Explain("Label a coin in COINS (tap it). Labels go in the backup file; here they can also go to a BIP-329 file, " +
            "which Sparrow and other wallets read, and come back from one.")
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            SecondaryButton("EXPORT", Modifier.weight(1f), enabled = labels.isNotEmpty()) {
                val n = labels.size
                platform.saveFile("kilowallet-labels.jsonl", CoinLabels.exportBip329().encodeToByteArray()) { err ->
                    msg = when (err) { null -> "Saved: $n labels." to true; "cancelled" -> null; else -> "Not saved: $err" to false }
                }
            }
            SecondaryButton("IMPORT", Modifier.weight(1f)) {
                platform.openFile { bytes ->
                    if (bytes == null) return@openFile
                    val n = runCatching { CoinLabels.importBip329(bytes.decodeToString()) }
                    msg = n.fold({ c -> (if (c == 0) "No coin labels in that file." else "Imported: $c labels.") to (c > 0) },
                        { e -> "Not imported: ${e.message ?: ""}" to false })
                }
            }
        }
        msg?.let { (t, ok) -> Text(t, style = MaterialTheme.typography.bodySmall, color = if (ok) Good else Bad) }
    }
}
