package com.alphaassets.wfa.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.progressSemantics
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.alphaassets.core.Look
import com.alphaassets.core.Settings
import com.alphaassets.core.Tone
import com.alphaassets.wfa.R
import com.alphaassets.wfa.design.Gap
import com.alphaassets.wfa.design.Icons
import com.alphaassets.wfa.design.MainButton
import com.alphaassets.wfa.design.Page
import com.alphaassets.wfa.design.Problem
import com.alphaassets.wfa.design.QuietButton
import com.alphaassets.wfa.design.Shades
import com.alphaassets.wfa.design.Sheet
import com.alphaassets.wfa.design.Sign
import com.alphaassets.wfa.design.Words
import com.alphaassets.wfa.design.color
import com.alphaassets.wfa.design.shades

fun lookName(set: String?): Int = when (set) { Look.GREEN -> R.string.look_green; Look.MONO -> R.string.look_mono; Look.OWN -> R.string.look_own; else -> R.string.look_blue }

/** Everyone picks their own: one of three ready sets, or two or three colors, and the app works out the rest so that every word can be read. [onDone]: right after the first sign-in, instead of the way back. */
@Composable
fun Colors(onBack: (() -> Unit)?, onDone: (() -> Unit)? = null) {
    val wallet = LocalWallet.current
    val settings by wallet.settings.collectAsStateWithLifecycle()
    val doing = rememberDoing()
    val now = settings.look?.read() ?: Look()
    /** The last own colors, also after trying a ready set. */
    var own by rememberSaveable { mutableStateOf(now.takeIf { it.set == Look.OWN }?.colors?.map { it.rgb } ?: listOf(0x7A3FA8, 0x35C3B1)) }
    var picking by rememberSaveable { mutableIntStateOf(-1) }
    fun choose(look: Look) = doing.go({ wallet.choose(look) })
    fun mine(colors: List<Int>) { own = colors; choose(Look(Look.OWN, colors.map(::Tone))) }
    Page(stringResource(if (onDone == null) R.string.colors else R.string.pick_colors), onBack, foot = { if (onDone != null) { MainButton(stringResource(R.string.go_on), onDone); Gap(12) } }) {
        if (onDone != null) Words(stringResource(R.string.pick_colors_text), 15, 500, shades.sub, Modifier.padding(bottom = 12.dp), line = 21)
        Problem(doing.problem, Modifier.padding(bottom = 12.dp))
        Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min).clip(RoundedCornerShape(16.dp)).background(shades.panel).padding(4.dp)) {
            for ((shade, name) in listOf(Settings.Shade.AUTO to R.string.like_the_phone, Settings.Shade.LIGHT to R.string.light, Settings.Shade.DARK to R.string.dark)) {
                val on = settings.shade == shade
                Box(Modifier.weight(1f).fillMaxHeight().clip(RoundedCornerShape(12.dp)).background(if (on) shades.accent else Color.Transparent).selectable(on, role = Role.RadioButton) { doing.go({ wallet.set { it.copy(shade = shade) } }) }.heightIn(48.dp).padding(6.dp), Alignment.Center) {
                    Words(stringResource(name), 14, 700, if (on) shades.onAccent else shades.ink, lines = 2, align = TextAlign.Center)
                }
            }
        }
        Gap(14)
        for (set in Look.READY) { Choice(Look(set), stringResource(lookName(set)), now.set == set) { choose(Look(set)) }; Gap(10) }
        Choice(Look(Look.OWN, own.map(::Tone)), stringResource(R.string.look_own), now.set == Look.OWN) { mine(own) }
        if (now.set == Look.OWN) {
            Gap(10)
            Words(stringResource(R.string.own_text), 15, 500, shades.sub, Modifier.padding(horizontal = 4.dp), line = 21)
            Gap(10)
            Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(8.dp)) {
                One(stringResource(R.string.own_cards), own[0], Modifier.weight(1f)) { picking = 0 }
                One(stringResource(R.string.own_buttons), own[1], Modifier.weight(1f)) { picking = 1 }
                One(stringResource(R.string.own_background), own.getOrNull(2), Modifier.weight(1f)) { picking = 2 }
            }
        }
        Gap(if (onDone == null) 28 else 14)
    }
    if (picking in 0..2) {
        val start = own.getOrNull(picking) ?: if (shades.night) shades.palette.bg.rgb else 0xDCE6F4
        Picker(stringResource(listOf(R.string.own_cards, R.string.own_buttons, R.string.own_background)[picking]), start, { picking = -1 }, if (picking == 2 && own.size > 2) ({ mine(own.take(2)); picking = -1 }) else null) { rgb ->
            mine(own.toMutableList().also { if (picking < it.size) it[picking] = rgb else it.add(rgb) })
        }
    }
}

/** A set as it will look: its page, two cards behind, the open card and the button. */
@Composable
private fun Choice(look: Look, name: String, on: Boolean, onPick: () -> Unit) {
    val night = shades.night
    val s = remember(look, night) { Shades(if (night) look.night else look.day) }
    val shape = RoundedCornerShape(20.dp)
    Row(Modifier.fillMaxWidth().clip(shape).background(s.bg).border(if (on) 3.dp else 1.5.dp, if (on) shades.accent else shades.line, shape).selectable(on, role = Role.RadioButton, onClick = onPick).padding(14.dp).heightIn(96.dp), Arrangement.spacedBy(14.dp), Alignment.CenterVertically) {
        Mini(s, Modifier.size(132.dp, 92.dp))
        Words(name, 16, 700, s.ink, Modifier.weight(1f), line = 22)
        if (on) Box(Modifier.size(28.dp).clip(RoundedCornerShape(10.dp)).background(s.accent), Alignment.Center) { Sign(Icons.check, 18, s.onAccent) }
    }
}

/** A wallet in small: two cards behind, the open one with its two lines, and the button. */
@Composable
private fun Mini(s: Shades, modifier: Modifier) = BoxWithConstraints(modifier.clearAndSetSemantics { }) {
    val step = maxHeight * .174f
    for (i in 0..2) { val card = if (i == 2) s.front else s.back(4 - i * 2, 5)
        Box(Modifier.offset(y = step * i).fillMaxWidth().height(if (i == 2) maxHeight - step * 2 else step * 2.5f).clip(RoundedCornerShape(11.dp)).background(card.bg)) {
            if (i == 2) Column(Modifier.padding(10.dp, 12.dp)) { Box(Modifier.size(54.dp, 8.dp).clip(RoundedCornerShape(4.dp)).background(card.ink)); Gap(10); Box(Modifier.size(34.dp, 5.dp).clip(RoundedCornerShape(3.dp)).background(card.sub)) }
        } }
    Box(Modifier.align(Alignment.BottomEnd).padding(8.dp).size(28.dp).clip(RoundedCornerShape(10.dp)).background(s.accent), Alignment.Center) { Sign(Icons.plus, 16, s.onAccent) }
}

@Composable
private fun One(name: String, rgb: Int?, modifier: Modifier, onPick: () -> Unit) = Column(modifier.clip(RoundedCornerShape(18.dp)).background(shades.panel).clickable(role = Role.Button, onClick = onPick).padding(8.dp), horizontalAlignment = Alignment.CenterHorizontally) {
    Box(Modifier.fillMaxWidth().height(52.dp).clip(RoundedCornerShape(12.dp)).background(rgb?.let { Tone(it).color } ?: shades.up).border(1.dp, shades.edge, RoundedCornerShape(12.dp)), Alignment.Center) { if (rgb == null) Sign(Icons.plus, 20, shades.sub) }
    Words(name, 13, 700, modifier = Modifier.padding(top = 6.dp, bottom = 2.dp), line = 17, lines = 2, align = androidx.compose.ui.text.style.TextAlign.Center)
}

private val HUES = listOf(25.0, 55.0, 85.0, 130.0, 160.0, 195.0, 230.0, 258.0, 295.0, 345.0)

/** Thirty colors to tap, and three sliders for every other one. The whole app changes along. */
@Composable
private fun Picker(title: String, start: Int, onClose: () -> Unit, onNone: (() -> Unit)?, onPick: (Int) -> Unit) = Sheet(onClose, title) {
    val first = remember { Tone(start).lch }
    var light by remember { mutableFloatStateOf(first.light.toFloat()) }
    var strength by remember { mutableFloatStateOf(first.strength.toFloat()) }
    var hue by remember { mutableFloatStateOf(first.hue.toFloat()) }
    fun tone(l: Float = light, c: Float = strength, h: Float = hue) = Tone.lch(l.toDouble(), c.toDouble(), h.toDouble())
    fun take(l: Float = light, c: Float = strength, h: Float = hue) { light = l; strength = c; hue = h; onPick(tone().rgb) }
    Mini(shades, Modifier.align(Alignment.CenterHorizontally).size(220.dp, 104.dp))
    Gap(14)
    val grid = remember { listOf(.36 to .11, .54 to .15, .78 to .13).map { (l, c) -> HUES.map { Tone.lch(l, c, it) } } + listOf((0..9).map { Tone.lch(.16 + .088 * it, .0, 0.0) }) }
    Column(Modifier.fillMaxWidth(), Arrangement.spacedBy(4.dp)) {
        for (row in grid) Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(4.dp)) {
            for (one in row) { val says = one.hex
                Box(Modifier.weight(1f).heightIn(44.dp).clip(RoundedCornerShape(10.dp)).background(one.color).clickable(role = Role.Button) { one.lch.let { take(it.light.toFloat(), it.strength.toFloat(), it.hue.toFloat()) } }.semantics { contentDescription = says }, Alignment.Center) {
                    if (one == tone()) Sign(Icons.check, 18, if (one.luminance > .35) Color.Black else Color.White)
                } }
        }
    }
    Gap(14)
    Slide(stringResource(R.string.hue), hue / 360f, (0..12).map { tone(.68f, .13f, it * 30f).color }) { take(h = it * 360f, c = strength.coerceAtLeast(.05f)) }
    Slide(stringResource(R.string.strength), strength / .25f, (0..6).map { tone(c = it / 6f * .25f).color }) { take(c = it * .25f) }
    Slide(stringResource(R.string.lightness), light, (0..8).map { tone(l = it / 8f).color }) { take(l = it.coerceIn(.05f, .98f)) }
    Gap(8)
    if (onNone != null) { QuietButton(stringResource(R.string.no_own_background), onNone, Modifier.fillMaxWidth()); Gap(8) }
    MainButton(stringResource(R.string.done), onClose)
}

/** A slider over the colors it leads to. */
@Composable
private fun Slide(name: String, value: Float, colors: List<Color>, onSlide: (Float) -> Unit) {
    var wide by remember { mutableIntStateOf(1) }
    val slide by rememberUpdatedState(onSlide)
    Words(name, 14, 600, shades.sub, Modifier.padding(start = 4.dp, top = 6.dp), line = 19)
    Box(Modifier.fillMaxWidth().height(48.dp).onSizeChanged { wide = it.width.coerceAtLeast(1) }
        .pointerInput(Unit) { detectTapGestures { slide((it.x / wide).coerceIn(0f, 1f)) } }
        .pointerInput(Unit) { detectHorizontalDragGestures { change, _ -> change.consume(); slide((change.position.x / wide).coerceIn(0f, 1f)) } }
        .semantics { contentDescription = name; setProgress { slide(it.coerceIn(0f, 1f)); true } }.progressSemantics(value.coerceIn(0f, 1f)), Alignment.CenterStart) {
        Box(Modifier.fillMaxWidth().height(26.dp).clip(RoundedCornerShape(10.dp)).drawBehind {
            // From one color to the next, piece by piece: one gradient of all of them is more than some graphics chips take.
            val piece = size.width / (colors.size - 1)
            for (i in 0 until colors.lastIndex) drawRect(Brush.horizontalGradient(listOf(colors[i], colors[i + 1]), piece * i, piece * (i + 1)), Offset(piece * i, 0f), Size(piece + 1f, size.height))
        }.border(1.dp, shades.edge, RoundedCornerShape(10.dp)))
        val at = with(LocalDensity.current) { (wide * value.coerceIn(0f, 1f)).toDp() }
        Box(Modifier.offset(x = (at - 7.dp).coerceAtLeast(0.dp)).width(14.dp).height(40.dp).clip(RoundedCornerShape(7.dp)).background(shades.ink).border(3.dp, shades.bg, RoundedCornerShape(7.dp)))
    }
}
