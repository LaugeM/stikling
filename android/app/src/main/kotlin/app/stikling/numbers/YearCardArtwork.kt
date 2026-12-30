package app.stikling.numbers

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
import app.stikling.ActiveRecords
import app.stikling.StiklingApplication
import app.stikling.core.stats.YearCardFormat
import app.stikling.core.stats.YearCardWords
import app.stikling.core.stats.YearPhoto
import app.stikling.core.sync.PhotoSize
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlin.math.max
import kotlin.math.min

/** The only export input: a public-facing card's words and its selected photo ids, not a YearPage. */
internal data class YearArtwork(val card: YearCardWords, val photos: List<YearPhoto>, val format: YearCardFormat,
    val subtitle: String? = null, val footer: String = "Stikling", val pin: Boolean = false,
    val requirePhotos: Boolean = false,
)
internal data class DrawnYearArtwork(val bitmap: Bitmap, val missing: Int)

/** Only the existing local photo cache. Never downloads a photo or reads another collection. */
internal class YearMediaAccess(val app: StiklingApplication, private val owner: ActiveRecords,
    private val current: () -> ActiveRecords?) {
    /** Only whose collection it is. A sync brings records and photos at any time, and whether that changed
     * a card is checked where the card is used. */
    fun checkOwner() {
        check(owner == current()) { "Collection changed." }
    }
    val ownerIdentity: String get() = yearOwnerIdentity(owner)
    fun currentOwnerIdentity(): String? = current()?.let(::yearOwnerIdentity)

    /** Hash only the selected local image files. This is stable across process restarts where the in-memory
     * media revision starts over, and catches replacement/removal even with identical metadata. */
    suspend fun photoIdentity(ids: List<String>): String {
        val fields=mutableListOf<String?>()
        ids.forEach { id ->
            checkOwner();fields.add(id)
            for (size in listOf(PhotoSize.Full,PhotoSize.Thumbnail)) {
                val file=app.photoCache.fileFor(app.media,owner.space,id,size)
                fields.add(size.name);fields.add(file?.takeIf { it.isFile }?.let { yearFileHash(it) })
            }
        }
        checkOwner();return yearFingerprint(fields)
    }

    suspend fun photo(id: String): Bitmap? {
        checkOwner()
        val decoded = app.photoCache.decodeMedia(app.media, owner.space, id, PhotoSize.Full, 1080)
            ?: app.photoCache.decodeMedia(app.media, owner.space, id, PhotoSize.Thumbnail, 1080)
        checkOwner()
        return decoded?.asAndroidBitmap()
    }
}

/** Draw the same card for the preview, JPEG and video. Crop around the web's saved frame. */
internal suspend fun drawYearArtwork(spec: YearArtwork, width: Int,
    readPhoto: suspend (String) -> Bitmap?): DrawnYearArtwork {
    val height = if (spec.pin) width * 3 / 2 else width * spec.format.height / spec.format.width
    val image = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
    try {
        val scale = width / 1080f
        val w = width.toFloat()
        val h = height.toFloat()
        val canvas = Canvas(image)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        val green = Color.rgb(27, 74, 54)
        val cream = Color.rgb(245, 249, 235)
        canvas.drawColor(cream)
        var missing = 0
        val imageHeight = if (spec.photos.isNotEmpty()) h * .53f else 0f
        suspend fun cell(photo: YearPhoto, rect: RectF) {
            currentCoroutineContext().ensureActive()
            val bitmap = readPhoto(photo.id)
            if (bitmap == null) {
                check(!spec.requirePhotos)
                missing++
                paint.color = Color.rgb(208, 221, 193)
                canvas.drawRect(rect, paint)
                return
            }
            val ratio = max(rect.width()/bitmap.width, rect.height()/bitmap.height)*photo.zoom.toFloat()
            val sw = bitmap.width * ratio
            val sh = bitmap.height * ratio
            val dx = (rect.width()/2-photo.x.toFloat()*sw).coerceIn(min(0f,rect.width()-sw),0f)
            val dy = (rect.height()/2-photo.y.toFloat()*sh).coerceIn(min(0f,rect.height()-sh),0f)
            canvas.save()
            canvas.clipRect(rect)
            canvas.drawBitmap(bitmap, null, RectF(rect.left+dx,rect.top+dy,rect.left+dx+sw,rect.top+dy+sh), paint)
            canvas.restore()
        }
        if (spec.photos.isNotEmpty()) {
            val columns = if (spec.card.id == "collage") 3 else spec.photos.size
            val rows = (spec.photos.size + columns - 1) / columns
            val gap = if (columns > 1) 4*scale else 0f
            val cw = w/columns
            val ch = imageHeight/rows
            spec.photos.forEachIndexed { i, photo ->
                cell(photo, RectF(i%columns*cw+gap, i/columns*ch+gap, (i%columns+1)*cw-gap, (i/columns+1)*ch-gap))
            }
        }
        val words = spec.card
        val strings = buildList {
            words.heading?.takeIf { it != words.title }?.let { add(it to 46f) }
            add(words.title to 76f)
            spec.subtitle?.let { add(it to 46f) }
            words.figures.forEach { add("${it.value}  ${it.caption}" to 76f) }
            if (words.before != null && words.after != null) add("${words.before}  →  ${words.after}" to 45f)
            words.line?.let { add(it to 43f) }
        }
        val pad = 56*scale
        val textWidth = (w-2*pad).toInt().coerceAtLeast(1)
        val bottom = h-65*scale
        val top = imageHeight + 45*scale
        var factor = 1f
        fun layouts(): List<StaticLayout> = strings.map { (text, size) ->
            val t = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
                color = green; textSize = size*scale*factor
                typeface = if (size >= 70f) Typeface.create("sans-serif", Typeface.BOLD) else Typeface.create("sans-serif", Typeface.NORMAL)
            }
            StaticLayout.Builder.obtain(text,0,text.length,t,textWidth).setAlignment(Layout.Alignment.ALIGN_CENTER)
                .setIncludePad(false).build()
        }
        var layouts = layouts()
        val gap = 22*scale
        while (layouts.sumOf { it.height }.toFloat()+gap*(layouts.size-1)>bottom-top && factor>.18f) {
            factor *= .88f; layouts = layouts()
        }
        var y = top + max(0f,(bottom-top-layouts.sumOf { it.height }.toFloat()-gap*(layouts.size-1))/2)
        layouts.forEach {
            canvas.save();canvas.translate(pad,y);it.draw(canvas);canvas.restore();y += it.height+gap
        }
        paint.color = green;paint.textSize = 34*scale;paint.typeface = Typeface.create("sans-serif",Typeface.BOLD)
        paint.textAlign = Paint.Align.CENTER
        canvas.drawText(spec.footer,w/2,h-24*scale,paint)
        return DrawnYearArtwork(image,missing)
    } catch (failure: Throwable) {
        image.recycle()
        throw failure
    }
}
