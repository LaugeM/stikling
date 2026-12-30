package app.stikling.scan

import android.content.ContentResolver
import android.graphics.BitmapFactory
import android.net.Uri
import app.stikling.core.labels.LabelRoutes
import app.stikling.core.storage.RecordKey
import app.stikling.core.storage.RecordSpace
import app.stikling.core.storage.RecordStore
import app.stikling.core.storage.isLiveForLinks
import java.net.URI

// Only keep the internal route. A QR code can contain arbitrary text, including private data.
internal fun labelPath(text: String): String? = try {
    val uri = URI(text.trim())
    if (uri.rawUserInfo != null || !uri.host.equals("stikling.app", ignoreCase = true)) null
    else LabelRoutes.appPath(text)
} catch (_: Exception) {
    null
}

internal sealed interface LabelResult {
    data class Open(val page: String) : LabelResult
    data object Removed : LabelResult
    data object Missing : LabelResult
}

internal suspend fun findLabel(store: RecordStore, space: RecordSpace, path: String): LabelResult {
    val id = requireNotNull(LabelRoutes.parseCode(path.substringAfter('/')))
    val route = path.substringBefore('/')
    var removed = false
    for (kind in listOf("plants", "propagations")) {
        if (route != "l" && route != kind) continue
        val row = store.find(RecordKey(space, kind, id)) ?: continue
        if (row.isLiveForLinks()) return LabelResult.Open("${kind.dropLast(1)}:$id")
        removed = true
    }
    return if (removed) LabelResult.Removed else LabelResult.Missing
}

/** Read a bounded copy from the picker. The picture never goes into the collection. */
internal fun readPhoto(resolver: ContentResolver, uri: Uri): String? {
    if (uri.scheme != ContentResolver.SCHEME_CONTENT) return null
    val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, options) }
    val edge = maxOf(options.outWidth, options.outHeight)
    if (edge <= 0) return null
    while (edge / options.inSampleSize.coerceAtLeast(1) > 2048) {
        options.inSampleSize = options.inSampleSize.coerceAtLeast(1) * 2
    }
    options.inJustDecodeBounds = false
    val image = resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, options) } ?: return null
    try {
        val width = image.width
        val height = image.height
        val y = ByteArray(width * height)
        val row = IntArray(width)
        for (r in 0 until height) {
            image.getPixels(row, 0, width, 0, r, width, 1)
            for (x in row.indices) {
                val rgb = row[x]
                y[r * width + x] = (((rgb shr 16 and 255) + 2 * (rgb shr 8 and 255) + (rgb and 255)) / 4).toByte()
            }
        }
        return LabelDecoder().decode(y, width, height)
    } finally {
        image.recycle()
    }
}
