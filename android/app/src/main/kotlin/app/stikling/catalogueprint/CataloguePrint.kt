package app.stikling.catalogueprint

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.os.Bundle
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import android.print.PrintAttributes
import android.print.PrintDocumentAdapter
import android.print.PrintDocumentInfo
import android.print.PrintManager
import android.print.PageRange
import android.print.pdf.PrintedPdfDocument
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import androidx.compose.runtime.staticCompositionLocalOf
import app.stikling.core.media.MediaStore
import app.stikling.core.storage.RecordSpace
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import app.stikling.core.sync.PhotoSize
import app.stikling.story.withPaperMargins
import java.io.FileOutputStream
import kotlin.math.min
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Hand the finished adapter to Android. The screen test inspects the same adapter at this boundary. */
internal val LocalCataloguePrint = staticCompositionLocalOf<(Context, String, CataloguePrint) -> Unit> {
    { context, title, document ->
        (context.getSystemService(Context.PRINT_SERVICE) as PrintManager).print(title, document, null)
        Unit
    }
}

/** One line of the printed catalogue, already formatted for the paper and the preview. */
internal sealed interface CataloguePaperLine {
    /** The catalogue title, the count line and the line about plants that are gone. */
    data class Title(val title: String, val countLine: String, val goneLine: String?) : CataloguePaperLine
    /** A group heading, like a room or a genus. */
    data class GroupHeading(val text: String) : CataloguePaperLine
    /** One plant, with only the columns that are shown. */
    data class Row(
        val photoId: String?,
        val photoAlt: String,
        val number: String?,
        val name: String,
        val botanical: String?,
        val place: String?,
        val received: String?,
        val price: String?,
        val left: String?,
        val showPhoto: Boolean = photoId != null,
    ) : CataloguePaperLine
    /** A group or overall price total. */
    data class Total(val text: String) : CataloguePaperLine
}

/** The system print service (including Save as PDF) receives only the chosen paper, with no HTML, URI or network. */
internal class CataloguePrint(
    private val context: Context,
    private val title: String,
    val lines: List<CataloguePaperLine>,
    private val media: MediaStore,
    private val space: RecordSpace,
    private val stillOwner: () -> Boolean,
    private val stillReviewed: suspend () -> Boolean,
    private val changedMessage: String,
) : PrintDocumentAdapter() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var attributes: PrintAttributes? = null

    override fun onLayout(old: PrintAttributes?, new: PrintAttributes, signal: CancellationSignal,
                          cb: LayoutResultCallback, extras: Bundle?) {
        attributes = withPaperMargins(new)
        if (signal.isCanceled || !stillOwner()) { cb.onLayoutCancelled(); return }
        cb.onLayoutFinished(PrintDocumentInfo.Builder(title + ".pdf")
            .setContentType(PrintDocumentInfo.CONTENT_TYPE_DOCUMENT).setPageCount(PrintDocumentInfo.PAGE_COUNT_UNKNOWN).build(), old != new)
    }

    override fun onWrite(ranges: Array<out PageRange>, destination: ParcelFileDescriptor, signal: CancellationSignal, cb: WriteResultCallback) {
        val attrs = attributes ?: run { cb.onWriteFailed(null); return }
        scope.launch {
            try {
                val written = withContext(Dispatchers.IO) {
                    val doc = PrintedPdfDocument(context, attrs)
                    try {
                        cancellation(signal)
                        if (!stillReviewed()) throw CatalogueChanged()
                        var page: android.graphics.pdf.PdfDocument.Page? = null
                        val pages = draw(doc.pageContentRect.width().coerceAtLeast(1),
                            doc.pageContentRect.height().coerceAtLeast(1), ranges, signal,
                            start = { number -> doc.startPage(number).also { page = it }.canvas },
                            finish = { page?.let(doc::finishPage); page = null },
                        )
                        // A sync or edit can happen while preparing a long document. Nothing
                        // has reached the system's destination before this final check.
                        if (!stillReviewed()) throw CatalogueChanged()
                        cancellation(signal)
                        FileOutputStream(destination.fileDescriptor).use { doc.writeTo(it) }
                        pages.toTypedArray()
                    } finally {
                        doc.close()
                    }
                }
                cb.onWriteFinished(written)
            } catch (_: CancellationException) { cb.onWriteCancelled() }
            catch (_: CatalogueChanged) {
                // Storage may change after the preparation check. Do not silently produce a
                // different PDF; fail the print and let the user prepare it again.
                cb.onWriteFailed(changedMessage)
            } catch (_: Exception) { cb.onWriteFailed(null) }
        }
    }

    private fun cancellation(signal: CancellationSignal) {
        if (signal.isCanceled || !stillOwner()) throw CancellationException()
    }

    // Android can retain image data until the PDF is written. Bound each 48 point picture
    // even when a collection only has the large original on this device.
    private suspend fun thumbnail(id: String): Bitmap? {
        for (size in listOf(PhotoSize.Thumbnail, PhotoSize.Full)) {
            val bytes = try { media.photo(space, id, size) } catch (_: java.io.IOException) { null } ?: continue
            val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
            if (options.outWidth <= 0 || options.outHeight <= 0) continue
            options.inJustDecodeBounds = false
            options.inSampleSize = 1
            while (maxOf(options.outWidth, options.outHeight) / options.inSampleSize > 144) options.inSampleSize *= 2
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)?.let { return it }
        }
        return null
    }

    internal suspend fun draw(
        width: Int, height: Int, ranges: Array<out PageRange>, signal: CancellationSignal,
        start: (Int) -> Canvas, finish: () -> Unit,
    ): List<PageRange> {
        val result = mutableListOf<PageRange>()
        var pageNumber = 0
        var y = 0f
        var canvas: Canvas? = null
        fun next() {
            if (canvas != null) finish()
            canvas = null; y = 0f
            cancellation(signal)
            if (ranges.any { pageNumber in it.start..it.end }) {
                canvas = start(pageNumber)
                result.add(PageRange(pageNumber, pageNumber))
            }
            pageNumber++
        }
        fun room(h: Float) { if (y > 0 && y + h > height) next() }
        fun text(value: String, size: Float, bold: Boolean, italic: Boolean = false, gapAfter: Float = 3f) {
            val paint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.BLACK; textSize = size
                typeface = when {
                    bold && italic -> Typeface.defaultFromStyle(Typeface.BOLD_ITALIC)
                    bold -> Typeface.DEFAULT_BOLD
                    italic -> Typeface.defaultFromStyle(Typeface.ITALIC)
                    else -> Typeface.DEFAULT
                }
            }
            val layout = StaticLayout.Builder.obtain(value, 0, value.length, paint, width)
                .setAlignment(Layout.Alignment.ALIGN_NORMAL).setIncludePad(false).build()
            for (i in 0 until layout.lineCount) {
                val top = layout.getLineTop(i).toFloat(); val h = layout.getLineBottom(i) - top
                room(h)
                canvas?.let { c -> c.save(); c.clipRect(0f, y, width.toFloat(), y + h)
                    c.translate(0f, y - top); layout.draw(c); c.restore() }
                y += h
            }
            y += gapAfter
        }

        try {
            next()
            for (line in lines) {
                cancellation(signal)
                when (line) {
                    is CataloguePaperLine.Title -> {
                        text(line.title, 18f, bold = true, gapAfter = 5f)
                        text(line.countLine, 11f, bold = false)
                        line.goneLine?.let { text(it, 11f, bold = false) }
                        y += 8f
                    }
                    is CataloguePaperLine.GroupHeading -> {
                        y += 6f
                        text(line.text, 14f, bold = true, gapAfter = 5f)
                    }
                    is CataloguePaperLine.Row -> {
                        val photoSize = if (line.showPhoto) 48f else 0f
                        val textWidth = (width - photoSize - if (photoSize > 0f) 8f else 0f).coerceAtLeast(1f)
                        // Measure the text block first so the photo and text share the row.
                        val parts = buildList {
                            add(listOfNotNull(line.number, line.name).joinToString("  ") to true)
                            line.botanical?.let { add(it to false) }
                            line.left?.let { add(it to false) }
                            val details = listOfNotNull(line.place, line.received, line.price)
                            if (details.isNotEmpty()) add(details.joinToString(" · ") to false)
                        }
                        val paints = parts.map { (value, bold) ->
                            TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
                                color = Color.BLACK; textSize = 11f
                                typeface = if (bold) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
                            }
                        }
                        val layouts = parts.mapIndexed { i, (value, _) ->
                            StaticLayout.Builder.obtain(value, 0, value.length, paints[i], textWidth.toInt())
                                .setAlignment(Layout.Alignment.ALIGN_NORMAL).setIncludePad(false).build()
                        }
                        val textHeight = layouts.sumOf { layout ->
                            (0 until layout.lineCount).sumOf { i ->
                                (layout.getLineBottom(i) - layout.getLineTop(i)).toLong()
                            }
                        }.toFloat() + 3f * (layouts.size - 1).coerceAtLeast(0)
                        val rowHeight = maxOf(textHeight, photoSize) + 6f
                        if (rowHeight > height) {
                            for ((value, bold) in parts) text(value, 11f, bold)
                            continue
                        }
                        room(rowHeight)
                        val c = canvas
                        if (c != null) {
                            val top = y
                            if (line.showPhoto) {
                                val bmp = line.photoId?.let { thumbnail(it) }
                                if (bmp != null) {
                                    try {
                                        val scale = min(photoSize / bmp.width, photoSize / bmp.height)
                                        val w = scale * bmp.width; val h = scale * bmp.height
                                        c.drawBitmap(bmp, null, RectF(0f, top, w, top + h), Paint(Paint.FILTER_BITMAP_FLAG))
                                    } finally { bmp.recycle() }
                                } else {
                                    context.getDrawable(app.stikling.R.drawable.ic_plants)?.mutate()?.let { sprout ->
                                        sprout.setTint(android.graphics.Color.DKGRAY)
                                        sprout.setBounds(0, top.toInt(), photoSize.toInt(), (top + photoSize).toInt())
                                        sprout.draw(c)
                                    }
                                }
                            }
                            var ty = top
                            val tx = photoSize + if (photoSize > 0f) 8f else 0f
                            for (layout in layouts) {
                                for (i in 0 until layout.lineCount) {
                                    val lineTop = layout.getLineTop(i).toFloat()
                                    val lh = layout.getLineBottom(i) - lineTop
                                    c.save(); c.clipRect(tx, ty, width.toFloat(), ty + lh)
                                    c.translate(tx, ty - lineTop); layout.draw(c); c.restore()
                                    ty += lh
                                }
                                ty += 3f
                            }
                        }
                        y += rowHeight
                    }
                    is CataloguePaperLine.Total -> text(line.text, 11f, bold = true, gapAfter = 5f)
                }
            }
        } finally { if (canvas != null) finish() }
        return result
    }

    override fun onFinish() { scope.cancel(); super.onFinish() }
}

private class CatalogueChanged : Exception()
