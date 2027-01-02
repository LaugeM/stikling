package app.stikling.sitter

import android.content.Context
import android.graphics.*
import android.graphics.pdf.PdfDocument
import android.print.PageRange
import android.print.PrintAttributes
import android.print.pdf.PrintedPdfDocument
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import app.stikling.core.care.*
import java.io.OutputStream
import kotlin.math.min

internal data class PaperCell(val text: String, val photo: Bitmap? = null)

/** Draw the public sheet, including a real visits table and plant cards. The only destination this
 * renderer can see is an already unlinked private file. No markup, URI, or network is interpreted. */
internal fun writeSitterPdf(
    context: Context, attrs: PrintAttributes, ranges: Array<out PageRange>, sheet: SitterPage,
    words: SitterWords, photos: Map<String, Bitmap>, out: OutputStream, check: () -> Unit,
): Array<PageRange> {
    val doc = PrintedPdfDocument(context, attrs)
    val paper = SitterPdfFlow(doc, ranges, check)
    try {
        drawSitterSheet(sheet, words, photos, paper)
        paper.finish()
        check()
        doc.writeTo(out)
        return paper.written.toTypedArray()
    } finally {
        paper.finish()
        doc.close()
    }
}

internal interface SitterPaperRows {
    val width: Int
    fun freshPage()
    fun row(cells: List<PaperCell>, size: Float = 11f, bold: Boolean = false, bordered: Boolean = false,
            weights: List<Float> = List(cells.size) { 1f })
}

/** The PDF canvas and the print-content tests receive these exact cells, never editor-only data. */
internal fun drawSitterSheet(page: SitterPage, words: SitterWords, photos: Map<String, Bitmap>, paper: SitterPaperRows) {
    val sheet = page.forSitter(words)
    fun text(s: String?, size: Float = 11f, bold: Boolean = false) {
        if (!s.isNullOrBlank()) paper.row(listOf(PaperCell(s)), size, bold)
    }
    fun image(card: SitterCard) = if (sheet.showPhotos) card.photoId?.let(photos::get) else null
    fun dayLine(card: SitterCard) = if (card.checkNote == null && sheet.choices.layout == SitterLayout.Labels && card.visits.isNotEmpty())
        words.text("sitter_sheet_text_check_on", card.visits.joinToString(", ") { words.day(it, true) }) else null
    text(sheet.title, 19f, true)
    text(sheet.header)
    if (sheet.choices.layout == SitterLayout.Labels && sheet.hasDates) {
        text(words.text("sitter_sheet_visits"), 11f, true)
        text(sheet.dates.joinToString(" · ") { words.day(it) })
    }
    text(sheet.generalNote)
    text(words.text("sitter_sheet_heading"), 14f, true)
    sheet.box.check.forEach { text(it) }
    if (sheet.box.steps.isNotEmpty()) text(words.text("sitter_sheet_steps_heading"), 12f, true)
    sheet.box.steps.forEach { (name, s) -> text(listOfNotNull(name, s).joinToString(": ")) }
    text(sheet.box.topUp)
    if (sheet.hasDates && sheet.choices.layout == SitterLayout.Visits) {
        for (visit in sheet.byVisit) {
            text(words.day(visit.day, true) + " · " + words.text("sitter_sheet_to_check", visit.count.toString()), 14f, true)
            if (visit.count == 0) text(words.text("sitter_sheet_nothing_to_check"))
            for (group in visit.groups) {
                text(group.heading, 12f, true)
                for (card in group.cards) {
                    val desc = listOfNotNull(card.spot, card.how, card.water).joinToString(" · ")
                    paper.row(listOf(PaperCell(listOf("□  " + card.label, desc).filter(String::isNotBlank).joinToString("\n"), image(card))))
                }
            }
        }
    }
    if (sheet.hasDates && sheet.choices.layout == SitterLayout.Chart) {
        for (days in sheet.dates.chunked(7)) {
            val weights = listOf(3f) + List(days.size) { 1f } + 2f
            val headings = listOf(words.text("sitter_sheet_chart_plant")) + days.map { words.day(it) } + words.text("sitter_sheet_chart_how")
            paper.row(headings.map { PaperCell(it) }, 9f, true, true, weights)
            for (group in sheet.groups) {
                text(group.heading, 10f, true)
                for (card in group.cards) {
                    val name = PaperCell(listOfNotNull(card.label, card.spot).joinToString("\n"), image(card))
                    val cells = listOf(name) + days.map { PaperCell(if (it in card.visits) "□" else "·") } +
                        PaperCell(listOfNotNull(card.how, card.water, card.meter).joinToString(" · "))
                    paper.row(cells, 9f, bordered = true, weights = weights)
                }
            }
        }
        text(words.text("sitter_sheet_chart_key"))
    }
    if (sheet.hasDates && sheet.choices.layout != SitterLayout.Labels && sheet.groups.isNotEmpty()) paper.freshPage()
    val columns = if (paper.width >= 440) 2 else 1
    for (group in sheet.groups) {
        text(group.heading, 14f, true)
        for (row in group.cards.chunked(columns)) {
            val cells = row.map { card ->
                val body = listOf(card.label) + card.printedDetails() + listOfNotNull(dayLine(card))
                PaperCell(body.joinToString("\n"), image(card))
            }
            paper.row(cells, bordered = true, weights = List(columns) { 1f })
        }
    }
}

private class SitterPdfFlow(
    private val doc: PrintedPdfDocument, private val ranges: Array<out PageRange>, private val check: () -> Unit,
) : SitterPaperRows {
    override val width = doc.pageContentRect.width().coerceAtLeast(1)
    private val height = doc.pageContentRect.height().coerceAtLeast(1)
    val written = mutableListOf<PageRange>()
    private var page: PdfDocument.Page? = null
    private var number = -1
    private var y = 0
    private val border = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; color = Color.GRAY; strokeWidth = 0.7f }
    private val picture = Paint(Paint.FILTER_BITMAP_FLAG)

    fun finish() { page?.let { doc.finishPage(it) }; page = null }

    override fun freshPage() {
        check()
        finish()
        number++
        y = 0
        if (ranges.any { number in it.start..it.end }) {
            page = doc.startPage(number)
            written += PageRange(number, number)
        }
    }

    /** Keep a row together if it fits on a fresh page. Even instructions longer than a page
     * wrap and continue; clipping is only to this part of a row, never to a fixed card height. */
    override fun row(cells: List<PaperCell>, size: Float, bold: Boolean, bordered: Boolean, weights: List<Float>) {
        check()
        if (number < 0) freshPage()
        val pad = if (bordered) 4 else 2
        val widths = weights.map { (width * it / weights.sum()).toInt().coerceAtLeast(1) }
        val label = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            textSize = size; color = Color.BLACK; typeface = if (bold) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
        }
        val pictures = cells.mapIndexed { i, cell ->
            val bmp = cell.photo
            if (bmp == null) null else {
                val scale = min(48f / maxOf(bmp.width, bmp.height), (widths[i] - 2 * pad).coerceAtLeast(1).toFloat() / bmp.width)
                RectF(pad.toFloat(), pad.toFloat(), pad + bmp.width * scale, pad + bmp.height * scale)
            }
        }
        val layouts = cells.mapIndexed { i, cell ->
            StaticLayout.Builder.obtain(cell.text, 0, cell.text.length, label, (widths[i] - 2 * pad).coerceAtLeast(1))
                .setAlignment(Layout.Alignment.ALIGN_NORMAL).setIncludePad(false).build()
        }
        val starts = pictures.map { (it?.bottom?.toInt()?.plus(pad) ?: pad) }
        val total = layouts.indices.maxOf { starts[it] + layouts[it].height + pad }
        if (y == height || (y > 0 && total <= height && total > height - y)) freshPage()
        var offset = 0
        while (offset < total) {
            check()
            val take = min(total - offset, height - y)
            var x = 0
            val canvas = page?.canvas
            layouts.forEachIndexed { i, layout ->
                if (canvas != null) {
                    canvas.save()
                    try {
                        canvas.clipRect(x, y, x + widths[i], y + take)
                        canvas.translate(x.toFloat(), (y - offset).toFloat())
                        if (bordered) canvas.drawRect(0.5f, 0.5f, widths[i] - 0.5f, total - 0.5f, border)
                        val bitmap = cells[i].photo
                        if (bitmap != null) pictures[i]?.let { canvas.drawBitmap(bitmap, null, it, picture) }
                        canvas.translate(pad.toFloat(), starts[i].toFloat())
                        layout.draw(canvas)
                    } finally { canvas.restore() }
                }
                x += widths[i]
            }
            y += take
            offset += take
            if (offset < total) freshPage()
        }
        y = (y + if (bordered) 2 else 1).coerceAtMost(height)
    }
}
