package com.kilombino.kilowallet.app.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

// The Android app's palette (ui/Theme.kt, 1.4.4): dark blue panels and text, and one colour per
// part of the wallet — BTC orange, Lightning gold, Kilojoin blue, Ark red.
val Ink = Color(0xFF000000)
// 1.7.7 (Kilombino's mock-ups): navy cards that stand out from a deep blue screen.
val PanelBg = Color(0xFF151F31)
val PanelSoft = Color(0xFF1B2740)
val Line = Color(0x2E278BF5)
val TextMain = Color(0xFFE4EAF4)
val TextSoft = Color(0xFFA7B4C8)
val TextFaint = Color(0xFF6B7A92)
/** The screen behind the cards: deep blue, a little lighter at the top. */
val ScreenTop = Color(0xFF111A2B)
val ScreenBottom = Color(0xFF080D17)
val ScreenBrush: androidx.compose.ui.graphics.Brush
    get() = androidx.compose.ui.graphics.Brush.verticalGradient(listOf(ScreenTop, ScreenBottom))
val CardBrush: androidx.compose.ui.graphics.Brush
    get() = androidx.compose.ui.graphics.Brush.verticalGradient(listOf(Color(0xFF1A2539), Color(0xFF131C2D)))
val PillShape = androidx.compose.foundation.shape.RoundedCornerShape(50)
/** The general accent, BTC's orange (named for the app's first colour, as on Android). */
val Purple = Color(0xFFF7931A)
val Orange = Color(0xFFF7931A)
val Good = Color(0xFF34D399)
/** Lightning (its tab). */
val LnGold = Color(0xFFF5B83D)
/** Kilojoin (its tab). */
val PoolBlue = Color(0xFF278BF5)
/** Ark (its tab): a crimson apart from the error red. */
val ArkRed = Color(0xFFE5484D)
val Warn = Color(0xFFFFC53D)
val Bad = Color(0xFFFF5D5D)

/** Sans-serif for the app's text (1.7.7); hashes and addresses ask for monospace where shown. */
private val mono = FontFamily.SansSerif

private val typo = Typography(
    displayLarge = TextStyle(fontFamily = mono, fontSize = 40.sp, fontWeight = FontWeight.Bold),
    headlineMedium = TextStyle(fontFamily = mono, fontSize = 28.sp, fontWeight = FontWeight.Bold),
    titleLarge = TextStyle(fontFamily = mono, fontSize = 20.sp, fontWeight = FontWeight.Bold),
    titleMedium = TextStyle(fontFamily = mono, fontSize = 15.sp, fontWeight = FontWeight.SemiBold),
    titleSmall = TextStyle(fontFamily = mono, fontSize = 14.sp, fontWeight = FontWeight.SemiBold),
    bodyLarge = TextStyle(fontFamily = mono, fontSize = 15.sp),
    bodyMedium = TextStyle(fontFamily = mono, fontSize = 14.sp),
    bodySmall = TextStyle(fontFamily = mono, fontSize = 12.sp),
    labelLarge = TextStyle(fontFamily = mono, fontSize = 14.sp, fontWeight = FontWeight.Bold, letterSpacing = 0.5.sp),
    labelSmall = TextStyle(fontFamily = mono, fontSize = 11.sp, fontWeight = FontWeight.SemiBold, letterSpacing = 0.6.sp),
)

@Composable
fun KilowalletTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = darkColorScheme(
            primary = Purple, background = ScreenBottom, surface = PanelBg,
            onPrimary = Ink, onBackground = TextMain, onSurface = TextMain,
            surfaceVariant = PanelSoft, onSurfaceVariant = TextSoft, outline = TextFaint,
            error = Bad,
        ),
        typography = typo,
        content = content,
    )
}
