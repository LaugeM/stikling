package app.stikling.core.care

import app.stikling.core.measurements.webField
import app.stikling.core.model.DotNetEnum
import app.stikling.core.model.MIN_DAY
import app.stikling.core.model.RecordReader
import app.stikling.core.storage.JsonEdit
import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.setEdits
import app.stikling.core.sync.CollectionRole
import app.stikling.core.sync.HelperSync
import app.stikling.core.sync.RecordKinds
import app.stikling.core.sync.RecordStamp
import app.stikling.core.sync.SyncRules
import app.stikling.core.sync.guid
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

    private fun JsonObject.isDeleted() = webField("deletedAt")?.let { it != JsonNull } == true

    /** Whether a stored stretch is deleted, also when it can't be read otherwise. */
    fun isDeleted(stored: RawRecord): Boolean = stored.data.isDeleted()

    // The pages read the last spelling and sync the exact name, so a stretch that is shown and written
    // must not be left deleted in another spelling. Nothing is written when none says so.
    private fun JsonObject.liveEdits(): List<JsonEdit> =
        if (entries.any { (key, value) -> key.equals("deletedAt", ignoreCase = true) && value != JsonNull })
            setEdits("deletedAt", JsonNull)
        else emptyList()

    private fun JsonObject.text(key: String) = webField(key).string

    private fun checkRole(context: WriteContext, role: CollectionRole, raw: String = "{}") {
        require(HelperSync.maySend(kind, raw, context.createdBy.orEmpty(), role)) {
            "This role cannot change an away stretch."
        }
    }

    // Entity.TouchUpdatedAt: one tick past the stored text through small clock skew, the clock when it is far ahead.
    // The pages read the last spelling and sync the exact name, so it has to be later than both.
    private fun nextUpdatedAt(stored: RawRecord, now: Instant, zone: TimeZone): JsonPrimitive {
        val next = listOf(stored.data.text("updatedAt"), stored.data["updatedAt"].string).distinct()
            .map { text -> text?.let { timestamp(it, zone) } ?: Instant.parse("0001-01-01T00:00:00Z") }
            .maxOf { SyncRules.nextUpdatedAt(it, now) }
        return JsonPrimitive(RecordStamp.text(next))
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
        require(!stored.data.isDeleted()) { "A deleted stretch cannot be changed." }
        require(until > from) { "The day back must be after the first day." }
        val data = stored.data
        val edits = mutableListOf<JsonEdit>()
        val storedFrom = data.text("from")?.let(LocalDate::parse) ?: MIN_DAY
        if (storedFrom != from)
            edits += data.setEdits("from", JsonPrimitive(from.toString()))
        val storedUntil = data.text("until")?.let(LocalDate::parse) ?: MIN_DAY
        if (storedUntil != until)
            edits += data.setEdits("until", JsonPrimitive(until.toString()))
        val storedKind = data.text("kind")?.let { text ->
            requireNotNull(DotNetEnum.parse(text, AwayKind.entries, ignoreCase = true)) {
                "The stored stretch has an unknown kind."
            }
        } ?: AwayKind.Away
        if (storedKind != kind)
            edits += data.setEdits("kind", JsonPrimitive(kind.name))
        edits += data.setEdits("updatedAt", nextUpdatedAt(stored, context.now, context.zone))
        edits += data.liveEdits()
        return RecordWrite.Edit(stored.key, edits)
    }

    /** AwayEdit.DeleteAsync: the soft delete the repository writes. Empty when already deleted. */
    fun delete(stored: RawRecord, context: WriteContext, role: CollectionRole): List<RecordWrite> {
        require(stored.key.space == context.space && stored.key.kind == kind)
        checkRole(context, role, stored.json)
        if (stored.data.isDeleted()) return emptyList()
        val stamp = nextUpdatedAt(stored, context.now, context.zone)
        return listOf(RecordWrite.Edit(
            stored.key, stored.data.setEdits("updatedAt", stamp) + stored.data.setEdits("deletedAt", stamp),
        ))
    }

    /**
     * AwayService.ImBackAsync for today. Ends every stretch in the current span that ends after
     * today, and deletes one that would be left with no days. Nothing is written when no span is
     * on today. A record the page and Today can't read is in no span there, so it has no part here
     * either and is never written. It refuses when a stretch it would write gives another id than the
     * one it is stored under.
     */
    fun imBack(
        stored: List<RawRecord>,
        today: LocalDate,
        context: WriteContext,
        role: CollectionRole,
    ): List<RecordWrite> {
        checkRole(context, role)
        val reader = RecordReader(context.zone)
        val read = stored.mapNotNull { raw ->
            try {
                reader.decode<AwayStretch>(raw.data)?.let { raw to it }
            } catch (_: IllegalArgumentException) {
                null
            }
        }
        val span = AwayTime.current(read.map { it.second }, today) ?: return emptyList()
        val writes = mutableListOf<RecordWrite>()
        for (stretch in span.stretches) {
            val raw = read.first { it.second === stretch }.first
            if (stretch.until <= today) continue
            // A second spelling of id must not redirect an edit to another stored record
            require(stretch.id == raw.key.id) { "The stretch's id does not match its stored record." }
            val stamp = nextUpdatedAt(raw, context.now, context.zone)
            val edits = raw.data.setEdits("until", JsonPrimitive(today.toString())) + raw.data.setEdits("updatedAt", stamp)
            // Left with no days: ImBackAsync sets until to today, then the repository's
            // DeleteAsync sets deletedAt to the new updatedAt
            val gone = if (today <= stretch.from) raw.data.setEdits("deletedAt", stamp) else raw.data.liveEdits()
            writes.add(RecordWrite.Edit(raw.key, edits + gone))
        }
        return writes
    }
}
