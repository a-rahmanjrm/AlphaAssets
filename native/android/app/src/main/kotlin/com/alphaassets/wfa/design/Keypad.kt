package com.alphaassets.wfa.design

import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusTarget
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.key.utf16CodePoint
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.alphaassets.core.Accepts
import com.alphaassets.core.Money
import com.alphaassets.core.Sum
import com.alphaassets.core.SumProblem
import com.alphaassets.core.Total
import com.alphaassets.wfa.R
import java.math.BigDecimal
import kotlinx.coroutines.delay

private val ROWS = listOf("()C/", "123*", "456-", "789+", ".0<=")

/** What is being typed. It survives turning the phone and the system closing the app. */
@Composable
fun rememberSum(start: BigDecimal? = null, accepts: Accepts = Accepts()): MutableState<Sum> =
    rememberSaveable(stateSaver = listSaver({ listOf(it.typed, it.fresh) }, { Sum(it[0] as String, it[1] as Boolean, accepts) })) { mutableStateOf(Sum.of(start, accepts)) }

/** The app's own keypad: every amount is typed here, and it works out sums. A keyboard that is plugged in does the same. */
@Composable
fun Keys(sum: MutableState<Sum>, modifier: Modifier = Modifier, high: Dp = fit(48, 58).dp, onEnter: () -> Unit = {}) {
    val feel = LocalHapticFeedback.current
    val focus = remember { FocusRequester() }
    fun press(key: Char) {
        val next = sum.value.press(key)
        feel.performHapticFeedback(if (next == null) HapticFeedbackType.Reject else HapticFeedbackType.KeyboardTap)
        if (next != null) sum.value = next
    }
    LaunchedEffect(Unit) { focus.requestFocus() }
    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
        // Not focusable(): that would also scroll a page or sheet down to the keypad as it opens.
        Column(modifier.focusRequester(focus).onKeyEvent { event ->
            if (event.type != KeyEventType.KeyDown) return@onKeyEvent false
            val typed = when (event.key) { Key.Backspace -> Sum.BACK; Key.Enter, Key.NumPadEnter -> { onEnter(); return@onKeyEvent true }; else -> Money.western(event.utf16CodePoint.toChar().toString())[0] }
            if (typed in "0123456789.()+-*/=" || typed == Sum.BACK) { press(typed); true } else false
        }.focusTarget(), Arrangement.spacedBy(fit(6, 8).dp)) {
            for (row in ROWS) Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(8.dp)) {
                for (key in row) One(key, high, Modifier.weight(1f), { press(key) }) { press(Sum.CLEAR) }
            }
        }
    }
}

@Composable
private fun One(key: Char, high: Dp, modifier: Modifier, onPress: () -> Unit, onHold: () -> Unit) {
    val digit = key.isDigit() || key == '.'
    val says = when (key) {
        '(' -> R.string.key_open; ')' -> R.string.key_close; 'C' -> R.string.key_clear; '/' -> R.string.key_divide; '*' -> R.string.key_times; '-' -> R.string.key_minus; '+' -> R.string.key_plus
        '.' -> R.string.key_point; Sum.BACK -> R.string.key_back; '=' -> R.string.key_equals; else -> null
    }?.let { stringResource(it) }
    val face = when (key) { '/' -> "÷"; '*' -> "×"; '-' -> "${Money.MINUS}"; else -> key.toString() }
    Box(modifier.heightIn(high).clip(RoundedCornerShape(16.dp)).background(if (digit) shades.panel else shades.up)
        .combinedClickable(role = Role.Button, onLongClick = if (key == Sum.BACK) onHold else null, hapticFeedbackEnabled = false, onClick = onPress)
        .then(if (says != null) Modifier.clearAndSetSemantics { contentDescription = says } else Modifier), Alignment.Center) {
        if (key == Sum.BACK) Sign(Icons.del, 24, shades.word) else Words(face, if (digit) 25 else 23, 700, if (digit) shades.ink else shades.word)
    }
}

/** The sum as it was typed, and under it what it comes to. Only a real sum shows the first line. [unit]: "months" or "%" for a number that isn't money. [beside]: both on one line, where height is short. [about]: what the figure means, in front of it: a name for it, and a line that a sum being typed takes over. */
@Composable
fun Typed(sum: Sum, size: Int, cents: Int, modifier: Modifier = Modifier, ink: Color = shades.ink, sub: Color = shades.sub, unit: String = "", beside: Boolean = false, about: Pair<String, String>? = null) = Column(modifier) {
    val wrong = (sum.total as? Total.Wrong)?.let {
        stringResource(when (it.problem) { SumProblem.DIVIDE_BY_ZERO -> R.string.sum_zero; SumProblem.TOO_BIG -> R.string.sum_big; SumProblem.CHECK_THE_SUM -> R.string.sum_check })
    }
    val line = buildAnnotatedString {
        if (wrong != null) append(wrong) else if (sum.isSum) { append(sum.shown); withStyle(SpanStyle(sub.copy(alpha = .5f))) { append(")".repeat(sum.open.coerceAtLeast(0))) } }
    }
    @Composable fun asTyped(modifier: Modifier = Modifier) = Text(line, modifier, color = sub, style = type(15, 600, 20), maxLines = 1, softWrap = false, overflow = TextOverflow.StartEllipsis)
    val color = if (sum.typed.isEmpty() || sum.fresh) sub else ink
    val number = Money.plain(sum.value ?: BigDecimal.ZERO, sum.accepts.places)
    @Composable fun result(modifier: Modifier = Modifier) = if (unit.isEmpty()) Figure(sum.value ?: BigDecimal.ZERO, size, cents, modifier, color)
        else Text(buildAnnotatedString { append(number); withStyle(SpanStyle(fontSize = cents.sp)) { append("\u00A0$unit") } }, modifier, color = color, style = type(size, 800, size + 8, -3f), maxLines = 1)
    if (about != null) Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Words(about.first, 14, 800, ink, line = 19, lines = 1)
            if (line.isNotEmpty()) asTyped() else if (about.second.isNotEmpty()) Words(about.second, 14, 600, sub, line = 20, lines = 1)
        }
        result()
    } else if (!beside) asTyped()
    if (about != null) Unit else if (beside && line.isNotEmpty()) Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) { result(Modifier.weight(3f, fill = false)); asTyped(Modifier.weight(2f, fill = false)) } else result()
    Spoken(wrong ?: sum.value?.let { if (unit.isEmpty()) Money.egp(it) else "$number $unit" }.orEmpty())
}

/** Read out by a screen reader once the typing pauses, not at every key. */
@Composable
private fun Spoken(text: String) {
    var said by remember { mutableStateOf("") }
    LaunchedEffect(text) { delay(900); said = text }
    Box(Modifier.size(1.dp).semantics { liveRegion = LiveRegionMode.Polite; contentDescription = said })
}
