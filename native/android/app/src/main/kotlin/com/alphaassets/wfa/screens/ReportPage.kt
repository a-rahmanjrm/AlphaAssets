package com.alphaassets.wfa.screens

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.alphaassets.core.Look
import com.alphaassets.core.Paths
import com.alphaassets.core.Report
import com.alphaassets.core.Tongue
import com.alphaassets.core.marks
import com.alphaassets.wfa.R
import com.alphaassets.wfa.ReportFile
import com.alphaassets.wfa.design.Gap
import com.alphaassets.wfa.design.Icons
import com.alphaassets.wfa.design.OneLine
import com.alphaassets.wfa.design.Panel
import com.alphaassets.wfa.design.Progress
import com.alphaassets.wfa.design.QuietButton
import com.alphaassets.wfa.design.Sheet
import com.alphaassets.wfa.design.Words
import com.alphaassets.wfa.design.shades
import com.alphaassets.wfa.design.type
import com.alphaassets.wfa.outbox
import com.alphaassets.wfa.share
import kotlin.math.ceil
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** One chapter of a report, on a page of its own. [period] is empty for the one that runs now. */
@Composable
fun ChapterPage(kind: String, period: String, key: String, onBack: () -> Unit) {
    val path = Paths.report(kind, period)
    val shown = known<Report>(path)
    val (from, today) = LocalResources.current to LocalWallet.current.today()
    val report = shown.value
    val riba = seesRiba
    val parts = remember(report, from, today, riba) { report?.let { Chapters(it, from, today, riba) } }
    val chapter = parts?.pages?.find { it.key == key }
    val go = LocalGo.current
    ListPage(chapter?.title ?: stringResource(R.string.report), shown, listOf(path), onBack) {
        if (report == null || parts == null) return@ListPage
        if (chapter?.pieces?.firstOrNull() !is Piece.Head) item("which") { Words(listOf(parts.name, parts.range).filter { it.isNotEmpty() }.joinToString(". "), 14, 600, shades.sub, Modifier.padding(horizontal = 4.dp), line = 20) }
        if (chapter == null) { item("none") { Words(stringResource(R.string.no_spending_here), 16, 500, shades.sub, Modifier.padding(4.dp, 12.dp), line = 23) }; return@ListPage }
        items(groups(chapter.pieces)) { group ->
            Column(Modifier.fillMaxWidth()) {
                (group.first() as? Piece.Head)?.let { Title(it.text); Gap(4) }
                val inside = group.filter { it !is Piece.Head && it !is Piece.Way }
                if (inside.isNotEmpty()) Panel(Modifier.fillMaxWidth()) { inside.forEachIndexed { i, piece -> Show(piece, i == 0, report, parts) } }
                for (way in group.filterIsInstance<Piece.Way>()) { Gap(8); QuietButton(way.text, { go(way.place) }, Modifier.fillMaxWidth(), high = 54.dp) }
            }
        }
    }
}

/** What stands together: each head starts the next group. */
fun groups(pieces: List<Piece>): List<List<Piece>> = pieces.fold(mutableListOf<MutableList<Piece>>()) { all, piece -> if (all.isEmpty() || piece is Piece.Head) all += mutableListOf(piece) else all.last() += piece; all }

@Composable
private fun ColumnScope.Show(piece: Piece, first: Boolean, report: Report, parts: Chapters) {
    when (piece) {
        is Piece.Big -> { OneLine(piece.figure, 34, 18, 800, shades.ink, align = TextAlign.Start, tight = -3f); if (piece.under.isNotEmpty()) Words(piece.under, 14, 600, shades.sub, Modifier.padding(bottom = 8.dp), line = 20) }
        is Piece.Say -> Words(piece.text, 15, if (piece.strong) 700 else 500, if (piece.strong) shades.ink else shades.sub, Modifier.padding(top = if (first) 0.dp else if (piece.strong) 12.dp else 6.dp), line = 21)
        is Piece.Line -> Fact(piece.name, piece.figure, piece.small, piece.strong, piece.left?.let(shades::left) ?: Color.Unspecified)
        is Piece.Meter -> Column(Modifier.fillMaxWidth().padding(vertical = 6.dp).semantics(mergeDescendants = true) { }) {
            Fact(piece.name, piece.figure)
            Progress(piece.share.coerceIn(0f, 1f))
            if (piece.small.isNotEmpty()) Words(piece.small, 13, 500, shades.sub, Modifier.padding(top = 5.dp), line = 18)
        }
        is Piece.Columns -> { ColumnsChart(piece); Gap(8); piece.lines.forEach { Fact(it.name, it.figure, it.small) } }
        Piece.Pace -> { Gap(12); DayChart(report, parts, parts.compared().joinToString("\n")) }
        is Piece.Head, is Piece.Way -> { }
    }
}

/** One column for each period, or two. A finger on them reads out a period, and the list under them has the same figures. */
@Composable
private fun ColumnsChart(c: Piece.Columns) {
    val measure = rememberTextMeasurer()
    val density = LocalDensity.current
    val s = shades
    val small = type(12, 600, 16)
    val values = c.series.flatMap { it.values }.filterNotNull()
    if (values.isEmpty()) return
    var touched by remember(c) { mutableStateOf<Int?>(null) }
    val marks = marks(values)
    val scale = marks.map { measure.measure(c.scale(it), small.copy(color = s.sub)) }
    val names = c.labels.map { measure.measure(if (Tongue.now == Tongue.AR) it.substringBefore(' ') else it.take(3), small.copy(color = s.sub)) }
    val left = scale.maxOf { it.size.width } + with(density) { 8.dp.toPx() }
    val fills = listOf(s.mark, s.quiet)
    Words(touched?.let(c::read) ?: c.name, 14, 600, shades.sub, line = 19)
    if (c.series.size > 1) Row(Modifier.padding(top = 6.dp), Arrangement.spacedBy(16.dp)) {
        c.series.forEachIndexed { i, one -> Row(horizontalArrangement = Arrangement.spacedBy(7.dp), verticalAlignment = Alignment.CenterVertically) { Box(Modifier.size(10.dp).clip(RoundedCornerShape(3.dp)).background(fills[i])); Words(one.name, 13, 600, shades.sub, line = 18) } }
    }
    Gap(12)
    fun at(x: Float, wide: Float) = ((x - left) / ((wide - left) / c.labels.size)).toInt().coerceIn(c.labels.indices)
    Canvas(Modifier.fillMaxWidth().height(170.dp).semantics { contentDescription = c.name }.pointerInput(c) { detectTapGestures(onPress = { touched = at(it.x, size.width.toFloat()); tryAwaitRelease(); touched = null }) }
        .pointerInput(c) { detectHorizontalDragGestures(onDragEnd = { touched = null }, onDragCancel = { touched = null }) { change, _ -> touched = at(change.position.x, size.width.toFloat()) } }) {
        val floor = size.height - names.maxOf { it.size.height } - 6.dp.toPx()
        val roof = scale.maxOf { it.size.height } / 2f
        val band = (size.width - left) / c.labels.size
        fun y(value: Float) = floor - (floor - roof) * ((value - marks.first()) / (marks.last() - marks.first()))
        touched?.let { drawRect(s.up, Offset(left + band * it, 0f), Size(band, floor)) }
        marks.forEachIndexed { i, mark ->
            val high = y(mark.toFloat())
            drawLine(if (mark == 0L) s.rest else s.line, Offset(left, high), Offset(size.width, high), 1.dp.toPx())
            drawText(scale[i], topLeft = Offset(left - 8.dp.toPx() - scale[i].size.width, high - scale[i].size.height / 2f))
        }
        val gap = 2.dp.toPx()
        val many = c.series.size
        val thick = minOf(24.dp.toPx(), (band * .62f - gap * (many - 1)) / many)
        val every = ceil((names.maxOf { it.size.width } + 4.dp.toPx()) / band).toInt().coerceAtLeast(1)          // with large text there may only be room for every second name
        c.labels.indices.forEach { i ->
            c.series.forEachIndexed { k, one ->
                val value = one.values[i]?.toFloat() ?: return@forEachIndexed
                val x = left + band * i + (band - thick * many - gap * (many - 1)) / 2 + k * (thick + gap)
                val (zero, end) = y(0f) to y(value)
                val tall = maxOf(kotlin.math.abs(zero - end), if (value != 0f) 1.dp.toPx() else 0f)
                val round = CornerRadius(minOf(4.dp.toPx(), tall, thick / 2))
                val box = if (value >= 0) Rect(x, zero - tall, x + thick, zero) else Rect(x, zero, x + thick, zero + tall)
                val (over, under) = if (value >= 0) round to CornerRadius.Zero else CornerRadius.Zero to round
                drawPath(Path().apply { addRoundRect(RoundRect(box, over, over, under, under)) }, fills[k])
            }
            if ((c.labels.lastIndex - i) % every == 0) drawText(names[i], topLeft = Offset((left + band * (i + .5f) - names[i].size.width / 2f).coerceAtMost(size.width - names[i].size.width), floor + 5.dp.toPx()))
        }
    }
}

/** The report as a file for another app of the phone. The PDF is made here, also without a connection. */
@Composable
fun ShareReport(report: Report, parts: Chapters, onClose: () -> Unit) = Sheet(onClose, stringResource(R.string.share_report), stringResource(R.string.share_text)) {
    val wallet = LocalWallet.current
    val context = LocalContext.current
    val online by wallet.online.collectAsStateWithLifecycle()
    val settings by wallet.settings.collectAsStateWithLifecycle()
    val doing = rememberDoing()
    val (name, all) = stringResource(R.string.file_report, report.label) to stringResource(R.string.file_data, wallet.today().toString())
    val made = stringResource(R.string.file_made, days.known(wallet.today().toString()))
    fun send(file: String, kind: String, bytes: suspend () -> ByteArray) = doing.go({ context.outbox.put(file, bytes()) }) { context.share(it, kind); onClose() }
    Refusal(doing, Modifier.padding(bottom = 10.dp))
    QuietButton(stringResource(R.string.share_pdf), { send("$name.pdf", "application/pdf") { withContext(Dispatchers.Default) { ReportFile(context, report.label, listOf(parts.range, made).filter { it.isNotEmpty() }.joinToString(". "), parts.all, (settings.look?.read() ?: Look()).day.mark.rgb).write() } } },
        Modifier.fillMaxWidth(), Icons.page, enabled = !doing.busy, high = 56.dp)
    Gap(8)
    QuietButton(stringResource(R.string.share_csv), { send("$name.csv", "text/csv") { wallet.file("/api/export/reports?kind=${report.kind}&period=${report.period}") } }, Modifier.fillMaxWidth(), Icons.bills, enabled = online && !doing.busy, high = 56.dp)
    Gap(8)
    QuietButton(stringResource(R.string.share_all), { send("$all.json", "application/json") { wallet.ask("/api/insights/export").text.encodeToByteArray() } }, Modifier.fillMaxWidth(), Icons.base, enabled = online && !doing.busy, high = 56.dp)
    if (!online) Words(stringResource(R.string.share_all_needs), 14, 600, shades.sub, Modifier.padding(top = 10.dp), line = 20)
    Gap(8)
}
