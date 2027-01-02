package com.alphaassets.wfa.design

import android.app.Activity
import android.content.Context
import android.graphics.Typeface
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.text.selection.LocalTextSelectionColors
import androidx.compose.foundation.text.selection.TextSelectionColors
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.ExperimentalTextApi
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import androidx.core.view.WindowCompat
import com.alphaassets.core.Look
import com.alphaassets.core.Money
import com.alphaassets.core.Palette
import com.alphaassets.core.Settings
import com.alphaassets.core.Skin
import com.alphaassets.core.Tone
import com.alphaassets.core.Tongue
import com.alphaassets.wfa.R
import java.io.File
import java.math.BigDecimal

val Tone.color: Color get() = Color(0xFF000000L or rgb.toLong())

/** The colors of the moment, under the design's own names (see Palette in core). */
@Immutable
class Shades(val palette: Palette) {
    val night = palette.night
    val bg = palette.bg.color; val panel = palette.panel.color; val up = palette.up.color; val line = palette.line.color; val rest = palette.rest.color; val edge = palette.edge.color
    val quiet = palette.quiet.color; val ink = palette.ink.color; val sub = palette.sub.color; val word = palette.word.color; val accent = palette.accent.color; val onAccent = palette.onAccent.color
    val mark = palette.mark.color; val needs = palette.needs.color; val wants = palette.wants.color
    val plus = palette.plus.color; val short = palette.short.color
    val front = CardShades(palette.front)
    val leather = palette.leather.color; val leatherLow = palette.leatherLow.color; val onLeather = palette.onLeather.color; val onLeatherSub = palette.onLeatherSub.color
    fun back(fromFront: Int, count: Int) = CardShades(palette.back(fromFront, count))

    /** The color of what is left over: green, red when it is missing, and none of them at zero. */
    fun left(amount: BigDecimal): Color = when (amount.signum()) { 1 -> plus; -1 -> short; else -> ink }
    /** The same on the wallet. */
    fun leftOnLeather(amount: BigDecimal): Color = when (amount.signum()) { 1 -> palette.leatherPlus.color; -1 -> palette.leatherShort.color; else -> onLeather }
}

@Immutable
class CardShades(skin: Skin) { val bg = skin.bg.color; val ink = skin.ink.color; val sub = skin.sub.color; val act = skin.act.color }

private val LocalShades = staticCompositionLocalOf { Shades(Look().night) }

/** `shades.accent`, `shades.panel`, … anywhere in a screen. */
val shades: Shades @Composable @ReadOnlyComposable get() = LocalShades.current

private val WEIGHTS = listOf(500, 600, 700, 800)

@OptIn(ExperimentalTextApi::class)
private val manrope = FontFamily(WEIGHTS.map { Font(R.font.manrope, FontWeight(it), variationSettings = FontVariation.Settings(FontVariation.weight(it))) })

private var arabic: Map<Int, Typeface>? = null
private var families: Map<Int, FontFamily> = emptyMap()

/** Manrope for an Arabic page. It has no Arabic letters, the phone's own font lends them, and that one only gives its bold ones to a typeface which says itself how strong it is. */
fun arabicFaces(context: Context): Map<Int, Typeface> = arabic ?: run {
    val bytes = context.resources.openRawResource(R.font.manrope).use { it.readBytes() }
    val file = File(context.codeCacheDir, "manrope.ttf").apply { if (length() != bytes.size.toLong()) writeBytes(bytes) }
    WEIGHTS.associateWith { Typeface.Builder(file).setFontVariationSettings("'wght' $it").setWeight(it).build() }.also { faces -> arabic = faces; families = faces.mapValues { FontFamily(it.value) } }
}

/** English runs from left to right, also when an Arabic name comes first. A text without any English in it runs its own way. In the Arabic app an Arabic word makes a line run its way, and figures and names in Latin letters keep theirs. */
fun facing(text: String): TextDirection = if (Tongue.now.rtl) (if (Money.runsArabic(text)) TextDirection.Rtl else TextDirection.Ltr) else if (text.any { it in 'A'..'Z' || it in 'a'..'z' }) TextDirection.Ltr else TextDirection.Content

/** [tight] is the design's letter spacing, in hundredths of the size. Figures always have digits of one width. */
fun type(size: Int, weight: Int = 600, line: Int = 0, tight: Float = 0f, way: TextDirection = TextDirection.Content): TextStyle = TextStyle(
    fontFamily = families[weight].takeIf { Tongue.now.rtl } ?: manrope, fontSize = size.sp, fontWeight = FontWeight(weight), lineHeight = (if (line > 0) line else (size * 1.36f).toInt()).sp, letterSpacing = (tight / 100).em,
    fontFeatureSettings = "tnum", textDirection = way)

@Composable
fun WalletTheme(look: Look, shade: Settings.Shade, content: @Composable () -> Unit) {
    val dark = when (shade) { Settings.Shade.AUTO -> isSystemInDarkTheme(); Settings.Shade.DARK -> true; Settings.Shade.LIGHT -> false }
    val shades = remember(look, dark) { Shades(if (dark) look.night else look.day) }
    val scheme = remember(shades) { with(shades) {
        (if (dark) darkColorScheme() else lightColorScheme()).copy(
            primary = accent, onPrimary = onAccent, primaryContainer = accent, onPrimaryContainer = onAccent, secondary = mark, onSecondary = bg, secondaryContainer = up, onSecondaryContainer = ink,
            tertiary = mark, background = bg, onBackground = ink, surface = bg, onSurface = ink, surfaceVariant = up, onSurfaceVariant = sub, surfaceTint = panel, surfaceContainerLowest = bg,
            surfaceContainerLow = panel, surfaceContainer = panel, surfaceContainerHigh = panel, surfaceContainerHighest = up, outline = edge, outlineVariant = line, inverseSurface = ink,
            inverseOnSurface = bg, inversePrimary = accent, error = ink, onError = bg, scrim = Color.Black)
    } }
    if (Tongue.now.rtl) arabicFaces(LocalContext.current)
    val view = LocalView.current
    if (!view.isInEditMode) SideEffect {
        val window = (view.context as? Activity)?.window ?: return@SideEffect
        WindowCompat.getInsetsController(window, view).run { isAppearanceLightStatusBars = !dark; isAppearanceLightNavigationBars = !dark }
    }
    MaterialTheme(scheme) {
        CompositionLocalProvider(LocalShades provides shades, LocalIndication provides ripple(color = shades.ink),
            LocalTextSelectionColors provides TextSelectionColors(shades.accent, shades.accent.copy(alpha = .35f)), content = content)
    }
}
