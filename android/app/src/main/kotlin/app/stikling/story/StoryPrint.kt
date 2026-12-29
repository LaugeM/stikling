package app.stikling.story

import androidx.compose.runtime.staticCompositionLocalOf
import android.content.Context
import android.graphics.*
import android.os.Bundle
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import android.print.*
import android.print.pdf.PrintedPdfDocument
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import app.stikling.core.media.MediaStore
import app.stikling.core.storage.RecordSpace
import kotlinx.coroutines.*
import java.io.FileOutputStream
import kotlin.math.min

/** Hand the finished adapter to Android. The screen test inspects the same adapter at this boundary. */
internal val LocalStoryPrint = staticCompositionLocalOf<(Context, String, StoryPrint) -> Unit> {
    { context, title, document ->
        (context.getSystemService(Context.PRINT_SERVICE) as PrintManager).print(title, document, null)
        Unit
    }
}

/** The system print service (including Save as PDF) receives only the chosen paper, with no HTML, URI or network. */
internal class StoryPrint(
    private val context: Context, private val title: String, val lines: List<PaperLine>,
    private val media: MediaStore, private val space: RecordSpace, private val dates: StoryDates,
    private val stillOwner: () -> Boolean, private val stillReviewed: suspend () -> Boolean,
    private val photoChangedMessage: String,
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
                        if (!stillReviewed()) throw UnavailableStoryPhoto()
                        val pages = draw(doc, ranges, signal)
                        // A sync or edit can happen while preparing a long document. Nothing
                        // has reached the system's destination before this final check.
                        if (!stillReviewed()) throw UnavailableStoryPhoto()
                        cancellation(signal)
                        FileOutputStream(destination.fileDescriptor).use { doc.writeTo(it) }
                        pages.toTypedArray()
                    } finally {
                        doc.close()
                    }
                }
                cb.onWriteFinished(written)
            } catch (_: CancellationException) { cb.onWriteCancelled() }
            catch (_: UnavailableStoryPhoto) {
                // Storage may change after the preparation check. Do not silently produce a
                // different PDF; fail the print and let the user prepare it again.
                cb.onWriteFailed(photoChangedMessage)
            } catch (_: Exception) { cb.onWriteFailed(null) }
        }
    }

    private fun cancellation(signal: CancellationSignal) {
        if (signal.isCanceled || !stillOwner()) throw CancellationException()
    }

    private suspend fun draw(doc: PrintedPdfDocument, ranges: Array<out PageRange>, signal: CancellationSignal): List<PageRange> {
        val result = mutableListOf<PageRange>()
        var pageNumber = 0
        var page: android.graphics.pdf.PdfDocument.Page? = null
        var y = 0f
        val width = doc.pageContentRect.width().coerceAtLeast(1)
        val height = doc.pageContentRect.height().coerceAtLeast(1)
        var canvas: Canvas? = null
        fun next() {
            page?.let(doc::finishPage)
            page = null; canvas = null; y = 0f
            cancellation(signal)
            if (ranges.any { pageNumber in it.start..it.end }) {
                page = doc.startPage(pageNumber)
                canvas = page!!.canvas
                result.add(PageRange(pageNumber,pageNumber))
            }
            pageNumber++
        }
        fun room(h: Float) { if (y > 0 && y + h > height) next() }
        fun text(value: String, heading: Boolean) {
            val paint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.BLACK; textSize = if (heading) 16f else 11f
                typeface = if (heading) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
            }
            val layout = StaticLayout.Builder.obtain(value,0,value.length,paint,width)
                .setAlignment(Layout.Alignment.ALIGN_NORMAL).setIncludePad(false).build()
            for (i in 0 until layout.lineCount) {
                val top=layout.getLineTop(i).toFloat(); val h = layout.getLineBottom(i)-top
                room(h)
                canvas?.let { c -> c.save(); c.clipRect(0f,y,width.toFloat(),y+h)
                    c.translate(0f,y-top); layout.draw(c); c.restore() }
                y += h
            }
            y += if (heading) 5 else 3
        }

        try {
            next()
            for (line in lines) {
                cancellation(signal)
                when (line) {
                    is PaperLine.Heading -> text(line.text,true)
                    is PaperLine.Words -> text(line.text,false)
                    is PaperLine.Pictures -> {
                        val gap=6f; val column=(width-gap*(line.columns-1))/line.columns
                        val imageHeight=min(min(180f,column), (height-18f).coerceAtLeast(1f))
                        for (row in line.photos.chunked(line.columns)) {
                            room(imageHeight+15f)
                            row.forEachIndexed { index, photo ->
                                cancellation(signal)
                                val c = canvas
                                if (c != null) {
                                    val bmp = localStoryBitmap(media, space, photo.id) ?: throw UnavailableStoryPhoto()
                                    try {
                                            val scale=min(column/bmp.width,imageHeight/bmp.height)
                                            val w=scale*bmp.width; val h=scale*bmp.height
                                            val left=(column+gap)*index + (column-w)/2
                                            c.drawBitmap(bmp,null,RectF(left,y,left+w,y+h),Paint(Paint.FILTER_BITMAP_FLAG))
                                            c.drawText(dates.day(photo.day),(column+gap)*index,y+imageHeight+11f,
                                                Paint(Paint.ANTI_ALIAS_FLAG).apply {color=Color.BLACK;textSize=9f})
                                    } finally { bmp.recycle() }
                                }
                            }
                            y += imageHeight+17f
                        }
                    }
                }
            }
        } finally { page?.let(doc::finishPage) }
        return result
    }

    override fun onFinish() { scope.cancel(); super.onFinish() }
}

/** 12 mm in thousandths of an inch, the margin the web app prints with. */
private const val PAPER_MARGIN = 472

/**
 * Save as PDF asks for no margins, which would put the text on the edge of the paper. On small paper, such as a
 * label, the margin is a tenth of the side, so there is room left to write.
 */
internal fun withPaperMargins(wanted: PrintAttributes): PrintAttributes {
    val least = wanted.minMargins ?: PrintAttributes.Margins.NO_MARGINS
    val paper = wanted.mediaSize ?: PrintAttributes.MediaSize.ISO_A4
    val side = minOf(PAPER_MARGIN, paper.widthMils / 10)
    val end = minOf(PAPER_MARGIN, paper.heightMils / 10)
    return PrintAttributes.Builder()
        .setMediaSize(paper)
        .setMinMargins(PrintAttributes.Margins(
            maxOf(least.leftMils, side), maxOf(least.topMils, end),
            maxOf(least.rightMils, side), maxOf(least.bottomMils, end)))
        .build()
}

private class UnavailableStoryPhoto : Exception()
