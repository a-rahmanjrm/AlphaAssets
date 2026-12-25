package com.alphaassets.wfa

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.pdf.PdfDocument
import android.text.Layout
import android.text.StaticLayout
import android.text.TextDirectionHeuristics
import android.text.TextPaint
import androidx.core.content.res.ResourcesCompat
import androidx.core.graphics.withTranslation
import com.alphaassets.core.Money
import com.alphaassets.wfa.screens.Chapter
import com.alphaassets.wfa.screens.Piece
import java.io.ByteArrayOutputStream

/** A report on pages of A4 paper, to read, print or send: all its chapters in the app's own words, with lists in place of the charts. [mark]: the color of its bars, as 0xRRGGBB. */
class ReportFile(context: Context, private val title: String, private val under: String, private val chapters: List<Chapter>, private val mark: Int) {
    private val app = context.getString(R.string.app_name)
    private val font = ResourcesCompat.getFont(context, R.font.manrope)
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
            is Piece.Line -> line(p.name, p.figure, p.small, p.strong)
            is Piece.Meter -> { room(38f); line(p.name, p.figure, ""); bar(p.share); if (p.small.isNotEmpty()) words(p.small, pen(9f, 500, SUB), 7f) else y += 6f }
            is Piece.Columns -> p.lines.forEach { line(it.name, it.figure, it.small) }
            Piece.Pace, is Piece.Way -> { }
        }
    }

    /** One pen for each look. With a new one every time the file would hold hundreds of copies of the font. */
    private val pens = HashMap<Triple<Float, Int, Int>, TextPaint>()
    private fun pen(size: Float, weight: Int, ink: Int) = pens.getOrPut(Triple(size, weight, ink)) { TextPaint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG or Paint.LINEAR_TEXT_FLAG).apply { hinting = Paint.HINTING_OFF; typeface = font; textSize = size; color = ink; fontVariationSettings = "'wght' $weight"; fontFeatureSettings = "tnum" } }

    private fun lay(text: String, pen: TextPaint, wide: Float, end: Boolean = false): StaticLayout = Money.inOrder(Money.tied(text)).let {
        // English runs from left to right, also when an Arabic name comes first, as on the screen.
        val way = if (text.any { c -> c in 'A'..'Z' || c in 'a'..'z' } || end) TextDirectionHeuristics.LTR else TextDirectionHeuristics.FIRSTSTRONG_LTR
        StaticLayout.Builder.obtain(it, 0, it.length, pen, wide.toInt()).setAlignment(if (end) Layout.Alignment.ALIGN_OPPOSITE else Layout.Alignment.ALIGN_NORMAL).setLineSpacing(0f, 1.12f).setIncludePad(false).setTextDirection(way).build()
    }

    private fun draw(text: StaticLayout, x: Float, high: Float) = canvas.withTranslation(x, high) { text.draw(this) }

    private fun words(text: String, pen: TextPaint, after: Float) {
        val lines = lay(text, pen, WIDE)
        room(lines.height.toFloat())
        draw(lines, EDGE, y)
        y += lines.height + after
    }

    /** A name, and its figure at the end of the line. */
    private fun line(name: String, figure: String, small: String, strong: Boolean = false) {
        val pen = pen(10.5f, if (strong) 800 else 600, INK)
        val wide = if (figure.isEmpty()) 0f else pen.measureText(figure) + 14f
        val (words, value) = lay(name, pen(10.5f, if (strong) 800 else 500, INK), WIDE - wide) to figure.takeIf { it.isNotEmpty() }?.let { lay(it, pen, wide, end = true) }
        val note = small.takeIf { it.isNotEmpty() }?.let { lay(it, pen(9f, 500, SUB), WIDE - wide) }
        room(words.height + (note?.height ?: 0) + 5f)
        draw(words, EDGE, y)
        value?.let { draw(it, EDGE + WIDE - wide, y) }
        note?.let { draw(it, EDGE, y + words.height + 1f) }
        y += words.height + (note?.height?.plus(1) ?: 0) + 5f
    }

    private fun bar(share: Float) {
        val pen = Paint(Paint.ANTI_ALIAS_FLAG)
        canvas.drawRoundRect(EDGE, y, EDGE + WIDE, y + 4f, 2f, 2f, pen.apply { color = REST })
        if (share > 0) canvas.drawRoundRect(EDGE, y, EDGE + WIDE * share.coerceIn(.01f, 1f), y + 4f, 2f, 2f, pen.apply { color = mark or (0xFF shl 24) })
        y += 8f
    }

    /** Goes on to the next page when what comes next doesn't fit on this one. */
    private fun room(high: Float) { if (y + high > FOOT - 20f) turn() }

    private fun turn() {
        page?.let(file::finishPage)
        page = file.startPage(PdfDocument.PageInfo.Builder(PAPER, HIGH, ++pages).create())
        y = EDGE
        val pen = pen(8.5f, 600, SUB)
        draw(lay(if (pages == 1) app else "$app, $title", pen, WIDE - 40f), EDGE, FOOT)
        draw(lay("$pages", pen, 40f, end = true), EDGE + WIDE - 40f, FOOT)
    }

    private companion object {
        const val PAPER = 595                               // A4, in points
        const val HIGH = 842
        const val EDGE = 46f
        const val WIDE = PAPER - 2 * EDGE
        const val FOOT = HIGH - 42f
        const val INK = 0xFF16181D.toInt()
        const val SUB = 0xFF5A5E68.toInt()
        const val LINE = 0xFFDADCE2.toInt()
        const val REST = 0xFFE6E8ED.toInt()
    }
}
