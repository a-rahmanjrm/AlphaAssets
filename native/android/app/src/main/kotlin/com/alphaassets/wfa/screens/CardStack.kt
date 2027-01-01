package com.alphaassets.wfa.screens

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.IntState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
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
import com.alphaassets.wfa.design.ShadowPicture
import com.alphaassets.wfa.design.Words
import com.alphaassets.wfa.design.cardEdge
import com.alphaassets.wfa.design.fit
import com.alphaassets.wfa.design.movingCard
import com.alphaassets.wfa.design.rememberCardShadow
import com.alphaassets.wfa.design.shades
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** What the buttons on the cards need: the figures they go by, and what a tap on one asks for. */
@Stable
internal class Acts(val of: Dashboard, val ask: (Held, String) -> Unit)

/** How everything in the stack moves: off softly, without swinging past its place. */
private val GLIDE = spring(1f, 300f, .0008f)

/**
 * One card on its way. Closed it is a strip among the others, open it is a face in front of them. Both are there from the start and only
 * moved, shown and hidden, because building one takes an older phone longer than a tap may.
 */
@Stable
private class Slide(place: Int, open: Boolean) {
    /** Which strip from the top it is, or was when its face went to the front. */
    val home = Animatable(place.toFloat())
    /** The way of its face from there (0) to the front (1). */
    val lift = Animatable(if (open) 1f else 0f)
    /** 0: no face to be seen. Of several, the highest lies on top. */
    var top by mutableIntStateOf(if (open) 1 else 0)
    var closed by mutableStateOf(!open)
    /** How high its face is, in pixels. */
    var high by mutableIntStateOf(0)
    /** How far its words, its color and its height are: they are there well before the card is, so that it can be read on its way. */
    fun done() = (lift.value / .5f).coerceAtMost(1f)
}

/**
 * Moves the cards. The new one glides down over the one that was open, which stays where it is until it is covered; its strip comes
 * out from under its neighbour at the same time, and the others close up. So nothing is ever blank, and nothing jumps.
 */
@Stable
private class Deck(private val scope: CoroutineScope) {
    private val slides = HashMap<String, Slide>()
    private var cards = emptyList<String>()
    private var open = ""
    private var top = 1
    /** How high the face was that the open one covers. */
    private var before by mutableIntStateOf(0)
    var front by mutableStateOf<Slide?>(null)
        private set

    fun of(key: String, place: Int, isOpen: Boolean) = slides.getOrPut(key) { (isOpen && front == null).let { first -> Slide(place, first).also { if (first) front = it } } }

    fun show(all: List<String>, key: String) {
        if (key == open && all == cards) return
        val face = slides.getValue(key)
        slides.keys.retainAll(all.toSet())
        // Tapped again while its face can still be seen under the one that comes: then that one only has to go back.
        val under = face.top > 0 && (face === front || (front?.lift?.value ?: 1f) < .97f)
        if (key != open) before = front?.high ?: face.high
        if (!under) face.top = ++top
        (all - key).forEachIndexed { place, one ->
            val slide = slides.getValue(one)
            val returns = under && slide.top > face.top
            go {
                // Where it comes out, its neighbour or the open card still covers it.
                if (!slide.closed && !returns) { slide.home.snapTo(all.indexOf(one).toFloat()); slide.closed = true }
                breath()
                slide.home.animateTo(place.toFloat(), GLIDE)
            }
            if (returns) go { breath(); slide.lift.animateTo(0f, GLIDE); slide.top = 0; slide.closed = true }
        }
        face.closed = false
        cards = all; open = key; front = face
        go {
            if (!under) face.lift.snapTo(0f)
            breath()
            face.lift.animateTo(1f, GLIDE)
            for (other in slides.values) if (other.top < face.top) other.top = 0
        }
    }

    /** At once, so that the first step belongs to the next picture. */
    private fun go(way: suspend CoroutineScope.() -> Unit) = scope.launch(start = CoroutineStart.UNDISPATCHED, block = way)

    /** The two pictures that take in the tap are the slowest. The way starts after them, or its first step would be a jump. */
    private suspend fun breath() = repeat(2) { withFrameNanos { } }

    /** How much of the words on [slide] is left. They give way to the card that comes over them: both have the same color, and two texts would run into each other. */
    fun words(slide: Slide): Float = slide.done() * (1f - (slides.values.maxOfOrNull { if (it.top > slide.top) it.done() else 0f } ?: 0f))

    /** How high the open face is on the way from the one before it. */
    fun high(): Float = front?.let { lerp(max(before, 1).toFloat(), it.high.toFloat(), it.lift.value) } ?: 0f
}

/** How the stack looks, for all of its cards. */
@Immutable
private class Looks(val strip: Dp, val least: Dp, val backs: List<CardShades>, val front: CardShades, val shadow: ShadowPicture)

/** All cards on top of each other, the open one in front. A tap brings a card to the front, and on a low phone the page moves up until its buttons are in sight. */
@Composable
internal fun Stack(cards: List<Held>, open: String, onOpen: (String) -> Unit, counted: Boolean, acts: Acts) {
    val density = LocalDensity.current
    val strip = with(density) { 22.sp.toDp() } + fit(20, 27).dp              // 49 as designed, 42 on a low phone, more for bigger text
    val least = fit(176, 196).dp
    val colors = shades
    val shadow = rememberCardShadow()
    val looks = remember(strip, least, colors, shadow, cards.size) { Looks(strip, least, List(cards.size) { colors.back(it, cards.size - 1) }, colors.front, shadow) }
    val step = with(density) { strip.toPx() }
    val scope = rememberCoroutineScope()
    val deck = remember { Deck(scope) }
    val keys = remember(cards) { cards.map { it.key } }
    val view = remember { BringIntoViewRequester() }
    val under = with(density) { barRoom().toPx() }
    val show = rememberUpdatedState { key: String ->
        deck.show(keys, key)
        onOpen(key)
        scope.launch { view.bringIntoView(Rect(0f, step * keys.lastIndex, 1f, step * keys.lastIndex + (deck.front?.high ?: 0) + under)) }
        Unit
    }
    val last = animateFloatAsState(cards.lastIndex.toFloat(), GLIDE, label = "cards")
    // The faces of the closed cards are built one by one once the page stands, so that a tap only has to move them.
    val built = remember { mutableIntStateOf(0) }
    LaunchedEffect(cards.size) { delay(500); while (built.intValue < cards.size) { built.intValue++; delay(80) } }
    val slides = remember(keys) { val at = keys.indexOf(open); keys.mapIndexed { i, key -> deck.of(key, if (i <= at) i else i - 1, i == at) } }
    LaunchedEffect(keys, open) { deck.show(keys, open) }
    Box(Modifier.fillMaxWidth().bringIntoViewRequester(view).layout { it, room ->
        val all = it.measure(room.copy(minHeight = 0, maxHeight = Constraints.Infinity))
        layout(all.width, (step * last.value + deck.high()).roundToInt()) { all.place(0, 0) }
    }) {
        cards.forEachIndexed { i, card -> key(card.key) { One(card, i, slides[i], deck, last, built, looks, counted, acts, show) } }
    }
}

/** One card, closed and open. A tap changes only the two that trade places, and the colors of those that move up. */
@Composable
private fun One(card: Held, i: Int, slide: Slide, deck: Deck, last: State<Float>, built: IntState, looks: Looks, counted: Boolean, acts: Acts, show: State<(String) -> Unit>) {
    val count = looks.backs.size
    val look = looks.backs[(count - 1 - slide.home.targetValue.roundToInt()).coerceIn(0, count - 1)]
    val step = with(LocalDensity.current) { looks.strip.toPx() }
    Strip(card, slide, i, look, looks.shadow, looks.strip, counted) { show.value(card.key) }
    val ready by remember(i) { derivedStateOf { slide.top > 0 || i < built.intValue } }
    if (ready) Face(card, slide, look, looks, counted, { count + slide.top }, { step * lerp(slide.home.value, last.value, slide.lift.value) }, { step * last.value + deck.high() }, { deck.words(slide) }, acts)
}

/** Lies at [z] among the others, or nowhere while it isn't [there]: then it is measured, but not drawn, not read out and not tapped. */
private fun Modifier.lies(z: () -> Float, there: () -> Boolean) = layout { it, room ->
    val all = it.measure(room)
    layout(all.width, all.height) { if (there()) all.place(0, 0, z()) }
}

/** Takes no taps until it has [arrived]: a card glides under the finger that brought it to the front, and the second half of a double tap would open its page. */
private fun Modifier.idle(arrived: () -> Boolean) = pointerInput(Unit) {
    awaitPointerEventScope { while (true) { val touch = awaitPointerEvent(PointerEventPass.Initial); if (!arrived()) touch.changes.forEach { it.consume() } } }
}

/** A closed card. The next one lies on its lower edge. */
@Composable
private fun Strip(card: Held, slide: Slide, z: Int, look: CardShades, shadow: ShadowPicture, high: Dp, counted: Boolean, onClick: () -> Unit) {
    val label = stringResource(R.string.bring_to_front)
    val finger = remember { MutableInteractionSource() }
    val touched = finger.collectIsPressedAsState()
    val fill = animateColorAsState(look.bg, tween(260), label = "card")
    Box(Modifier.lies({ z.toFloat() }) { slide.closed }.graphicsLayer { translationY = slide.home.value * high.toPx() }.fillMaxWidth()) {
        CardShadow(shadow)
        Box(Modifier.movingCard({ fill.value }, { (high + 22.dp).toPx() }, { touched.value }, cardEdge)) {
            StripWords(card, look.ink, look.sub, high, counted, Modifier.clickable(finger, LocalIndication.current, onClickLabel = label, role = Role.Button, onClick = onClick))
        }
    }
}

@Composable
private fun StripWords(card: Held, ink: Color, sub: Color, high: Dp, counted: Boolean, modifier: Modifier) =
    Row(modifier.fillMaxWidth().height(high).padding(horizontal = 18.dp), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
        Row(Modifier.weight(1f), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
            OneLine(card.name, 16, 12, 700, ink, Modifier.weight(1f, fill = false), TextAlign.Start)
            if (card.place == Held.Place.CARD && LocalDensity.current.fontScale < 1.4f) Words(stringResource(if (card.amount.signum() < 0) R.string.over_the_limit else R.string.left_to_use), 13, 600, sub, lines = 1)
        }
        Words(card.figure(counted)?.let { if (card.currency.isEmpty()) Money.amount(it) else Money.of(card.currency, it) } ?: if (card.hidden) stringResource(R.string.hidden) else "–", 16, 700, ink, lines = 1)
    }

/** An open card, from the strip it was to the front. [y]: where it is. [floor]: the lower edge of the whole stack, which it never crosses. [words]: how much of its words is to be seen. */
@Composable
private fun Face(card: Held, slide: Slide, look: CardShades, looks: Looks, counted: Boolean, z: () -> Int, y: () -> Float, floor: () -> Float, words: () -> Float, acts: Acts) {
    val strip = looks.strip
    val done = slide::done
    // The strip's name stands a little higher than the face's.
    val lower = with(LocalDensity.current) { (fit(12, 16).dp + 12.sp.toDp() - strip / 2).toPx() }
    Box(Modifier.lies({ z().toFloat() }) { slide.top > 0 }.graphicsLayer { translationY = y() }.fillMaxWidth().idle { slide.lift.value > .9f }) {
        CardShadow(looks.shadow)
        Box(Modifier.movingCard({ lerp(look.bg, looks.front.bg, done()) }, { min(lerp(strip.toPx(), slide.high.toFloat(), done()), floor() - y()) }, { true }, cardEdge)) {
            Box(Modifier.graphicsLayer { alpha = words(); translationY = (done() - 1f) * lower; compositingStrategy = CompositingStrategy.ModulateAlpha }.onSizeChanged { slide.high = it.height }) { Inside(card, looks.least, counted, acts) }
            // The strip's words give way to the face's on the way.
            StripWords(card, look.ink, look.sub, strip, counted, Modifier.lies({ 1f }) { done() < 1f }.graphicsLayer { alpha = 1f - done(); translationY = done() * lower; compositingStrategy = CompositingStrategy.ModulateAlpha }.clearAndSetSemantics { })
        }
    }
}

/** Apart from the face, so that another color of its strip doesn't build it again. */
@Composable
private fun Inside(card: Held, least: Dp, counted: Boolean, acts: Acts) = Open(card, least, counted, acts(card, acts.of) { acts.ask(card, it) })
