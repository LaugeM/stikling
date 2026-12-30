package app.stikling.core.shelves

import app.stikling.core.care.TimelineKind
import app.stikling.core.model.DotNetEnum
import app.stikling.core.care.SubjectType
import app.stikling.core.measurements.*
import app.stikling.core.photos.PhotoDates
import app.stikling.core.plantform.formText
import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.webField
import app.stikling.core.sync.CollectionRole
import app.stikling.core.sync.guid
import app.stikling.core.sync.string
import app.stikling.core.today.ProblemWrites
import app.stikling.core.today.RecordWrite
import app.stikling.core.today.WriteContext
import kotlinx.datetime.LocalDate
import kotlinx.datetime.toLocalDateTime
import kotlinx.serialization.json.*

enum class Variegation { Reverted, Low, Medium, High, AllWhite }

/** The leaf and its history line keep their own ids. Never move or delete the underlying photos. */
class LeafWrites(private val context: WriteContext, private val role: CollectionRole) {
    private fun checkDay(day: LocalDate) {
        require(day.year in 1..9999 && day <= context.now.toLocalDateTime(context.zone).date)
    }
    private fun history(rating: Variegation, note: String?): List<ProblemWrites.Line> = buildList {
        val label = if (rating == Variegation.AllWhite) "All white" else rating.name
        add(ProblemWrites.Line("NewLeaf", "New leaf: " + label, listOf(ProblemWrites.arg(enum = "Variegation." + rating.name))))
        if (note != null) add(ProblemWrites.Line("TextLine", note, listOf(ProblemWrites.arg(text = note))))
    }
    private fun occurred(day: LocalDate) = PhotoDates.momentOn(day, context.now, context.zone).wire()

    /** Add the history entry first so the new leaf can point at it, even when it has no photos. */
    fun add(type: SubjectType, subjectId: String, rating: Variegation, day: LocalDate,
            note: String?, photos: List<String>): List<RecordWrite> {
        authorize(context, role, "leaves"); checkDay(day)
        val owner = id(subjectId)
        val pictureIds = photos.map { requireNotNull(guid(it)) }
        val by = context.createdBy?.let { requireNotNull(guid(it)) }
        val clean = formText(note)
        val lines = history(rating, clean)
        val entry = makeRecord("timeline", {
            put("createdBy", ProblemWrites.str(by)); put("subjectType", type.name); put("subjectId", owner)
            put("occurredAt", occurred(day)); put("kind", "Change")
            put("text", lines.joinToString("\n") { it.english }); put("lines", JsonArray(lines.map { it.json() }))
            put("event", "NewLeaf"); put("failReason", JsonNull); put("count", JsonNull); put("price", JsonNull)
            put("photoIds", ProblemWrites.strings(pictureIds)); put("relatedType", JsonNull); put("relatedId", JsonNull)
            put("pestCaseId", JsonNull); put("pestTreatmentId", JsonNull); put("comesBackOn", JsonNull)
            put("cameBackDoneOn", JsonNull); put("mentions", JsonNull); put("edits", ProblemWrites.empty)
        }, context.newId(), context)
        val leaf = makeRecord("leaves", {
            put("subjectType", type.name); put("subjectId", owner); put("on", day.toString())
            put("rating", rating.name); put("note", ProblemWrites.str(clean)); put("timelineEntryId", entry.record.key.id)
        }, context.newId(), context)
        return listOf(entry, leaf)
    }

    private fun readLeaf(leaf: RawRecord) {
        listOf(leaf).scoped(context, "leaves")
        leaf.data.dayAt("on"); leaf.data.requiredGuid("subjectId"); leaf.data.idAt("timelineEntryId")
        leaf.data.subjectType(); leaf.data.text("note")
        leaf.data.instant("createdAt", context); leaf.data.instant("updatedAt", context)
    }

    private fun timeline(leaf: RawRecord, rows: List<RawRecord>): RawRecord? {
        val link = leaf.data.idAt("timelineEntryId") ?: return null
        return rows.scoped(context, "timeline").singleOrNull { it.key.id == link }?.takeIf { it.live(context) }?.also {
            it.data.requiredGuid("subjectId"); it.data.instant("updatedAt", context); it.data.instant("createdAt", context)
            it.data.subjectType(); it.data.instant("occurredAt", context)
            it.data.webField("kind")?.let { token ->
                require(token is JsonPrimitive && token != JsonNull &&
                    (DotNetEnum.parse(token.content, TimelineKind.entries, true) != null ||
                        token.content.trim().toIntOrNull() != null)) { "Unreadable timeline kind." }
            }
            photoCount(it)
        }
    }

    private fun photoCount(record: RawRecord): Int {
        val photos = record.data.webField("photoIds")?.takeUnless { it == JsonNull } ?: return 0
        require(photos is JsonArray && photos.all { it == JsonNull || guid(it.string) != null }) {
            "Invalid photo ids on the linked history."
        }
        // StoredJson skips null slots. Only a real photo keeps the line on the history when the leaf is removed.
        return photos.count { it != JsonNull }
    }

    /** Save the corrected day, rating and note. Keep the photos and all other history details. */
    fun editLeaf(leaf: RawRecord, entries: List<RawRecord>, day: LocalDate, rating: Variegation, note: String?): List<RecordWrite> {
        authorize(context, role, "leaves"); checkDay(day); readLeaf(leaf)
        require(leaf.live(context))
        val owner = id(requireNotNull(leaf.data.idAt("subjectId")))
        val clean = formText(note)
        val line = timeline(leaf, entries)?.takeIf { it.data.idAt("subjectId") == owner }
        return buildList {
            if (line != null) {
                val lines = history(rating, clean)
                add(edit(line, buildJsonObject {
                    put("lines", JsonArray(lines.map { it.json() })); put("text", lines.joinToString("\n") { it.english })
                    put("occurredAt", occurred(day))
                    // The line can have become a plain photo entry when the leaf was removed on another device
                    if (line.data.optionalChoice("kind", TimelineKind.entries) != TimelineKind.Change) put("kind", "Change")
                    if (!line.data.webField("event").string.equals("NewLeaf", ignoreCase = true)) put("event", "NewLeaf")
                }, context, firstSave = false))
            }
            add(edit(leaf, buildJsonObject {
                put("on", day.toString()); put("note", ProblemWrites.str(clean))
                if (leaf.data.optionalChoice("rating", Variegation.entries) != rating) put("rating", rating.name)
            }, context))
        }
    }

    /** Delete the leaf. Its matching entry becomes a plain photo entry if it still owns photos. */
    fun removeLeaf(leaf: RawRecord?, entries: List<RawRecord>): List<RecordWrite> {
        authorize(context, role, "leaves")
        if (leaf == null) return emptyList()
        readLeaf(leaf)
        if (!leaf.live(context)) return emptyList()
        val entry = timeline(leaf, entries)
        return buildList {
            add(remove(leaf, context))
            if (entry != null) {
                if (entry.data.idAt("subjectId") == leaf.data.idAt("subjectId") && photoCount(entry) > 0) {
                    add(edit(entry, buildJsonObject {
                        put("kind", "Photo"); put("event", JsonNull); put("text", JsonNull); put("lines", JsonNull)
                    }, context, firstSave = false))
                } else add(remove(entry, context))
            }
        }
    }
}
