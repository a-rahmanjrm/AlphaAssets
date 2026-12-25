package com.alphaassets.wfa

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.pdf.PdfDocument
import android.text.Layout
import android.text.StaticLayout
import android.text.TextDirectionHeuristics
import android.text.TextPaint
import android.view.View
import androidx.core.content.res.ResourcesCompat
import androidx.core.graphics.PathParser
import androidx.core.graphics.withScale
import androidx.core.graphics.withTranslation
import com.alphaassets.core.Look
import com.alphaassets.core.Money
import com.alphaassets.wfa.design.arabicFaces
import com.alphaassets.wfa.screens.Chapter
import com.alphaassets.wfa.screens.Piece
import java.io.ByteArrayOutputStream
import java.math.BigDecimal

/** Older phones round the width of each word, which shows in small writing. So everything is laid out this many times larger, and drawn back at its size. */
private const val FINE = 8f

class Pen(val paint: TextPaint) { fun measureText(text: String): Float = paint.measureText(text) / FINE }

class Laid(private val lines: StaticLayout) {
    val height = lines.height / FINE
    fun draw(on: Canvas) = on.withScale(1 / FINE, 1 / FINE) { lines.draw(this) }
}

/** What every file is written with. In a language that runs from right to left, names stand on the right and figures on the left. */
abstract class Paper(context: Context) {
    protected val app = context.getString(R.string.app_name)
    protected val rtl = context.resources.configuration.layoutDirection == View.LAYOUT_DIRECTION_RTL
    private val font = ResourcesCompat.getFont(context, R.font.manrope)
    private val faces = if (rtl) arabicFaces(context) else emptyMap()

    /** One pen for each look. With a new one every time the file would hold hundreds of copies of the font. */
    private val pens = HashMap<Triple<Float, Int, Int>, Pen>()
    protected fun pen(size: Float, weight: Int, ink: Int) = pens.getOrPut(Triple(size, weight, ink)) { Pen(TextPaint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG or Paint.LINEAR_TEXT_FLAG).apply { hinting = Paint.HINTING_OFF; textSize = size * FINE; color = ink; faces[weight]?.let { typeface = it } ?: run { typeface = font; fontVariationSettings = "'wght' $weight" }; fontFeatureSettings = "tnum" }) }

    /** [end]: at the end of its line, as a figure is. */
    protected fun lay(text: String, pen: Pen, wide: Float, end: Boolean = false): Laid = Money.inOrder(Money.tied(text)).let {
        // English runs from left to right, also when an Arabic name comes first, as on the screen. On an Arabic page an Arabic word makes the line run its way.
        val way = if (rtl) (if (Money.runsArabic(text)) TextDirectionHeuristics.RTL else TextDirectionHeuristics.LTR) else if (text.any { c -> c in 'A'..'Z' || c in 'a'..'z' } || end) TextDirectionHeuristics.LTR else TextDirectionHeuristics.FIRSTSTRONG_LTR
        val right = rtl != end
        Laid(StaticLayout.Builder.obtain(it, 0, it.length, pen.paint, (wide * FINE).toInt().coerceAtLeast(1)).setAlignment(if (right == way.isRtl(it, 0, it.length)) Layout.Alignment.ALIGN_NORMAL else Layout.Alignment.ALIGN_OPPOSITE).setLineSpacing(0f, 1.12f).setIncludePad(false).setTextDirection(way).build())
    }

    /** What is left over is green on paper too, and what is missing red. */
    protected fun ink(left: BigDecimal?): Int = when (left?.signum()) { 1 -> PLUS; -1 -> SHORT; else -> INK }

    companion object {
        const val WIDTH = 595                               // A4, in points
        const val HEIGHT = 842
        const val INK = 0xFF16181D.toInt()
        const val SUB = 0xFF5A5E68.toInt()
        const val LINE = 0xFFDADCE2.toInt()
        const val REST = 0xFFE6E8ED.toInt()
        val PLUS = Look().day.plus.rgb or (0xFF shl 24)
        val SHORT = Look().day.short.rgb or (0xFF shl 24)
    }
}

/** A report on pages of A4 paper, to read, print or send: all its chapters in the app's own words, with lists in place of the charts. [mark]: the color of its bars, as 0xRRGGBB. */
class ReportFile(context: Context, private val title: String, private val under: String, private val chapters: List<Chapter>, private val mark: Int) : Paper(context) {
    private val file = PdfDocument()
    private var page: PdfDocument.Page? = null
    private var pages = 0
    private var y = 0f
    private val canvas: Canvas get() = page!!.canvas

    fun write(): ByteArray {
        turn()
        words(title, pen(24f, 800, INK), 4f)
        words(under, pen(10f, 500, SUB), 6f)
        for (chapter in chapters) chapter(chapter)
        file.finishPage(page)
        return ByteArrayOutputStream().also(file::writeTo).toByteArray().also { file.close() }
    }

    private fun chapter(c: Chapter) {
        room(90f)                                           // a name never stands alone at the foot of a page
        if (y > EDGE) {
            y += 22f
            canvas.drawLine(EDGE, y, EDGE + WIDE, y, Paint().apply { color = LINE; strokeWidth = 1f })
            y += 12f
        }
        words(c.title, pen(15f, 800, INK), 6f)
        c.pieces.forEachIndexed { i, piece -> piece(piece, i == 0, c) }
    }

    private fun piece(p: Piece, first: Boolean, c: Chapter) {
        when (p) {
            is Piece.Big -> { words(p.figure, pen(19f, 800, INK), 2f); if (p.under.isNotEmpty()) words(p.under, pen(10f, 500, SUB), 6f) }
            is Piece.Say -> { if (p.strong && !first) y += 5f; words(p.text, pen(10.5f, if (p.strong) 700 else 500, if (p.strong) INK else SUB), 4f) }
            is Piece.Head -> if (p.text != c.title) { room(50f); if (!first) y += 8f; words(p.text, pen(11.5f, 800, INK), 4f) }
            is Piece.Line -> line(p.name, p.figure, p.small, p.strong, ink(p.left))
            is Piece.Meter -> { room(38f); line(p.name, p.figure, ""); bar(p.share); if (p.small.isNotEmpty()) words(p.small, pen(9f, 500, SUB), 7f) else y += 6f }
            is Piece.Columns -> p.lines.forEach { line(it.name, it.figure, it.small) }
            Piece.Pace, is Piece.Way -> { }
        }
    }

    private fun draw(text: Laid, x: Float, high: Float) = canvas.withTranslation(x, high) { text.draw(this) }

    private fun words(text: String, pen: Pen, after: Float) {
        val lines = lay(text, pen, WIDE)
        room(lines.height)
        draw(lines, EDGE, y)
        y += lines.height + after
    }

    /** A name, and its figure at the end of the line. */
    private fun line(name: String, figure: String, small: String, strong: Boolean = false, ink: Int = INK) {
        val pen = pen(10.5f, if (strong) 800 else 600, ink)
        val wide = if (figure.isEmpty()) 0f else pen.measureText(figure) + 14f
        val (words, value) = lay(name, pen(10.5f, if (strong) 800 else 500, INK), WIDE - wide) to figure.takeIf { it.isNotEmpty() }?.let { lay(it, pen, wide, end = true) }
        val note = small.takeIf { it.isNotEmpty() }?.let { lay(it, pen(9f, 500, SUB), WIDE - wide) }
        room(words.height + (note?.height ?: 0f) + 5f)
        val names = if (rtl) EDGE + wide else EDGE
        draw(words, names, y)
        value?.let { draw(it, if (rtl) EDGE else EDGE + WIDE - wide, y) }
        note?.let { draw(it, names, y + words.height + 1f) }
        y += words.height + (note?.height?.plus(1f) ?: 0f) + 5f
    }

    private fun bar(share: Float) {
        val pen = Paint(Paint.ANTI_ALIAS_FLAG)
        canvas.drawRoundRect(EDGE, y, EDGE + WIDE, y + 4f, 2f, 2f, pen.apply { color = REST })
        val full = WIDE * share.coerceIn(.01f, 1f)
        if (share > 0) canvas.drawRoundRect(if (rtl) EDGE + WIDE - full else EDGE, y, if (rtl) EDGE + WIDE else EDGE + full, y + 4f, 2f, 2f, pen.apply { color = mark or (0xFF shl 24) })
        y += 8f
    }

    /** Goes on to the next page when what comes next doesn't fit on this one. */
    private fun room(high: Float) { if (y + high > FOOT - 20f) turn() }

    private fun turn() {
        page?.let(file::finishPage)
        page = file.startPage(PdfDocument.PageInfo.Builder(WIDTH, HEIGHT, ++pages).create())
        y = EDGE
        val pen = pen(8.5f, 600, SUB)
        draw(lay(if (pages == 1) app else "$app, $title", pen, WIDE - 40f), if (rtl) EDGE + 40f else EDGE, FOOT)
        draw(lay("$pages", pen, 40f, end = true), if (rtl) EDGE else EDGE + WIDE - 40f, FOOT)
    }

    private companion object {
        const val EDGE = 46f
        const val WIDE = WIDTH - 2 * EDGE
        const val FOOT = HEIGHT - 42f
    }
}

/** The whole report on one sheet of A4: the three sums on top, and under them every part with its picture in two or three columns, as large as it fits. */
class OnePage(context: Context, private val title: String, private val under: String, private val sums: List<Pair<String, String>>, private val parts: List<Chapter>, private val mark: Int) : Paper(context) {
    private var canvas: Canvas? = null                      // null: only measuring
    private var scale = 1f

    fun write(): ByteArray {
        val file = PdfDocument()
        val page = file.startPage(PdfDocument.PageInfo.Builder(WIDTH, HEIGHT, 1).create())
        // The largest writing with which every part still fits. The last one is drawn whatever it takes.
        val (columns, size) = SIZES.find { (columns, size) -> scale = size; high(columns, layOut(columns)) <= FOOT - 12f - top() } ?: SIZES.last()
        scale = size
        canvas = page.canvas
        val y = top()
        for ((part, x, down) in layOut(columns)) part(part, x, y + down, wide(columns), true)
        words(app, pen(8f, 600, SUB), EDGE, FOOT, FULL)
        file.finishPage(page)
        return ByteArrayOutputStream().also(file::writeTo).toByteArray().also { file.close() }
    }

    private fun wide(columns: Int) = (FULL - GAP * (columns - 1)) / columns
    private fun high(columns: Int, places: List<Triple<Chapter, Float, Float>>) = places.maxOf { (part, _, down) -> down + part(part, 0f, 0f, wide(columns), false) }

    /** Each part in turn goes where most room is left. */
    private fun layOut(columns: Int): List<Triple<Chapter, Float, Float>> {
        val filled = FloatArray(columns)
        return parts.map { part ->
            val at = filled.indices.minBy { filled[it] }
            val x = EDGE + (if (rtl) columns - 1 - at else at) * (wide(columns) + GAP)
            Triple(part, x, filled[at]).also { filled[at] += part(part, 0f, 0f, wide(columns), false) + GAP }
        }
    }

    /** The title and the three sums. Returns where the parts begin. */
    private fun top(): Float {
        var y = EDGE
        y += words(title, pen(20f, 800, INK), EDGE, y, FULL) + 1f
        y += words(under, pen(8.5f, 500, SUB), EDGE, y, FULL) + 8f
        val each = (FULL - GAP * (sums.size - 1)) / sums.size
        var most = 0f
        sums.forEachIndexed { i, (name, sum) ->
            val x = EDGE + (if (rtl) sums.size - 1 - i else i) * (each + GAP)
            box(x, y, each, 40f)
            val high = words(name, pen(8.5f, 600, SUB), x + 9f, y + 7f, each - 18f)
            words(sum, pen(13f, 800, INK), x + 9f, y + 8f + high, each - 18f)
            most = 40f
        }
        return y + most + GAP
    }

    private fun box(x: Float, y: Float, wide: Float, high: Float) { canvas?.drawRoundRect(x, y, x + wide, y + high, 7f, 7f, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = LINE; style = Paint.Style.STROKE; strokeWidth = .8f }) }

    private fun words(text: String, pen: Pen, x: Float, y: Float, wide: Float, end: Boolean = false): Float = lay(text, pen, wide, end).let { lines -> canvas?.withTranslation(x, y) { lines.draw(this) }; lines.height }

    /** One part in its box. Returns how high it is. */
    private fun part(c: Chapter, x: Float, y: Float, wide: Float, frame: Boolean): Float {
        if (frame) box(x, y, wide, part(c, x, y, wide, false).also { })
        val keep = canvas
        if (!frame) canvas = null
        val (left, inner) = x + 9f * scale to wide - 18f * scale
        var at = y + 9f * scale
        val picture = 15f * scale
        icon(c, if (rtl) left + inner - picture else left, at, picture)
        val brief = pen(9.5f * scale, 800, INK)
        val sum = brief.measureText(c.brief).coerceAtMost(inner * .55f) + 4f
        val name = inner - picture - 6f * scale - sum
        val high = maxOf(words(c.title, pen(10.5f * scale, 800, INK), if (rtl) left + sum else left + picture + 6f * scale, at, name), words(c.brief, brief, if (rtl) left else left + inner - sum, at, sum, end = true), picture)
        at += high + 4f * scale
        for (p in c.pieces) at = piece(p, left, at, inner)
        canvas = keep
        return at + 6f * scale - y
    }

    private fun piece(p: Piece, x: Float, y: Float, wide: Float): Float = when (p) {
        is Piece.Head -> y + 3f * scale + words(p.text, pen(7.5f * scale, 700, SUB), x, y + 3f * scale, wide) + 1.5f * scale
        is Piece.Say -> y + words(p.text, pen(8.5f * scale, 500, SUB), x, y, wide) + 2f * scale
        is Piece.Line -> line(p.name, p.figure, p.small, p.strong, x, y, wide, ink(p.left))
        is Piece.Meter -> bar(p.share, x, line(p.name, p.figure, p.small, false, x, y, wide), wide)
        else -> y
    }

    private fun line(name: String, figure: String, small: String, strong: Boolean, x: Float, y: Float, wide: Float, ink: Int = INK): Float {
        val value = pen(8.5f * scale, if (strong) 800 else 600, ink)
        val room = (value.measureText(figure) + 6f).coerceAtMost(wide * .6f)
        val names = if (rtl) x + room else x
        val high = maxOf(words(name, pen(8.5f * scale, if (strong) 800 else 500, INK), names, y, wide - room), words(figure, value, if (rtl) x else x + wide - room, y, room, end = true))
        return y + high + (if (small.isEmpty()) 0f else words(small, pen(7.2f * scale, 500, SUB), x, y + high, wide)) + 2.5f * scale
    }

    private fun bar(share: Float, x: Float, y: Float, wide: Float): Float {
        val (thick, full) = 2.6f * scale to wide * share.coerceIn(0f, 1f)
        val pen = Paint(Paint.ANTI_ALIAS_FLAG)
        canvas?.drawRoundRect(x, y, x + wide, y + thick, thick / 2, thick / 2, pen.apply { color = REST })
        if (share > 0) canvas?.drawRoundRect(if (rtl) x + wide - full else x, y, if (rtl) x + wide else x + full, y + thick, thick / 2, thick / 2, pen.apply { color = mark or (0xFF shl 24) })
        return y + thick + 4f * scale
    }

    /** The app's own line icon. Its name is its drawing (see Icons). */
    private fun icon(c: Chapter, x: Float, y: Float, size: Float) {
        val on = canvas ?: return
        val pen = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 2f; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND; color = mark or (0xFF shl 24) }
        on.withTranslation(x, y) { scale(size / 24f, size / 24f); drawPath(PathParser.createPathFromPathData(c.icon.name), pen) }
    }

    private companion object {
        const val EDGE = 34f
        const val FULL = WIDTH - 2 * EDGE
        const val GAP = 9f
        const val FOOT = HEIGHT - 32f
        val SIZES = listOf(2 to 1.15f, 2 to 1.05f, 2 to .95f, 2 to .88f, 3 to .86f, 2 to .8f, 3 to .78f, 3 to .7f, 3 to .62f, 3 to .55f, 3 to .48f)
    }
}
