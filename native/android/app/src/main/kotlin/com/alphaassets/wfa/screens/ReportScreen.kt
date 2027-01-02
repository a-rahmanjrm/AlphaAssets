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
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.alphaassets.core.Advice
import com.alphaassets.core.Failure
import com.alphaassets.core.Money
import com.alphaassets.core.Pace
import com.alphaassets.core.Paths
import com.alphaassets.core.Period
import com.alphaassets.core.Report
import com.alphaassets.core.Share
import com.alphaassets.core.Spending
import com.alphaassets.core.Spent
import com.alphaassets.core.WentWell
import com.alphaassets.core.body
import com.alphaassets.wfa.R
import com.alphaassets.wfa.design.Figure
import com.alphaassets.wfa.design.Gap
import com.alphaassets.wfa.design.Heading
import com.alphaassets.wfa.design.IconButton
import com.alphaassets.wfa.design.Icons
import com.alphaassets.wfa.design.MainButton
import com.alphaassets.wfa.design.MenuRow
import com.alphaassets.wfa.design.Notice
import com.alphaassets.wfa.design.OneLine
import com.alphaassets.wfa.design.Panel
import com.alphaassets.wfa.design.QuietButton
import com.alphaassets.wfa.design.Sheet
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
import kotlinx.coroutines.launch

/** One month, or one cycle from paycheck to paycheck: what was spent next to the one before, what to do next, what it went on, and the way to everything else the server knows about it. */
@Composable
fun ReportScreen() {
    val wallet = LocalWallet.current
    val go = LocalGo.current
    val from = LocalResources.current
    val settings by wallet.settings.collectAsStateWithLifecycle()
    val doing = rememberDoing()
    val kind = if (settings.reportCycles) Report.CYCLE else Report.MONTH
    var period by rememberSaveable(kind) { mutableStateOf("") }                      // empty: the one that runs now
    var sheet by rememberSaveable { mutableStateOf("") }
    val path = Paths.report(kind, period)
    val shown = known<Report>(path)
    val report = shown.value
    /** The periods there are, from whichever report came last: turning to another one keeps the title and the arrows. */
    var all by remember(kind) { mutableStateOf(emptyList<Period>()) }
    var kinds by rememberSaveable { mutableIntStateOf(0) }
    LaunchedEffect(report) { report?.let { all = it.periods; kinds = it.kinds.size } }
    val today = wallet.today()
    val riba = seesRiba
    val parts = remember(report, from, today, riba) { report?.let { Chapters(it, from, today, riba) } }
    val here = period.ifEmpty { report?.period ?: YearMonth.from(today).toString() }
    val cycle = report?.cycle ?: (kind == Report.CYCLE)
    val at = all.indexOfFirst { it.period == here }
    fun turn(to: Period?) { if (to != null) period = if (to == all.first()) "" else to.period }
    Pull(listOf(path)) { Column(Modifier.fillMaxSize().statusBarsPadding().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp)) {
        Row(Modifier.fillMaxWidth().padding(top = 6.dp).heightIn(52.dp), verticalAlignment = Alignment.CenterVertically) {
            Row(Modifier.weight(1f).clip(RoundedCornerShape(14.dp)).clickable(all.size > 1, stringResource(if (cycle) R.string.pick_a_cycle else R.string.pick_a_month), Role.Button) { sheet = PERIODS }.heightIn(48.dp).padding(start = 4.dp), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
                val name = periodName(here, cycle, today, from)
                val title = Modifier.weight(1f, fill = false)
                // Text that big needs a second line for it.
                if (LocalDensity.current.fontScale > 1.3f) Heading(name, 22, title, 28, -3f) else OneLine(name, 30, 17, 800, shades.ink, title.semantics { heading() }, TextAlign.Start, tight = -3f)
                if (all.size > 1) Sign(Icons.down, 18, shades.sub)
            }
            IconButton(Icons.left, stringResource(if (cycle) R.string.cycle_before else R.string.month_before), { turn(all.getOrNull(at + 1)) }, enabled = at >= 0 && at < all.lastIndex)
            IconButton(Icons.right, stringResource(if (cycle) R.string.cycle_after else R.string.month_after), { turn(all.getOrNull(at - 1)) }, enabled = at > 0)
        }
        Gap(4)
        if (kinds > 1) { Strip(listOf(false to stringResource(R.string.by_month), true to stringResource(R.string.by_cycle)), settings.reportCycles) { cycles -> doing.go({ wallet.set { it.copy(reportCycles = cycles) } }) }; Gap(8) }
        if (report == null || parts == null) { Nothing(shown); return@Column }
        for (line in listOfNotNull(asOf(shown), parts.range.takeIf { it.isNotEmpty() })) Words(line, 14, 600, shades.sub, Modifier.padding(start = 4.dp, bottom = 6.dp), line = 19)
        if (report.hasSpending) {
            SpentPanel(report, parts)
            Gap(8)
            Needs(report.byNeed)
            Gap(8)
            if (report.unsorted.count > 0) { Notice(pluralStringResource(R.plurals.entries_not_sorted, report.unsorted.count, report.unsorted.count), Icons.look, { go(Place.Spending(report.firstMonth?.toString().orEmpty(), Spent.UNSORTED)) }); Gap(8) }
        } else { Empty(stringResource(R.string.no_spending_here) + " " + stringResource(R.string.no_spending_text), stringResource(R.string.add_spending), { go(Place.Add()) }); Gap(8) }
        Refusal(doing)
        Next(report, parts, doing) { sheet = "$ADVICE $it" }
        report.good?.let { Well(it, report.goodPeriod) }
        if (report.hasSpending) {
            Title(stringResource(R.string.where_it_went)); Gap(4)
            val total = report.byCategory.sumOf { it.amount.max(BigDecimal.ZERO) }
            val columns = if (LocalDensity.current.fontScale > 1.5f) 1 else 2
            report.byCategory.chunked(columns).forEach { row ->
                Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min), Arrangement.spacedBy(8.dp)) {
                    row.forEach { CategoryTile(it, total, Modifier.weight(1f).fillMaxHeight()) { sheet = "$CATEGORY ${it.name}" } }
                    if (row.size < columns) Box(Modifier.weight(1f))
                }
                Gap(8)
            }
        }
        Title(stringResource(R.string.more_in_report)); Gap(4)
        Panel(Modifier.fillMaxWidth(), PaddingValues(vertical = 4.dp)) {
            if (report.hasSpending) MenuRow(Icons.spending, stringResource(R.string.everything_spent), onClick = { go(Place.Spending(report.months.lastOrNull()?.toString().orEmpty())) })
            for (part in parts.pages) MenuRow(part.icon, part.title, part.brief, { go(Place.ReportPart(kind, period, part.key)) })
        }
        Gap(10)
        QuietButton(stringResource(R.string.share_report), { sheet = SHARE }, Modifier.fillMaxWidth(), Icons.send, high = 56.dp)
        Gap(barRoom().value.toInt())
    } }
    val close = { sheet = "" }
    val about = sheet.substringAfter(' ')
    when (sheet.substringBefore(' ')) {
        PERIODS -> OneOf(stringResource(if (cycle) R.string.pick_a_cycle else R.string.pick_a_month), "", all.map { it to periodName(it.period, cycle, today, from).let { name -> if (it.open) stringResource(R.string.period_now, name) else name } }, all.getOrNull(at), close) { turn(it) }
        CATEGORY -> if (report != null && parts != null) CategorySheet(report, parts, about, close)
        ADVICE -> report?.coach?.items?.find { "${it.id}" == about }?.let { AdviceSheet(it, close) }
        SHARE -> if (report != null && parts != null) ShareReport(report, parts, close)
    }
}

private const val PERIODS = "periods"
private const val CATEGORY = "category"
private const val ADVICE = "advice"
private const val SHARE = "share"

/** What the server suggests, at most three things. A tap shows its figures and what can be done about it. */
@Composable
private fun Next(report: Report, parts: Chapters, doing: Doing, onOpen: (Int) -> Unit) {
    val coach = report.coach ?: return
    val wallet = LocalWallet.current
    val online by wallet.online.collectAsStateWithLifecycle()
    Title(stringResource(R.string.what_next)); Gap(4)
    if (coach.items.isEmpty()) Panel(Modifier.fillMaxWidth()) { Words(parts.quiet(), 15, 500, shades.sub, line = 21) }
    for (advice in coach.items) { Item(advice.title, advice.text, onClick = { onOpen(advice.id) }, small = if (advice.taken) stringResource(R.string.on_it) else "", lines = 6); Gap(6) }
    if (coach.hidden.isNotEmpty()) {
        Gap(2)
        QuietButton(pluralStringResource(R.plurals.show_hidden, coach.hidden.size, coach.hidden.size), { doing.go({ coach.hidden.forEach { wallet.change("POST", Paths.advice(it), body("status" to Advice.SHOWN)) } }) }, Modifier.fillMaxWidth(), Icons.eye, enabled = online && !doing.busy)
        if (!online) Words(stringResource(R.string.needs_server), 14, 600, shades.sub, Modifier.padding(4.dp, 6.dp))
    }
}

@Composable
private fun Well(good: WentWell, period: String) {
    Title(stringResource(R.string.went_well)); Gap(4)
    Panel(Modifier.fillMaxWidth()) {
        if (period.isNotEmpty()) Words(period, 13, 600, shades.sub, line = 18)
        Words(good.text, 15, 700, line = 21)
        if (good.figures.isNotEmpty()) Gap(4)
        good.figures.forEach { Fact(it.label, it.value) }
    }
}

/** One suggestion: why, and what this person makes of it. */
@Composable
private fun AdviceSheet(advice: Advice, onClose: () -> Unit) = Sheet(onClose, advice.title, advice.text) {
    val wallet = LocalWallet.current
    val go = LocalGo.current
    val voice = LocalVoice.current
    val work = LocalWork.current
    val res = LocalResources.current
    val online by wallet.online.collectAsStateWithLifecycle()
    val doing = rememberDoing()
    suspend fun set(status: String) = wallet.change("POST", Paths.advice(advice.id), body("status" to status))
    fun answer(status: String, says: Int) = doing.go({ set(status) }) {
        onClose()
        if (status == Advice.SHOWN) voice.say(res.getString(says))
        else voice.say(res.getString(says), res.getString(R.string.undo)) { work.launch { try { set(Advice.SHOWN) } catch (e: Failure) { voice.say(e.sentence(res)) } } }
    }
    if (advice.figures.isNotEmpty()) { Panel(Modifier.fillMaxWidth()) { advice.figures.forEach { Fact(it.label, it.value) } }; Gap(12) }
    if (advice.worked.isNotEmpty()) Words(stringResource(R.string.advice_helped), 15, 600, shades.sub, Modifier.padding(bottom = 12.dp), line = 21)
    Refusal(doing, Modifier.padding(bottom = 10.dp))
    if (!online) Words(stringResource(R.string.needs_server), 14, 600, shades.sub, Modifier.padding(bottom = 8.dp))
    val place = lead(advice.href)
    if (advice.taken) MainButton(advice.action, { onClose(); place?.let(go) }, enabled = place != null)
    else { MainButton(stringResource(R.string.will_do_it), { answer(Advice.ACCEPTED, R.string.advice_taken) }, enabled = online, busy = doing.busy); if (place != null) { Gap(8); QuietButton(advice.action, { onClose(); go(place) }, Modifier.fillMaxWidth()) } }
    Gap(8)
    if (advice.taken) QuietButton(stringResource(R.string.undo), { answer(Advice.SHOWN, R.string.undone) }, Modifier.fillMaxWidth(), Icons.undo, enabled = online && !doing.busy)
    else QuietButton(stringResource(R.string.not_for_me), { answer(Advice.DISMISSED, R.string.advice_hidden) }, Modifier.fillMaxWidth(), enabled = online && !doing.busy)
}

/** What one category is made of, from the lists of every month this report lies in. */
@Composable
private fun CategorySheet(report: Report, parts: Chapters, category: String, onClose: () -> Unit) {
    val now = YearMonth.from(LocalWallet.current.today())
    val lists = report.months.filter { it <= now }.map { month -> key(month) { known<Spending>(Paths.spending(month, now)).value } }
    Movements(categoryName(category), report.within(lists.flatMap { it?.items.orEmpty() }, category), onClose, listOf(parts.name, parts.usual(category)).filter { it.isNotEmpty() }.joinToString(", "),
        none = stringResource(if (null in lists) R.string.loading else R.string.no_spending_here))
}

@Composable
private fun SpentPanel(r: Report, parts: Chapters) = Panel(Modifier.fillMaxWidth(), PaddingValues(16.dp, 14.dp)) {
    Words(stringResource(if (r.open) R.string.spent_so_far else R.string.spent), 14, 600, shades.sub, line = 19)
    Figure(r.spent.amount, 38, 22, tight = -3f)
    DayChart(r, parts, parts.compared().joinToString("\n"))
    val left = parts.aDayLeft()
    if (left.isNotEmpty()) { Gap(8); Words(left, 14, 600, shades.sub, line = 19) }
}

/** Spending day by day over the period before. [says] stands over it until a finger on the chart reads out a day. */
@Composable
fun DayChart(r: Report, parts: Chapters, says: String) {
    var touched by remember(r) { mutableStateOf<Int?>(null) }
    val pace = r.pace?.takeIf { p -> p.days.isNotEmpty() && (p.days + p.prev.orEmpty()).any { it.signum() != 0 } }
    val day = touched
    // Both texts take the same room, so that the chart doesn't jump under the finger.
    Box { Words(says, 14, 600, shades.sub, Modifier.alpha(if (day != null && pace != null) 0f else 1f), line = 19)
        if (day != null && pace != null) Words(listOfNotNull(pace.days.getOrNull(day)?.let { stringResource(R.string.by_day, day + 1, Money.amount(it)) }, pace.prev?.getOrNull(day)?.let { stringResource(R.string.by_day_before, parts.before.orEmpty(), Money.amount(it)) }).joinToString("\n"), 14, 600, shades.sub, line = 19) }
    if (pace != null) { Gap(12); Lines(pace, parts.name, parts.before.orEmpty(), touched) { touched = it } }
}

/** The steps of the scale: 1, 2 or 5 times a power of ten, so that two or three lines fit under the highest value. */
private fun step(top: Double): Double {
    if (top <= 0) return 100.0
    val power = 10.0.pow(kotlin.math.floor(log10(top)))
    return listOf(.2, .5, 1.0, 2.0, 5.0).map { it * power }.first { top / it <= 3.2 }
}

/** What was spent day after day, this period over the last one, under the line of the plan. A finger on it reads out one day. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Lines(pace: Pace, now: String, before: String, touched: Int?, onTouch: (Int?) -> Unit) {
    val measure = rememberTextMeasurer()
    val mine = pace.days.map { it.toFloat() }
    val last = pace.prev.orEmpty().map { it.toFloat() }
    val plan = pace.planned?.takeIf { it.signum() > 0 }
    val top = (mine + last + listOfNotNull(plan?.toFloat())).maxOrNull()?.coerceAtLeast(1f) ?: 1f
    val step = step(top.toDouble()).toFloat()
    val length = maxOf(pace.length, mine.size, last.size, 2)
    val s = shades
    val small = type(12, 600, 16).copy(color = s.sub)
    val scale = generateSequence(0f) { it + step }.takeWhile { it <= maxOf(top, step) * 1.001f }.map { it to measure.measure(Money.amount(it.toBigDecimal(), 0), small) }.toList()
    val left = scale.maxOf { it.second.size.width } + with(LocalDensity.current) { 10.dp.toPx() }
    val says = listOfNotNull(stringResource(R.string.chart_says, now, Money.egp(pace.days.last()), pace.days.size), pace.prev?.getOrNull(pace.days.size - 1)?.let { stringResource(R.string.chart_says_before, before, Money.egp(it)) }, plan?.let { stringResource(R.string.chart_says_plan, Money.egp(it)) }).joinToString(" ")
    val dashes = PathEffect.dashPathEffect(with(LocalDensity.current) { floatArrayOf(5.dp.toPx(), 4.dp.toPx()) })
    FlowRow(Modifier.fillMaxWidth().clearAndSetSemantics { }, Arrangement.spacedBy(16.dp), Arrangement.spacedBy(4.dp)) {
        Key(now) { drawLine(s.mark, Offset(0f, center.y), Offset(size.width, center.y), 3.dp.toPx(), StrokeCap.Round) }
        if (last.size > 1) Key(before) { drawLine(s.quiet, Offset(0f, center.y), Offset(size.width, center.y), 2.5.dp.toPx(), StrokeCap.Round) }
        if (plan != null) Key(stringResource(R.string.plan_line, Money.amount(plan, 0))) { drawLine(s.sub, Offset(0f, center.y), Offset(size.width, center.y), 1.5.dp.toPx(), pathEffect = dashes) }
    }
    Gap(10)
    fun dayAt(x: Float, wide: Float) = ((x - left) / (wide - left) * (length - 1)).roundToInt().coerceIn(0, length - 1)
    Canvas(Modifier.fillMaxWidth().height(170.dp).semantics { contentDescription = says }.pointerInput(length, left) { detectTapGestures(onPress = { onTouch(dayAt(it.x, size.width.toFloat())); tryAwaitRelease(); onTouch(null) }) }
        .pointerInput(length, left) { detectHorizontalDragGestures(onDragEnd = { onTouch(null) }, onDragCancel = { onTouch(null) }) { change, _ -> onTouch(dayAt(change.position.x, size.width.toFloat())) } }) {
        val floor = size.height - scale[0].second.size.height - 6.dp.toPx()
        val roof = maxOf(scale[0].second.size.height / 2f, 7.dp.toPx())
        val edge = size.width - 7.dp.toPx()                                              // room for the dot at the end of a line
        fun x(day: Int) = left + (edge - left) * day / (length - 1)
        fun y(value: Float) = floor - (floor - roof) * (value.coerceAtLeast(0f) / maxOf(top, step))
        for ((value, text) in scale) {
            drawLine(if (value == 0f) s.rest else s.line, Offset(left, y(value)), Offset(size.width, y(value)), 1.dp.toPx())
            drawText(text, topLeft = Offset(left - 10.dp.toPx() - text.size.width, y(value) - text.size.height / 2f))
        }
        for (day in listOf(1, 16, length).distinct()) {
            val text = measure.measure("$day", small)
            drawText(text, topLeft = Offset((x(day - 1) - text.size.width / 2f).coerceIn(left, size.width - text.size.width), floor + 5.dp.toPx()))
        }
        if (plan != null) drawLine(s.sub, Offset(left, y(plan.toFloat())), Offset(size.width, y(plan.toFloat())), 1.5.dp.toPx(), pathEffect = dashes)
        touched?.let { drawLine(s.edge, Offset(x(it), 0f), Offset(x(it), floor), 1.5.dp.toPx()) }
        // the one before lies under this one
        if (last.size > 1) { drawPath(path(last, ::x, ::y), s.quiet, style = Stroke(2.5.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round)); dot(Offset(x(last.lastIndex), y(last.last())), s.quiet, s.panel) }
        if (mine.size > 1) drawPath(path(mine, ::x, ::y), s.mark, style = Stroke(3.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
        dot(Offset(x(mine.lastIndex), y(mine.last())), s.mark, s.panel)
    }
}

/** What a line of the chart stands for: a piece of it, and its name. */
@Composable
private fun Key(name: String, line: DrawScope.() -> Unit) = Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
    Canvas(Modifier.size(18.dp, 10.dp), onDraw = line)
    Words(name, 13, 600, shades.sub, line = 18, lines = 1)
}

private fun path(values: List<Float>, x: (Int) -> Float, y: (Float) -> Float) = Path().apply { values.forEachIndexed { i, v -> if (i == 0) moveTo(x(i), y(v)) else lineTo(x(i), y(v)) } }

private fun DrawScope.dot(at: Offset, color: Color, ring: Color) { drawCircle(ring, 7.dp.toPx(), at); drawCircle(color, 5.dp.toPx(), at) }

/** Needs next to wants. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun Needs(all: List<Share>) {
    val parts = all.filter { it.amount.signum() > 0 }
    val total = parts.sumOf { it.amount }
    if (total.signum() <= 0) return
    Panel(Modifier.fillMaxWidth()) {
        FlowRow(Modifier.fillMaxWidth(), Arrangement.SpaceBetween, Arrangement.spacedBy(8.dp)) {
            for (part in parts) Column(Modifier.semantics(mergeDescendants = true) { }) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(10.dp).clip(RoundedCornerShape(3.dp)).background(needColor(part.name)))
                    Words(needPercent(part, total), 14, 600, shades.sub, line = 19)
                }
                Words(Money.amount(part.amount), 18, 800, tight = -1f, line = 25)
            }
        }
        Gap(8)
        NeedsBar(parts, total)
    }
}

/** The same in one line of colors, with what each of them is under it. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun NeedsLine(all: List<Share>) {
    val parts = all.filter { it.amount.signum() > 0 }
    val total = parts.sumOf { it.amount }
    NeedsBar(parts, total)
    FlowRow(Modifier.fillMaxWidth().padding(top = 6.dp), Arrangement.SpaceBetween) { for (part in parts) Words(needPercent(part, total), 13, 600, shades.sub, line = 18) }
}

@Composable
private fun NeedsBar(parts: List<Share>, total: BigDecimal) =
    Row(Modifier.fillMaxWidth().height(14.dp), Arrangement.spacedBy(2.dp)) { for (part in parts) Box(Modifier.weight(part.amount.toFloat().coerceAtLeast(total.toFloat() * .01f)).fillMaxSize().clip(RoundedCornerShape(4.dp)).background(needColor(part.name))) }

@Composable
private fun needColor(name: String) = when (name) { "need" -> shades.needs; "want" -> shades.wants; "save" -> shades.word; else -> shades.quiet }

@Composable
private fun needPercent(part: Share, total: BigDecimal): String = stringResource(R.string.name_percent, stringResource(when (part.name) { "need" -> R.string.needs; "want" -> R.string.wants; "save" -> R.string.savings; else -> R.string.not_sorted }), percent(part.amount, total))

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
