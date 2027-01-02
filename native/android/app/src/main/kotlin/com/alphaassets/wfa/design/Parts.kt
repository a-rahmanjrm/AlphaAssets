package com.alphaassets.wfa.design

import android.os.Build
import android.view.View
import android.view.Window
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.progressSemantics
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicSecureTextField
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.foundation.text.input.InputTransformation
import androidx.compose.foundation.text.input.KeyboardActionHandler
import androidx.compose.foundation.text.input.TextFieldDecorator
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.TextObfuscationMode
import androidx.compose.foundation.text.input.maxLengthReject
import androidx.compose.foundation.text.input.maxLengthTrim
import androidx.compose.foundation.text.modifiers.TextAutoSizeLayoutScope
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Text
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.autofill.ContentType
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.contentType
import androidx.compose.ui.semantics.editableText
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.DialogWindowProvider
import com.alphaassets.core.Money
import com.alphaassets.core.Tongue
import com.alphaassets.wfa.R
import java.math.BigDecimal
import kotlin.math.roundToInt

/** The color words have when nothing else is said: the page's, or a card's own. */
val LocalInk = compositionLocalOf { Color.Unspecified }

/** [lines]: how many it may take at most. Large text needs twice as many for the same words, and gets smaller where a word wouldn't fit; what has to be on one line stays there. */
@Composable
fun Words(text: String, size: Int, weight: Int = 600, color: Color = Color.Unspecified, modifier: Modifier = Modifier, line: Int = 0, tight: Float = 0f, lines: Int = Int.MAX_VALUE, align: TextAlign? = null) {
    val large = LocalDensity.current.fontScale > 1.3f
    Text(Money.inOrder(Money.tied(text)), modifier, color = pick(color), autoSize = if (large) Whole(size, size * 3 / 5) else null, style = type(size, weight, line, tight, facing(text)), maxLines = if (large && lines in 2..99) lines * 2 else lines, overflow = TextOverflow.Ellipsis, textAlign = side(align))
}

/** Someone else's words exactly as they wrote them, such as a bank message: the first letter decides the direction, also when Latin letters follow. */
@Composable
fun AsWritten(text: String, modifier: Modifier = Modifier) = Text(text, modifier, color = pick(Color.Unspecified), style = type(14, 500, 21, way = TextDirection.Content))

/** A message as WhatsApp will show it: *…* is bold there. All of it runs the way the app's language does. */
@Composable
fun Message(text: String, modifier: Modifier = Modifier) = Text(buildAnnotatedString {
    var at = 0
    for (bold in BOLD.findAll(text)) { append(text.substring(at, bold.range.first)); withStyle(type(15, 800).toSpanStyle()) { append(bold.groupValues[1]) }; at = bold.range.last + 1 }
    append(text.substring(at))
}, modifier, color = pick(Color.Unspecified), style = type(15, 500, 22, way = if (Tongue.now.rtl) TextDirection.Rtl else TextDirection.Ltr))
private val BOLD = Regex("\\*([^*\n]+)\\*")

/** Start and end are the page's, not the line's: on a page from right to left a name in Latin letters begins at the right too. */
@Composable
private fun side(align: TextAlign?): TextAlign? = if (LocalLayoutDirection.current == LayoutDirection.Ltr) align else when (align) { null, TextAlign.Unspecified, TextAlign.Start -> TextAlign.Right; TextAlign.End -> TextAlign.Left; else -> align }

@Composable
private fun pick(color: Color): Color = if (color != Color.Unspecified) color else LocalInk.current.let { if (it != Color.Unspecified) it else shades.ink }

/** Words that have to stay on one line: where they wouldn't fit they get a little smaller, down to [least]. What doesn't fit even then ends in "…", so that nobody takes it for the whole. */
@Composable
fun OneLine(text: String, size: Int, least: Int, weight: Int, color: Color, modifier: Modifier = Modifier, align: TextAlign = TextAlign.Center, tight: Float = 0f) =
    BasicText(Money.inOrder(text), modifier, style = type(size, weight, tight = tight, way = facing(text)).copy(color = pick(color), textAlign = side(align) ?: align), overflow = TextOverflow.Ellipsis, maxLines = 1, softWrap = false, autoSize = TextAutoSize.StepBased(least.sp, size.sp, .5.sp))

/** What a page, a sheet or a part of them is called. It takes the lines it needs, but none of its words is torn: where the longest one wouldn't fit, all of them get a little smaller. */
@Composable
fun Heading(text: String, size: Int, modifier: Modifier = Modifier, line: Int = size + 8, tight: Float = -1f, align: TextAlign = TextAlign.Unspecified) =
    BasicText(Money.inOrder(Money.tied(text)), modifier.semantics { heading() }, style = type(size, 800, tight = tight, way = facing(text)).copy(color = pick(Color.Unspecified), lineHeight = (line.toFloat() / size).em, textAlign = side(align) ?: align), autoSize = Whole(size, size * 3 / 5))

/** The biggest size at which every line ends between two words. Where not even [least] is small enough, as with a long web address, nothing gets smaller. */
private data class Whole(val size: Int, val least: Int) : TextAutoSize {
    override fun TextAutoSizeLayoutScope.getFontSize(constraints: Constraints, text: AnnotatedString): TextUnit = ((size downTo least).firstOrNull { !torn(performLayout(constraints, text, it.sp)) } ?: size).sp

    private fun torn(all: TextLayoutResult) = (0 until all.lineCount - 1).any { line ->
        val (text, end) = all.layoutInput.text to all.getLineEnd(line)
        end in 1 until text.length && !text[end - 1].isWhitespace() && text[end - 1] !in "-–—/" && !text[end].isWhitespace()
    }
}

/** A big figure: the cents smaller, and everything smaller when it wouldn't fit. */
@Composable
fun Figure(value: BigDecimal?, size: Int, cents: Int, modifier: Modifier = Modifier, color: Color = Color.Unspecified, tight: Float = -4f) {
    val text = if (value == null) AnnotatedString("–") else remember(value, size, cents) {
        val (whole, rest) = Money.parts(value)
        buildAnnotatedString { append(whole); withStyle(SpanStyle(fontSize = (cents.toFloat() / size).em, letterSpacing = (-.01f).em)) { append(rest) } }
    }
    BasicText(text, modifier, style = type(size, 800, size + 8, tight, TextDirection.Ltr).copy(color = pick(color), textAlign = side(null) ?: TextAlign.Unspecified), maxLines = 1, softWrap = false, autoSize = TextAutoSize.StepBased(14.sp, size.sp, 1.sp))
}

@Composable
fun Sign(icon: ImageVector, size: Int = 24, color: Color = Color.Unspecified, modifier: Modifier = Modifier, says: String? = null) = Icon(icon, says, modifier.size(size.dp), tint = pick(color))

/** A round-cornered area that takes a tap of at least 48 dp and says what it does. */
@Composable
fun IconButton(icon: ImageVector, says: String, onClick: () -> Unit, modifier: Modifier = Modifier, size: Int = 24, color: Color = Color.Unspecified, enabled: Boolean = true, badge: Int = 0) = Box(
    modifier.size(48.dp).clip(RoundedCornerShape(16.dp)).clickable(enabled, says, Role.Button, onClick = onClick).semantics { contentDescription = says }, Alignment.Center) {
    Sign(icon, size, if (enabled) color else shades.rest)
    if (badge > 0) Badge(badge, Modifier.align(Alignment.TopEnd).offset((-3).dp, 4.dp))
}

/** A count on the corner of a picture. [says]: how it is read out, when nothing around it does. */
@Composable
fun Badge(count: Int, modifier: Modifier = Modifier, says: String = "") = Box(modifier.clearAndSetSemantics { if (says.isNotEmpty()) contentDescription = says }.defaultMinSize(20.dp, 20.dp).clip(RoundedCornerShape(7.dp)).background(shades.accent).padding(horizontal = 5.dp), Alignment.Center) {
    // It has to leave the picture it sits on in sight.
    UpTo(1.3f) { Words(if (count > 99) "99+" else "$count", 12, 800, shades.onAccent, line = 20) }
}

/** Words, and a figure at the end of their line. Where big text would leave the words too little room, the figure goes under them. [middle]: each in the middle of the other's height. */
@Composable
fun Beside(figure: @Composable () -> Unit, modifier: Modifier = Modifier, middle: Boolean = false, words: @Composable () -> Unit) = Layout(listOf(words, figure), modifier) { (start, end), limits ->
    val (text, value) = start.first() to end.firstOrNull()
    val gap = 12.dp.roundToPx()
    val line = text.maxIntrinsicWidth(Constraints.Infinity)
    val full = value?.maxIntrinsicWidth(Constraints.Infinity) ?: 0
    val wide = if (limits.hasBoundedWidth) limits.maxWidth else line + gap + full
    val (least, rest) = wide / 2 to wide - gap - full
    val space = when {
        value == null -> wide
        rest >= line || rest >= least && rest >= text.minIntrinsicWidth(Constraints.Infinity) -> rest      // the figure keeps to one line
        line + gap + maxOf(least, value.minIntrinsicWidth(Constraints.Infinity)) <= wide -> line           // a short name with a long text at its end
        else -> wide
    }
    val under = value != null && space == wide
    val first = text.measure(Constraints(maxWidth = space))
    val second = value?.measure(Constraints(maxWidth = if (under) wide else wide - gap - space))
    val high = if (under) first.height + second!!.height else maxOf(first.height, second?.height ?: 0)
    layout(wide, high) {
        first.placeRelative(0, if (middle && !under) (high - first.height) / 2 else 0)
        second?.placeRelative(wide - second.width, if (under) first.height else if (middle) (high - second.height) / 2 else 0)
    }
}

/** Buttons in one line, each as wide and as high as the others. Where big text would need more than two lines in one of them, they stand under each other. */
@Composable
fun Abreast(modifier: Modifier = Modifier, buttons: @Composable () -> Unit) = Layout(buttons, modifier.fillMaxWidth()) { all, limits ->
    val gap = 8.dp.roundToPx()
    val wide = limits.maxWidth
    val part = (wide - gap * (all.size - 1)) / all.size.coerceAtLeast(1)
    val line = all.all { it.minIntrinsicWidth(Constraints.Infinity) <= part && it.maxIntrinsicWidth(Constraints.Infinity) * 5 <= part * 7 }
    val each = if (line) part else wide
    val high = if (line) all.maxOfOrNull { it.maxIntrinsicHeight(each) } ?: 0 else 0
    val put = all.map { it.measure(Constraints(minWidth = each, maxWidth = each, minHeight = high)) }
    layout(wide, if (line) put.maxOfOrNull { it.height } ?: 0 else put.sumOf { it.height } + gap * (put.size - 1)) {
        var at = 0
        put.forEach { if (line) { it.placeRelative(at, 0); at += part + gap } else { it.placeRelative(0, at); at += it.height + gap } }
    }
}

/** The height there is between the phone's own bars. */
@Composable
fun room(): Dp {
    val bars = WindowInsets.systemBars.union(WindowInsets.displayCutout)
    return with(LocalDensity.current) { (LocalWindowInfo.current.containerSize.height - bars.getTop(this) - bars.getBottom(this)).toDp() }
}

/** A height or text size that suits the phone: [full] on a tall one, as designed, and down to [least] on a low one, so that a page still shows all it has. */
@Composable
fun fit(least: Int, full: Int): Int = (least + (full - least) * ((room() - 700.dp) / 130.dp).coerceIn(0f, 1f)).roundToInt()

/** Lower than the design's smallest sizes are made for: an older long phone with a bar of buttons. */
val low: Boolean @Composable get() = room() < 700.dp

/** So low that a page can't show everything at once whatever the sizes: small old phones, big display sizes, a phone on its side. */
val tiny: Boolean @Composable get() = room() < 650.dp

/** A small phone with large text: what has to stay in sight there can't grow with it. */
val crowded: Boolean @Composable get() = tiny && LocalDensity.current.fontScale > 1.3f

/** What is in here grows with the phone's text size, but only up to [most]. */
@Composable
fun UpTo(most: Float, content: @Composable () -> Unit) {
    val density = LocalDensity.current
    CompositionLocalProvider(LocalDensity provides Density(density.density, density.fontScale.coerceAtMost(most)), content)
}

/** So narrow that words need every bit of it: a small old phone, or the screen zoom turned up. */
val narrow: Boolean @Composable get() = with(LocalDensity.current) { LocalWindowInfo.current.containerSize.width.toDp() } < 350.dp

/** The one filled button of a screen. */
@Composable
fun MainButton(text: String, onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true, busy: Boolean = false, high: Dp = fit(52, 58).dp) {
    val fill by animateColorAsState(if (enabled) shades.accent else shades.up, label = "button")
    Row(modifier.fillMaxWidth().heightIn(high).clip(RoundedCornerShape(18.dp)).background(fill).clickable(enabled && !busy, role = Role.Button, onClick = onClick).padding(horizontal = 16.dp, vertical = 8.dp),
        Arrangement.Center, Alignment.CenterVertically) {
        if (busy) CircularProgressIndicator(Modifier.size(24.dp), color = shades.onAccent, strokeWidth = 3.dp)
        else Words(text, 18, 800, if (enabled) shades.onAccent else shades.sub, align = TextAlign.Center)
    }
}

/** Everything else that can be pressed: a quiet box in the page's own color. */
@Composable
fun QuietButton(text: String, onClick: () -> Unit, modifier: Modifier = Modifier, icon: ImageVector? = null, fill: Color = shades.panel, ink: Color = Color.Unspecified, enabled: Boolean = true, high: Dp = 48.dp) =
    Row(modifier.heightIn(high).clip(RoundedCornerShape(14.dp)).background(if (enabled || fill == shades.panel) fill else shades.up).clickable(enabled, role = Role.Button, onClick = onClick).padding(horizontal = 12.dp, vertical = 6.dp),
        Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally), Alignment.CenterVertically) {
        val color = if (enabled) ink else shades.sub
        if (icon != null) Sign(icon, 18, color)
        Words(text, 15, 700, color, align = TextAlign.Center, lines = 2)
    }

@Composable
fun Chip(text: String, on: Boolean, onClick: () -> Unit, fill: Color = shades.panel) = Box(
    Modifier.heightIn(44.dp).clip(RoundedCornerShape(14.dp)).background(if (on) shades.accent else fill).clickable(role = Role.Tab, onClick = onClick).semantics { selectedState(on) }.padding(horizontal = 15.dp), Alignment.Center) {
    Words(text, 14, 700, if (on) shades.onAccent else shades.ink, lines = 2)
}

private fun androidx.compose.ui.semantics.SemanticsPropertyReceiver.selectedState(on: Boolean) { set(androidx.compose.ui.semantics.SemanticsProperties.Selected, on) }

/** The design's switch: 44 by 26, in a place of 60 by 48 that takes the tap. */
@Composable
fun Toggle(on: Boolean, onChange: (Boolean) -> Unit, says: String, modifier: Modifier = Modifier, enabled: Boolean = true, track: Color = shades.up, edge: Color = shades.edge, knob: Color = shades.sub) = Box(
    modifier.size(60.dp, 48.dp).clip(RoundedCornerShape(14.dp)).toggleable(on, remember { MutableInteractionSource() }, null, enabled, Role.Switch, onChange).semantics { contentDescription = says }.alpha(if (enabled) 1f else .45f), Alignment.Center) { Knob(on, track, edge, knob) }

/** A sentence with its switch: the whole line takes the tap and is read out as one thing. [sub]: what it means. */
@Composable
fun ToggleRow(text: String, on: Boolean, onChange: (Boolean) -> Unit, size: Int = 15, weight: Int = 600, sub: String = "", enabled: Boolean = true) = Row(
    Modifier.fillMaxWidth().heightIn(48.dp).toggleable(on, remember { MutableInteractionSource() }, null, enabled, Role.Switch, onChange), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
    Column(Modifier.weight(1f).padding(vertical = if (LocalDensity.current.fontScale > 1.3f) 8.dp else 4.dp)) {      // rows of several lines stay apart
        Words(text, size, weight, line = size + 6)
        if (sub.isNotEmpty()) Words(sub, 13, 500, shades.sub, line = 18)
    }
    Box(Modifier.size(60.dp, 48.dp).alpha(if (enabled) 1f else .45f), Alignment.Center) { Knob(on) }
}

/** A handle on a line, from 0 to 1. [name] and [says] are what a screen reader hears; [line] is what the handle moves over. */
@Composable
fun Slide(name: String, value: Float, onSlide: (Float) -> Unit, says: String = "", line: @Composable BoxScope.() -> Unit) {
    var wide by remember { mutableIntStateOf(1) }
    val slide by rememberUpdatedState(onSlide)
    Box(Modifier.fillMaxWidth().height(48.dp).onSizeChanged { wide = it.width.coerceAtLeast(1) }
        .pointerInput(Unit) { detectTapGestures { slide((it.x / wide).coerceIn(0f, 1f)) } }
        .pointerInput(Unit) { detectHorizontalDragGestures { change, _ -> change.consume(); slide((change.position.x / wide).coerceIn(0f, 1f)) } }
        .semantics { contentDescription = name; if (says.isNotEmpty()) stateDescription = says; setProgress { slide(it.coerceIn(0f, 1f)); true } }.progressSemantics(value.coerceIn(0f, 1f)), Alignment.CenterStart) {
        line()
        val at = with(LocalDensity.current) { (wide * value.coerceIn(0f, 1f)).toDp() }
        val most = with(LocalDensity.current) { wide.toDp() } - 14.dp
        Box(Modifier.offset(x = (at - 7.dp).coerceIn(0.dp, most.coerceAtLeast(0.dp))).width(14.dp).height(40.dp).clip(RoundedCornerShape(7.dp)).background(shades.ink).border(3.dp, shades.bg, RoundedCornerShape(7.dp)))
    }
}

@Composable
private fun Knob(on: Boolean, track: Color = shades.up, edge: Color = shades.edge, knob: Color = shades.sub) {
    val shift by animateDpAsState(if (on) 20.dp else 5.dp, label = "switch")
    Box(Modifier.size(44.dp, 26.dp).clip(RoundedCornerShape(13.dp)).background(if (on) shades.accent else track).then(if (on) Modifier else Modifier.border(2.dp, edge, RoundedCornerShape(13.dp)))) {
        Box(Modifier.align(Alignment.CenterStart).offset(shift).size(if (on) 19.dp else 16.dp).clip(RoundedCornerShape(10.dp)).background(if (on) shades.onAccent else knob))
    }
}

/** A box of the page: 18 round, in the panel color. */
@Composable
fun Panel(modifier: Modifier = Modifier, inside: PaddingValues = PaddingValues(16.dp, 14.dp), onClick: (() -> Unit)? = null, content: @Composable ColumnScope.() -> Unit) = Column(
    modifier.clip(RoundedCornerShape(18.dp)).background(shades.panel).then(if (onClick != null) Modifier.clickable(role = Role.Button, onClick = onClick) else Modifier).padding(inside), content = content)

/** A line that needs a look: the icon in the accent, the words, and an arrow when it leads somewhere. */
@Composable
fun Notice(text: String, icon: ImageVector, onClick: (() -> Unit)?, modifier: Modifier = Modifier, loud: Boolean = true, more: Int = 0) = Row(
    modifier.fillMaxWidth().heightIn(52.dp).clip(RoundedCornerShape(16.dp)).background(shades.panel).then(if (onClick != null) Modifier.clickable(role = Role.Button, onClick = onClick) else Modifier)
        .padding(start = 10.dp, end = 12.dp, top = fit(5, 8).dp, bottom = fit(5, 8).dp), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
    Box(Modifier.size(32.dp).clip(RoundedCornerShape(11.dp)).background(if (loud) shades.accent else shades.up), Alignment.Center) { Sign(icon, 20, if (loud) shades.onAccent else shades.word) }
    Words(text, 15, 700, modifier = Modifier.weight(1f), line = 20)
    if (more > 0) { val says = stringResource(R.string.and_more, more); Words("+$more", 14, 700, shades.sub, Modifier.semantics { contentDescription = says }, lines = 1) }
    if (onClick != null) Sign(Icons.right, 18, shades.sub)
}

/** One line of a list in the menu. */
@Composable
fun MenuRow(icon: ImageVector, title: String, detail: String = "", onClick: (() -> Unit)? = null, end: @Composable (RowScope.() -> Unit)? = null) = Row(
    Modifier.fillMaxWidth().heightIn(60.dp).then(if (onClick != null) Modifier.clickable(role = Role.Button, onClick = onClick) else Modifier).padding(horizontal = 16.dp, vertical = 10.dp),
    Arrangement.spacedBy(14.dp), Alignment.CenterVertically) {
    Sign(icon, 24, shades.word)
    Column(Modifier.weight(1f)) {
        Words(title, 16, 700, line = 22)
        if (detail.isNotEmpty()) Words(detail, 14, 500, shades.sub, line = 20)
    }
    if (end != null) end() else if (onClick != null) Sign(Icons.right, 18, shades.sub)
}

/** A field to type in. The label stays readable while typing. [fills] tells a password manager what belongs here. */
@Composable
fun Field(text: TextFieldState, label: String, modifier: Modifier = Modifier, keyboard: KeyboardOptions = KeyboardOptions.Default, done: (() -> Unit)? = null, secret: Boolean = false, lines: Int = 1,
          limit: Int = 200, fill: Color = shades.panel, hint: String = "", fills: ContentType? = null) {
    var open by remember { mutableStateOf(false) }
    val words = type(17, 600, 24).copy(color = shades.ink, textAlign = side(null) ?: TextAlign.Unspecified)
    // Other apps that read the screen get dots for a hidden password, as the eye does.
    val whole = modifier.fillMaxWidth().semantics { if (fills != null) contentType = fills; if (secret && !open) editableText = AnnotatedString("•".repeat(text.text.length)) }
    val action = done?.let { KeyboardActionHandler { _ -> it() } }
    val frame = TextFieldDecorator { inner ->
        Row(Modifier.clip(RoundedCornerShape(16.dp)).background(fill).heightIn(62.dp).padding(start = 16.dp, end = if (secret) 6.dp else 16.dp, top = 8.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Words(label, 13, 600, shades.sub, line = 18)
                Box { if (text.text.isEmpty() && hint.isNotEmpty()) Words(hint, 17, 500, shades.quiet, line = 24, lines = 1); inner() }
            }
            if (secret) IconButton(Icons.eye, stringResource(if (open) R.string.hide_password else R.string.show_password), { open = !open }, color = if (open) shades.ink else shades.sub)
        }
    }
    if (secret) BasicSecureTextField(text, whole, inputTransformation = InputTransformation.maxLengthReject(limit), textStyle = words, keyboardOptions = keyboard.copy(keyboardType = KeyboardType.Password), onKeyboardAction = action,
        cursorBrush = SolidColor(shades.accent), decorator = frame, textObfuscationMode = if (open) TextObfuscationMode.Visible else TextObfuscationMode.RevealLastTyped)
    else BasicTextField(text, whole, inputTransformation = InputTransformation.maxLengthTrim(limit), textStyle = words, keyboardOptions = keyboard, onKeyboardAction = action,
        lineLimits = if (lines == 1) TextFieldLineLimits.SingleLine else TextFieldLineLimits.MultiLine(lines, 9), cursorBrush = SolidColor(shades.accent), decorator = frame)
}

/** A field that is filled in on a sheet of its own: an amount, a day, one of a few choices. It looks like the fields next to it. [small]: something to know about it. */
@Composable
fun Pick(label: String, value: String, onClick: () -> Unit, modifier: Modifier = Modifier, hint: String = "", fill: Color = shades.panel, small: String = "") = Column(
    modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(fill).clickable(role = Role.Button, onClick = onClick).heightIn(62.dp).padding(16.dp, 8.dp), Arrangement.Bottom) {
    Words(label, 13, 600, shades.sub, line = 18, lines = 2)
    // A figure is one word, and is never torn in two.
    if (value.isEmpty()) Words(hint, 17, 500, shades.quiet, line = 24, lines = 2) else if (value[0].isDigit() && ' ' !in value) OneLine(value, 17, 11, 600, shades.ink) else Words(value, 17, 600, line = 24, lines = 3)
    if (small.isNotEmpty()) Words(small, 13, 500, shades.sub, line = 18)
}

/** Two boxes of a form side by side, or the one there is. Large text needs the whole width for each. */
@Composable
fun Two(one: (@Composable (Modifier) -> Unit)?, other: (@Composable (Modifier) -> Unit)?) {
    val both = listOfNotNull(one, other)
    val text = LocalDensity.current.fontScale
    if (text > 1.4f || narrow && text > 1.15f) Column(verticalArrangement = Arrangement.spacedBy(8.dp)) { both.forEach { it(Modifier) } }
    else Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min), Arrangement.spacedBy(8.dp)) { both.forEach { it(Modifier.weight(1f).fillMaxHeight()) } }
    Gap(8)
}

/** How far something is: [done] from 0 to 1. The words next to it say the same. */
@Composable
fun Progress(done: Float, modifier: Modifier = Modifier, track: Color = shades.rest, fill: Color = shades.mark) = Box(modifier.fillMaxWidth().height(8.dp).clip(RoundedCornerShape(4.dp)).background(track).clearAndSetSemantics { }) {
    if (done > 0) Box(Modifier.fillMaxWidth(done.coerceIn(.02f, 1f)).height(8.dp).clip(RoundedCornerShape(4.dp)).background(fill))
}

/** The server's own sentence, or why there is none. */
@Composable
fun Problem(text: String?, modifier: Modifier = Modifier) {
    if (text.isNullOrEmpty()) return
    Row(modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).border(2.dp, shades.mark, RoundedCornerShape(14.dp)).padding(14.dp, 10.dp), Arrangement.spacedBy(10.dp), Alignment.CenterVertically) {
        Sign(Icons.info, 20, shades.word); Words(text, 15, 600, line = 21)
    }
}

/** For each window of the app: its own color behind the phone's buttons, and only real helpers such as TalkBack may read it. */
@Suppress("DEPRECATION")
fun Window.settle() {
    if (Build.VERSION.SDK_INT >= 29) isNavigationBarContrastEnforced = false
    // An older phone colors it light or dark as it is itself, and the app may be the other way.
    else navigationBarColor = Color.Transparent.toArgb()
    if (Build.VERSION.SDK_INT >= 34) decorView.setAccessibilityDataSensitive(View.ACCESSIBILITY_DATA_SENSITIVE_YES)
}

/** A sheet from the bottom, for one small thing. [foot] stays in sight under it while the rest scrolls ([stays]). With a keypad in it, it can't on a phone so low that nearly nothing would be left for the rest. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun Sheet(onClose: () -> Unit, title: String = "", sub: String = "", foot: (@Composable ColumnScope.() -> Unit)? = null, stays: Boolean = !tiny, content: @Composable ColumnScope.() -> Unit) = ModalBottomSheet(onClose,
    sheetState = rememberBottomSheetState(SheetValue.Hidden, setOf(SheetValue.Hidden, SheetValue.Expanded)), containerColor = shades.bg, contentColor = shades.ink, scrimColor = Color.Black.copy(alpha = .55f),
    shape = RoundedCornerShape(topStart = 26.dp, topEnd = 26.dp), dragHandle = {
        val close = stringResource(R.string.close)
        Box(Modifier.padding(top = 10.dp, bottom = 6.dp).size(36.dp, 4.dp).clip(RoundedCornerShape(2.dp)).background(shades.rest).semantics { contentDescription = close })
    }) {
    // A sheet is a window of its own.
    val view = LocalView.current
    SideEffect { generateSequence(view.parent) { it.parent }.filterIsInstance<DialogWindowProvider>().firstOrNull()?.window?.settle() }
    val pinned = foot != null && stays
    Column(Modifier.fillMaxWidth().imePadding().padding(horizontal = 20.dp).padding(bottom = 16.dp)) {
        Column(Modifier.fillMaxWidth().weight(1f, fill = false).verticalScroll(rememberScrollState())) {
            if (title.isNotEmpty()) Heading(title, 22, tight = -2f)
            if (sub.isNotEmpty()) Words(sub, 15, 500, shades.sub, line = 21, modifier = Modifier.padding(top = 2.dp))
            if (title.isNotEmpty()) Spacer(Modifier.height(14.dp))
            content()
            if (!pinned) foot?.invoke(this)
        }
        if (pinned) foot(this)
    }
}

/** The page stands in the bar at the bottom: it is where the person is, so nothing leads back from it. */
val LocalAsTab = staticCompositionLocalOf { false }

/** A page of its own: an arrow back, a title, and what it holds. [foot] stays in sight under it. */
@Composable
fun Page(title: String, onBack: (() -> Unit)?, modifier: Modifier = Modifier, scroll: Boolean = true, end: @Composable RowScope.() -> Unit = {}, foot: @Composable ColumnScope.() -> Unit = {}, content: @Composable ColumnScope.() -> Unit) = Box(
    modifier.fillMaxSize().background(shades.bg), Alignment.TopCenter) {
    val back = onBack.takeUnless { LocalAsTab.current }
    Column(Modifier.widthIn(max = 640.dp).fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing)) {
        Row(Modifier.fillMaxWidth().heightIn(56.dp).padding(start = if (back == null) 20.dp else 6.dp, end = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            if (back != null) IconButton(Icons.back, stringResource(R.string.back), back)
            Heading(title, 24, Modifier.weight(1f).padding(start = if (back == null) 0.dp else 6.dp), tight = -3f)
            end()
        }
        Column(Modifier.fillMaxWidth().weight(1f).then(if (scroll) Modifier.verticalScroll(rememberScrollState()) else Modifier).padding(horizontal = 20.dp), content = content)
        val feet = LocalFeet.current
        val page = remember { Any() }
        DisposableEffect(feet) { onDispose { feet.put(page, 0) } }
        Column(Modifier.fillMaxWidth().onSizeChanged { feet.put(page, it.height) }.padding(horizontal = 20.dp), content = foot)
    }
}

/** How much of the bottom of the screen the open page's own buttons take, so that a notice doesn't lie on them. */
class Feet {
    private val all = mutableStateMapOf<Any, Int>()
    val high get() = all.values.maxOrNull() ?: 0
    fun put(page: Any, high: Int) { if (high > 0) all[page] = high else all.remove(page) }
    /** How much the bar takes under all of that. */
    var bar by mutableIntStateOf(0)
}
val LocalFeet = staticCompositionLocalOf { Feet() }

@Composable
fun Busy(modifier: Modifier = Modifier) = Box(modifier.fillMaxSize(), Alignment.Center) { CircularProgressIndicator(color = shades.mark, trackColor = shades.up) }

@Composable
fun Gap(high: Int) = Spacer(Modifier.height(high.dp))
