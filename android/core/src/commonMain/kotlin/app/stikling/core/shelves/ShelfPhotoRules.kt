package app.stikling.core.shelves

import app.stikling.core.care.SubjectType
import app.stikling.core.model.GrowingMedium
import app.stikling.core.measurements.*
import app.stikling.core.model.DotNetText
import app.stikling.core.model.composed
import app.stikling.core.photos.StoredPhoto
import app.stikling.core.plantform.PlaceFormResult
import app.stikling.core.plantform.PlaceFormWrites
import app.stikling.core.plantform.formStamp
import app.stikling.core.plantform.updatedPast
import app.stikling.core.storage.*
import app.stikling.core.sync.CollectionRole
import app.stikling.core.sync.guid
import app.stikling.core.today.Places
import app.stikling.core.today.RecordWrite
import app.stikling.core.today.WriteContext
import kotlinx.serialization.json.*

/** The picker was valid when opened, but its subject or picture can no longer take this dot. */
class ShelfChoiceChanged : IllegalArgumentException()

data class ShelfPoint(val x: Double, val y: Double) {
    val labelToLeft get() = x > .55
    val labelEdge get() = when { y < .1 -> ShelfEdge.Top; y > .9 -> ShelfEdge.Bottom; else -> null }

    /** Move the keyboard cross, without needing to touch or drag a dot. */
    fun moved(direction: ShelfArrow, shift: Boolean): ShelfPoint {
        val step = if (shift) .1 else .02
        return ShelfPoint((x + direction.dx * step).coerceIn(0.0,1.0), (y + direction.dy * step).coerceIn(0.0,1.0))
    }

    companion object {
        val center = ShelfPoint(.5,.5)

        /** The box is measured at the tap, after scrolling. A zero-sized box cannot hold a mark. */
        fun fromTap(clientX: Double, clientY: Double, left: Double, top: Double, width: Double, height: Double): ShelfPoint? {
            if (width <= 0 || height <= 0 || !listOf(clientX,clientY,left,top,width,height).all { it.isFinite() }) return null
            return ShelfPoint(((clientX-left)/width).coerceIn(0.0,1.0),((clientY-top)/height).coerceIn(0.0,1.0))
        }
    }
}
enum class ShelfEdge { Top, Bottom }
enum class ShelfArrow(val dx: Int, val dy: Int) { Left(-1,0), Right(1,0), Up(0,-1), Down(0,1) }

sealed interface ShelfAddResult {
    data class OpenForMarking(val photoId: String) : ShelfAddResult
    data object ReloadList : ShelfAddResult
    data object StayOnSheet : ShelfAddResult
}

object ShelfPhotoRules {
    fun canAdd(place: String?, busy: Boolean, role: CollectionRole) =
        role == CollectionRole.Editor && !busy && !place?.let(DotNetText::trim).isNullOrEmpty()

    fun afterAdd(saved: List<String>, failed: Int): ShelfAddResult {
        require(failed >= 0)
        return when {
            saved.size == 1 && failed == 0 -> ShelfAddResult.OpenForMarking(requireNotNull(guid(saved.single())))
            saved.isNotEmpty() -> ShelfAddResult.ReloadList
            else -> ShelfAddResult.StayOnSheet
        }
    }

    /** Free text can make a place. A button or preset chose a specific place, even if its name changes. */
    fun placeForAdd(text: String?, places: Places, role: CollectionRole, ctx: WriteContext, pickedId: String? = null): PlaceFormResult {
        if (pickedId == null) return PlaceFormWrites.placeId(text, null, places, role, ctx)
        require(role == CollectionRole.Editor && ctx.space.owner == RecordOwner.Collection)
        // Find rejects a dead end, but keeps the oldest room when two devices merge in opposite directions.
        val current = requireNotNull(places.find(id(pickedId))) { "The selected room or spot is gone." }
        return PlaceFormResult(current.id, true, emptyList())
    }

    /** Use this inside the caller's transaction with places and current photos read for that same collection. */
    fun addPhotos(placeText: String?, places: Places, files: List<StoredPhoto>, current: List<RawRecord>,
        role: CollectionRole, ctx: WriteContext): List<RecordWrite> {
        require(canAdd(placeText, false, role))
        if (files.isEmpty()) return emptyList()
        val destination = placeForAdd(placeText, places, role, ctx)
        return destination.writes + recordPhotos(requireNotNull(destination.id),files,current,role,ctx)
    }

    /** Only the place-photo metadata; no history entry or cover change is made for a place. */
    fun recordPhotos(placeId: String, files: List<StoredPhoto>, current: List<RawRecord>,
        role: CollectionRole, ctx: WriteContext): List<RecordWrite.New> {
        require(role == CollectionRole.Editor && ctx.space.owner == RecordOwner.Collection)
        val owner = id(placeId)
        val existing = current.scoped(ctx,"photos").associateBy { it.key.id }
        require(files.map { id(it.id) }.distinct().size == files.size)
        return files.mapNotNull { file ->
            val photoId = id(file.id)
            existing[photoId]?.let { previous ->
                require(previous.isLiveForLinks() && previous.data.subjectType() == SubjectType.Place && previous.data.idAt("subjectId") == owner)
                return@mapNotNull null
            }
            val taken = file.taken(ctx.now, ctx.zone).first
            makeRecord("photos", {
                put("createdBy",ctx.createdBy?.let(::id)); put("subjectType","Place"); put("subjectId",owner)
                put("takenAt",formStamp(taken.instant,taken.offset)); put("width",file.width); put("height",file.height)
                put("frame",JsonNull); put("description",JsonNull); put("receivedHistoryId",JsonNull)
                put("isReference",false); put("hiddenFromPublicPage",false)
            },photoId,ctx)
        }
    }

    /** Resolve the selected pair, including its type, in the same store transaction before calling this rule. */
    fun mark(photo: RawRecord?, subject: RawRecord?, choice: ShelfSubject, photoId: String, point: ShelfPoint,
        role: CollectionRole, ctx: WriteContext): RecordWrite.New {
        require(role == CollectionRole.Editor && photo?.key?.id == id(photoId) && subject?.key?.id == choice.id)
        val raw = requireNotNull(subject)
        val fields = raw.data
        val validated = fields.withShelfMediumCode()
        // The reused writer checks its input again. Give it the same decoded medium as the reader.
        // This is a throwaway validation view, never an edit to the subject or the store.
        val checked = if (validated === fields) raw
            else RawRecord.read(raw.key.space,raw.key.kind,validated.toString(),validated)
        return ShelfWrites(ctx, role).mark(photo,checked,choice.kind,point.x,point.y)
    }

    /** Recheck the picker with the subject, its namesake of the other type, and its marks from the same pull lock. A restored
     * draft reuses its reserved id and never revives or clobbers a different mark. */
    fun confirmMark(markId: String, currentMark: RawRecord?, photo: RawRecord?, subject: RawRecord?,
        choice: ShelfSubject, photoId: String, point: ShelfPoint, role: CollectionRole, ctx: WriteContext,
        marksForSubject: List<RawRecord>, otherSubject: RawRecord?): List<RecordWrite> {
        require(role == CollectionRole.Editor && ctx.space.owner == RecordOwner.Collection)
        val reserved = id(markId)
        if (currentMark != null) {
            require(currentMark.key.space == ctx.space && currentMark.key.kind == "photoMarks" && currentMark.key.id == reserved)
            if (!currentMark.live(ctx)) return emptyList()
            require(currentMark.data.requiredGuid("photoId") == id(photoId) && currentMark.data.subjectType() == choice.kind &&
                currentMark.data.requiredGuid("subjectId") == choice.id)
            return emptyList()
        }
        // A tap can wait behind a sync. Earlier dots stay visible for a subject that has left,
        // but the picker no longer offers a new one, nor a second dot for the same subject.
        if (photo == null || !photo.isLiveForLinks() || photo.data.subjectType() != SubjectType.Place ||
            subject == null || !subject.isLiveForLinks() || !ShelfPhotoPageLoader.mayPick(subject,choice.kind))
            throw ShelfChoiceChanged()
        // The picker excludes a visible *id*. An old mark for a missing counterpart is hidden,
        // but one for a counterpart that is still here (even faded) is visible and blocks both.
        val shownTypes = buildSet {
            add(choice.kind)
            if (otherSubject != null) {
                val plant = choice.kind == SubjectType.Propagation
                require(otherSubject.key == RecordKey(ctx.space,if (plant) "plants" else "propagations",choice.id))
                if (otherSubject.live(ctx)) add(if (plant) SubjectType.Plant else SubjectType.Propagation)
            }
        }
        val target = id(photoId)
        if (marksForSubject.scoped(ctx,"photoMarks").any { row ->
            row.live(ctx) && row.data.idAt("photoId") == target &&
                row.data.idAt("subjectId") == choice.id && row.data.subjectType() in shownTypes
        }) throw ShelfChoiceChanged()
        return listOf(mark(photo,subject,choice,photoId,point,role,ctx.copy(newId = { reserved })))
    }

    /** A stale dot from a different photo cannot remove one of its marks. */
    fun removeMark(photoId: String, markId: String, mark: RawRecord?, role: CollectionRole, ctx: WriteContext): List<RecordWrite> {
        require(role == CollectionRole.Editor)
        if (mark != null) {
            require(mark.key.id == id(markId) && mark.key.space == ctx.space && mark.key.kind == "photoMarks")
            if (!mark.live(ctx)) return emptyList()
            require(mark.data.requiredGuid("photoId") == id(photoId))
        }
        return ShelfWrites(ctx,role).removeMark(mark).map { keepTimestamps(it, requireNotNull(mark),ctx) }
    }

    /** Apply these tombstones together. Keep the image bytes for the normal Recently removed retention window. */
    fun deletePhoto(photoId: String, photo: RawRecord?, marks: List<RawRecord>, role: CollectionRole,
        ctx: WriteContext): List<RecordWrite> {
        require(role == CollectionRole.Editor && ctx.space.owner == RecordOwner.Collection)
        val target = id(photoId)
        if (photo == null) return emptyList()
        listOf(photo).scoped(ctx,"photos")
        require(photo.key.id == target)
        if (!photo.live(ctx)) return emptyList()
        require(photo.data.subjectType() == SubjectType.Place)
        photo.data.checkShelfPhoto(ctx)
        val byId = marks.associateBy { it.key }
        val dots = ShelfWrites(ctx,role).removeMarksOfPhoto(target,marks).map { write ->
            keepTimestamps(write,byId.getValue((write as RecordWrite.Edit).key),ctx)
        }
        return dots + keepTimestamps(remove(photo,ctx),photo,ctx)
    }
    // The writer uses the web's last spelling. Sync reads the exact spelling. Correct each
    // clock separately before choosing the later result, so an invalid lead cannot mask a valid one.
    private fun keepTimestamps(write: RecordWrite, row: RawRecord, ctx: WriteContext): RecordWrite.Edit {
        require(write is RecordWrite.Edit)
        // main's clock follows Entity.cs and passes *every* valid spelling, without advancing an already-computed stamp.
        val stamp = JsonPrimitive(updatedPast(row.data,ctx))
        return write.copy(edits = listOf("updatedAt","deletedAt").flatMap { row.data.setEdits(it,stamp) })
    }

}

private val shelfInteger = Regex("[+-]?[0-9]+")
private val shelfJsonInteger = Regex("-?(0|[1-9][0-9]*)")
private val mediumNumbers = GrowingMedium.entries.associate { DotNetText.ignoreCaseKey(it.name) to it.ordinal }

/** The web's strict enum converter accepts signed Int32 values and names combined with a comma. */
internal fun JsonObject.withShelfMediumCode(): JsonObject {
    val field = entries.lastOrNull { it.key.equals("medium",true) } ?: return this
    val token = field.value
    require(token is JsonPrimitive && token != JsonNull) { "Unreadable medium." }
    val raw = if (token.isString) DotNetText.trim(token.content) else token.content
    val code = when {
        !token.isString -> {
            require(shelfJsonInteger.matches(raw) && raw.toIntOrNull() != null) { "Unreadable medium." }
            return this
        }
        shelfInteger.matches(raw) -> requireNotNull(raw.toIntOrNull()) { "Unreadable medium." }
        else -> {
            // System.Text.Json ignores one final comma, but never an empty member between commas.
            raw.removeSuffix(",").split(',').fold(0) { bits,name ->
                val member = DotNetText.ignoreCaseKey(DotNetText.trim(name))
                bits or requireNotNull(mediumNumbers[member]) { "Unreadable medium." }
            }
        }
    }
    return JsonObject(LinkedHashMap(this).apply { put(field.key,JsonPrimitive(code)) })
}

// As in TagsPage's private substring rule, match complete collation elements, including Danish aa.
internal fun shelfContains(field: String, word: String, order: Comparator<String>, da: Boolean): Boolean {
    if (field.all { it.code in 32..126 } && word.all { it.code in 32..126 } &&
        (!da || !field.contains("aa",true) && !word.contains("aa",true))) return field.contains(word, true)
    val s = composed(field)
    val q = composed(word)
    if (order.compare("",q) == 0) return true
    val boundaries = mutableListOf(0)
    var i = 0
    while (i < s.length) {
        i += when {
            s[i].isHighSurrogate() && i+1 < s.length && s[i+1].isLowSurrogate() -> 2
            da && (s.startsWith("aa",i) || s.startsWith("AA",i) || s.startsWith("Aa",i)) -> 2
            else -> 1
        }
        while (i < s.length && s[i].category in marks) i++
        boundaries.add(i)
    }
    for (a in 0 until boundaries.lastIndex) for (b in a+1..boundaries.lastIndex) {
        if (order.compare(s.substring(boundaries[a],boundaries[b]),q) == 0) return true
    }
    return false
}
private val marks = setOf(CharCategory.NON_SPACING_MARK, CharCategory.COMBINING_SPACING_MARK, CharCategory.ENCLOSING_MARK)
