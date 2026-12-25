package com.alphaassets.wfa.design

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.dropShadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.shadow.Shadow
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import java.math.BigDecimal

/** What can be done with a card: the word on the button, and what it does. */
class Act(val name: String, val go: () -> Unit)

/** A card's own body: rounded, lit along its top edge, with a soft shadow on the card behind it. */
@Composable
fun Modifier.card(fill: Color, round: Dp = 18.dp): Modifier {
    val color by animateColorAsState(fill, tween(260), label = "card")
    val shape = RoundedCornerShape(round)
    return dropShadow(shape, cardShadow(shades.night))
        .clip(shape).background(color).border(1.dp, Brush.verticalGradient(0f to cardEdge, 1f to Color.Transparent, endY = with(LocalDensity.current) { 14.dp.toPx() }), shape)
}

/** A [card] that moves and grows without being built or measured again: only [high] and [fill] are read, while it is drawn. What is on it is cut off only when it could stick out: while it is higher than at [rest], or [touched]. Its shadow is a [CardShadow] under it. */
fun Modifier.movingCard(fill: State<Color>, high: State<Dp>, rest: Dp, touched: State<Boolean>, edge: Color, round: Dp = 18.dp): Modifier = graphicsLayer {
    clip = high.value > rest || touched.value
    shape = CutAt(high.value.toPx(), round.toPx())
}.drawWithCache {
    val line = 1.dp.toPx()
    val light = Brush.verticalGradient(0f to edge, 1f to Color.Transparent, endY = 14.dp.toPx())
    onDrawWithContent {
        drawRoundRect(fill.value, size = Size(size.width, high.value.toPx()), cornerRadius = CornerRadius(round.toPx()))
        drawContent()
        drawRoundRect(light, Offset(line / 2, line / 2), Size(size.width - line, high.value.toPx() - line), CornerRadius(round.toPx() - line / 2), style = Stroke(line))
    }
}

/** Rounded, and as high as it says, whatever is in it. */
private data class CutAt(val high: Float, val round: Float) : Shape {
    override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density): Outline = Outline.Rounded(RoundRect(0f, 0f, size.width, high, CornerRadius(round)))
}

/** The soft shadow that a card in a stack throws on the one behind it, as a picture that is made once and then only moves with its card. Blurring it anew at every step is too much for an older phone. */
@Composable
fun CardShadow(round: Dp = 18.dp) {
    val shape = RoundedCornerShape(round)
    val shadow = cardShadow(shades.night)
    Box(Modifier.layout { it, room ->
        val (side, up) = 16.dp.roundToPx() to 26.dp.roundToPx()
        val picture = it.measure(Constraints.fixed(room.maxWidth + 2 * side, up + 58.dp.roundToPx()))
        layout(room.maxWidth, 0) { picture.place(-side, -up) }
    }.graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }.drawWithContent {
        drawContent()
        drawRect(Brush.verticalGradient(.45f to Color.Black, 1f to Color.Transparent), blendMode = BlendMode.DstIn)
    }.clipToBounds().padding(start = 16.dp, top = 26.dp, end = 16.dp).wrapContentHeight(Alignment.Top, unbounded = true).fillMaxWidth().height(120.dp).dropShadow(shape, shadow))
}

private fun cardShadow(night: Boolean) = if (night) Shadow(16.dp, Color.Black.copy(alpha = .28f), offset = DpOffset(0.dp, (-8).dp)) else Shadow(12.dp, Color(20, 24, 28).copy(alpha = .10f), offset = DpOffset(0.dp, (-6).dp))

/** The light along a card's top edge. */
val cardEdge: Color @Composable get() = Color.White.copy(alpha = if (shades.night) .14f else .70f)

/** What is on an open card: its name, its figure, a line about it, how far it is, and its buttons. [more]: what a tap anywhere else on it opens. */
@Composable
fun CardFace(name: String, icon: ImageVector, figure: BigDecimal?, line: String, acts: List<Act>, least: Dp = 0.dp, done: Float? = null, more: Act? = null, beside: @Composable RowScope.() -> Unit = {}) = Column(
    Modifier.fillMaxWidth().then(if (more != null) Modifier.clickable(onClickLabel = more.name, onClick = more.go) else Modifier).heightIn(least).padding(18.dp, fit(12, 16).dp)) {
    val look = shades.front
    Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
        Row(Modifier.weight(1f), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
            Words(name, 18, 800, look.ink, Modifier.weight(1f, fill = false).semantics { heading() }, lines = 2, tight = -1f)
            beside()
        }
        Sign(icon, 26, look.sub)
    }
    Spacer(Modifier.weight(1f))
    if (least == 0.dp) Gap(8)
    Figure(figure, 40, 22, color = look.ink, tight = -3f)
    if (line.isNotEmpty()) Words(line, 14, 600, look.sub, line = 19)
    if (done != null) { Gap(10); Progress(done, track = look.act, fill = look.ink) }
    Spacer(Modifier.weight(1f))
    Gap(if (acts.isEmpty()) 0 else if (least == 0.dp) 14 else 8)
    Acts(acts)
}

/** One thing that has a page of its own, as the front card of the wallet. */
@Composable
fun BigCard(name: String, icon: ImageVector, figure: BigDecimal?, line: String, acts: List<Act> = emptyList(), done: Float? = null, beside: @Composable RowScope.() -> Unit = {}) =
    Box(Modifier.fillMaxWidth().card(shades.front.bg)) { CardFace(name, icon, figure, line, acts, done = done, beside = beside) }

/** Up to three buttons on a card. */
@Composable
private fun Acts(all: List<Act>) {
    if (all.isEmpty()) return
    val look = shades.front
    val big = LocalDensity.current.fontScale
    @Composable fun one(act: Act, modifier: Modifier) = Box(modifier.heightIn(48.dp).padding(vertical = 2.dp).clip(RoundedCornerShape(13.dp)).background(look.act).clickable(role = Role.Button, onClick = act.go).heightIn(44.dp).padding(horizontal = 4.dp), Alignment.Center) {
        // On one line, a little smaller where three of them share a narrow phone. Bigger text may take two lines.
        if (big <= 1.1f) OneLine(act.name, 14, 11, 700, look.ink)
        else Words(act.name, 14, 700, look.ink, align = TextAlign.Center, lines = 2)
    }
    // Three of the same width, unless one has much to say: then each gets the room its words need.
    val even = all.size < 3 || all.none { it.name.length > 12 }
    val measure = rememberTextMeasurer()
    val style = type(14, 700)
    val sides = with(LocalDensity.current) { 8.dp.toPx() }
    if (big < 1.6f) Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(8.dp)) { all.forEach { one(it, Modifier.weight(if (even) 1f else measure.measure(it.name, style).size.width + sides)) } }
    else Column { all.forEach { one(it, Modifier.fillMaxWidth()) } }
}
