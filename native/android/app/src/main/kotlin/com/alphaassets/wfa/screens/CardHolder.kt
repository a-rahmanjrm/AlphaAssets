package com.alphaassets.wfa.screens

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.spring
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.util.lerp
import com.alphaassets.core.Dashboard
import com.alphaassets.core.Held
import com.alphaassets.core.Money
import com.alphaassets.wfa.R
import com.alphaassets.wfa.design.CardShades
import com.alphaassets.wfa.design.CardShadow
import com.alphaassets.wfa.design.OneLine
import com.alphaassets.wfa.design.Words
import com.alphaassets.wfa.design.cardEdge
import com.alphaassets.wfa.design.fit
import com.alphaassets.wfa.design.movingCard
import com.alphaassets.wfa.design.rememberCardShadow
import com.alphaassets.wfa.design.shades
import kotlin.math.roundToInt
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** What the buttons on the cards need: the figures they go by, and what a tap on one asks for. */
@Stable
internal class Acts(val of: Dashboard, val ask: (Held, String) -> Unit)

/** How everything moves: off softly, without swinging past its place. */
private val GLIDE = spring(1f, 300f, .0008f)
/** From the wallet's edge to the cards in it, and the leather between two of them. */
private val SIDE = 20.dp
private val SEAM = 5.dp
private val TOP = 20.dp

/** How far one card is out of the wallet. Its face is there from early on and only moved, because building one takes an older phone longer than a tap may. */
@Stable
private class Lift(out: Boolean) {
    /** In its slot (0), or on top of the page (1). */
    val up = Animatable(if (out) 1f else 0f)
    /** Of several on their way, the one taken last lies on top. */
    var z by mutableIntStateOf(if (out) 1 else 0)
    /** How high its face is, in pixels. */
    var high by mutableIntStateOf(0)
    /** How far its words and its color are: there well before the card is, so that it can be read on its way. */
    fun done() = (up.value / .5f).coerceAtMost(1f)
}

/**
 * The wallet: every account in a slot of its own, with its name and figure in sight, and [lip] on the leather under them. A tap takes a
 * card [out]: it glides to the top of the page, [about] says more under it, and the wallet moves down and closes up. Another tap on
 * another card trades the two.
 */
@Composable
internal fun Holder(cards: List<Held>, out: String, onOut: (String) -> Unit, counted: Boolean, acts: Acts, lip: @Composable () -> Unit, about: @Composable () -> Unit) {
    val density = LocalDensity.current
    val strip = with(density) { 24.sp.toDp() } + (if (cards.size > 6) fit(17, 21) else fit(20, 27)).dp
    val least = fit(176, 196).dp
    val step = with(density) { strip.toPx() }
    val top = with(density) { TOP.toPx() }
    val gap = with(density) { 12.dp.toPx() }
    val kept = remember { HashMap<String, Lift>() }
    val keys = remember(cards) { cards.map { it.key } }
    val lifts = remember(keys) { kept.keys.retainAll(keys.toSet()); keys.map { kept.getOrPut(it) { Lift(it == out) } } }
    /** The wallet made room for a card (1), or holds them all (0). */
    val open = remember { Animatable(if (out.isEmpty()) 0f else 1f) }
    /** The room that the card and what is under it take. */
    val room = remember { Animatable(0f) }
    var aboutHigh by remember { mutableIntStateOf(0) }
    var lipHigh by remember { mutableIntStateOf(0) }
    val need = kept[out]?.high?.takeIf { it > 0 }?.let { it + aboutHigh + 2 * gap } ?: 0f
    LaunchedEffect(need) { if (need > 0) if (open.value == 0f || room.value == 0f) room.snapTo(need) else room.animateTo(need, GLIDE) }
    LaunchedEffect(out, keys) {
        kept[out]?.let { one -> if (one.up.value < 1f) one.z = (kept.values.maxOf { it.z }) + 1 }
        // The two pictures that take in the tap are the slowest. The way starts after them, or its first step would be a jump.
        repeat(2) { withFrameNanos { } }
        launch { open.animateTo(if (kept[out] == null) 0f else 1f, GLIDE) }
        for (key in keys) kept[key]?.let { launch { it.up.animateTo(if (key == out) 1f else 0f, GLIDE) } }
    }
    // The faces are built one by one once the page stands, so that a tap only has to move them.
    val built = remember { mutableIntStateOf(0) }
    LaunchedEffect(cards.size) { delay(500); while (built.intValue < cards.size) { built.intValue++; delay(80) } }

    val walletY = { open.value * room.value }
    fun slotY(i: Int): Float { var y = top; for (j in 0 until i) y += step * (1 - lifts[j].up.value); return y }
    val walletHigh = { slotY(lifts.size) + lipHigh }
    val shadow = rememberCardShadow()
    val colors = shades
    val looks = remember(colors, cards.size) { List(cards.size) { if (it == cards.lastIndex) colors.front else colors.back(cards.lastIndex - it, cards.lastIndex) } }
    Box(Modifier.fillMaxWidth().layout { it, limits ->
        val all = it.measure(limits.copy(minHeight = 0, maxHeight = Constraints.Infinity))
        layout(all.width, (walletY() + walletHigh()).roundToInt()) { all.place(0, 0) }
    }) {
        Box(Modifier.lies({ -2f }) { open.value > 0f }.graphicsLayer { alpha = ((open.value - .4f) / .6f).coerceIn(0f, 1f); translationY = (kept[out]?.high ?: 0) + gap }.fillMaxWidth().onSizeChanged { aboutHigh = it.height }) { about() }
        Leather(walletY, walletHigh)
        cards.forEachIndexed { i, card -> key(card.key) {
            Slot(card, lifts[i], looks[i], strip, counted, { walletY() + slotY(i) }) { onOut(card.key) }
            if (i < built.intValue || out == card.key || lifts[i].z > 0) Face(card, lifts[i], looks[i], strip, least, counted, { lerp(walletY() + slotY(i), 0f, lifts[i].up.value) }, { CardShadow(shadow) }, acts)
        } }
        Box(Modifier.graphicsLayer { translationY = walletY() + slotY(lifts.size) }.fillMaxWidth().onSizeChanged { lipHigh = it.height }) { lip() }
    }
}

/** The body of the wallet with its stitching, drawn as high as it is at the moment. */
@Composable
private fun Leather(y: () -> Float, high: () -> Float) {
    val (up, low) = shades.leather to shades.leatherLow
    val light = Color.White.copy(alpha = if (shades.night) .12f else .06f)
    Box(Modifier.graphicsLayer { translationY = y() }.fillMaxWidth().height(1.dp).drawWithCache {
        val round = CornerRadius(26.dp.toPx())
        val line = 1.5.dp.toPx()
        val inset = 9.dp.toPx()
        val stitch = Stroke(line, pathEffect = PathEffect.dashPathEffect(floatArrayOf(7.dp.toPx(), 5.dp.toPx())))
        onDrawBehind {
            val tall = high()
            for (i in 3 downTo 1) drawRoundRect(Color.Black.copy(alpha = .035f), Offset(-i * 1.dp.toPx(), i * 3.dp.toPx()), Size(size.width + 2 * i * 1.dp.toPx(), tall), round)
            drawRoundRect(Brush.verticalGradient(listOf(up, low), 0f, tall), size = Size(size.width, tall), cornerRadius = round)
            drawRoundRect(light, size = Size(size.width, tall), cornerRadius = round, style = Stroke(1.dp.toPx()))
            drawRoundRect(Color.White.copy(alpha = .30f), Offset(inset, inset), Size(size.width - 2 * inset, tall - 2 * inset), CornerRadius(18.dp.toPx()), style = stitch)
        }
    })
}

/** Lies at [z] among the others, or nowhere while it isn't [there]: then it is measured, but not drawn, not read out and not tapped. */
private fun Modifier.lies(z: () -> Float, there: () -> Boolean) = layout { it, room ->
    val all = it.measure(room)
    layout(all.width, all.height) { if (there()) all.place(0, 0, z()) }
}

/** Takes no taps until it has [arrived]: a card glides under the finger that took it, and the second half of a double tap would open its page. */
private fun Modifier.idle(arrived: () -> Boolean) = pointerInput(Unit) {
    awaitPointerEventScope { while (true) { val touch = awaitPointerEvent(PointerEventPass.Initial); if (!arrived()) touch.changes.forEach { it.consume() } } }
}

/** A card in the wallet: its upper edge looks out, and the leather of the next slot lies over the rest. */
@Composable
private fun Slot(card: Held, lift: Lift, look: CardShades, high: Dp, counted: Boolean, y: () -> Float, onClick: () -> Unit) {
    val label = stringResource(R.string.take_out)
    val leather = shades.leather
    val edge = cardEdge
    Box(Modifier.lies({ 0f }) { lift.up.value == 0f }.graphicsLayer { translationY = y() }.fillMaxWidth().padding(horizontal = SIDE).height(high).drawWithCache {
        val seam = SEAM.toPx()
        val round = CornerRadius(14.dp.toPx())
        val shade = Brush.verticalGradient(listOf(Color.Transparent, Color.Black.copy(alpha = .26f)), size.height - seam - 7.dp.toPx(), size.height - seam)
        val shine = Brush.verticalGradient(0f to edge, 1f to Color.Transparent, endY = 12.dp.toPx())
        onDrawWithContent {
            // Its lower corners are deep in the slot: the card is drawn higher than it shows, and cut off.
            drawContext.canvas.save()
            drawContext.canvas.clipRect(0f, 0f, size.width, size.height - seam)
            drawRoundRect(look.bg, size = Size(size.width, size.height + 2 * round.y), cornerRadius = round)
            drawRoundRect(shine, Offset(.5.dp.toPx(), .5.dp.toPx()), Size(size.width - 1.dp.toPx(), size.height + 2 * round.y), round, style = Stroke(1.dp.toPx()))
            drawContext.canvas.restore()
            drawContent()
            drawRect(shade, Offset(0f, size.height - seam - 7.dp.toPx()), Size(size.width, 7.dp.toPx()))
            drawRect(lerp(leather, Color.White, .16f), Offset(-7.dp.toPx(), size.height - seam), Size(size.width + 14.dp.toPx(), 1.dp.toPx()))
        }
    }) {
        StripWords(card, look.ink, look.sub, high - SEAM, counted, 14.dp, Modifier.clip(RoundedCornerShape(topStart = 14.dp, topEnd = 14.dp))
            .clickable(remember { MutableInteractionSource() }, LocalIndication.current, onClickLabel = label, role = Role.Button, onClick = onClick))
    }
}

@Composable
private fun StripWords(card: Held, ink: Color, sub: Color, high: Dp, counted: Boolean, side: Dp, modifier: Modifier) =
    Row(modifier.fillMaxWidth().height(high).padding(horizontal = side), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
        Row(Modifier.weight(1f), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
            OneLine(card.name, 16, 12, 700, ink, Modifier.weight(1f, fill = false), TextAlign.Start)
            if (card.place == Held.Place.CARD && LocalDensity.current.fontScale < 1.4f) Words(stringResource(if (card.amount.signum() < 0) R.string.over_the_limit else R.string.left_to_use), 13, 600, sub, lines = 1)
        }
        Words(card.figure(counted)?.let { if (card.currency.isEmpty()) Money.amount(it) else Money.of(card.currency, it) } ?: if (card.hidden) stringResource(R.string.hidden) else "–", 16, 700, ink, lines = 1)
    }

/** A card that was taken out, from its slot to the top of the page. [y]: where it is. */
@Composable
private fun Face(card: Held, lift: Lift, look: CardShades, strip: Dp, least: Dp, counted: Boolean, y: () -> Float, shadow: @Composable () -> Unit, acts: Acts) {
    val done = lift::done
    val front = shades.front
    val slot = strip - SEAM
    // The strip's name stands a little higher than the face's.
    val lower = with(LocalDensity.current) { (fit(12, 16).dp + 12.sp.toDp() - slot / 2).toPx() }
    Box(Modifier.lies({ 1f + lift.z }) { lift.up.value > 0f }.graphicsLayer { translationY = y() }.fillMaxWidth().idle { lift.up.value > .9f }) {
        Box(Modifier.graphicsLayer { alpha = done() }) { shadow() }
        Box(Modifier.movingCard({ lerp(look.bg, front.bg, done()) }, { lerp(slot.toPx(), lift.high.toFloat(), done()) }, { true }, cardEdge, side = { SIDE.toPx() * (1 - done()) })) {
            Box(Modifier.graphicsLayer { alpha = done(); translationY = (done() - 1f) * lower; compositingStrategy = CompositingStrategy.ModulateAlpha }.onSizeChanged { lift.high = it.height }) { Inside(card, least, counted, acts) }
            // The strip's words give way to the face's on the way.
            StripWords(card, look.ink, look.sub, slot, counted, SIDE + 14.dp, Modifier.lies({ 1f }) { done() < 1f }.graphicsLayer { alpha = 1f - done(); translationY = done() * lower; compositingStrategy = CompositingStrategy.ModulateAlpha }.clearAndSetSemantics { })
        }
    }
}

/** Apart from the face, so that another color of its strip doesn't build it again. */
@Composable
private fun Inside(card: Held, least: Dp, counted: Boolean, acts: Acts) = Open(card, least, counted, acts(card, acts.of) { acts.ask(card, it) })
