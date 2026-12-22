package app.stikling.core.today

import app.stikling.core.model.DotNetText
import app.stikling.core.storage.*
import app.stikling.core.sync.CollectionRole
import app.stikling.core.sync.HelperSync
import app.stikling.core.sync.RecordKinds
import app.stikling.core.sync.RecordStamp
import app.stikling.core.sync.SyncRules
import app.stikling.core.sync.guid
import app.stikling.core.sync.timestamp
import kotlinx.datetime.*
import kotlinx.serialization.json.*
import kotlin.time.Instant

/** A plain note or hands-on treatment on a case, not a plan step or a recipe. */
enum class CaseLogKind { Treated, Checked }

enum class UpdateTrend(internal val english: String) { Better("Better"), Same("About the same"), Worse("Worse") }
enum class UpdateAction(internal val english: String) {
    CutOffLeaves("Cut off leaves"), MovedIt("Moved it"), WateredLess("Watered less"), WateredMore("Watered more"),
    Repotted("Repotted"), CutAwayRoots("Cut away roots"), MoreLight("More light"), LessLight("Less light")
}
enum class CloseOutcome(internal val english: String) {
    GotBetter("Got better"), WentAway("Went away by itself"), DidntHelp("Nothing helped"), Died("It died")
}

/** Pure write rules. The caller supplies the current raw parent from the same collection. */
object ProblemWrites {
    private val empty = JsonArray(emptyList())
    private const val zeroId = "00000000-0000-0000-0000-000000000000"
    private fun clean(text: String?) = text?.let(DotNetText::trim)?.takeIf { it.isNotEmpty() }
    private fun str(text: String?): JsonElement = text?.let(::JsonPrimitive) ?: JsonNull
    private fun strings(values: List<String>) = JsonArray(values.map(::JsonPrimitive))
    private fun JsonObject.string(key: String) = (get(key) as? JsonPrimitive)?.takeIf { it.isString }?.content
    private fun JsonObject.date(key: String) = string(key)?.let(LocalDate::parse)
    private fun JsonObject.present(key: String) = get(key)?.let { it != JsonNull } == true

    private fun open(
        source: RawRecord, context: WriteContext, role: CollectionRole, parentKind: String, writtenKind: String,
    ): JsonObject {
        require(source.key.space == context.space && context.space.owner == RecordOwner.Collection)
        require(source.key.kind == parentKind)
        require(HelperSync.maySend(writtenKind, source.json, context.createdBy.orEmpty(), role)) { "This role cannot change a case." }
        val parent = source.data
        require(!parent.present("deletedAt")) { "A deleted case cannot be changed." }
        if (parentKind == RecordKinds.pestCases.name)
            require((parent.string("status") ?: "Active") in setOf("Active", "Monitoring")) { "The pest case is not open." }
        else require(!parent.present("closedOn")) { "The problem is not open." }
        return parent
    }

    /** The web keeps only the nonzero part of a DateTimeOffset fraction in JSON. */
    private fun stamp(at: Instant, offset: UtcOffset = UtcOffset.ZERO): String {
        val full = RecordStamp.text(at, offset)
        return full.take(19) + full.substring(19, 27).trimEnd('0').trimEnd('.') + full.substring(27)
    }

    private fun newRecord(context: WriteContext, kind: String, fields: JsonObjectBuilder.() -> Unit): RecordWrite.New {
        val whenSaved = stamp(context.now)
        val data = buildJsonObject {
            fields()
            put("id", requireNotNull(guid(context.newId())) { "A new record needs a GUID." })
            put("createdAt", whenSaved); put("updatedAt", whenSaved); put("deletedAt", JsonNull)
        }
        return RecordWrite.New(RawRecord.read(context.space, kind, data.toString()))
    }

    /** Records exactly one plain case log; photos, releases, recipes and plan steps are separate flows. */
    fun log(
        source: RawRecord, context: WriteContext, role: CollectionRole, kind: CaseLogKind, day: LocalDate,
        note: String? = null, what: String? = null, nextDueOn: LocalDate? = null, daysBeforeEating: Int? = null,
    ): RecordWrite.New {
        val parent = open(source, context, role, RecordKinds.pestCases.name, RecordKinds.pestTreatments.name)
        require(day <= context.now.toLocalDateTime(context.zone).date)
        require(nextDueOn == null || nextDueOn >= day)
        require(daysBeforeEating == null || daysBeforeEating in 0..365)
        val used = clean(what)
        require(kind != CaseLogKind.Checked || (used == null && nextDueOn == null && daysBeforeEating == null))
        val interval = (parent["intervalDays"] as? JsonPrimitive)?.intOrNull ?: 4
        val explicitDue = nextDueOn?.takeUnless { day.daysUntil(it) == interval }
        return newRecord(context, RecordKinds.pestTreatments.name) {
            put("caseId", source.key.id); put("planRound", 0); put("plantId", JsonNull); put("kind", kind.name)
            put("occurredOn", day.toString()); put("what", str(used)); put("recipeId", JsonNull)
            put("ingredients", empty); put("method", JsonNull); put("notes", str(clean(note))); put("mentions", JsonNull)
            put("nextDueOn", str(explicitDue?.toString())); put("onTrap", JsonNull); put("newTrap", false)
            put("planStepId", JsonNull); put("isRelease", false); put("skipped", false); put("treatedPlantIds", JsonNull)
            put("daysBeforeEating", daysBeforeEating?.let(::JsonPrimitive) ?: JsonNull)
        }
    }

    private fun arg(text: String? = null, enum: String? = null, enums: List<String>? = null) = buildJsonObject {
        put("text", str(text)); put("enum", str(enum)); put("enums", enums?.let(::strings) ?: JsonNull)
        put("number", JsonNull); put("day", JsonNull)
    }

    private data class Line(val key: String, val english: String, val args: List<JsonObject> = emptyList()) {
        fun json() = buildJsonObject { put("key", key); put("args", JsonArray(args)) }
    }

    private fun timeline(parent: JsonObject, context: WriteContext, day: LocalDate, lines: List<Line>, photos: List<String>): RecordWrite.New {
        val subject = guid(parent.string("subjectId"))
        require(subject != null && subject != zeroId)
        val photoIds = photos.map { requireNotNull(guid(it)) { "A photo id must be a GUID." } }
        val moment = if (context.now.toLocalDateTime(context.zone).date == day) context.now else day.atTime(12, 0).toInstant(context.zone)
        return newRecord(context, RecordKinds.timeline.name) {
            put("createdBy", str(context.createdBy?.let { requireNotNull(guid(it)) { "The person id must be a GUID." } })); put("subjectType", parent.string("subjectType") ?: "Plant"); put("subjectId", subject)
            put("occurredAt", stamp(moment, context.zone.offsetAt(moment))); put("kind", "Change")
            put("text", lines.joinToString("\n") { it.english }); put("lines", JsonArray(lines.map { it.json() }))
            put("event", "Problem"); put("failReason", JsonNull); put("count", JsonNull); put("price", JsonNull)
            put("photoIds", strings(photoIds)); put("relatedType", JsonNull); put("relatedId", JsonNull)
            put("pestCaseId", JsonNull); put("pestTreatmentId", JsonNull); put("comesBackOn", JsonNull)
            put("cameBackDoneOn", JsonNull); put("mentions", JsonNull); put("edits", empty)
        }
    }

    fun addUpdate(
        source: RawRecord, context: WriteContext, role: CollectionRole, day: LocalDate, trend: UpdateTrend? = null,
        did: List<UpdateAction> = emptyList(), note: String? = null, lookAgainOn: LocalDate? = null, photoIds: List<String> = emptyList(),
    ): List<RecordWrite> {
        val parent = open(source, context, role, RecordKinds.problems.name, RecordKinds.problemUpdates.name)
        val actions = did.distinct()
        val words = clean(note)
        require(trend != null || actions.isNotEmpty() || words != null || photoIds.isNotEmpty())
        val start = parent.date("startedOn") ?: LocalDate(1, 1, 1)
        require(day >= start && day <= context.now.toLocalDateTime(context.zone).date)
        require(lookAgainOn == null || lookAgainOn >= day)
        val actionsText = actions.mapIndexed { i, a -> if (i == 0) a.english else a.english.replaceFirstChar { it.lowercaseChar() } }.joinToString(", ")
        val args = listOfNotNull(trend?.let { arg(enum = "ProblemTrend." + it.name) },
            actions.takeIf { it.isNotEmpty() }?.let { list -> arg(enums = list.map { "ProblemAction." + it.name }) })
        val first = when {
            trend != null && actions.isNotEmpty() -> Line("ProblemUpdateTrendActions", trend.english + " · " + actionsText, args)
            trend != null -> Line("ProblemUpdateTrend", trend.english, args)
            actions.isNotEmpty() -> Line("ProblemUpdateActions", actionsText, args)
            else -> Line("ProblemUpdateEmpty", "Update on the problem")
        }
        val lines = listOfNotNull(first, words?.let { Line("TextLine", it, listOf(arg(text = it))) })
        val entry = timeline(parent, context, day, lines, photoIds)
        val update = newRecord(context, RecordKinds.problemUpdates.name) {
            put("problemId", source.key.id); put("occurredOn", day.toString()); put("trend", str(trend?.name))
            put("did", strings(actions.map { it.name })); put("note", str(words)); put("lookAgainOn", str(lookAgainOn?.toString()))
            put("timelineEntryId", entry.record.key.id)
        }
        return listOf(entry, update)
    }

    fun close(source: RawRecord, context: WriteContext, role: CollectionRole, day: LocalDate, outcome: CloseOutcome): List<RecordWrite> {
        val parent = open(source, context, role, RecordKinds.problems.name, RecordKinds.problems.name)
        val start = parent.date("startedOn") ?: LocalDate(1, 1, 1)
        require(day >= start && day <= context.now.toLocalDateTime(context.zone).date)
        require((parent["signs"] as? JsonArray)?.isNotEmpty() == true)
        require(parent.date("lookAgainOn")?.let { it >= start } != false)
        val previous = timestamp(parent.string("updatedAt"), context.zone) ?: Instant.parse("0001-01-01T00:00:00Z")
        val updated = stamp(SyncRules.nextUpdatedAt(previous, context.now))
        val line = Line("ProblemClosed", "Problem over: " + outcome.english.replaceFirstChar { it.lowercaseChar() },
            listOf(arg(enum = "ProblemOutcome." + outcome.name)))
        val entry = timeline(parent, context, day, listOf(line), emptyList())
        fun change(field: String, value: String) = JsonEdit.Set(listOf(JsonStep.Field(field)), JsonPrimitive(value))
        return listOf(entry, RecordWrite.Edit(source.key, listOf(change("closedOn", day.toString()), change("outcome", outcome.name),
            change("closedTimelineEntryId", entry.record.key.id), change("updatedAt", updated))))
    }
}
