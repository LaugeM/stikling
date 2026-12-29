package app.stikling.labels

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.graphics.*
import android.graphics.pdf.PdfDocument
import android.net.Uri
import android.os.*
import android.print.*
import app.stikling.core.labels.*
import java.io.File
import java.io.OutputStream
import java.util.UUID
import java.util.concurrent.Executors
import kotlin.math.*

/** Give the receiving app time to read its grant, even if Stikling restarts. */
internal fun cleanLabelCopies(
    cache: File,
    before: Long = System.currentTimeMillis() - 86_400_000L,
) {
    File(cache, "label-pictures")
        .listFiles()
        ?.filter { it.lastModified() <= before }
        ?.forEach { it.deleteRecursively() }
}

internal data class PrintCell(val page: Int, val x: Float, val y: Float)

internal class LabelPrint(val items: List<LabelItem>, val choices: LabelChoices, val start: Int) {
    val shape = choices.shape()
    val sheet = choices.tab == LabelTab.Sheet
    private val letter = choices.paper == LabelPaper.Letter
    val width = if (sheet) (if (letter) 215.9 else 210.0) else shape.widthMm
    val height = if (sheet) (if (letter) 279.4 else 297.0) else shape.heightMm

    fun cell(i: Int): PrintCell {
        if (!sheet) return PrintCell(i, 0f, 0f)
        val sticker = choices.showsStickerStart
        val mx = if (sticker) (if (letter) 4.7625 else 7.25) else 5.0
        val my = if (sticker) (if (letter) 12.7 else 15.15) else 5.0
        val dx = shape.widthMm + (if (sticker) (if (letter) 3.175 else 2.54) else 2.0)
        val dy = shape.heightMm + (if (sticker) 0.0 else 2.0)
        val cols = if (sticker) 3 else max(1, ((width - 2 * mx + 2) / dx).toInt())
        val rows =
            if (sticker) choices.stickersPerSheet / 3
            else max(1, ((height - 2 * my + 2) / dy).toInt())
        val pos = i + (if (sticker) choices.stickerStart(start) - 1 else 0)
        return PrintCell(
            pos / (cols * rows),
            (mx + pos % cols * dx).toFloat(),
            (my + (pos / cols % rows) * dy).toFloat(),
        )
    }

    fun paint(canvas: Canvas, item: LabelItem) {
        val w = shape.widthMm.toFloat()
        val h = shape.heightMm.toFloat()
        val p = shape.paddingMm.toFloat()
        canvas.save()
        canvas.clipRect(0f, 0f, w, h)
        val ink = item.shown(choices)
        // The text is a few units high here, since the canvas is in millimetres. Letter widths rounded to
        // whole units would put the letters on top of each other and a long name past the edge.
        val brush =
            Paint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG or Paint.LINEAR_TEXT_FLAG)
                .apply { color = Color.BLACK }
        if (shape.cut != "none") {
            brush.style = Paint.Style.STROKE
            brush.strokeWidth = .13f
            if (shape.cut == "point") {
                val path =
                    Path().apply {
                        moveTo(.1f, .1f)
                        lineTo(w - .1f, .1f)
                        lineTo(w - .1f, h - w / 2)
                        lineTo(w / 2, h - .1f)
                        lineTo(.1f, h - w / 2)
                        close()
                    }
                canvas.drawPath(path, brush)
            } else canvas.drawRect(.1f, .1f, w - .1f, h - .1f, brush)
            brush.style = Paint.Style.FILL
        }
        val qr = ink.qr
        val side = if (qr == null) 0f else (if (shape.stake) w else h) - 2 * p
        if (qr != null) {
            val m = LabelMatrix.make(qr)
            val unit = side / (m.size + 8)
            val left = if (shape.stake) p else w - p - side
            brush.isAntiAlias = false
            for (row in m.indices) for (col in m[row].indices) if (m[row][col])
                canvas.drawRect(
                    left + (col + 4) * unit,
                    p + (row + 4) * unit,
                    left + (col + 5) * unit,
                    p + (row + 5) * unit,
                    brush,
                )
            brush.isAntiAlias = true
        }
        var avail = if (!shape.stake && qr != null) w - 3 * p - side else w - 2 * p
        var top = if (shape.stake && qr != null) 2 * p + side else p
        var bottom = h - p
        if (shape.stake) {
            canvas.translate(p, h - w / 2 - p)
            canvas.rotate(-90f)
            avail = h - w / 2 - p - top
            top = 0f
            bottom = w - 2 * p
        }
        val lines0 = listOfNotNull(ink.number?.let { "#" + it }, ink.name, ink.botanical, ink.date)
        val lines = if (shape.oneLine) listOf(lines0.joinToString(" · ")) else lines0
        val left = if (shape.stake) 0f else p
        val lineH = min(5f, (bottom - top) / max(1, lines.size))
        var y = top
        for (text in lines) {
            brush.textSize = lineH * .76f
            brush.typeface = if (text == ink.name) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
            val wide = brush.measureText(text)
            if (wide > avail && wide > 0) brush.textSize *= avail.coerceAtLeast(.2f) / wide
            canvas.drawText(text, left, y - brush.ascent(), brush)
            y += lineH
        }
        canvas.restore()
    }

    fun bitmap(item: LabelItem): Bitmap {
        val scale = 8f // 203 dpi, like the label maker pictures on the web.
        val b =
            Bitmap.createBitmap(
                ceil(shape.widthMm * scale).toInt(),
                ceil(shape.heightMm * scale).toInt(),
                Bitmap.Config.ARGB_8888,
            )
        val c = Canvas(b)
        c.drawColor(Color.WHITE)
        c.scale(scale, scale)
        paint(c, item)
        return b
    }

    fun pictures(context: Context, uriFor: (File) -> Uri): Intent {
        require(items.isNotEmpty())
        val parent = File(context.cacheDir, "label-pictures").apply { mkdirs() }
        cleanLabelCopies(context.cacheDir)
        val dir = File(parent, UUID.randomUUID().toString()).also { check(it.mkdir()) }
        try {
            val uris =
                ArrayList(
                    items.mapIndexed { i, item ->
                        val file = File(dir, "label-" + (i + 1) + ".png")
                        val b = bitmap(item)
                        try {
                            file.outputStream().use {
                                check(b.compress(Bitmap.CompressFormat.PNG, 100, it))
                            }
                        } finally {
                            b.recycle()
                        }
                        uriFor(file)
                    }
                )
            return Intent(if (uris.size == 1) Intent.ACTION_SEND else Intent.ACTION_SEND_MULTIPLE)
                .apply {
                    type = "image/png"
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    if (uris.size == 1) putExtra(Intent.EXTRA_STREAM, uris[0])
                    else putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris)
                    clipData =
                        ClipData.newUri(context.contentResolver, "labels", uris[0]).apply {
                            uris.drop(1).forEach { addItem(ClipData.Item(it)) }
                        }
                }
        } catch (failure: Exception) {
            dir.deleteRecursively()
            throw failure
        }
    }

    private val pages
        get() = cell(items.lastIndex).page + 1

    fun drawPages(
        ranges: Array<out PageRange>,
        signal: CancellationSignal,
        draw: (PdfDocument.PageInfo, (Canvas) -> Unit) -> Unit,
    ): List<PageRange> {
        val done = mutableListOf<PageRange>()
        val byPage = items.indices.groupBy { cell(it).page }
        for (n in 0 until pages) {
            if (signal.isCanceled) break
            if (ranges.none { n in it.start..it.end }) continue
            val info =
                PdfDocument.PageInfo.Builder(
                        (width * 72 / 25.4).roundToInt(),
                        (height * 72 / 25.4).roundToInt(),
                        n + 1,
                    )
                    .create()
            draw(info) { canvas ->
                canvas.scale(72f / 25.4f, 72f / 25.4f)
                for (i in byPage.getValue(n)) {
                    val loc = cell(i)
                    canvas.save()
                    canvas.translate(loc.x, loc.y)
                    paint(canvas, items[i])
                    canvas.restore()
                }
            }
            done.add(PageRange(n, n))
        }
        return done
    }

    private fun writePdf(
        out: OutputStream,
        ranges: Array<out PageRange>,
        signal: CancellationSignal,
    ): List<PageRange> {
        val doc = PdfDocument()
        try {
            val done =
                drawPages(ranges, signal) { info, draw ->
                    val page = doc.startPage(info)
                    try {
                        draw(page.canvas)
                    } finally {
                        doc.finishPage(page)
                    }
                }
            if (!signal.isCanceled) doc.writeTo(out)
            return done
        } finally {
            doc.close()
        }
    }

    fun print(context: Context, title: String) {
        require(items.isNotEmpty())
        val media =
            if (sheet)
                (if (letter) PrintAttributes.MediaSize.NA_LETTER
                else PrintAttributes.MediaSize.ISO_A4)
            else
                PrintAttributes.MediaSize(
                    "STIKLING_LABEL",
                    title,
                    (width * 1000 / 25.4).roundToInt(),
                    (height * 1000 / 25.4).roundToInt(),
                )
        val executor = Executors.newSingleThreadExecutor()
        val adapter =
            object : PrintDocumentAdapter() {
                override fun onLayout(
                    old: PrintAttributes?,
                    new: PrintAttributes,
                    signal: CancellationSignal,
                    cb: LayoutResultCallback,
                    extras: Bundle?,
                ) {
                    if (signal.isCanceled) cb.onLayoutCancelled()
                    else if (
                        sheet &&
                            new.mediaSize?.let {
                                abs(it.widthMils - media.widthMils) > 10 ||
                                    abs(it.heightMils - media.heightMils) > 10
                            } == true
                    )
                        cb.onLayoutFailed(
                            context.getString(app.stikling.R.string.labels_print_actual_size)
                        )
                    else
                        cb.onLayoutFinished(
                            PrintDocumentInfo.Builder(title + ".pdf")
                                .setContentType(PrintDocumentInfo.CONTENT_TYPE_DOCUMENT)
                                .setPageCount(pages)
                                .build(),
                            old != new,
                        )
                }

                override fun onWrite(
                    ranges: Array<out PageRange>,
                    out: ParcelFileDescriptor,
                    signal: CancellationSignal,
                    cb: WriteResultCallback,
                ) {
                    executor.execute {
                        try {
                            val done =
                                ParcelFileDescriptor.AutoCloseOutputStream(out).use {
                                    writePdf(it, ranges, signal)
                                }
                            if (signal.isCanceled) cb.onWriteCancelled()
                            else cb.onWriteFinished(done.toTypedArray())
                        } catch (_: Exception) {
                            cb.onWriteFailed(context.getString(app.stikling.R.string.labels_failed))
                        }
                    }
                }

                override fun onFinish() {
                    executor.shutdown()
                }
            }
        try {
            (context.getSystemService(Context.PRINT_SERVICE) as PrintManager).print(
                title,
                adapter,
                PrintAttributes.Builder()
                    .setMediaSize(media)
                    .setMinMargins(PrintAttributes.Margins.NO_MARGINS)
                    .build(),
            )
        } catch (failure: Exception) {
            executor.shutdown()
            throw failure
        }
    }
}
