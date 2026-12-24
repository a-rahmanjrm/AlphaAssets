package com.alphaassets.wfa.screens

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.alphaassets.core.Days
import com.alphaassets.core.Money
import com.alphaassets.core.Pace
import com.alphaassets.core.Paths
import com.alphaassets.core.Report
import com.alphaassets.core.Share
import com.alphaassets.core.Spending
import com.alphaassets.wfa.R
import com.alphaassets.wfa.design.Figure
import com.alphaassets.wfa.design.Gap
import com.alphaassets.wfa.design.IconButton
import com.alphaassets.wfa.design.Icons
import com.alphaassets.wfa.design.MenuRow
import com.alphaassets.wfa.design.OneLine
import com.alphaassets.wfa.design.Panel
import com.alphaassets.wfa.design.Sign
import com.alphaassets.wfa.design.Words
import com.alphaassets.wfa.design.narrow
import com.alphaassets.wfa.design.shades
import com.alphaassets.wfa.design.type
import java.math.BigDecimal
import java.math.RoundingMode
import java.time.YearMonth
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.roundToInt

/** One month: what was spent, next to the month before, and what it went on. */
@Composable
fun ReportScreen() {
    val wallet = LocalWallet.current
    val go = LocalGo.current
    var period by rememberSaveable { mutableStateOf("") }
    var category by rememberSaveable { mutableStateOf("") }
    val path = "/api/reports?kind=month" + if (period.isEmpty()) "" else "&period=$period"
    val shown = known<Report>(path)
    val report = shown.value
    /** The months there are, from whichever report came last: turning to another one keeps the title and the arrows. */
    var months by rememberSaveable { mutableStateOf(emptyList<String>()) }
    LaunchedEffect(report) { report?.let { months = it.periods.map { p -> p.period } } }
    val today = wallet.today()
    val month = Days.month(period.ifEmpty { report?.period }) ?: YearMonth.from(today)
    val at = months.indexOf(month.toString())
    Pull(listOf(path)) { Column(Modifier.fillMaxSize().statusBarsPadding().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp)) {
        Row(Modifier.fillMaxWidth().padding(start = 4.dp, top = 6.dp).heightIn(52.dp), verticalAlignment = Alignment.CenterVertically) {
            Words(days.month(month, today), 30, 800, modifier = Modifier.weight(1f).semantics { heading() }, tight = -3f, line = 38)
            IconButton(Icons.left, stringResource(R.string.month_before), { months.getOrNull(at + 1)?.let { period = it } }, enabled = at >= 0 && at < months.lastIndex)
            IconButton(Icons.right, stringResource(R.string.month_after), { months.getOrNull(at - 1)?.let { period = it } }, enabled = at > 0)
        }
        Gap(4)
        if (report == null) { Nothing(shown); return@Column }
        asOf(shown)?.let { Words(it, 14, 600, shades.sub, Modifier.padding(start = 4.dp, bottom = 6.dp), line = 19) }
        Spent(report, days.month(month.minusMonths(1), today))
        Gap(8)
        if (report.hasSpending) {
            Needs(report.byNeed)
            Gap(8)
            val total = report.byCategory.sumOf { it.amount.max(BigDecimal.ZERO) }
            val columns = if (LocalDensity.current.fontScale > 1.5f) 1 else 2
            report.byCategory.chunked(columns).forEach { row ->
                Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min), Arrangement.spacedBy(8.dp)) {
                    row.forEach { CategoryTile(it, total, Modifier.weight(1f).fillMaxHeight()) { category = it.name } }
                    if (row.size < columns) Box(Modifier.weight(1f))
                }
                Gap(8)
            }
        }
        if (report.hasSpending) Panel(Modifier.fillMaxWidth(), PaddingValues(vertical = 4.dp)) { MenuRow(Icons.spending, stringResource(R.string.everything_spent), onClick = { go(Place.Spending(month.toString())) }) }
        Gap(barRoom().value.toInt())
    } }
    if (category.isNotEmpty()) {
        val spending = known<Spending>(Paths.spending(month, YearMonth.from(today)))
        Movements(categoryName(category), spending.value?.items?.filter { it.category == category }.orEmpty(), { category = "" }, days.month(month, today))
    }
}

@Composable
private fun Spent(r: Report, before: String) = Panel(Modifier.fillMaxWidth(), PaddingValues(16.dp, 14.dp)) {
    var touched by remember(r) { mutableStateOf<Int?>(null) }
    Words(stringResource(if (r.open) R.string.spent_so_far else R.string.spent), 14, 600, shades.sub, line = 19)
    Figure(r.spent.amount, 38, 22, tight = -3f)
    val (now, then) = r.spent.amount to r.spent.prev
    val pace = r.pace?.takeIf { p -> (p.days + p.prev.orEmpty()).any { it.signum() != 0 } }
    val day = touched
    Words(when {
        !r.hasSpending && pace == null -> stringResource(R.string.no_moves)
        day != null && pace != null -> listOfNotNull(pace.days.getOrNull(day)?.let { stringResource(R.string.by_day, day + 1, Money.amount(it)) }, pace.prev?.getOrNull(day)?.let { stringResource(R.string.by_day_before, before, Money.amount(it)) }).joinToString(". ")
        now == null || then == null -> stringResource(R.string.nothing_before, before)
        else -> {
            val more = now - then
            val amount = Money.amount(more.abs())
            if (r.open) stringResource(if (more.signum() >= 0) R.string.more_by_day else R.string.less_by_day, amount, before) else stringResource(if (more.signum() >= 0) R.string.more_than else R.string.less_than, amount, before)
        }
    }, 14, 600, shades.sub, line = 19)
    if (pace != null && pace.days.isNotEmpty()) { Gap(12); Lines(pace, days.month(YearMonth.parse(r.period.take(7)), LocalWallet.current.today()), before, touched) { touched = it } }
}

/** The steps of the scale: 1, 2 or 5 times a power of ten, so that two or three lines fit under the highest value. */
private fun step(top: Double): Double {
    if (top <= 0) return 100.0
    val power = 10.0.pow(kotlin.math.floor(log10(top)))
    return listOf(.2, .5, 1.0, 2.0, 5.0).map { it * power }.first { top / it <= 3.2 }
}

/** What was spent day after day, this month over the last one. A finger on it reads out one day. */
@Composable
private fun Lines(pace: Pace, month: String, before: String, touched: Int?, onTouch: (Int?) -> Unit) {
    val measure = rememberTextMeasurer()
    val now = pace.days.map { it.toFloat() }
    val then = pace.prev.orEmpty().map { it.toFloat() }
    val top = (now + then).maxOrNull()?.coerceAtLeast(1f) ?: 1f
    val step = step(top.toDouble()).toFloat()
    val length = maxOf(pace.length, now.size, then.size, 2)
    val s = shades
    val small = type(12, 600, 16)
    val name = type(13, 700, 17)
    val says = listOfNotNull(stringResource(R.string.chart_says, month, Money.egp(pace.days.last()), pace.days.size), pace.prev?.getOrNull(pace.days.size - 1)?.let { stringResource(R.string.chart_says_before, before, Money.egp(it)) }).joinToString(" ")
    fun dayAt(x: Float, wide: Float) = (x / wide * (length - 1)).roundToInt().coerceIn(0, length - 1)
    Canvas(Modifier.fillMaxWidth().height(170.dp).semantics { contentDescription = says }.pointerInput(length) { detectTapGestures(onPress = { onTouch(dayAt(it.x, size.width.toFloat())); tryAwaitRelease(); onTouch(null) }) }
        .pointerInput(length) { detectHorizontalDragGestures(onDragEnd = { onTouch(null) }, onDragCancel = { onTouch(null) }) { change, _ -> onTouch(dayAt(change.position.x, size.width.toFloat())) } }) {
        val floor = size.height - 24.dp.toPx()
        val roof = 22.dp.toPx()
        fun x(day: Int) = size.width * day / (length - 1)
        fun y(value: Float) = floor - (floor - roof) * (value / maxOf(top, step))
        // the scale
        var line = 0f
        while (line <= maxOf(top, step) * 1.001f) {
            drawLine(s.line, Offset(0f, y(line)), Offset(size.width, y(line)), 1.dp.toPx())
            if (line > 0) drawText(measure.measure(Money.amount(line.toBigDecimal(), 0), small.copy(color = s.sub)), topLeft = Offset(0f, y(line) - 18.dp.toPx()))
            line += step
        }
        for (day in listOf(1, 16, length).distinct()) {
            val text = measure.measure("$day", small.copy(color = s.sub))
            drawText(text, topLeft = Offset((x(day - 1) - text.size.width / 2f).coerceIn(0f, size.width - text.size.width), floor + 6.dp.toPx()))
        }
        touched?.let { drawLine(s.edge, Offset(x(it), roof - 10.dp.toPx()), Offset(x(it), floor), 1.5.dp.toPx()) }
        // last month under this one
        val (thenEnd, nowEnd) = Offset(x(then.lastIndex.coerceAtLeast(0)), y(then.lastOrNull() ?: 0f)) to Offset(x(now.lastIndex), y(now.last()))
        if (then.size > 1) { path(then, ::x, ::y).let { drawPath(it, s.quiet, style = Stroke(2.5.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round)) }; dot(thenEnd, s.quiet, s.panel) }
        if (now.size > 1) drawPath(path(now, ::x, ::y), s.mark, style = Stroke(3.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
        dot(nowEnd, s.mark, s.panel)
        // their names at their ends, never on top of each other
        val mine = place(measure.measure(month, name.copy(color = s.ink)), nowEnd, below = false)
        val other = if (then.size > 1) measure.measure(before, name.copy(color = s.ink)).let { t -> place(t, thenEnd, below = false).takeIf { !it.overlaps(mine) } ?: place(t, thenEnd, below = true).takeIf { !it.overlaps(mine) && it.bottom < floor + 4.dp.toPx() } } else null
        drawText(measure.measure(month, name.copy(color = s.ink)), topLeft = mine.topLeft)
        other?.let { drawText(measure.measure(before, name.copy(color = s.sub)), topLeft = it.topLeft) }
    }
}

private fun path(values: List<Float>, x: (Int) -> Float, y: (Float) -> Float) = Path().apply { values.forEachIndexed { i, v -> if (i == 0) moveTo(x(i), y(v)) else lineTo(x(i), y(v)) } }

private fun DrawScope.dot(at: Offset, color: Color, ring: Color) { drawCircle(ring, 7.dp.toPx(), at); drawCircle(color, 5.dp.toPx(), at) }

/** Left of the end when there is room, else over or under it, inside the picture. */
private fun DrawScope.place(text: TextLayoutResult, end: Offset, below: Boolean): Rect {
    val (w, h) = text.size.width.toFloat() to text.size.height.toFloat()
    val gap = 11.dp.toPx()
    val x = if (!below && end.x - w - gap > 60.dp.toPx() && end.x < size.width * .95f) end.x - w - gap else (end.x - w).coerceIn(0f, size.width - w)
    val y = if (below) end.y + gap else if (x + w < end.x - gap / 2) end.y - h / 2 else end.y - h - gap
    return Rect(Offset(x, y.coerceIn(0f, size.height - h)), Size(w, h))
}

/** Needs next to wants. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun Needs(all: List<Share>) {
    val parts = all.filter { it.amount.signum() > 0 }
    val total = parts.sumOf { it.amount }
    if (total.signum() <= 0) return
    @Composable fun color(name: String) = when (name) { "need" -> shades.needs; "want" -> shades.wants; "save" -> shades.word; else -> shades.quiet }
    Panel(Modifier.fillMaxWidth()) {
        FlowRow(Modifier.fillMaxWidth(), Arrangement.SpaceBetween, Arrangement.spacedBy(8.dp)) {
            for (part in parts) Column(Modifier.semantics(mergeDescendants = true) { }) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(10.dp).clip(RoundedCornerShape(3.dp)).background(color(part.name)))
                    Words(stringResource(R.string.name_percent, stringResource(when (part.name) { "need" -> R.string.needs; "want" -> R.string.wants; "save" -> R.string.savings; else -> R.string.not_sorted }), percent(part.amount, total)), 14, 600, shades.sub, line = 19)
                }
                Words(Money.amount(part.amount), 18, 800, tight = -1f, line = 25)
            }
        }
        Gap(8)
        Row(Modifier.fillMaxWidth().height(14.dp), Arrangement.spacedBy(2.dp)) { for (part in parts) Box(Modifier.weight(part.amount.toFloat().coerceAtLeast(total.toFloat() * .01f)).fillMaxSize().clip(RoundedCornerShape(4.dp)).background(color(part.name))) }
    }
}

/** Whole percents. A part too small for one says so. */
private fun percent(part: BigDecimal, total: BigDecimal): String {
    val value = part.multiply(BigDecimal(100)).divide(total, 0, RoundingMode.HALF_UP).toInt()
    return if (value == 0 && part.signum() > 0) "<1" else "$value"
}

@Composable
private fun CategoryTile(share: Share, total: BigDecimal, modifier: Modifier, onOpen: () -> Unit) = Row(modifier.clip(RoundedCornerShape(18.dp)).background(shades.panel).clickable(role = Role.Button, onClick = onOpen).heightIn(88.dp).padding(horizontal = if (narrow) 10.dp else 14.dp, vertical = 12.dp),
    Arrangement.spacedBy(if (narrow) 8.dp else 12.dp), Alignment.CenterVertically) {
    Box(Modifier.size(if (narrow) 36.dp else 40.dp).clip(RoundedCornerShape(14.dp)).background(shades.up), Alignment.Center) { Sign(Icons.category(share.name), 22, shades.word) }
    Column(Modifier.weight(1f)) {
        val name = categoryName(share.name)
        if (' ' in name) Words(name, 14, 600, shades.sub, line = 19, lines = 2) else OneLine(name, 14, 10, 600, shades.sub, align = TextAlign.Start)          // a single word can't be shared between two lines
        OneLine(Money.amount(share.amount), 17, 11, 800, shades.ink, align = TextAlign.Start)
        if (total.signum() > 0 && share.amount.signum() > 0) Words("${percent(share.amount, total)}%", 13, 600, shades.sub, line = 17)
    }
}
