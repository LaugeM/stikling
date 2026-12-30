package app.stikling.swap

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.asAndroidPath
import androidx.compose.ui.graphics.vector.PathParser
import app.stikling.CollectionView
import app.stikling.StiklingApplication
import app.stikling.core.storage.RecordSpace
import app.stikling.core.sync.PhotoSize
import app.stikling.numbers.cleanYearCopies
import app.stikling.numbers.yearFingerprint
import app.stikling.numbers.yearFileHash
import java.io.File
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min

/** One tile of the swap list picture: a photo with a name and a count under it.
 * [propagation] is true for cuttings, false for plants, as the tone on the share card. */
internal data class SwapTile(val name: String, val detail: String, val propagation: Boolean, val photoId: String?,
    val frame: app.stikling.core.stats.YearPhoto? = null, val days: Int? = null)

/** The size of a swap list picture. [maxTiles] is how many tiles fit on one picture. */
internal enum class SwapPictureFormat(val width: Int, val height: Int, val maxTiles: Int, val label: String) {
    Square(1080, 1080, 9, "1:1"),
    Portrait(1080, 1350, 12, "4:5"),
    Story(1080, 1920, 12, "9:16"),
}

/** One picture of the swap list. [line] is "1 of 3" when the list is split over several pictures, else null. */
internal data class SwapArtwork(val format: SwapPictureFormat, val title: String, val line: String?, val tiles: List<SwapTile>,
    val experiment: Boolean = false, val more: String? = null) {
    fun fileName(index: Int, count: Int) = if (experiment) "stikling-experiment-result.jpg" else swapFileName(index, count)
}

internal data class DrawnSwapArtwork(val bitmap: Bitmap, val missing: Int)

/** The tiles split into pictures: the fewest that hold them at that size, shared out evenly so
 * 13 tiles at 12 a picture make 7 and 6. The order is kept. */
internal fun splitSwapTiles(tiles: List<SwapTile>, format: SwapPictureFormat): List<List<SwapTile>> {
    if (tiles.isEmpty()) return emptyList()
    val pictures = ceil(tiles.size / format.maxTiles.toDouble()).toInt()
    val basic = tiles.size / pictures
    val extra = tiles.size - basic * pictures
    val result = mutableListOf<List<SwapTile>>()
    var next = 0
    for (i in 0 until pictures) {
        val size = basic + if (i < extra) 1 else 0
        result.add(tiles.subList(next, next + size))
        next += size
    }
    return result
}

/** "stikling-swap-list.jpg" for one picture, "stikling-swap-list-1.jpg" and on for several. */
internal fun swapFileName(index: Int, count: Int): String =
    if (count == 1) "stikling-swap-list.jpg" else "stikling-swap-list-${index + 1}.jpg"

/** Only the existing local photo cache. Never downloads a photo or reads another collection. */
internal class SwapMediaAccess(val app: StiklingApplication, val space: RecordSpace,
    private val revision: Long, private val current: () -> CollectionView) {
    /** Only whose collection it is. A sync brings records and photos at any time, and whether that changed
     * a picture is checked where the picture is used. */
    fun checkOwner() {
        val now = current()
        check(now.space == space && now.revision == revision) { "Collection changed." }
    }

    /** Hash only the selected local image files. This is stable across process restarts where the in-memory
     * media revision starts over, and catches replacement/removal even with identical metadata. */
    suspend fun photoIdentity(ids: List<String>): String {
        val fields = mutableListOf<String?>()
        ids.forEach { id ->
            checkOwner(); fields.add(id)
            for (size in listOf(PhotoSize.Full, PhotoSize.Thumbnail)) {
                val file = app.photoCache.fileFor(app.media, space, id, size)
                fields.add(size.name); fields.add(file?.takeIf { it.isFile }?.let { yearFileHash(it) })
            }
        }
        checkOwner(); return yearFingerprint(fields)
    }

    suspend fun photo(id: String): Bitmap? {
        checkOwner()
        val decoded = app.photoCache.decodeMedia(app.media, space, id, PhotoSize.Full, 1080)
            ?: app.photoCache.decodeMedia(app.media, space, id, PhotoSize.Thumbnail, 1080)
        checkOwner()
        return decoded?.asAndroidBitmap()
    }
}

// The same colours as the web's share card (sharecard.js), always light because the picture is posted elsewhere.
private val SWAP_PAPER = Color.rgb(246, 247, 244)
private val SWAP_SURFACE = Color.rgb(255, 255, 255)
private val SWAP_INK = Color.rgb(29, 37, 32)
private val SWAP_MUTED = Color.rgb(95, 107, 99)
private val SWAP_POTTING_GREEN = Color.rgb(47, 125, 79)
private val SWAP_LEAF_TINT = Color.rgb(230, 242, 234)
private val SWAP_CLAY = Color.rgb(184, 92, 56)
private val SWAP_CLAY_SOFT = Color.rgb(246, 230, 220)
private val SWAP_BORDER = Color.rgb(221, 227, 220)

// Word sizes at 1080px width, as swapcard.js sets them to be read on a phone.
private const val NAME_SIZE = 30f
private const val DETAIL_SIZE = 25f
private const val STRIP_PAD = 14f
private const val NAME_LINES = 2
private const val PAIR_GAP = 8f

/** Draw the same picture for the preview, JPEG and share. The grid of tiles above, the title band under it.
 * Photos are cover-cropped into their cells, as the web's drawCover does with the saved frame. */
internal suspend fun drawSwapArtwork(spec: SwapArtwork, width: Int,
    readPhoto: suspend (String) -> Bitmap?): DrawnSwapArtwork {
    val height = width * spec.format.height / spec.format.width
    val image = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
    try {
        val scale = width / 1080f
        val w = width.toFloat()
        val h = height.toFloat()
        val canvas = Canvas(image)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        canvas.drawColor(SWAP_PAPER)

        if (spec.experiment) {
            canvas.scale(scale, scale)
            return DrawnSwapArtwork(image, drawExperiment(canvas, spec, readPhoto))
        }

        // The title band at the bottom, as paintPhotoCard lays it out on the web.
        val bandPadTop = 60 * scale
        val bandPadBottom = 52 * scale
        val footerHeight = 32 * scale
        val titleSize = 40 * scale
        val lineSize = 34 * scale
        val titlePaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = SWAP_INK; textSize = titleSize
            typeface = Typeface.create("sans-serif", Typeface.BOLD)
        }
        val linePaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = SWAP_MUTED; textSize = lineSize
            typeface = Typeface.create("sans-serif", Typeface.NORMAL)
        }
        val textWidth = (w - 2 * 72 * scale).toInt().coerceAtLeast(1)
        val titleLayout = StaticLayout.Builder.obtain(spec.title, 0, spec.title.length, titlePaint, textWidth)
            .setAlignment(Layout.Alignment.ALIGN_CENTER).setIncludePad(false).build()
        val lineLayout = spec.line?.let {
            StaticLayout.Builder.obtain(it, 0, it.length, linePaint, textWidth)
                .setAlignment(Layout.Alignment.ALIGN_CENTER).setIncludePad(false).build()
        }
        val blocksHeight = titleLayout.height.toFloat() + (lineLayout?.height?.toFloat() ?: 0f) + if (lineLayout != null) 12 * scale else 0f
        val bandHeight = bandPadTop + blocksHeight + 36 * scale + footerHeight + bandPadBottom
        val bandTop = h - bandHeight

        // The grid of tiles fills everything above the band.
        val tiles = spec.tiles
        var missing = 0
        if (tiles.isNotEmpty()) {
            val rowSizes = swapRowSizes(tiles.size)
            val widest = rowSizes.maxOrNull() ?: 1
            val cellWidthMin = (w - (widest - 1) * PAIR_GAP * scale) / widest
            val stripHeight = STRIP_PAD * scale + NAME_LINES * NAME_SIZE * scale * 1.12f + 6 * scale + DETAIL_SIZE * scale * 1.2f + STRIP_PAD * scale
            val fill = (bandTop - (rowSizes.size - 1) * PAIR_GAP * scale) / rowSizes.size
            val rowHeight = min(fill, cellWidthMin * 1.4f + stripHeight)

            var next = 0
            rowSizes.forEachIndexed { row, count ->
                currentCoroutineContext().ensureActive()
                val y = row * (rowHeight + PAIR_GAP * scale)
                val rh = (row + 1) * rowHeight + row * PAIR_GAP * scale - y
                val cellWidth = (w - (count - 1) * PAIR_GAP * scale) / count
                for (i in 0 until count) {
                    val x = i * (cellWidth + PAIR_GAP * scale)
                    val cw = (i + 1) * cellWidth + i * PAIR_GAP * scale - x
                    val tile = tiles[next++]
                    val photoHeight = rh - stripHeight
                    val rect = RectF(x, y, x + cw, y + photoHeight)
                    val bitmap = tile.photoId?.let { readPhoto(it) }
                    if (bitmap == null) {
                        if (tile.photoId != null) missing++
                        paint.color = if (tile.propagation) SWAP_LEAF_TINT else SWAP_CLAY_SOFT
                        canvas.drawRect(rect, paint)
                        // The plant icon the web draws, as the thumbnails in the app show it.
                        val extent = min(cw, photoHeight) * 0.4f
                        drawPlantIcon(canvas, rect.left + (cw - extent) / 2, rect.top + (photoHeight - extent) / 2,
                            extent, if (tile.propagation) SWAP_POTTING_GREEN else SWAP_CLAY)
                    } else {
                        drawCover(canvas, rect, bitmap, tile, paint)
                    }

                    // The text strip under the photo.
                    val stripTop = y + photoHeight
                    paint.color = SWAP_SURFACE
                    canvas.drawRect(x, stripTop, x + cw, y + rh, paint)
                    val stripTextWidth = (cw - 2 * STRIP_PAD * scale).toInt().coerceAtLeast(1)
                    val namePaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
                        color = SWAP_INK; textSize = NAME_SIZE * scale
                        typeface = Typeface.create("sans-serif", Typeface.BOLD)
                    }
                    val nameLayout = StaticLayout.Builder.obtain(tile.name, 0, tile.name.length, namePaint, stripTextWidth)
                        .setAlignment(Layout.Alignment.ALIGN_NORMAL).setIncludePad(false)
                        .setMaxLines(NAME_LINES).build()
                    canvas.save()
                    canvas.translate(x + STRIP_PAD * scale, stripTop + STRIP_PAD * scale)
                    nameLayout.draw(canvas)
                    canvas.restore()
                    val detailPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
                        color = SWAP_MUTED; textSize = DETAIL_SIZE * scale
                        typeface = Typeface.create("sans-serif", Typeface.NORMAL)
                    }
                    val detailLayout = StaticLayout.Builder.obtain(tile.detail, 0, tile.detail.length, detailPaint, stripTextWidth)
                        .setAlignment(Layout.Alignment.ALIGN_NORMAL).setIncludePad(false)
                        .setMaxLines(1).build()
                    canvas.save()
                    canvas.translate(x + STRIP_PAD * scale, y + rh - STRIP_PAD * scale - detailLayout.height)
                    detailLayout.draw(canvas)
                    canvas.restore()
                }
            }
        }

        // The title band.
        paint.color = SWAP_SURFACE
        canvas.drawRect(0f, bandTop, w, h, paint)
        paint.color = SWAP_BORDER
        canvas.drawRect(0f, bandTop, w, bandTop + 2 * scale, paint)
        var textY = bandTop + bandPadTop
        canvas.save(); canvas.translate(72 * scale, textY); titleLayout.draw(canvas); canvas.restore()
        textY += titleLayout.height
        if (lineLayout != null) {
            textY += 12 * scale
            canvas.save(); canvas.translate(72 * scale, textY); lineLayout.draw(canvas); canvas.restore()
        }
        paint.color = SWAP_POTTING_GREEN
        paint.textSize = 34 * scale
        paint.typeface = Typeface.create("sans-serif", Typeface.BOLD)
        paint.textAlign = Paint.Align.CENTER
        canvas.drawText("Stikling", w / 2, h - 24 * scale, paint)
        return DrawnSwapArtwork(image, missing)
    } catch (failure: Throwable) {
        image.recycle()
        throw failure
    }
}

// The strokes of ICONS.plant in sharecard.js, in a 24 by 24 box.
private const val PLANT_ICON = "M12 21v-9 M12 12C12 7 8 4 4 4c0 4 3 8 8 8Z M12 14c0-4 3-7 8-7 0 4-3 7-8 7Z"

private fun drawPlantIcon(canvas: Canvas, x: Float, y: Float, extent: Float, ink: Int) {
    val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = ink; style = Paint.Style.STROKE; strokeWidth = 1.5f
        strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND
    }
    canvas.save()
    canvas.translate(x, y)
    canvas.scale(extent / 24, extent / 24)
    canvas.drawPath(PathParser().parsePathString(PLANT_ICON).toPath().asAndroidPath(), stroke)
    canvas.restore()
}

/** Two across for four or fewer tiles, else three, in rows that share the tiles out evenly. */
internal fun swapRowSizes(count: Int): List<Int> {
    val perRow = if (count <= 4) 2 else 3
    val rows = max(1, ceil(count / perRow.toDouble()).toInt())
    val base = count / rows
    val extra = count - base * rows
    return List(rows) { i -> base + if (i < extra) 1 else 0 }
}

/** As the year cards: a shared picture is kept a day, for an app that reads it late. */
internal class SwapFiles(private val media: SwapMediaAccess) {
    // The exported pictures never replace or edit collection records/media.
    suspend fun images(specs: List<SwapArtwork>): List<File> = withContext(Dispatchers.IO) {
        require(specs.isNotEmpty())
        val folder = folder()
        try {
            specs.mapIndexed { index, spec ->
                media.checkOwner()
                val output = File(folder, spec.fileName(index, specs.size))
                val picture = drawSwapArtwork(spec, spec.format.width, media::photo).bitmap
                try { output.outputStream().use { check(picture.compress(Bitmap.CompressFormat.JPEG, 94, it)) } }
                finally { picture.recycle() }
                media.checkOwner(); output
            }
        } catch (e: Throwable) {
            folder.deleteRecursively(); throw e
        }
    }

    suspend fun archive(files: List<File>): File = withContext(Dispatchers.IO) {
        require(files.isNotEmpty())
        media.checkOwner()
        val archive = File(files.first().parentFile, "stikling-swap-list.zip")
        try {
            ZipOutputStream(archive.outputStream()).use { zip ->
                files.forEach { file ->
                    currentCoroutineContext().ensureActive(); media.checkOwner()
                    zip.putNextEntry(ZipEntry(file.name)); file.inputStream().use { it.copyTo(zip) }; zip.closeEntry()
                }
            }
            archive
        } catch (e: Throwable) { archive.delete(); throw e }
    }

    private fun folder(): File {
        media.checkOwner()
        val root = File(media.app.cacheDir, "year-cards")
        root.mkdirs()
        cleanYearCopies(media.app.cacheDir)
        return File(root, UUID.randomUUID().toString()).apply { check(mkdir()) }
    }
}

private fun drawCover(canvas: Canvas, rect: RectF, bitmap: Bitmap, tile: SwapTile, paint: Paint) {
    // Cover-crop: scale to fill the cell, using the focus and zoom chosen for the cover.
    val ratio = max(rect.width() / bitmap.width, rect.height() / bitmap.height) * (tile.frame?.zoom?.toFloat() ?: 1f)
    val sw = bitmap.width * ratio
    val sh = bitmap.height * ratio
    val dx = (rect.width() / 2 - sw * (tile.frame?.x?.toFloat() ?: .5f)).coerceIn(min(0f, rect.width() - sw), 0f)
    val dy = (rect.height() / 2 - sh * (tile.frame?.y?.toFloat() ?: .5f)).coerceIn(min(0f, rect.height() - sh), 0f)
    canvas.save()
    canvas.clipRect(rect)
    canvas.drawBitmap(bitmap, null,
        RectF(rect.left + dx, rect.top + dy, rect.left + dx + sw, rect.top + dy + sh), paint)
    canvas.restore()
}

/** One row per medium. The bar compares average days to root, separately from the success rate. */
private suspend fun drawExperiment(canvas: Canvas, spec: SwapArtwork, readPhoto: suspend (String) -> Bitmap?): Int {
    val ink = TextPaint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    fun line(value: String, x: Float, y: Float, width: Float, size: Float, color: Int, bold: Boolean = false) {
        ink.color = color
        ink.textSize = size
        ink.typeface = Typeface.create("sans-serif", if (bold) Typeface.BOLD else Typeface.NORMAL)
        val fitted = android.text.TextUtils.ellipsize(value.replace('\n', ' '), ink, width, android.text.TextUtils.TruncateAt.END)
        canvas.drawText(fitted.toString(), x, y, ink)
    }
    line(spec.line.orEmpty(), 60f, 84f, 960f, 36f, SWAP_POTTING_GREEN, true)
    line(spec.title, 60f, 165f, 960f, 60f, SWAP_INK, true)
    val height = spec.format.height.toFloat()
    val step = min(220f, (height - 320f) / spec.tiles.size)
    val longest = max(1, spec.tiles.maxOf { it.days ?: 0 })
    var missing = 0
    for ((i, tile) in spec.tiles.withIndex()) {
        currentCoroutineContext().ensureActive()
        val top = 210f + i * step
        val edge = step - 20f
        val rect = RectF(60f, top, 60f + edge, top + edge)
        val photo = tile.photoId?.let { readPhoto(it) }
        if (photo == null) {
            if (tile.photoId != null) missing++
            ink.color = SWAP_LEAF_TINT
            canvas.drawRect(rect, ink)
            drawPlantIcon(canvas, rect.left + edge * .25f, top + edge * .25f, edge * .5f, SWAP_POTTING_GREEN)
        } else drawCover(canvas, rect, photo, tile, ink)
        val x = rect.right + 30f
        line(tile.name, x, top + 39f, 1020f - x, 38f, SWAP_INK, true)
        line(tile.detail, x, top + 82f, 1020f - x, 32f, SWAP_MUTED)
        tile.days?.let {
            ink.color = SWAP_POTTING_GREEN
            canvas.drawRoundRect(x, top + 96f, x + (1020f - x) * it / longest, top + 108f, 6f, 6f, ink)
        }
    }
    spec.more?.let { line(it, 60f, height - 60f, 700f, 32f, SWAP_MUTED) }
    line("Stikling", 880f, height - 60f, 180f, 34f, SWAP_POTTING_GREEN, true)
    return missing
}
