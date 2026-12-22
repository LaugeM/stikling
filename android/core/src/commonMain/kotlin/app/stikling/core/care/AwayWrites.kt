package app.stikling.core.care

import app.stikling.core.model.DotNetEnum
import app.stikling.core.model.MIN_DAY
import app.stikling.core.storage.JsonEdit
import app.stikling.core.storage.JsonStep
import app.stikling.core.storage.RawRecord
import app.stikling.core.sync.CollectionRole
import app.stikling.core.sync.HelperSync
import app.stikling.core.sync.RecordKinds
import app.stikling.core.sync.RecordStamp
import app.stikling.core.sync.SyncRules
import app.stikling.core.sync.guid
import app.stikling.core.sync.hasValue
import app.stikling.core.sync.string
import app.stikling.core.sync.timestamp
import app.stikling.core.today.RecordWrite
import app.stikling.core.today.WriteContext
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlin.time.Instant

/**
 * The records each change to an away stretch writes, as the web app writes them, so a collection
 * can be used on both. New records have the fields and the field order `System.Text.Json` gives
 * the C# entity, and an edit sets only the fields it changes, so fields this version doesn't know
 * stay in the record.
 *
 * The web refuses a stretch whose day back is not after its first day, both in
 * `AwayStretch.Validate` and in the edit page. Only an editor may change away stretches:
 * `HelperSync` does not list the kind among those a helper may send, and the edit page asks for
 * edit access.
 */
object AwayWrites {
    private val kind = RecordKinds.awayStretches.name

    private fun field(name: String) = listOf<JsonStep>(JsonStep.Field(name))

    private fun JsonObject.text(key: String) = this[key].string

    private fun checkRole(context: WriteContext, role: CollectionRole, raw: String = "{}") {
        require(HelperSync.maySend(kind, raw, context.createdBy.orEmpty(), role)) {
            "This role cannot change an away stretch."
        }
    }

    // Entity.TouchUpdatedAt: one tick past the stored text through small clock skew, the clock when it is far ahead
    private fun nextUpdatedAt(stored: RawRecord, now: Instant, zone: TimeZone): String {
        val previous = stored.data["updatedAt"].string
            ?.let { timestamp(it, zone) } ?: Instant.parse("0001-01-01T00:00:00Z")
        return RecordStamp.text(SyncRules.nextUpdatedAt(previous, now))
    }

    /** AwayEdit.SaveAsync for a new stretch: the record the repository validates, stamps and stores. */
    fun create(
        from: LocalDate,
        until: LocalDate,
        kind: AwayKind,
        context: WriteContext,
        role: CollectionRole,
    ): RecordWrite.New {
        checkRole(context, role)
        require(until > from) { "The day back must be after the first day." }
        val stamp = RecordStamp.text(context.now)
        val fields = linkedMapOf(
            "from" to JsonPrimitive(from.toString()),
            "until" to JsonPrimitive(until.toString()),
            "kind" to JsonPrimitive(kind.name),
            "id" to JsonPrimitive(requireNotNull(guid(context.newId())) { "A new record needs a GUID." }),
            "createdAt" to JsonPrimitive(stamp),
            "updatedAt" to JsonPrimitive(stamp),
            "deletedAt" to JsonNull,
        )
        return RecordWrite.New(RawRecord.read(context.space, AwayWrites.kind, JsonObject(fields).toString()))
    }

    /**
     * AwayEdit.SaveAsync for an existing stretch. Only the fields that change are set, plus
     * updatedAt, so fields this version doesn't know stay in the record.
     */
    fun edit(
        stored: RawRecord,
        from: LocalDate,
        until: LocalDate,
        kind: AwayKind,
        context: WriteContext,
        role: CollectionRole,
    ): RecordWrite.Edit {
        require(stored.key.space == context.space && stored.key.kind == AwayWrites.kind)
        checkRole(context, role, stored.json)
        require(!stored.data.hasValue("deletedAt")) { "A deleted stretch cannot be changed." }
        require(until > from) { "The day back must be after the first day." }
        val data = stored.data
        val edits = mutableListOf<JsonEdit>()
        val storedFrom = data.text("from")?.let(LocalDate::parse) ?: MIN_DAY
        if (storedFrom != from)
            edits.add(JsonEdit.Set(field("from"), JsonPrimitive(from.toString())))
        val storedUntil = data.text("until")?.let(LocalDate::parse) ?: MIN_DAY
        if (storedUntil != until)
            edits.add(JsonEdit.Set(field("until"), JsonPrimitive(until.toString())))
        val storedKind = data.text("kind")?.let { text ->
            requireNotNull(DotNetEnum.parse(text, AwayKind.entries)) { "The stored stretch has an unknown kind." }
        } ?: AwayKind.Away
        if (storedKind != kind)
            edits.add(JsonEdit.Set(field("kind"), JsonPrimitive(kind.name)))
        edits.add(JsonEdit.Set(field("updatedAt"), JsonPrimitive(nextUpdatedAt(stored, context.now, context.zone))))
        return RecordWrite.Edit(stored.key, edits)
    }

    /** AwayEdit.DeleteAsync: the soft delete the repository writes. Empty when already deleted. */
    fun delete(stored: RawRecord, context: WriteContext, role: CollectionRole): List<RecordWrite> {
        require(stored.key.space == context.space && stored.key.kind == kind)
        checkRole(context, role, stored.json)
        if (stored.data.hasValue("deletedAt")) return emptyList()
        val stamp = JsonPrimitive(nextUpdatedAt(stored, context.now, context.zone))
        return listOf(RecordWrite.Edit(stored.key, listOf(
            JsonEdit.Set(field("updatedAt"), stamp),
            JsonEdit.Set(field("deletedAt"), stamp),
        )))
    }

    /**
     * AwayService.ImBackAsync for today. Ends every stretch in the current span that ends after
     * today, and deletes one that would be left with no days. Nothing is written when no span is
     * on today.
     */
    fun imBack(
        stored: List<RawRecord>,
        today: LocalDate,
        context: WriteContext,
        role: CollectionRole,
    ): List<RecordWrite> {
        checkRole(context, role)
        val stretches = stored.map { toStretch(it, context.zone) }
        val span = AwayTime.current(stretches, today) ?: return emptyList()
        val byId = stored.associateBy { it.key.id }
        val writes = mutableListOf<RecordWrite>()
        for (stretch in span.stretches) {
            if (stretch.until <= today) continue
            val raw = requireNotNull(byId[stretch.id]) { "The span holds a stretch that is not stored." }
            if (today <= stretch.from) {
                // Left with no days: ImBackAsync sets until to today, then the repository's
                // DeleteAsync sets deletedAt to the new updatedAt
                val stamp = JsonPrimitive(nextUpdatedAt(raw, context.now, context.zone))
                writes.add(RecordWrite.Edit(raw.key, listOf(
                    JsonEdit.Set(field("until"), JsonPrimitive(today.toString())),
                    JsonEdit.Set(field("updatedAt"), stamp),
                    JsonEdit.Set(field("deletedAt"), stamp),
                )))
            } else {
                writes.add(RecordWrite.Edit(raw.key, listOf(
                    JsonEdit.Set(field("until"), JsonPrimitive(today.toString())),
                    JsonEdit.Set(field("updatedAt"), JsonPrimitive(nextUpdatedAt(raw, context.now, context.zone))),
                )))
            }
        }
        return writes
    }

    // Reads a stored record as the typed model AwayTime works on. An unknown kind is refused,
    // since skipping the record could change what is written.
    private fun toStretch(raw: RawRecord, zone: TimeZone): AwayStretch {
        val data = raw.data
        val kindText = data.text("kind")
        val kind = if (kindText == null) AwayKind.Away
        else requireNotNull(DotNetEnum.parse(kindText, AwayKind.entries)) {
            "The stored stretch has an unknown kind."
        }
        return AwayStretch(
            id = raw.key.id,
            from = data.text("from")?.let(LocalDate::parse) ?: MIN_DAY,
            until = data.text("until")?.let(LocalDate::parse) ?: MIN_DAY,
            kind = kind,
            deletedAt = data.text("deletedAt")?.let { timestamp(it, zone) },
        )
    }
}
