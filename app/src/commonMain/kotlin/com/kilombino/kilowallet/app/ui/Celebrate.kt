package com.kilombino.kilowallet.app.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kilombino.kilowallet.app.AppPlatform
import com.kilombino.kilowallet.app.i18n.Text
import com.kilombino.kilowallet.app.res.Res
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlin.math.cos
import kotlin.math.sin

/**
 * The moment a payment of ours goes out (as Android 1.7.7's Celebrate): a short celebration over
 * the whole screen in that part's colour, with the send chime. [fire] from anywhere; the app's root
 * shows it ([CelebrationOverlay]) and it goes by itself after a couple of seconds, or on a tap.
 */
object Celebrate {
    enum class Kind(val symbol: String, val color: Long, val title: String) {
        ONCHAIN("✓", 0xFFF7931A, "Payment sent"),
        LIGHTNING("⚡", 0xFFF5B83D, "Lightning payment sent"),
        JOINBLAKET("🔀", 0xFF34D399, "JoinBlaket payment sent"),
        ARK("⛵", 0xFFE5484D, "Ark payment sent"),
        /** 1.8.13: a SHA-256 invoice paid through Kilombino's bridge: its own artwork ([BridgeArt]) and fanfare. */
        BRIDGE("🌉", 0xFFF5B83D, "Paid across the bridge"),
    }
    data class Event(val kind: Kind, val line: String, val at: Long)

    private val _event = MutableStateFlow<Event?>(null)
    val event: StateFlow<Event?> = _event
    private var seq = 0L

    fun fire(platform: AppPlatform, kind: Kind, line: String) {
        _event.value = Event(kind, line, ++seq)
        PaymentSound.play(platform, sent = true, bridge = kind == Kind.BRIDGE)
    }

    fun dismiss() { _event.value = null }
}

/** The payment chimes (1.7.7): settings can turn them off ([enabled]). */
object PaymentSound {
    private const val KEY = "payment_sounds"
    fun enabled(platform: AppPlatform): Boolean = platform.prefs.get(KEY) != "0"
    fun setEnabled(platform: AppPlatform, on: Boolean) = platform.prefs.put(KEY, if (on) "1" else "0")

    /**
     * [bridge] (1.8.13): the bridge's fanfare instead of the send chime. Every chime plays as an
     * ambient sound (IosPlatform.playSound), so the silent switch keeps them all quiet, the fanfare too.
     */
    fun play(platform: AppPlatform, sent: Boolean, bridge: Boolean = false) {
        if (!enabled(platform)) return
        CoroutineScope(Dispatchers.Default).launch {
            runCatching { Res.readBytes(if (bridge) "files/pay_bridge.wav" else if (sent) "files/pay_sent.wav" else "files/pay_received.wav") }
                .onSuccess { platform.playSound(it) }
        }
    }
}

/** Shown at the root of the app, over everything, while a [Celebrate.Event] is on. */
@Composable
fun CelebrationOverlay() {
    val ev by Celebrate.event.collectAsState()
    val e = ev ?: return
    val color = Color(e.kind.color)
    val pop = remember(e.at) { Animatable(0.3f) }
    val ring = remember(e.at) { Animatable(0f) }
    val sparks = remember(e.at) { Animatable(0f) }
    val fade = remember(e.at) { Animatable(0f) }
    LaunchedEffect(e.at) {
        launch { fade.animateTo(1f, tween(180)) }
        launch { pop.animateTo(1f, spring(dampingRatio = 0.42f, stiffness = 260f)) }
        launch { ring.animateTo(1f, tween(900, easing = FastOutSlowInEasing)) }
        launch { sparks.animateTo(1f, tween(1300, easing = LinearEasing)) }
        delay(if (e.kind == Celebrate.Kind.BRIDGE) 3400 else 2600)
        fade.animateTo(0f, tween(300))
        Celebrate.dismiss()
    }
    Box(
        Modifier.fillMaxSize().graphicsLayer { alpha = fade.value }.background(Color(0xE6080D17))
            .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) { Celebrate.dismiss() },
        contentAlignment = Alignment.Center,
    ) {
        if (e.kind == Celebrate.Kind.BRIDGE) { BridgeCelebration(e, pop.value, sparks.value); return@Box }
        Canvas(Modifier.size(320.dp)) {
            val c = Offset(size.width / 2, size.height / 2)
            val r0 = size.minDimension * 0.2f
            for (k in 0..2) {
                val t = (ring.value - k * 0.18f).coerceIn(0f, 1f)
                if (t > 0f) drawCircle(color.copy(alpha = (1f - t) * 0.6f), radius = r0 + t * size.minDimension * 0.32f, center = c,
                    style = Stroke(width = (6f - k * 1.5f) * density))
            }
            val n = 18
            for (i in 0 until n) {
                val a = (i * 2 * kotlin.math.PI / n + (i % 3) * 0.2).toFloat()
                val dist = r0 + sparks.value * size.minDimension * (0.34f + (i % 4) * 0.04f)
                val alpha = (1f - sparks.value).coerceIn(0f, 1f)
                drawCircle((if (i % 2 == 0) color else Color.White).copy(alpha = alpha), radius = (3.5f - (i % 3)) * density,
                    center = Offset(c.x + cos(a) * dist, c.y + sin(a) * dist))
            }
        }
        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
            Box(Modifier.size(120.dp).graphicsLayer { scaleX = pop.value; scaleY = pop.value }
                    .clip(CircleShape).background(color.copy(alpha = 0.2f)), contentAlignment = Alignment.Center) {
                Box(Modifier.size(84.dp).clip(CircleShape).background(Color(0xFF131C2D)).border(3.dp, color, CircleShape),
                    contentAlignment = Alignment.Center) {
                    androidx.compose.material3.Text(e.kind.symbol, color = color, fontSize = 40.sp)
                }
            }
            Spacer(Modifier.height(18.dp))
            Text(e.kind.title, style = MaterialTheme.typography.titleLarge, color = TextMain)
            Spacer(Modifier.height(6.dp))
            androidx.compose.material3.Text(e.line, style = MaterialTheme.typography.titleMedium, color = color,
                textAlign = TextAlign.Center, modifier = Modifier.padding(horizontal = 24.dp))
        }
    }
}

/**
 * The bridge's celebration (1.8.13, Android's, Kilombino TG 20427): an original drawing, made here in
 * code. Two shores, this chain's gold coin on the left and the SHA-256 side's silver coin on the right;
 * an arch bridge draws itself between them, a bolt of lightning runs over it and lands on the far
 * coin, which flashes, and gold and silver confetti falls. [t] runs 0 → 1 over ~1.3 s.
 */
@Composable
private fun BridgeCelebration(e: Celebrate.Event, pop: Float, t: Float) {
    Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
        BridgeArt(t, Modifier.size(300.dp, 190.dp).graphicsLayer { scaleX = 0.85f + 0.15f * pop; scaleY = 0.85f + 0.15f * pop })
        Spacer(Modifier.height(14.dp))
        Text(e.kind.title, style = MaterialTheme.typography.titleLarge, color = TextMain)
        Spacer(Modifier.height(6.dp))
        androidx.compose.material3.Text(e.line, style = MaterialTheme.typography.titleMedium, color = Color(e.kind.color),
            textAlign = TextAlign.Center, modifier = Modifier.padding(horizontal = 24.dp))
    }
}

/** One frame of the bridge drawing at time [t] (0 → 1). */
@Composable
internal fun BridgeArt(t: Float, modifier: Modifier = Modifier) {
    val gold = Color(0xFFF5B83D); val silver = Color(0xFFC9D3E3); val deep = Color(0xFF131C2D)
    Canvas(modifier) {
        val w = size.width; val h = size.height; val d = density
        val left = Offset(w * 0.14f, h * 0.62f); val right = Offset(w * 0.86f, h * 0.62f)
        val r = h * 0.15f
        // the water and the two shores
        for (k in 0..2) {
            val y = h * (0.86f + k * 0.045f)
            val p = androidx.compose.ui.graphics.Path().apply {
                moveTo(0f, y)
                var x = 0f
                while (x <= w) { val nx = x + w / 12; quadraticTo(x + w / 24, y + (if (((x / (w / 12)).toInt() + k) % 2 == 0) -4f else 4f) * d, nx, y); x = nx }
            }
            drawPath(p, Color(0xFF278BF5).copy(alpha = 0.35f - k * 0.09f), style = Stroke(width = 2f * d))
        }
        drawRect(Color(0xFF1E2A40), topLeft = Offset(0f, h * 0.74f), size = androidx.compose.ui.geometry.Size(w * 0.24f, h * 0.1f))
        drawRect(Color(0xFF1E2A40), topLeft = Offset(w * 0.76f, h * 0.74f), size = androidx.compose.ui.geometry.Size(w * 0.24f, h * 0.1f))
        // the arch, drawn from the left as t grows, with its hangers
        val build = (t / 0.45f).coerceIn(0f, 1f)
        val archTop = h * 0.2f
        fun arch(u: Float) = Offset(left.x + (right.x - left.x) * u, h * 0.74f - (h * 0.74f - archTop) * 4 * u * (1 - u))
        val path = androidx.compose.ui.graphics.Path()
        val steps = 48
        for (i in 0..(steps * build).toInt()) { val o = arch(i / steps.toFloat()); if (i == 0) path.moveTo(o.x, o.y) else path.lineTo(o.x, o.y) }
        drawPath(path, gold.copy(alpha = 0.95f), style = Stroke(width = 5f * d, cap = androidx.compose.ui.graphics.StrokeCap.Round))
        drawLine(gold.copy(alpha = 0.6f * build), Offset(left.x, h * 0.74f), Offset(left.x + (right.x - left.x) * build, h * 0.74f), strokeWidth = 3f * d)
        for (i in 1..7) {
            val u = i / 8f
            if (u > build) break
            val o = arch(u)
            drawLine(gold.copy(alpha = 0.45f), o, Offset(o.x, h * 0.74f), strokeWidth = 1.5f * d)
        }
        // the coins: gold on this side, silver on the SHA-256 side
        fun coin(c: Offset, col: Color, glow: Float) {
            if (glow > 0f) drawCircle(col.copy(alpha = 0.35f * glow), radius = r * (1.2f + 0.8f * glow), center = c)
            drawCircle(deep, radius = r, center = c)
            drawCircle(col, radius = r, center = c, style = Stroke(width = 3.5f * d))
            drawCircle(col.copy(alpha = 0.5f), radius = r * 0.72f, center = c, style = Stroke(width = 1.5f * d))
        }
        val land = ((t - 0.75f) / 0.25f).coerceIn(0f, 1f)
        coin(left, gold, if (t < 0.2f) 1f - t / 0.2f else 0f)
        coin(right, silver, if (land > 0f) 1f - land * 0.6f else 0f)
        // a B and a # mark, drawn as strokes (no font needed)
        val b = left
        drawLine(gold, Offset(b.x - r * 0.18f, b.y - r * 0.5f), Offset(b.x - r * 0.18f, b.y + r * 0.5f), strokeWidth = 3f * d)
        drawArc(gold, -90f, 180f, false, topLeft = Offset(b.x - r * 0.35f, b.y - r * 0.5f), size = androidx.compose.ui.geometry.Size(r * 0.7f, r * 0.5f), style = Stroke(width = 3f * d))
        drawArc(gold, -90f, 180f, false, topLeft = Offset(b.x - r * 0.35f, b.y), size = androidx.compose.ui.geometry.Size(r * 0.8f, r * 0.5f), style = Stroke(width = 3f * d))
        val s2 = right
        for (k in listOf(-0.2f, 0.2f)) {
            drawLine(silver, Offset(s2.x + k * r - r * 0.1f, s2.y - r * 0.45f), Offset(s2.x + k * r + r * 0.1f, s2.y + r * 0.45f), strokeWidth = 2.5f * d)
            drawLine(silver, Offset(s2.x - r * 0.45f, s2.y + k * r), Offset(s2.x + r * 0.45f, s2.y + k * r), strokeWidth = 2.5f * d)
        }
        // the bolt running over the arch, with a fading tail
        val run = ((t - 0.35f) / 0.45f).coerceIn(0f, 1f)
        if (run in 0.001f..0.999f) {
            for (k in 0..5) {
                val u = (run - k * 0.035f).coerceIn(0f, 1f)
                val o = arch(u).let { Offset(it.x, it.y - 10f * d) }
                drawCircle(gold.copy(alpha = 0.9f - k * 0.15f), radius = (7f - k) * d, center = o)
            }
            val o = arch(run).let { Offset(it.x, it.y - 10f * d) }
            val bolt = androidx.compose.ui.graphics.Path().apply {
                moveTo(o.x + 4 * d, o.y - 16 * d); lineTo(o.x - 5 * d, o.y + 1 * d); lineTo(o.x + 1 * d, o.y + 1 * d)
                lineTo(o.x - 4 * d, o.y + 16 * d); lineTo(o.x + 6 * d, o.y - 3 * d); lineTo(o.x, o.y - 3 * d); close()
            }
            drawPath(bolt, Color.White)
        }
        // confetti once it lands: gold and silver, falling and fading
        if (land > 0f) {
            for (i in 0 until 26) {
                val x0 = w * (0.08f + 0.84f * ((i * 37) % 26) / 26f)
                val y = h * 0.05f + land * h * (0.35f + 0.5f * ((i * 11) % 7) / 7f)
                val a = (1f - land * 0.8f).coerceIn(0f, 1f)
                val c = if (i % 2 == 0) gold else silver
                rotate((i * 29f + land * 200f), Offset(x0, y)) {
                    drawRect(c.copy(alpha = a), topLeft = Offset(x0 - 3 * d, y - 1.5f * d), size = androidx.compose.ui.geometry.Size(6 * d, 3 * d))
                }
            }
        }
    }
}
