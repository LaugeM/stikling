package app.stikling.core.today

import app.stikling.core.model.DotNetEnum
import app.stikling.core.care.SubjectType
import app.stikling.core.model.PestCaseStatus
import app.stikling.core.sync.nextUpdatedPast
import app.stikling.core.model.DotNetText
import app.stikling.core.model.ProblemSign
import app.stikling.core.storage.*
import app.stikling.core.sync.CollectionRole
import app.stikling.core.sync.HelperSync
import app.stikling.core.sync.RecordKinds
import app.stikling.core.sync.RecordStamp
import app.stikling.core.sync.guid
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
    internal val empty = JsonArray(emptyList())
    internal const val zeroId = "00000000-0000-0000-0000-000000000000"
    internal fun clean(text: String?) = text?.let(DotNetText::trim)?.takeIf { it.isNotEmpty() }
    internal fun str(text: String?): JsonElement = text?.let(::JsonPrimitive) ?: JsonNull
    internal fun strings(values: List<String>) = JsonArray(values.map(::JsonPrimitive))
    // Read as the pages read them, so what is checked and what is written is what they show
    internal fun JsonObject.string(key: String) = (webField(key) as? JsonPrimitive)?.takeIf { it.isString }?.content
    internal fun JsonObject.date(key: String) = string(key)?.let(LocalDate::parse)
    internal fun JsonObject.present(key: String) = webField(key)?.let { it != JsonNull } == true

    private fun open(
        source: RawRecord, context: WriteContext, role: CollectionRole, parentKind: String, writtenKind: String,
    ): JsonObject {
        require(source.key.space == context.space && context.space.owner == RecordOwner.Collection)
        require(source.key.kind == parentKind)
        require(HelperSync.maySend(writtenKind, source.json, context.createdBy.orEmpty(), role)) { "This role cannot change a case." }
        val parent = source.data
        require(!parent.present("deletedAt")) { "A deleted case cannot be changed." }
        if (parentKind == RecordKinds.pestCases.name)
            require(CaseWrites.status(parent) != PestCaseStatus.Resolved) { "The pest case is not open." }
        else require(!parent.present("closedOn")) { "The problem is not open." }
        return parent
    }

    /** The web keeps only the nonzero part of a DateTimeOffset fraction in JSON. */
    internal fun stamp(at: Instant, offset: UtcOffset = UtcOffset.ZERO): String {
        val full = RecordStamp.text(at, offset)
        return full.take(19) + full.substring(19, 27).trimEnd('0').trimEnd('.') + full.substring(27)
    }

    internal fun newRecord(context: WriteContext, kind: String, fields: JsonObjectBuilder.() -> Unit): RecordWrite.New {
        val whenSaved = stamp(context.now)
        val data = buildJsonObject {
            fields()
            put("id", requireNotNull(guid(context.newId())) { "A new record needs a GUID." })
            put("createdAt", whenSaved); put("updatedAt", whenSaved); put("deletedAt", JsonNull)
        }
        return RecordWrite.New(RawRecord.read(context.space, kind, data.toString()))
    }

    /**
     * Records one treatment or check on a case, without photos. A [recipe] fills in what was used as it is today, and a
     * [step] of the plan the case follows marks that step done in [round]. With [ticking] the treatment starts with an
     * empty list of plants, so the plants can be ticked off one by one on its checklist.
     */
    fun log(
        source: RawRecord, context: WriteContext, role: CollectionRole, kind: CaseLogKind, day: LocalDate,
        note: String? = null, what: String? = null, nextDueOn: LocalDate? = null, daysBeforeEating: Int? = null,
        recipe: RawRecord? = null, release: Boolean = false, step: String? = null, round: Int = 0,
        picked: List<JsonObject> = emptyList(), ticking: Boolean = false,
    ): RecordWrite.New {
        val parent = open(source, context, role, RecordKinds.pestCases.name, RecordKinds.pestTreatments.name)
        require(day <= context.now.toLocalDateTime(context.zone).date)
        require(nextDueOn == null || nextDueOn >= day)
        require(daysBeforeEating == null || daysBeforeEating in 0..365)
        require(recipe == null || recipe.key.space == context.space && recipe.key.kind == RecordKinds.treatmentRecipes.name)
        val saved = recipe?.data
        require(saved == null || !saved.present("deletedAt")) { "A deleted recipe cannot be used." }
        val used = if (saved != null) clean(saved.string("name")) else clean(what)
        require(kind != CaseLogKind.Checked || (used == null && nextDueOn == null && daysBeforeEating == null))
        require(kind != CaseLogKind.Checked || (recipe == null && !release && step == null))
        require(!release || (recipe == null && used != null))
        require(!ticking || kind != CaseLogKind.Checked)
        if (step != null) {
            require(CaseWrites.planRunning(parent)) { "The case is not following a plan." }
            require(CaseWrites.steps(parent).any { it.string("id").equals(step, ignoreCase = true) })
        }
        val interval = (parent.webField("intervalDays") as? JsonPrimitive)?.intOrNull ?: 4
        val explicitDue = nextDueOn?.takeUnless { step != null || day.daysUntil(it) == interval }
        val words = clean(note)
        return newRecord(context, RecordKinds.pestTreatments.name) {
            put("caseId", source.key.id); put("planRound", if (step != null) round else 0); put("plantId", JsonNull)
            put("kind", kind.name); put("occurredOn", day.toString()); put("what", str(used))
            put("recipeId", str(recipe?.key?.id)); put("ingredients", saved?.webField("ingredients") as? JsonArray ?: empty)
            put("method", str(clean(saved?.string("method")))); put("notes", str(words))
            put("mentions", Mentions.wire(words, picked))
            put("nextDueOn", str(explicitDue?.toString())); put("onTrap", JsonNull); put("newTrap", false)
            put("planStepId", str(step?.lowercase())); put("isRelease", release); put("skipped", false)
            put("treatedPlantIds", if (ticking) empty else JsonNull)
            put("daysBeforeEating", daysBeforeEating?.let(::JsonPrimitive) ?: JsonNull)
        }
    }

    internal fun arg(text: String? = null, enum: String? = null, enums: List<String>? = null) = buildJsonObject {
        put("text", str(text)); put("enum", str(enum)); put("enums", enums?.let(::strings) ?: JsonNull)
        put("number", JsonNull); put("day", JsonNull)
    }

    internal data class Line(val key: String, val english: String, val args: List<JsonObject> = emptyList()) {
        fun json() = buildJsonObject { put("key", key); put("args", JsonArray(args)) }
    }

    /** Missing on old plant entries; otherwise read the same name or number as the web. */
    internal fun historySubjectType(fields: JsonObject): SubjectType? {
        val token = fields.webField("subjectType") ?: return SubjectType.Plant
        return (token as? JsonPrimitive)?.let { DotNetEnum.parse(it.content, SubjectType.entries, ignoreCase = true) }
    }

    internal fun timeline(parent: JsonObject, context: WriteContext, day: LocalDate, lines: List<Line>, photos: List<String>): RecordWrite.New {
        val subjectType = requireNotNull(historySubjectType(parent)).name
        val subject = guid(parent.string("subjectId"))
        require(subject != null && subject != zeroId)
        val photoIds = photos.map { requireNotNull(guid(it)) { "A photo id must be a GUID." } }
        val moment = if (context.now.toLocalDateTime(context.zone).date == day) context.now else day.atTime(12, 0).toInstant(context.zone, TransitionHandler.USE_OFFSET_BEFORE)
        return newRecord(context, RecordKinds.timeline.name) {
            put("createdBy", str(context.createdBy?.let { requireNotNull(guid(it)) { "The person id must be a GUID." } })); put("subjectType", subjectType); put("subjectId", subject)
            put("occurredAt", stamp(moment, context.zone.offsetAt(moment))); put("kind", "Change")
            put("text", lines.joinToString("\n") { it.english }); put("lines", JsonArray(lines.map { it.json() }))
            put("event", "Problem"); put("failReason", JsonNull); put("count", JsonNull); put("price", JsonNull)
            put("photoIds", strings(photoIds)); put("relatedType", JsonNull); put("relatedId", JsonNull)
            put("pestCaseId", JsonNull); put("pestTreatmentId", JsonNull); put("comesBackOn", JsonNull)
            put("cameBackDoneOn", JsonNull); put("mentions", JsonNull); put("edits", empty)
        }
    }

    private fun withNote(first: Line, words: String?) = listOfNotNull(first, words?.let { Line("TextLine", it, listOf(arg(text = it))) })

    internal fun openedLines(signs: List<ProblemSign>, words: String?): List<Line> {
        // "Yellow leaves, brown tips": the first as it stands, the rest in lower case
        val listed = signs.mapIndexed { i, sign -> signEnglish(sign).let { if (i == 0) it else it.replaceFirstChar(Char::lowercaseChar) } }
            .joinToString(", ")
        return withNote(Line("ProblemOpened", "Something's wrong: " + listed.replaceFirstChar(Char::lowercaseChar),
            listOf(arg(enums = signs.map { "ProblemSign." + it.name }))), words)
    }

    internal fun updateLines(trend: UpdateTrend?, actions: List<UpdateAction>, words: String?): List<Line> {
        val actionsText = actions.mapIndexed { i, a -> if (i == 0) a.english else a.english.replaceFirstChar { it.lowercaseChar() } }.joinToString(", ")
        val args = listOfNotNull(trend?.let { arg(enum = "ProblemTrend." + it.name) },
            actions.takeIf { it.isNotEmpty() }?.let { list -> arg(enums = list.map { "ProblemAction." + it.name }) })
        return withNote(when {
            trend != null && actions.isNotEmpty() -> Line("ProblemUpdateTrendActions", trend.english + " · " + actionsText, args)
            trend != null -> Line("ProblemUpdateTrend", trend.english, args)
            actions.isNotEmpty() -> Line("ProblemUpdateActions", actionsText, args)
            else -> Line("ProblemUpdateEmpty", "Update on the problem")
        }, words)
    }

    internal fun closedLines(outcome: CloseOutcome) = listOf(
        Line("ProblemClosed", "Problem over: " + outcome.english.replaceFirstChar { it.lowercaseChar() },
            listOf(arg(enum = "ProblemOutcome." + outcome.name))),
    )

    /** A new problem on a plant, with its first line on the plant's history. */
    fun open(
        plant: RawRecord, context: WriteContext, role: CollectionRole, day: LocalDate, signs: List<ProblemSign>,
        note: String? = null, lookAgainOn: LocalDate? = null, photoIds: List<String> = emptyList(),
    ): List<RecordWrite> {
        require(plant.key.space == context.space && context.space.owner == RecordOwner.Collection)
        require(plant.key.kind == RecordKinds.plants.name)
        require(!plant.data.present("deletedAt")) { "A deleted plant cannot have a problem." }
        require(role == CollectionRole.Editor) { "This role cannot open a problem." }
        val seen = signs.distinct()
        require(seen.isNotEmpty())
        require(day <= context.now.toLocalDateTime(context.zone).date)
        require(lookAgainOn == null || lookAgainOn >= day)
        val words = clean(note)
        val lines = openedLines(seen, words)
        val subject = buildJsonObject { put("subjectId", plant.key.id); put("subjectType", "Plant") }
        val entry = timeline(subject, context, day, lines, photoIds)
        val problem = newRecord(context, RecordKinds.problems.name) {
            put("subjectType", "Plant"); put("subjectId", plant.key.id); put("startedOn", day.toString())
            put("signs", strings(seen.map { it.name })); put("note", str(words))
            put("lookAgainOn", str(lookAgainOn?.toString())); put("closedOn", JsonNull); put("outcome", JsonNull)
            put("timelineEntryId", entry.record.key.id); put("closedTimelineEntryId", JsonNull)
            put("reopenedOn", JsonNull); put("reopenedAt", JsonNull)
        }
        return listOf(entry, problem)
    }

    /** A problem that was over is open again from today. */
    fun reopen(source: RawRecord, context: WriteContext, role: CollectionRole): List<RecordWrite> {
        require(source.key.space == context.space && context.space.owner == RecordOwner.Collection)
        require(source.key.kind == RecordKinds.problems.name)
        require(role == CollectionRole.Editor) { "This role cannot open a problem." }
        val parent = source.data
        require(!parent.present("deletedAt") && parent.present("closedOn")) { "The problem is not over." }
        val today = context.now.toLocalDateTime(context.zone).date
        val entry = timeline(parent, context, today, listOf(Line("ProblemReopened", "The problem came back")), emptyList())
        fun change(field: String, value: JsonElement) = parent.setEdits(field, value)
        return listOf(entry, RecordWrite.Edit(source.key, listOf(
            change("closedOn", JsonNull), change("outcome", JsonNull), change("closedTimelineEntryId", JsonNull),
            change("reopenedOn", JsonPrimitive(today.toString())), change("reopenedAt", JsonPrimitive(stamp(context.now))),
            change("lookAgainOn", JsonNull), change("updatedAt", JsonPrimitive(CaseWrites.touched(parent, context))),
        ).flatten()))
    }

    private fun signEnglish(sign: ProblemSign) = when (sign) {
        ProblemSign.YellowLeaves -> "Yellow leaves"
        ProblemSign.BrownTips -> "Brown or crispy tips"
        ProblemSign.Drooping -> "Drooping"
        ProblemSign.Spots -> "Spots on leaves"
        ProblemSign.LeafDrop -> "Dropping leaves"
        ProblemSign.RootRot -> "Root rot"
        ProblemSign.MushyStem -> "Mushy stem"
        ProblemSign.Sunburn -> "Sunburn"
        ProblemSign.Leggy -> "Leggy or pale"
        ProblemSign.Edema -> "Bumps under the leaves"
        ProblemSign.PaleLeaves -> "Pale leaves"
        ProblemSign.PaleNewGrowth -> "New growth small and pale"
        ProblemSign.LostVariegation -> "Lost its variegation"
        ProblemSign.Speckled -> "Tiny speckles"
        ProblemSign.Sticky -> "Sticky leaves"
        ProblemSign.Curled -> "Curled or twisted"
        ProblemSign.Other -> "Something else"
    }

    fun addUpdate(
        source: RawRecord, context: WriteContext, role: CollectionRole, day: LocalDate, trend: UpdateTrend? = null,
        did: List<UpdateAction> = emptyList(), note: String? = null, lookAgainOn: LocalDate? = null, photoIds: List<String> = emptyList(),
    ): List<RecordWrite> {
        val parent = open(source, context, role, RecordKinds.problems.name, RecordKinds.problemUpdates.name)
        val form = UpdateForm(day, trend?.name, did.map { it.name }, note, lookAgainOn)
        return ProblemUpdateWrites.newUpdate(source.key.id, parent, context, form, photoIds)
    }

    fun close(source: RawRecord, context: WriteContext, role: CollectionRole, day: LocalDate, outcome: CloseOutcome): List<RecordWrite> {
        val parent = open(source, context, role, RecordKinds.problems.name, RecordKinds.problems.name)
        val start = parent.date("startedOn") ?: LocalDate(1, 1, 1)
        require(day >= start && day <= context.now.toLocalDateTime(context.zone).date)
        require((parent.webField("signs") as? JsonArray)?.isNotEmpty() == true)
        require(parent.date("lookAgainOn")?.let { it >= start } != false)
        val updated = stamp(nextUpdatedPast(parent, context.now, context.zone))
        val entry = timeline(parent, context, day, closedLines(outcome), emptyList())
        fun change(field: String, value: String) = parent.setEdits(field, JsonPrimitive(value))
        return listOf(entry, RecordWrite.Edit(source.key, listOf(change("closedOn", day.toString()), change("outcome", outcome.name),
            change("closedTimelineEntryId", entry.record.key.id), change("updatedAt", updated)).flatten()))
    }
}
