package app.stikling.core.plantform

import kotlinx.serialization.json.JsonObject
import app.stikling.core.sync.string
import app.stikling.core.storage.webField
import app.stikling.core.model.DotNetText
import app.stikling.core.sync.RecordStamp
import app.stikling.core.sync.SyncRules
import app.stikling.core.sync.timestamp
import app.stikling.core.today.WriteContext
import kotlinx.datetime.UtcOffset
import kotlinx.datetime.offsetAt
import kotlin.time.Instant

internal fun formText(value: String?) = value?.let(DotNetText::trim)?.ifEmpty { null }
internal fun formTextKey(value: String?) = formText(value)?.let(DotNetText::ignoreCaseKey)
internal fun formPlace(value: String?) = value?.split('/')?.mapNotNull(::formText)?.joinToString(" / ")?.ifEmpty { null }

/** System.Text.Json omits insignificant fractional zeroes but retains the DateTimeOffset's offset. */
internal fun formStamp(at: Instant, offset: UtcOffset = UtcOffset.ZERO): String {
    val full = RecordStamp.text(at, offset)
    val split = full.indexOf('.')
    val frac = full.substring(split + 1, split + 8).trimEnd('0')
    return full.take(split) + (if (frac.isEmpty()) "" else "." + frac) + full.substring(split + 8)
}

internal val formEpoch = Instant.parse("0001-01-01T00:00:00Z")

internal fun formUpdated(previousText: String?, ctx: WriteContext): String {
    val old = timestamp(previousText, ctx.zone) ?: formEpoch
    val next = SyncRules.nextUpdatedAt(old, ctx.now)
    val clock = Instant.fromEpochSeconds(ctx.now.epochSeconds, ctx.now.nanosecondsOfSecond / 100 * 100)
    if (next <= clock || previousText == null) return formStamp(next)
    val tail = previousText.substringAfter('T', "")
    val offsetStart = tail.indexOfFirst { it == '+' || it == '-' }
    val offset = when {
        tail.endsWith("Z") -> UtcOffset.ZERO
        offsetStart >= 0 -> tail.substring(offsetStart).let { UtcOffset.parse(if (it.length == 3) it + ":00" else it) }
        else -> ctx.zone.offsetAt(old)
    }
    return formStamp(next, offset)
}

/**
 * The changed time for a save over [data]. Sync reads the exact name and the pages the last spelling, so the new time
 * passes both. Each is corrected by itself, since one that is far ahead must not hide a small lead in the other.
 */
internal fun updatedPast(data: JsonObject, ctx: WriteContext): String {
    val pages = data.webField("updatedAt").string
    val sync = data["updatedAt"].string
    fun next(text: String?) = SyncRules.nextUpdatedAt(timestamp(text, ctx.zone) ?: formEpoch, ctx.now)
    return formUpdated(if (sync != null && next(sync) > next(pages)) sync else pages, ctx)
}
