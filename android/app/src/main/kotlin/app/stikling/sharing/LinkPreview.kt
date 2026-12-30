package app.stikling.sharing

import app.stikling.core.care.SubjectType
import app.stikling.core.model.webChoice
import app.stikling.core.media.MediaStore
import app.stikling.core.storage.RecordKey
import app.stikling.core.storage.RecordSpace
import app.stikling.core.storage.RecordStore
import app.stikling.core.storage.forSubject
import app.stikling.core.storage.isDeleted
import app.stikling.core.storage.webField
import app.stikling.core.sync.RecordKinds
import app.stikling.core.sync.guid
import app.stikling.core.sync.timestamp
import kotlin.time.Instant
import kotlinx.datetime.TimeZone
import kotlinx.datetime.LocalDate
import kotlinx.datetime.toLocalDateTime
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull

/** One photo that can go on the public page: the subject's own, not deleted and not a reference. */
internal data class LinkPhoto(val id: String, val takenAt: Instant?, val description: String?)

/**
 * What the public page for one plant or propagation would show, read from the device before
 * anything is published. The server writes its own sentence under the name when the link has no
 * words of its own, so the line is not part of this preview.
 */
internal data class LinkPreview(
    val name: String,
    val latin: String?,
    val cultivar: String?,
    val coverPhotoId: String?,
    val photos: List<LinkPhoto>,
)

/** The longest name and line the server accepts, from ShareLinkRules. */
internal const val LINK_NAME_MAX = 80
internal const val LINK_LINE_MAX = 200

/** The text without spaces around it, or null when nothing is left. ShareLinkRules.Clean. */
internal fun cleanLinkText(text: String?): String? = text?.trim()?.ifEmpty { null }

/**
 * The words are saved to the link only when they differ from the app's, so the page keeps
 * following the app's words as the plant changes. The Share sheet's OwnWords rule.
 */
internal fun ownLinkWords(written: String?, appsWords: String?): String? =
    cleanLinkText(written)?.takeIf { it != appsWords }

/** The photos left off the page with one more or one fewer. */
internal fun toggleLeftOut(leftOut: List<String>, id: String): List<String> =
    if (id in leftOut) leftOut - id else leftOut + id

/** The photos on the page with these left out. */
internal fun LinkPreview.shownPhotos(leftOut: Set<String>): List<LinkPhoto> =
    photos.filter { it.id !in leftOut }

/** The cover when it is on the page, otherwise the newest photo that is. As the Share sheet chooses it. */
internal fun LinkPreview.coverPhoto(leftOut: Set<String>): LinkPhoto? {
    val shown = shownPhotos(leftOut)
    return shown.firstOrNull { it.id == coverPhotoId }
        ?: shown.maxWithOrNull(compareBy<LinkPhoto> { it.takenAt })
}

/** How many of the photos are still waiting to be uploaded, also those left off the page, as the web counts them. */
internal suspend fun waitingPhotos(media: MediaStore, space: RecordSpace, preview: LinkPreview): Int {
    val waiting = media.photoUploads(space, null, Int.MAX_VALUE).mapTo(mutableSetOf()) { it.id }
    return preview.photos.count { it.id in waiting }
}

/**
 * Reads the preview for one plant or propagation. Null when the id is not a guid, the subject is
 * missing or it is deleted. Photos are the subject's own: not deleted, not a reference, and of the
 * subject's kind. A photo record without a subjectType reads as a plant's, as the plant and
 * propagation lists read it.
 */
internal suspend fun loadLinkPreview(
    store: RecordStore,
    space: RecordSpace,
    subjectId: String,
    propagation: Boolean,
    zone: TimeZone,
    unnamed: String,
    nameUnknown: String,
): LinkPreview? {
    val id = guid(subjectId) ?: return null
    val kind = if (propagation) RecordKinds.propagations.name else RecordKinds.plants.name
    val subject = store.find(RecordKey(space, kind, id)) ?: return null
    if (subject.isDeleted()) return null
    val data = subject.data

    val expected = if (propagation) "Propagation" else "Plant"
    suspend fun pictures(owner: String, type: String) = store.forSubject(space, RecordKinds.photos.name, owner).mapNotNull { record ->
        val photo = record.data
        if (!record.ownPhoto(type)) return@mapNotNull null
        LinkPhoto(record.key.id, timestamp(photo.text("takenAt"), zone), photo.text("description"))
    }.sortedWith(compareBy<LinkPhoto> { it.takenAt == null }.thenBy { it.takenAt }.thenBy { it.id })

    val from = if (propagation) null else guid(data.text("fromPropagationId"))
    val rooting = if (from != null && store.find(RecordKey(space, "propagations", from))?.isDeleted() == false) {
        val cutoff = data.text("acquiredOn")?.let { runCatching { LocalDate.parse(it) }.getOrNull() }
            ?: timestamp(data.text("createdAt"), zone)?.toLocalDateTime(zone)?.date
        pictures(from, "Propagation").filter { photo ->
            cutoff == null || photo.takenAt == null || photo.takenAt.toLocalDateTime(zone).date <= cutoff
        }
    } else emptyList()
    val photos = rooting + pictures(id, expected)
    return previewNames(data, unnamed, nameUnknown).copy(photos = photos)
}

internal fun app.stikling.core.storage.RawRecord.ownPhoto(type: String) =
    !isDeleted() && !data.flag("isReference") &&
        data.webChoice("subjectType", SubjectType.entries, SubjectType.Plant)?.name == type

internal fun previewNames(data: JsonObject, unnamed: String, nameUnknown: String): LinkPreview {
    val parts = nameParts(data)
    return LinkPreview(
        name = displayName(parts, data.text("nickname"), unnamed, nameUnknown),
        latin = latinName(parts, data.text("nickname")),
        cultivar = parts.cultivar.takeIf { data.text("nickname") != null },
        coverPhotoId = guid(data.text("coverPhotoId")),
        photos = emptyList(),
    )
}

private fun JsonObject.text(name: String): String? =
    (webField(name) as? JsonPrimitive)?.takeIf { it.isString }?.content?.trim()?.ifEmpty { null }

private fun JsonObject.flag(name: String): Boolean =
    (webField(name) as? JsonPrimitive)?.booleanOrNull == true

/** The name fields, normalised the way the Core's display name reads them. */
private data class NameParts(
    val genus: String?,
    val species: String?,
    val qualifierWord: String?,
    val cultivar: String?,
    val nameNote: String?,
    val unknown: Boolean,
)

private fun nameParts(data: JsonObject): NameParts {
    val qualifier = data.text("nameQualifier")
    val unknown = qualifier.equals("Unknown", ignoreCase = true)
    val genus = data.text("genus")?.lowercase()?.replaceFirstChar { it.uppercaseChar() }
    val species = data.text("species")?.lowercase()?.takeUnless {
        qualifier.equals("Sp", ignoreCase = true) || unknown
    }
    val qualifierWord = when {
        qualifier.equals("Cf", ignoreCase = true) && species != null -> "cf."
        qualifier.equals("Aff", ignoreCase = true) && species != null -> "aff."
        qualifier.equals("Sp", ignoreCase = true) && genus != null -> "sp."
        else -> null
    }
    return NameParts(
        genus = genus,
        species = species,
        qualifierWord = qualifierWord,
        cultivar = data.text("cultivar")?.trim('\'', '"')?.ifEmpty { null },
        nameNote = data.text("nameNote"),
        unknown = unknown,
    )
}

/** The Core's display name: the nickname, then the botanical name, then the fallback text. */
private fun displayName(parts: NameParts, nickname: String?, unnamed: String, nameUnknown: String): String {
    if (nickname != null) return nickname
    val botanical = listOfNotNull(
        parts.genus,
        parts.qualifierWord,
        parts.species,
        parts.cultivar?.let { "'$it'" },
        parts.nameNote,
    ).joinToString(" ")
    if (botanical.isNotEmpty()) return botanical
    return if (parts.unknown) nameUnknown else unnamed
}

/**
 * The Latin part shown in italics next to a nickname. Only with a nickname, as the Share sheet's
 * card text shows it; without one the botanical name is already the name itself.
 */
private fun latinName(parts: NameParts, nickname: String?): String? {
    if (nickname == null) return null
    return listOfNotNull(parts.genus, parts.qualifierWord, parts.species, parts.nameNote)
        .joinToString(" ").ifEmpty { null }
}
