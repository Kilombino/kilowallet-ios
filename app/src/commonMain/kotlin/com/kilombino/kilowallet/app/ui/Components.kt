package com.kilombino.kilowallet.app.ui

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import com.kilombino.kilowallet.app.i18n.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.foundation.layout.width
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.runtime.remember
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp

/** A bordered panel, the app's one container shape (Android: ui/Components.kt). */
@Composable
fun Panel(modifier: Modifier = Modifier, accent: Color = Purple, content: @Composable ColumnScope.() -> Unit) {
    // A card (1.7.7): rounded, a soft sheen, a thin edge and a faint glow of the section's colour.
    Column(
        modifier.fillMaxWidth()
            .shadow(10.dp, RoundedCornerShape(20.dp), ambientColor = accent.copy(alpha = 0.25f), spotColor = accent.copy(alpha = 0.25f))
            .clip(RoundedCornerShape(20.dp))
            .background(CardBrush)
            .border(1.dp, accent.copy(alpha = 0.18f), RoundedCornerShape(20.dp))
            .padding(18.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
        content = content,
    )
}

/** A section's title: a short bar of its colour, then the title in plain case. */
@Composable
fun SectionLabel(text: String, color: Color = Purple) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(width = 3.dp, height = 14.dp).clip(RoundedCornerShape(2.dp)).background(color))
        androidx.compose.foundation.layout.Spacer(Modifier.size(8.dp))
        androidx.compose.material3.Text(com.kilombino.kilowallet.app.i18n.I18n.tr(text).replaceFirstChar { it.uppercase() },
            style = MaterialTheme.typography.titleSmall, color = TextMain)
    }
}

/** One item of a list (a movement, a coin) as its own small card, tappable. */
fun Modifier.itemCard(onClick: (() -> Unit)? = null): Modifier = this
    .padding(vertical = 4.dp)
    .fillMaxWidth()
    .clip(RoundedCornerShape(14.dp))
    .background(PanelSoft)
    .border(1.dp, Color.White.copy(alpha = 0.05f), RoundedCornerShape(14.dp))
    .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)
    .padding(horizontal = 12.dp, vertical = 10.dp)

/**
 * A movement's sign as a round badge: an arrow down-left in green for money in, up-right in the
 * accent for money out. 1.8.9 (as Android): drawn thick, filling most of the circle, instead of
 * the "↙"/"↗" characters, which were almost invisible at that size.
 */
@Composable
fun DirectionBadge(incoming: Boolean, accent: Color) {
    val c = if (incoming) Good else accent
    Box(Modifier.size(38.dp).clip(RoundedCornerShape(50)).background(c.copy(alpha = 0.20f))
            .border(1.5.dp, c.copy(alpha = 0.55f), RoundedCornerShape(50)),
        contentAlignment = Alignment.Center) {
        androidx.compose.foundation.Canvas(Modifier.size(20.dp)) {
            val w = size.width; val stroke = w * 0.16f
            val (from, to) = if (incoming) Offset(w * 0.85f, w * 0.15f) to Offset(w * 0.18f, w * 0.82f)
                else Offset(w * 0.15f, w * 0.85f) to Offset(w * 0.82f, w * 0.18f)
            val cap = androidx.compose.ui.graphics.StrokeCap.Round
            drawLine(c, from, to, stroke, cap)
            // The head: two strokes along the axes from the tip.
            val head = w * 0.48f
            val dx = if (incoming) head else -head
            val dy = if (incoming) -head else head
            drawLine(c, to, Offset(to.x + dx, to.y), stroke, cap)
            drawLine(c, to, Offset(to.x, to.y + dy), stroke, cap)
        }
    }
}

/**
 * 1.8.9: a movement's chips ([com.kilombino.kilowallet.core.wallet.MovementTags]): where it went
 * or came from (HOT, WATCH, JAM, SELF, EXTERNAL, LIGHTNING, ARK, POOL, MINING) and the way (POOL, JB).
 */
@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
fun MovementChips(tags: List<String>, accent: Color) {
    if (tags.isEmpty()) return
    androidx.compose.foundation.layout.FlowRow(Modifier.padding(top = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        tags.forEach { t ->
            val c = when (t) {
                com.kilombino.kilowallet.core.wallet.MovementTags.EXTERNAL -> TextSoft
                com.kilombino.kilowallet.core.wallet.MovementTags.MINING -> Warn
                com.kilombino.kilowallet.core.wallet.MovementTags.POOL, com.kilombino.kilowallet.core.wallet.MovementTags.JB -> Good
                else -> accent
            }
            Text(t, style = MaterialTheme.typography.labelSmall, color = c, maxLines = 1,
                modifier = Modifier.clip(PillShape).background(c.copy(alpha = 0.14f))
                    .border(1.dp, c.copy(alpha = 0.40f), PillShape).padding(horizontal = 7.dp, vertical = 1.dp))
        }
    }
}

/**
 * 1.8.10 (Android's MovementRow): one movement as a card, as in the HOT wallet: the in/out arrow
 * circle, the amount, the lines under it, the chips ([MovementChips]) and, on the right, [trailing]
 * (confirmations, a status). Used by the wallet's movement list and by the Lightning tab's FUND,
 * INVOICE and PAY lists.
 */
@Composable
fun MovementCard(incoming: Boolean?, accent: Color, amount: String?, amountColor: Color, lines: List<Pair<String, Color>>,
                 tags: List<String>, onClick: (() -> Unit)? = null, trailing: @Composable () -> Unit = {}) {
    Row(Modifier.itemCard(onClick), verticalAlignment = Alignment.CenterVertically) {
        incoming?.let { DirectionBadge(it, accent); androidx.compose.foundation.layout.Spacer(Modifier.width(10.dp)) }
        Column(Modifier.weight(1f)) {
            amount?.let { Text(it, style = MaterialTheme.typography.bodyLarge, color = amountColor) }
            lines.forEach { (l, c) -> Text(l, style = MaterialTheme.typography.bodySmall, color = c) }
            MovementChips(tags, accent)
        }
        trailing()
    }
}

@Composable
fun Explain(text: String, modifier: Modifier = Modifier, color: Color = TextFaint) {
    Text(text, style = MaterialTheme.typography.bodySmall, color = color, textAlign = TextAlign.Start, modifier = modifier.fillMaxWidth())
}

@Composable
fun PrimaryButton(text: String, modifier: Modifier = Modifier, enabled: Boolean = true, color: Color = Purple, onClick: () -> Unit) {
    Button(
        onClick = onClick, enabled = enabled, modifier = modifier.height(56.dp),
        shape = PillShape,
        colors = ButtonDefaults.buttonColors(containerColor = color, contentColor = Ink,
            disabledContainerColor = color.copy(alpha = 0.25f), disabledContentColor = Ink.copy(alpha = 0.6f)),
    ) { Text(text.uppercase(), style = MaterialTheme.typography.labelLarge) }
}

@Composable
fun SecondaryButton(text: String, modifier: Modifier = Modifier, enabled: Boolean = true, color: Color = Purple, onClick: () -> Unit) {
    Button(
        onClick = onClick, enabled = enabled, modifier = modifier.height(56.dp),
        shape = PillShape,
        colors = ButtonDefaults.buttonColors(containerColor = PanelSoft, contentColor = color,
            disabledContainerColor = PanelSoft, disabledContentColor = TextFaint),
    ) { Text(text.uppercase(), style = MaterialTheme.typography.labelLarge) }
}

/** A small selectable pill (Android: the settings screen's chips). */
@Composable
fun Chip(text: String, selected: Boolean, color: Color = Purple, onClick: () -> Unit) {
    Text(text, style = MaterialTheme.typography.bodyMedium, color = if (selected) Ink else TextMain,
        modifier = Modifier.clip(RoundedCornerShape(50)).background(if (selected) color else PanelSoft)
            .clickable(onClick = onClick).padding(horizontal = 14.dp, vertical = 8.dp))
}

@Composable
fun LinkText(text: String, color: Color = TextSoft, modifier: Modifier = Modifier, onClick: () -> Unit) {
    Text(text, style = MaterialTheme.typography.bodyMedium, color = color,
        modifier = modifier.clip(RoundedCornerShape(6.dp)).clickable(onClick = onClick).padding(vertical = 8.dp, horizontal = 4.dp))
}

@Composable
fun Field(
    value: String, onChange: (String) -> Unit, label: String, modifier: Modifier = Modifier,
    keyboard: KeyboardType = KeyboardType.Text, singleLine: Boolean = true, minLines: Int = 1, enabled: Boolean = true,
    /** Dotted out, as a password (the backup file's). */
    password: Boolean = false,
) {
    OutlinedTextField(
        value = value, onValueChange = onChange, modifier = modifier.fillMaxWidth(), enabled = enabled,
        label = { Text(label, style = MaterialTheme.typography.bodySmall) },
        singleLine = singleLine || password, minLines = minLines,
        textStyle = MaterialTheme.typography.bodyLarge,
        visualTransformation = if (password) androidx.compose.ui.text.input.PasswordVisualTransformation() else androidx.compose.ui.text.input.VisualTransformation.None,
        keyboardOptions = KeyboardOptions(keyboardType = if (password) KeyboardType.Password else keyboard, autoCorrectEnabled = false,
            capitalization = KeyboardCapitalization.None),
        colors = OutlinedTextFieldDefaults.colors(
            focusedBorderColor = Purple, unfocusedBorderColor = TextFaint,
            focusedLabelColor = Purple, unfocusedLabelColor = TextSoft, cursorColor = Purple,
            focusedTextColor = TextMain, unfocusedTextColor = TextMain,
        ),
    )
}

/** A slowly breathing dot — "this is live". */
@Composable
fun PulseDot(color: Color, size: Int = 8) {
    val t = rememberInfiniteTransition(label = "pulse")
    val a by t.animateFloat(0.35f, 1f, infiniteRepeatable(tween(1100, easing = LinearEasing), RepeatMode.Reverse), label = "a")
    Box(Modifier.size(size.dp).clip(RoundedCornerShape(50)).background(color.copy(alpha = a)))
}

/** The gap-limit ring: fills as consecutive empty addresses accumulate; the scan stops when it closes. */
@Composable
fun GapRing(used: Int, limit: Int, color: Color, modifier: Modifier = Modifier) {
    val frac = (used.toFloat() / limit.coerceAtLeast(1)).coerceIn(0f, 1f)
    Box(modifier.size(46.dp), contentAlignment = Alignment.Center) {
        Box(Modifier.size(46.dp).drawBehind {
            val stroke = 3.dp.toPx(); val inset = stroke / 2
            val sz = Size(size.width - stroke, size.height - stroke)
            drawArc(color.copy(alpha = 0.18f), 0f, 360f, false, Offset(inset, inset), sz, style = Stroke(stroke))
            drawArc(color, -90f, 360f * frac, false, Offset(inset, inset), sz, style = Stroke(stroke))
        })
        Text("$used", style = MaterialTheme.typography.bodySmall, color = color)
    }
}

@Composable
fun KeyValue(key: String, value: String, valueColor: Color = TextMain) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.Top) {
        Text(key, style = MaterialTheme.typography.bodySmall, color = TextSoft, modifier = Modifier.padding(end = 12.dp))
        Text(value, style = MaterialTheme.typography.bodyMedium, color = valueColor, textAlign = TextAlign.End)
    }
}

fun shortAddress(a: String): String = if (a.length <= 20) a else "${a.take(10)}…${a.takeLast(8)}"
fun shortTxid(t: String): String = "${t.take(8)}…${t.takeLast(6)}"

/** 4 groups of 4 for reading an address or fingerprint aloud. */
fun chunked(s: String, n: Int = 4): String = s.chunked(n).joinToString(" ")


/**
 * The moment a payment is done: a big round check in [accent] with a soft halo that grows in,
 * the [title] and a line under it.
 */
@Composable
fun PaymentDone(title: String, line: String, accent: Color) {
    val grow = remember { androidx.compose.animation.core.Animatable(0.6f) }
    androidx.compose.runtime.LaunchedEffect(Unit) {
        grow.animateTo(1f, androidx.compose.animation.core.spring(dampingRatio = 0.45f, stiffness = 300f))
    }
    Column(Modifier.fillMaxWidth().padding(vertical = 10.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Box(Modifier.size(96.dp).graphicsLayer { scaleX = grow.value; scaleY = grow.value }
                .clip(androidx.compose.foundation.shape.CircleShape).background(accent.copy(alpha = 0.18f)),
            contentAlignment = Alignment.Center) {
            Box(Modifier.size(62.dp).clip(androidx.compose.foundation.shape.CircleShape).background(accent),
                contentAlignment = Alignment.Center) {
                androidx.compose.material3.Text("✓", color = Color.White, style = MaterialTheme.typography.displayLarge.copy(fontSize = androidx.compose.ui.unit.TextUnit(34f, androidx.compose.ui.unit.TextUnitType.Sp)))
            }
        }
        androidx.compose.foundation.layout.Spacer(Modifier.size(12.dp))
        Text(title, style = MaterialTheme.typography.titleLarge, color = TextMain)
        androidx.compose.foundation.layout.Spacer(Modifier.size(4.dp))
        Text(line, style = MaterialTheme.typography.bodySmall, color = TextSoft, textAlign = TextAlign.Center)
    }
}

/**
 * Every dialog of the app in the cards' style (1.7.7): a rounded navy card with the soft sheen,
 * the title after a short orange bar, the details, and the buttons at the bottom, the one that
 * goes ahead in an orange pill. Takes [androidx.compose.material3.AlertDialog]'s parameters, so
 * a call only changes its name; the colours passed in are left for the card's own.
 */
@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable
fun KwAlertDialog(
    onDismissRequest: () -> Unit,
    confirmButton: @Composable () -> Unit,
    modifier: Modifier = Modifier,
    dismissButton: (@Composable () -> Unit)? = null,
    title: (@Composable () -> Unit)? = null,
    text: (@Composable () -> Unit)? = null,
    @Suppress("UNUSED_PARAMETER") containerColor: Color = PanelBg,
    @Suppress("UNUSED_PARAMETER") titleContentColor: Color = TextMain,
    textContentColor: Color = TextSoft,
    accent: Color = Purple,
    /**
     * 1.8.10: the buttons one under another, full width ([confirmButton] first, in the accent; then
     * [dismissButton], which lays out its own column): for dialogs with more actions than fit in a row.
     */
    stackedButtons: Boolean = false,
) {
    androidx.compose.material3.BasicAlertDialog(onDismissRequest = onDismissRequest, modifier = modifier) {
        Column(
            Modifier.fillMaxWidth()
                .shadow(18.dp, RoundedCornerShape(26.dp), ambientColor = accent.copy(alpha = 0.3f), spotColor = accent.copy(alpha = 0.3f))
                .clip(RoundedCornerShape(26.dp))
                .background(CardBrush)
                .border(1.dp, accent.copy(alpha = 0.22f), RoundedCornerShape(26.dp))
                .padding(horizontal = 22.dp, vertical = 20.dp),
        ) {
            if (title != null) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(width = 4.dp, height = 20.dp).clip(RoundedCornerShape(2.dp)).background(accent))
                    androidx.compose.foundation.layout.Spacer(Modifier.width(10.dp))
                    androidx.compose.runtime.CompositionLocalProvider(
                        androidx.compose.material3.LocalContentColor provides TextMain,
                        androidx.compose.material3.LocalTextStyle provides MaterialTheme.typography.titleLarge,
                    ) { Box(Modifier.weight(1f)) { title() } }
                }
                androidx.compose.foundation.layout.Spacer(Modifier.size(14.dp))
            }
            if (text != null) {
                androidx.compose.runtime.CompositionLocalProvider(
                    androidx.compose.material3.LocalContentColor provides textContentColor,
                    androidx.compose.material3.LocalTextStyle provides MaterialTheme.typography.bodyMedium,
                ) {
                    // As Material's AlertDialog: the details take the room left, the buttons stay in sight
                    // (a dialog with long details scrolls them itself).
                    Box(Modifier.weight(1f, fill = false)) { text() }
                }
                androidx.compose.foundation.layout.Spacer(Modifier.size(18.dp))
            }
            if (stackedButtons) Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Box(Modifier.fillMaxWidth().clip(PillShape).background(accent.copy(alpha = 0.16f)).border(1.dp, accent.copy(alpha = 0.55f), PillShape),
                    contentAlignment = Alignment.Center) { confirmButton() }
                dismissButton?.invoke()
            } else
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End, verticalAlignment = Alignment.CenterVertically) {
                if (dismissButton != null) {
                    Box(Modifier.clip(PillShape)) { dismissButton() }
                    androidx.compose.foundation.layout.Spacer(Modifier.width(10.dp))
                }
                // The button that goes ahead, in a pill of the accent.
                Box(Modifier.clip(PillShape).background(accent.copy(alpha = 0.16f)).border(1.dp, accent.copy(alpha = 0.55f), PillShape)) {
                    confirmButton()
                }
            }
        }
    }
}

/** 1.8.10: a full-width outlined button of a dialog with its buttons stacked ([KwAlertDialog] stackedButtons). */
@Composable
fun StackedAction(label: String, color: Color, onClick: () -> Unit) {
    androidx.compose.material3.TextButton(onClick = onClick,
        modifier = Modifier.fillMaxWidth().clip(PillShape).border(1.dp, color.copy(alpha = 0.45f), PillShape)) {
        Text(label, color = color, maxLines = 1, softWrap = false)
    }
}

/** A small action in a dialog or card: an outlined pill of [color]. */
@Composable
fun PillAction(text: String, color: Color, enabled: Boolean = true, onClick: () -> Unit) {
    Text(text, style = MaterialTheme.typography.bodySmall, color = if (enabled) color else TextFaint,
        modifier = Modifier.clip(PillShape).border(1.dp, (if (enabled) color else TextFaint).copy(alpha = 0.5f), PillShape)
            .clickable(enabled = enabled, onClick = onClick).padding(horizontal = 12.dp, vertical = 7.dp))
}
