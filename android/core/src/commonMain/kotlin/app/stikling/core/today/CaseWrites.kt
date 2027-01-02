package app.stikling.core.today

import app.stikling.core.edits.AskFirst
import app.stikling.core.edits.EditAnswers
import app.stikling.core.edits.EditChoice
import app.stikling.core.edits.EditQuestion
import app.stikling.core.edits.EditShape
import app.stikling.core.edits.EditUnit
import app.stikling.core.edits.FormEdits
import app.stikling.core.feeds.storedObjectList
import app.stikling.core.model.DotNetEnum
import app.stikling.core.sync.nextUpdatedPast
import app.stikling.core.storage.webField
import app.stikling.core.storage.isWebField
import app.stikling.core.model.Pest
import app.stikling.core.model.PestCase
import app.stikling.core.model.Plant
import app.stikling.core.model.PestCaseStatus
import app.stikling.core.model.PestScope
import app.stikling.core.model.PestTreatment
import app.stikling.core.model.RecordReader
import app.stikling.core.plantform.PlantFormSave
import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.RecordOwner
import app.stikling.core.storage.setEdits
import app.stikling.core.sync.CollectionRole
import app.stikling.core.sync.RecordKinds
import app.stikling.core.sync.guid
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.atTime
import kotlinx.datetime.TransitionHandler
import kotlinx.datetime.toInstant
import kotlinx.datetime.toLocalDateTime
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** What the form for a pest case holds. */
@Serializable
data class CaseForm(
    val pest: Pest,
    val startedOn: LocalDate,
    val status: PestCaseStatus,
    val resolvedOn: LocalDate?,
    val scope: PestScope,
    val placeId: String?,
    val plantIds: List<String>,
    val foundOnPlantIds: List<String>,
    val intervalDays: Int,
    val notes: String?,
)

/** Why a case can't be saved, in the order the web lists them. */
enum class CaseFormError {
    StartInFuture, IntervalTooShort, PickRoom, PickPlant, ResolvedInFuture, ResolvedBeforeStart
}

/** The days between treatments a pest usually needs, as `PestTraits.UsualIntervalDays`. */
fun usualIntervalDays(pest: Pest) = when (pest) {
    Pest.SpiderMites -> 4
    Pest.Thrips, Pest.Aphids, Pest.Whitefly -> 5
    Pest.FungusGnats, Pest.Mealybugs, Pest.Scale, Pest.Other -> 7
}

/** The pests that are caught on a sticky trap, so their cases get a place to count it. */
fun caughtOnTrap(pest: Pest) = pest == Pest.Thrips || pest == Pest.FungusGnats || pest == Pest.Whitefly

/**
 * The writes of the pest case pages, matching PestCaseDetail, PestCaseEdit, PestFoundService and PestPhotoService
 * in Core. Only an editor writes, since a helper sees these pages without their buttons.
 */
object CaseWrites {
    fun errors(form: CaseForm, today: LocalDate): List<CaseFormError> = buildList {
        if (form.startedOn > today) add(CaseFormError.StartInFuture)
        if (form.intervalDays < 1) add(CaseFormError.IntervalTooShort)
        if (form.scope == PestScope.Room && form.placeId == null) add(CaseFormError.PickRoom)
        if (form.scope == PestScope.PickedPlants && form.plantIds.isEmpty()) add(CaseFormError.PickPlant)
        form.resolvedOn?.let {
            if (it > today) add(CaseFormError.ResolvedInFuture)
            else if (it < form.startedOn) add(CaseFormError.ResolvedBeforeStart)
        }
    }

    private val covered = listOf("scope", "placeId", "plantIds")
    private val edits = FormEdits(CaseForm.serializer(), listOf("status", "resolvedOn"), covered)

    /** The form as it is filled in from a stored case. */
    fun form(case: JsonObject, zone: TimeZone): CaseForm {
        val read = requireNotNull(RecordReader(zone).decode<PestCase>(case)) { "A deleted case has no form." }
        return CaseForm(
            read.pest, read.startedOn, read.status,
            case.string("resolvedOn")?.takeIf { read.status == PestCaseStatus.Resolved }?.let(LocalDate::parse),
            read.scope, read.placeId.takeIf { read.scope == PestScope.Room },
            if (read.scope == PestScope.PickedPlants) read.plantIds else emptyList(), read.foundOnPlantIds, read.intervalDays,
            case.string("notes"),
        )
    }

    /**
     * What to save when the case may have been changed somewhere else since the form read [opened]. [newer] is how it is
     * stored now. Throws AskFirst when the person has to choose first. See [FormEdits].
     *
     * The pest is only seen on plants the case covers. So a plant that one side marked since the form opened, and the other
     * side doesn't cover, is named in the question, since the mark and its line in the history go away with that choice.
     */
    fun merge(opened: CaseForm, mine: CaseForm, newer: CaseForm, answers: EditAnswers, today: LocalDate): CaseForm {
        if (newer == opened) return mine
        // The order of the picked plants means nothing, so another order isn't a change
        fun CaseForm.like(other: CaseForm) = if (plantIds.toSet() == other.plantIds.toSet()) copy(plantIds = other.plantIds) else this
        fun CaseForm.covers(plant: String) = scope != PestScope.PickedPlants || plantIds.any { it.equals(plant, ignoreCase = true) }
        fun CaseForm.seen() = foundOnPlantIds.filter(::covers).map { it.lowercase() }
        val marked = (mine.seen() + newer.seen()).distinct() - opened.foundOnPlantIds.map { it.lowercase() }.toSet()
        val loses = mapOf(EditChoice.Mine to marked.filterNot(mine::covers), EditChoice.Newer to marked.filterNot(newer::covers))
        return edits.merge(opened, mine.like(newer).like(opened), newer.like(opened), answers, mapOf(EditUnit(covered).name to loses)) {
            errors(it, today)
        }
    }

    /** A step of the plan that was left out today. */
    fun skip(case: RawRecord, context: WriteContext, role: CollectionRole, step: String, round: Int): RecordWrite {
        val parent = case(case, context, role)
        require(planRunning(parent)) { "The case is not following a plan." }
        require(steps(parent).any { it.string("id").equals(step, ignoreCase = true) })
        return treatment(context, case.key.id, "Treated", today(context), round, onTrap = null, newTrap = false,
            notes = null, step = step, skipped = true)
    }

    fun trapCount(
        case: RawRecord, context: WriteContext, role: CollectionRole, day: LocalDate, onTrap: Int?, newTrap: Boolean,
        note: String? = null,
    ): RecordWrite {
        case(case, context, role)
        require(day <= today(context))
        require(onTrap != null || newTrap)
        require(onTrap == null || onTrap >= 0)
        return treatment(context, case.key.id, "TrapCount", day, 0, onTrap, newTrap, ProblemWrites.clean(note))
    }

    /** The case starts on a plan, which it keeps a copy of. Each step gets an id of its own. */
    fun followPlan(
        case: RawRecord, context: WriteContext, role: CollectionRole, plan: RawRecord, on: LocalDate,
    ): RecordWrite {
        val parent = case(case, context, role)
        require(status(parent) == PestCaseStatus.Active && !planRunning(parent))
        require(on <= today(context) && on >= requireNotNull(parent.day("startedOn")))
        return edit(case, context, planFields(plan, context, on))
    }

    /** Identifies the run the Stop button displayed. Even restarting the same template today
     * creates fresh step ids. Unrelated edits do not invalidate confirmation. */
    fun planToStop(case: JsonObject): String? {
        if (case.present("deletedAt") || !planRunning(case)) return null
        val step = guid(steps(case).firstOrNull()?.string("id"))
        // A legacy run without an identifiable step gets the stricter record timestamp instead.
        val started = case.string("planStartedOn").orEmpty()
        return listOf(guid(case.string("planId")).orEmpty(), started, step ?: case.string("updatedAt").orEmpty()).joinToString("|")
    }

    fun stopShownPlan(case: RawRecord, context: WriteContext, role: CollectionRole, shown: String): List<RecordWrite> {
        if (planToStop(case(case, context, role)) != shown) return emptyList()
        return listOf(stopPlan(case, context, role))
    }

    fun stopPlan(case: RawRecord, context: WriteContext, role: CollectionRole): RecordWrite {
        require(planRunning(case(case, context, role))) { "The case is not following a plan." }
        return edit(case, context, listOf("planStoppedOn" to day(today(context))))
    }

    fun resolve(case: RawRecord, context: WriteContext, role: CollectionRole): RecordWrite {
        require(status(case(case, context, role)) != PestCaseStatus.Resolved) { "The case is already resolved." }
        return edit(case, context, listOf("status" to JsonPrimitive("Resolved"), "resolvedOn" to day(today(context))))
    }

    /** The Today button changes the current case only after its finished plan was checked again. */
    fun startWatching(case: RawRecord, context: WriteContext, role: CollectionRole, treatments: List<RawRecord>): RecordWrite {
        val parent = case(case, context, role)
        require(status(parent) == PestCaseStatus.Active)
        return edit(case, context, listOf("status" to JsonPrimitive("Monitoring")) +
            statusChanged(read(parent, context), PestCaseStatus.Active, PestCaseStatus.Monitoring, context, treatments))
    }

    /** A case being watched goes back to treating. */
    fun treatAgain(
        case: RawRecord, context: WriteContext, role: CollectionRole, treatments: List<RawRecord>,
    ): RecordWrite {
        val parent = case(case, context, role)
        require(status(parent) == PestCaseStatus.Monitoring) { "The case is not being watched." }
        val read = read(parent, context)
        return edit(case, context, listOf("status" to JsonPrimitive("Active")) +
            statusChanged(read, PestCaseStatus.Monitoring, PestCaseStatus.Active, context, treatments))
    }

    /**
     * Marks the pest as seen on [add] and takes the mark off [remove]. A plant marked joins a case on picked plants,
     * and a case being watched goes back to treating, also with [resume] alone. [lines] are the history entries of
     * the case. Null writes nothing.
     */
    fun seen(
        case: RawRecord, context: WriteContext, role: CollectionRole, add: List<String>, remove: List<String>,
        lines: List<RawRecord>, treatments: List<RawRecord>, resume: Boolean = false,
    ): List<RecordWrite> {
        val parent = case(case, context, role)
        val read = read(parent, context)
        val pest = read.pest
        val found = parent.strings("foundOnPlantIds").map { it.lowercase() }
        val picked = parent.strings("plantIds").map { it.lowercase() }
        val added = add.map { it.lowercase() }.distinct().filterNot { it in found }
        val removed = remove.map { it.lowercase() }.distinct().filter { it in found }

        val writes = mutableListOf<RecordWrite>()
        for (plant in added) writes += foundLine(context, case.key.id, pest, plant, today(context))
        for (plant in removed) writes += takeOffLines(case.key.id, plant, lines, context)

        val fields = mutableListOf<Pair<String, JsonElement>>()
        val newFound = found.filterNot { it in removed } + added
        if (newFound != found) fields += "foundOnPlantIds" to ids(newFound)
        if (read.scope == PestScope.PickedPlants && added.any { it !in picked }) fields += "plantIds" to ids(picked + added.filterNot { it in picked })
        if ((added.isNotEmpty() || resume) && read.status == PestCaseStatus.Monitoring) {
            fields += "status" to JsonPrimitive("Active")
            fields += statusChanged(read, PestCaseStatus.Monitoring, PestCaseStatus.Active, context, treatments)
        }
        if (fields.isNotEmpty()) writes += edit(case, context, fields)
        return writes
    }

    /** The plant was looked over on [day] and nothing was found. The check belongs to the plant and not to a case. */
    fun checkPlant(plant: RawRecord, context: WriteContext, role: CollectionRole, day: LocalDate, note: String?): RecordWrite.New {
        requireCheckablePlant(plant, context, role)
        require(day <= today(context))
        return PlantFormSave.plantCheck(plant.key.id, day, context, ProblemWrites.clean(note))
    }

    /**
     * The same form saved again after its check was already stored: only what was changed since is written. A check that
     * somebody corrected or deleted since is asked about first.
     */
    fun correctCheck(
        check: RawRecord, plant: RawRecord, context: WriteContext, role: CollectionRole, day: LocalDate, note: String?,
        answers: EditAnswers = EditAnswers(),
    ): List<RecordWrite> {
        requireCheckablePlant(plant, context, role)
        require(check.key.space == context.space && check.key.kind == RecordKinds.pestTreatments.name)
        require(day <= today(context))
        val text = ProblemWrites.clean(note)
        if (check.data.present("deletedAt")) {
            if (!answers.bringBack) throw AskFirst(EditQuestion.Deleted)
            // Sync can have stripped it down to its dates, so all of it is written
            val whole = PlantFormSave.plantCheck(plant.key.id, day, context.copy(newId = { check.key.id }), text).record.data
            return listOf(edit(check, context, whole.filterKeys { it !in listOf("id", "createdAt", "updatedAt") }.toList()))
        }
        require(RecordReader(context.zone).decode<PestTreatment>(check.data)?.isCheckOf(plant.key.id) == true) { "Another record has this id." }
        val mine = buildJsonObject { put("occurredOn", day.toString()); put("notes", ProblemWrites.str(text)) }
        val stored = JsonObject(mine.keys.associateWith { check.data.webField(it) ?: JsonNull })
        if (stored == mine) return emptyList()
        // Nobody knows what the form saved the first time once it was corrected, so every difference is asked about
        val untouched = check.data.string("updatedAt") == check.data.string("createdAt")
        val opened = if (untouched) stored else JsonObject(mine.keys.associateWith { JsonPrimitive("\u0000") })
        val values = EditShape().merge(opened, mine, stored, answers)
        return if (values == stored) emptyList() else listOf(edit(check, context, values.toList()))
    }

    /** Both answers on Check for pests apply only while the plant is still in the collection. */
    fun requireCheckablePlant(plant: RawRecord, context: WriteContext, role: CollectionRole) {
        require(plant.key.space == context.space && context.space.owner == RecordOwner.Collection)
        require(plant.key.kind == RecordKinds.plants.name && role == CollectionRole.Editor)
        require(RecordReader(context.zone).decode<Plant>(plant.data)?.inCollection == true) { "The plant has left." }
    }

    /** Deletes a treatment, check or trap count. A history line with photos stays as a plain photo entry. */
    fun removeTreatment(
        treatment: RawRecord, context: WriteContext, role: CollectionRole, lines: List<RawRecord>,
    ): List<RecordWrite> {
        require(treatment.key.space == context.space && context.space.owner == RecordOwner.Collection)
        require(treatment.key.kind == RecordKinds.pestTreatments.name)
        require(role == CollectionRole.Editor) { "This role cannot change a case." }
        require(!treatment.data.present("deletedAt")) { "It is already removed." }
        return listOf(delete(treatment, context)) + lines.filter {
            !it.data.present("deletedAt") && it.data.string("pestTreatmentId").equals(treatment.key.id, ignoreCase = true)
        }.map { line ->
            if (line.data.strings("photoIds").isEmpty()) delete(line, context)
            else plainPhoto(line, context, "kind", "event", "text", "lines", "pestCaseId", "pestTreatmentId")
        }
    }

    /**
     * Deletes a case and its treatments. The photos stay on the plants, and so do the lines for where the pest was
     * found.
     */
    fun deleteCase(
        case: RawRecord, context: WriteContext, role: CollectionRole, treatments: List<RawRecord>,
        lines: List<RawRecord>,
    ): List<RecordWrite> {
        case(case, context, role)
        return treatments.filter {
            !it.data.present("deletedAt") && it.data.string("caseId").equals(case.key.id, ignoreCase = true)
        }.flatMap { removeTreatment(it, context, role, lines) } + delete(case, context)
    }

    /**
     * A new case from the form, with the plan picked on it and a history line for each plant the pest was seen on. The
     * photos with [photoIds] are of [photoPlant], which counts as a plant it was seen on, and they go on its line.
     */
    fun openCase(
        context: WriteContext, role: CollectionRole, form: CaseForm, knownPlants: Set<String>, plan: RawRecord? = null,
        photoPlant: String? = null, photoIds: List<String> = emptyList(),
    ): List<RecordWrite> {
        require(role == CollectionRole.Editor) { "This role cannot open a case." }
        require(context.space.owner == RecordOwner.Collection)
        require(errors(form, today(context)).isEmpty())
        require(form.status == PestCaseStatus.Active && form.resolvedOn == null)
        val id = requireNotNull(guid(context.newId())) { "A new record needs a GUID." }
        val shown = photoPlant?.lowercase()
        val wanted = wanted(form.copy(foundOnPlantIds = form.foundOnPlantIds + listOfNotNull(shown)), knownPlants, emptyList())
        require(photoIds.isEmpty() || shown in wanted) { "The photos are of a plant the case doesn't cover." }
        val plans = plan?.let { planFields(it, context, form.startedOn) }?.toMap()
        val record = ProblemWrites.newRecord(context.copy(newId = { id }), RecordKinds.pestCases.name) {
            put("pest", form.pest.name); put("startedOn", form.startedOn.toString()); put("status", form.status.name)
            put("resolvedOn", JsonNull); put("treatingAgainOn", JsonNull); put("scope", form.scope.name)
            put("placeId", ProblemWrites.str(form.placeId?.takeIf { form.scope == PestScope.Room }))
            put("plantIds", ids(if (form.scope == PestScope.PickedPlants) form.plantIds else emptyList()))
            put("foundOnPlantIds", ids(wanted)); put("intervalDays", form.intervalDays)
            put("notes", ProblemWrites.str(form.notes?.takeIf { it.isNotEmpty() }))
            for (name in listOf("planId", "planName")) put(name, plans?.get(name) ?: JsonNull)
            put("planSteps", plans?.get("planSteps") ?: ProblemWrites.empty)
            for (name in listOf("planRepeatAfterDays", "planStartedOn", "planStoppedOn")) put(name, plans?.get(name) ?: JsonNull)
        }
        return listOf<RecordWrite>(record) +
            wanted.map { foundLine(context, id, form.pest, it, form.startedOn, if (it == shown) photoIds else emptyList()) }
    }

    /**
     * Saves the form over a case. Only the fields that differ from what is stored are written, and the history lines
     * follow the plants that were added to or taken off the ones the pest was seen on.
     */
    fun editCase(
        case: RawRecord, context: WriteContext, role: CollectionRole, form: CaseForm, knownPlants: Set<String>,
        lines: List<RawRecord>, treatments: List<RawRecord>,
    ): List<RecordWrite> {
        val parent = case(case, context, role)
        require(errors(form, today(context)).isEmpty())
        val read = read(parent, context)
        val before = parent.strings("foundOnPlantIds").map { it.lowercase() }
        val wanted = wanted(form, knownPlants, before)
        val values = listOf<Pair<String, JsonElement>>(
            "pest" to JsonPrimitive(form.pest.name),
            "startedOn" to JsonPrimitive(form.startedOn.toString()),
            "status" to JsonPrimitive(form.status.name),
            "resolvedOn" to ProblemWrites.str(form.resolvedOn?.toString()),
            "scope" to JsonPrimitive(form.scope.name),
            "placeId" to ProblemWrites.str(form.placeId?.takeIf { form.scope == PestScope.Room }),
            "plantIds" to ids(if (form.scope == PestScope.PickedPlants) form.plantIds else emptyList()),
            "foundOnPlantIds" to ids(wanted),
            "intervalDays" to JsonPrimitive(form.intervalDays),
            "notes" to ProblemWrites.str(form.notes?.takeIf { it.isNotEmpty() }),
        )
        // A field that was never written is the same as one that holds nothing
        val changed = values.filter { (name, value) -> (parent.webField(name) ?: missing(value)) != value } +
            statusChanged(read, read.status, form.status, context, treatments)
        val writes = mutableListOf<RecordWrite>()
        if (changed.isNotEmpty()) writes += edit(case, context, changed)
        for (plant in wanted.filterNot { it in before })
            writes += foundLine(context, case.key.id, form.pest, plant, today(context))
        for (plant in before.filterNot { it in wanted }.distinct()) writes += takeOffLines(case.key.id, plant, lines, context)
        return writes
    }

    private fun missing(value: JsonElement): JsonElement =
        if (value is JsonArray && value.isEmpty()) value else JsonNull

    private fun wanted(form: CaseForm, known: Set<String>, before: List<String>) = form.foundOnPlantIds
        .map { it.lowercase() }
        .filter { form.scope != PestScope.PickedPlants || form.plantIds.any { picked -> picked.equals(it, ignoreCase = true) } }
        .filter { it in known || it in before }
        .distinct()

    private fun planFields(plan: RawRecord, context: WriteContext, on: LocalDate): List<Pair<String, JsonElement>> {
        require(plan.key.space == context.space && plan.key.kind == RecordKinds.treatmentPlans.name)
        val data = plan.data
        require(!data.present("deletedAt")) { "A deleted plan cannot be followed." }
        // As in the plan catalogue, skip only genuine nulls. A malformed non-null
        // template row must prevent plan start instead of being silently dropped.
        val steps = JsonArray(data.storedObjectList("steps").map { step ->
            // The plan step is a template. A copy on a case always gets a fresh id, also
            // when older devices left both "id" and "Id" in the template.
            JsonObject(step.filterKeys { !it.isWebField("id") } +
                ("id" to JsonPrimitive(requireNotNull(guid(context.newId())))))
        })
        val repeat = data.number("repeatAfterDays")?.takeIf { it >= 1 }
        return listOf(
            "planId" to JsonPrimitive(plan.key.id),
            "planName" to ProblemWrites.str(data.string("name")?.trim()),
            "planSteps" to steps,
            "planRepeatAfterDays" to (repeat?.let(::JsonPrimitive) ?: JsonNull),
            "planStartedOn" to day(on),
            "planStoppedOn" to JsonNull,
        )
    }

    // PestService.StatusChanged: leaving treatment stops a plan that was still going, and coming back restarts the count
    private fun statusChanged(
        case: PestCase, from: PestCaseStatus, to: PestCaseStatus, context: WriteContext,
        records: List<RawRecord>,
    ): List<Pair<String, JsonElement>> = buildList {
        val active = PestCaseStatus.Active
        val reader = RecordReader(context.zone)
        val treatments = records.mapNotNull { reader.decode<PestTreatment>(it.data) }
        if (case.planStartedOn != null && case.planStoppedOn == null) {
            val leaves = from == active && to != active && !PestService.planFinished(case, treatments)
            if (leaves || from != active && to == active) add("planStoppedOn" to day(today(context)))
        }
        if (to == active && from != active || from == PestCaseStatus.Resolved && to != PestCaseStatus.Resolved)
            add("treatingAgainOn" to day(today(context)))
    }

    private fun treatment(
        context: WriteContext, caseId: String, kind: String, day: LocalDate, round: Int, onTrap: Int?,
        newTrap: Boolean, notes: String?, step: String? = null, skipped: Boolean = false,
    ) = ProblemWrites.newRecord(context, RecordKinds.pestTreatments.name) {
        put("caseId", caseId); put("planRound", round); put("plantId", JsonNull); put("kind", kind)
        put("occurredOn", day.toString()); put("what", JsonNull); put("recipeId", JsonNull)
        put("ingredients", ProblemWrites.empty); put("method", JsonNull); put("notes", ProblemWrites.str(notes))
        put("mentions", JsonNull); put("nextDueOn", JsonNull)
        put("onTrap", onTrap?.let(::JsonPrimitive) ?: JsonNull); put("newTrap", newTrap)
        put("planStepId", ProblemWrites.str(step?.lowercase())); put("isRelease", false); put("skipped", skipped)
        put("treatedPlantIds", JsonNull); put("daysBeforeEating", JsonNull)
    }

    // PestFoundService.AddLine
    private fun foundLine(
        context: WriteContext, caseId: String, pest: Pest, plant: String, day: LocalDate, photoIds: List<String> = emptyList(),
    ): RecordWrite {
        val moment = if (today(context) == day) context.now else day.atTime(12, 0).toInstant(context.zone, TransitionHandler.USE_OFFSET_BEFORE)
        val line = ProblemWrites.Line("PestFound", pestEnglish(pest) + " found", listOf(ProblemWrites.arg(enum = "Pest." + pest.name)))
        return ProblemWrites.newRecord(context, RecordKinds.timeline.name) {
            put("createdBy", ProblemWrites.str(context.createdBy?.let { requireNotNull(guid(it)) }))
            put("subjectType", "Plant"); put("subjectId", requireNotNull(guid(plant)))
            put("occurredAt", ProblemWrites.stamp(moment, context.zone.offsetAt(moment))); put("kind", "Change")
            put("text", line.english); put("lines", JsonArray(listOf(line.json()))); put("event", "Pest")
            put("failReason", JsonNull); put("count", JsonNull); put("price", JsonNull)
            put("photoIds", ProblemWrites.strings(photoIds.map { requireNotNull(guid(it)) }.distinct())); put("relatedType", JsonNull); put("relatedId", JsonNull)
            put("pestCaseId", caseId); put("pestTreatmentId", JsonNull); put("comesBackOn", JsonNull)
            put("cameBackDoneOn", JsonNull); put("mentions", JsonNull); put("edits", ProblemWrites.empty)
        }
    }

    private fun takeOffLines(
        caseId: String, plant: String, lines: List<RawRecord>, context: WriteContext,
    ): List<RecordWrite> = lines.filter {
        val data = it.data
        !data.present("deletedAt") && data.string("pestCaseId").equals(caseId, ignoreCase = true) &&
            data.string("subjectId").equals(plant, ignoreCase = true) && data.string("event") == "Pest" &&
            !data.present("pestTreatmentId")
    }.map { line ->
        if (line.data.strings("photoIds").isEmpty()) delete(line, context)
        else plainPhoto(line, context, "kind", "event", "text", "lines", "pestCaseId")
    }

    /** The line becomes a plain photo entry: its kind is Photo and the other named fields are emptied. */
    internal fun plainPhoto(line: RawRecord, context: WriteContext, vararg fields: String): RecordWrite =
        edit(line, context, fields.map { it to if (it == "kind") JsonPrimitive("Photo") else JsonNull })

    internal fun delete(record: RawRecord, context: WriteContext): RecordWrite {
        val stamp = JsonPrimitive(touched(record.data, context))
        return RecordWrite.Edit(record.key, record.data.setEdits("deletedAt", stamp) + record.data.setEdits("updatedAt", stamp))
    }

    internal fun edit(record: RawRecord, context: WriteContext, fields: List<Pair<String, JsonElement>>): RecordWrite =
        RecordWrite.Edit(record.key, fields.flatMap { record.data.setEdits(it.first, it.second) } +
            record.data.setEdits("updatedAt", JsonPrimitive(touched(record.data, context))))

    internal fun touched(record: JsonObject, context: WriteContext): String =
        ProblemWrites.stamp(nextUpdatedPast(record, context.now, TimeZone.UTC))

    private fun case(record: RawRecord, context: WriteContext, role: CollectionRole): JsonObject {
        require(record.key.space == context.space && context.space.owner == RecordOwner.Collection)
        require(record.key.kind == RecordKinds.pestCases.name)
        require(role == CollectionRole.Editor) { "This role cannot change a case." }
        val data = record.data
        require(!data.present("deletedAt")) { "A deleted case cannot be changed." }
        return data
    }

    private fun read(data: JsonObject, context: WriteContext) =
        requireNotNull(RecordReader(context.zone).decode<PestCase>(data))

    internal fun status(data: JsonObject): PestCaseStatus {
        val token = data.webField("status") ?: return PestCaseStatus.Active
        return requireNotNull(DotNetEnum.parse((token as? JsonPrimitive)?.content.orEmpty(), PestCaseStatus.entries, ignoreCase = true))
    }

    internal fun planRunning(data: JsonObject) =
        data.present("planStartedOn") && !data.present("planStoppedOn") && status(data) == PestCaseStatus.Active

    internal fun steps(data: JsonObject, name: String = "planSteps") =
        (data.webField(name) as? JsonArray).orEmpty().filterIsInstance<JsonObject>()

    private fun today(context: WriteContext) = context.now.toLocalDateTime(context.zone).date

    private fun day(day: LocalDate) = JsonPrimitive(day.toString())

    private fun ids(ids: List<String>) = ProblemWrites.strings(ids.map { it.lowercase() })

    internal fun pestEnglish(pest: Pest) = when (pest) {
        Pest.SpiderMites -> "Spider mites"
        Pest.Thrips -> "Thrips"
        Pest.FungusGnats -> "Fungus gnats"
        Pest.Mealybugs -> "Mealybugs"
        Pest.Scale -> "Scale"
        Pest.Aphids -> "Aphids"
        Pest.Whitefly -> "Whitefly"
        Pest.Other -> "Other"
    }

    private fun JsonObject.string(key: String) = ProblemWrites.run { string(key) }
    private fun JsonObject.present(key: String) = ProblemWrites.run { present(key) }
    private fun JsonObject.day(key: String) = string(key)?.let(LocalDate::parse)
    private fun JsonObject.number(key: String) = (webField(key) as? JsonPrimitive)?.content?.toIntOrNull()
    private fun JsonObject.strings(key: String) =
        (webField(key) as? JsonArray).orEmpty().filterIsInstance<JsonPrimitive>().filter { it.isString }.map { it.content }
}
