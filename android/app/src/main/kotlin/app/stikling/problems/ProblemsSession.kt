package app.stikling.problems

import app.stikling.ActiveRecords
import app.stikling.core.edits.EditAnswers
import app.stikling.core.edits.EditBase
import app.stikling.core.model.PestCase
import app.stikling.core.model.PestCaseStatus
import app.stikling.core.model.PestTreatment
import app.stikling.core.model.PestTreatmentKind
import app.stikling.core.model.PlantStatus
import app.stikling.core.model.RecordReader
import app.stikling.core.plantform.FullPlantFormWrites
import app.stikling.core.plantform.PlantDeparture
import app.stikling.core.plantform.plantAsRead
import app.stikling.core.storage.webField
import app.stikling.core.today.PestService
import app.stikling.core.problems.closedOutcome
import app.stikling.core.problems.ProblemBook
import app.stikling.core.model.PestScope
import app.stikling.core.problems.CaseTypedPlace
import app.stikling.core.problems.currentCasePlace
import app.stikling.core.model.placeForList
import app.stikling.core.today.Places
import app.stikling.core.problems.ProblemReader
import app.stikling.core.problems.TreatmentPlanDraft
import app.stikling.core.pests.PestWrites
import app.stikling.core.photos.PhotoWrites
import app.stikling.core.photos.StoredPhoto
import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.RecordKey
import app.stikling.core.storage.RecordStore
import app.stikling.core.storage.isDeleted
import app.stikling.core.sync.CollectionRole
import app.stikling.core.sync.RecordKind
import app.stikling.core.sync.RecordKinds
import app.stikling.core.sync.guid
import app.stikling.core.today.CaseForm
import app.stikling.core.today.CaseLogKind
import app.stikling.core.today.CaseWrites
import app.stikling.core.today.CloseOutcome
import app.stikling.core.today.ProblemForm
import app.stikling.core.today.ProblemWrites
import app.stikling.core.today.ProblemUpdateWrites
import app.stikling.core.today.PutOffs
import app.stikling.core.today.RecordWrite
import app.stikling.core.today.RoundWrites
import app.stikling.core.today.UpdateForm
import app.stikling.core.today.WriteContext
import app.stikling.core.model.ProblemSign
import app.stikling.photos.PhotoTarget
import app.stikling.storage.recordsForWrites
import app.stikling.storage.saveWrites
import java.util.UUID
import kotlin.time.Clock
import kotlin.uuid.Uuid
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/** A treatment or check as the form on a case holds it. */
internal data class TreatInput(
    val kind: PestTreatmentKind,
    val day: LocalDate,
    val what: String = "",
    val note: String = "",
    val nextDue: LocalDate? = null,
    val daysBeforeEating: Int? = null,
    val recipe: JsonObject? = null,
    val release: Boolean = false,
    val stepId: String? = null,
    val round: Int = 0,
    /** The records named with an @ in the notes, as the picker held them. */
    val picked: List<JsonObject> = emptyList(),
    /** Ticking off the plants one by one after the save, which starts the treatment with none ticked yet. */
    val ticking: Boolean = false,
)

/** A record the screen meant to change is no longer stored. */
internal class ProblemGoneException : Exception()
internal class CasePlaceGone : Exception()

/** The collection changed, or the person may no longer write. Nothing is saved. */
internal class NotAllowedException : Exception()

/**
 * Saves the photos that wait for a form together with its records, which the last parameter makes from them. The text is the
 * id of the plant, where a photo that comes later goes. It is `Photos.saveWith`.
 */
internal typealias SaveWithPhotos =
    suspend (PhotoTarget, String, suspend (RecordStore, List<StoredPhoto>) -> List<RawRecord>) -> Unit

/**
 * Reads the pest and problem records of one collection, and writes what the screens ask for. It holds no Android and
 * no texts, so it is tested with the in-memory store. A write that started before a change of collection or a
 * sign-out saves nothing.
 */
internal class ProblemsSession(
    private val store: RecordStore,
    private val active: ActiveRecords,
    private val clock: Clock,
    private val zone: TimeZone,
    private val language: String,
    private val isCurrent: () -> Boolean = { true },
    private val saved: () -> Unit = {},
    private val newId: () -> String = { Uuid.random().toString() },
    private val saveWithPhotos: SaveWithPhotos? = null,
) {
    private val space = active.space

    /** The pages only offer their buttons to an editor. */
    val canEdit get() = active.canEdit

    private val role get() = active.role ?: CollectionRole.Editor

    fun today(): LocalDate = clock.now().toLocalDateTime(zone).date

    suspend fun load(): ProblemBook = ProblemReader(store, space, active.person, zone).load(today(), language)

    /**
     * [photos] is what the photos on the form wait for, and [photoPlant] the plant they are of. Returns the id of the
     * treatment, so the checklist for ticking off its plants can be opened.
     */
    suspend fun treat(
        caseId: String, input: TreatInput, photos: PhotoTarget? = null, photoPlant: String? = null,
    ): String {
        val writes = writeWithPhotos(photoPlant, photos) { context, added ->
            val case = record(RecordKinds.pestCases, caseId)
            // This is an observation about what was used, not an edit to a recipe. A catalogue
            // pull must not substitute a different dose or erase the choice after the form opened.
            val recipe = input.recipe?.let { RawRecord.read(space, RecordKinds.treatmentRecipes.name, it.toString()) }
            val check = input.kind == PestTreatmentKind.Checked
            if (!check) input.stepId?.let { requireCurrentStep(caseId, it, input.round) }
            val log = ProblemWrites.log(
                case, context, role, if (check) CaseLogKind.Checked else CaseLogKind.Treated, input.day, note = input.note,
                what = input.what.takeUnless { check }, nextDueOn = input.nextDue.takeUnless { check },
                daysBeforeEating = input.daysBeforeEating.takeUnless { check || input.release },
                recipe = recipe.takeUnless { check || input.release }, release = input.release && !check,
                step = input.stepId.takeUnless { check }, round = input.round,
                picked = input.picked, ticking = input.ticking && !check,
            )
            listOf(log) + ofPlant(photoPlant, context, added) { plantId, ids ->
                PestWrites(context, role).addLine(case, log.record, plantId, ids)
            }
        }
        return (writes.first() as RecordWrite.New).record.key.id
    }

    suspend fun skip(caseId: String, stepId: String, round: Int) = write {
        requireCurrentStep(caseId, stepId, round)
        listOf(CaseWrites.skip(record(RecordKinds.pestCases, caseId), it, role, stepId, round))
    }

    /** A step moved to another day, which is stored as a put-off of the step. */
    suspend fun moveStep(caseId: String, stepId: String, round: Int, to: LocalDate) = write {
        require(to >= today())
        requireCurrentStep(caseId, stepId, round)
        val key = PutOffs.planStep(caseId, stepId, round)
        val existing = store.find(RecordKey(space, RecordKinds.putOffs.name, PutOffs.id(key)))
        listOf(RoundWrites.putOff(key, to, existing, it))
    }

    suspend fun makePlan(caseId: String, id: String, draft: TreatmentPlanDraft, on: LocalDate) = write { context ->
        require(draft.errors().isEmpty())
        val case = record(RecordKinds.pestCases, caseId)
        val plan = draft.save(context.copy(newId = { id }), role) as RecordWrite.New
        require(store.find(plan.record.key) == null)
        listOf(plan, CaseWrites.followPlan(case, context, role, plan.record, on))
    }

    suspend fun followPlan(caseId: String, planId: String, on: LocalDate) = write {
        val case = record(RecordKinds.pestCases, caseId)
        listOf(CaseWrites.followPlan(case, it, role, record(RecordKinds.treatmentPlans, planId), on))
    }

    suspend fun stopPlan(caseId: String, shown: String) = write {
        CaseWrites.stopShownPlan(record(RecordKinds.pestCases, caseId), it, role, shown)
    }

    suspend fun resolve(caseId: String) = write {
        listOf(CaseWrites.resolve(record(RecordKinds.pestCases, caseId), it, role))
    }

    /** The pest was found on [add] and not on [remove]. With [resume] a case being watched goes back to treating. */
    suspend fun seen(caseId: String, add: List<String>, remove: List<String>, resume: Boolean = false) = write {
        CaseWrites.seen(
            record(RecordKinds.pestCases, caseId), it, role, add, remove, all(RecordKinds.timeline),
            all(RecordKinds.pestTreatments), resume,
        )
    }

    /** Re-read the scope under the collection write lock. A moved neighbour or a closed case
     * is no longer the action on screen. A retry of an already stored inspection writes nothing. */
    suspend fun neighbour(caseId: String, plantId: String, checkId: String?) = write { context ->
        val fresh = load()
        val case = fresh.cases.singleOrNull { it.id == caseId } ?: throw ProblemGoneException()
        val nearby = fresh.neighbours(case.view.case)
        if (nearby.none { it.plant.id == plantId }) throw ProblemGoneException()
        if (checkId == null) {
            app.stikling.core.problems.addCaseNeighbour(record(RecordKinds.pestCases, caseId), context, role, nearby, plantId)
        } else {
            // The token belongs to the open panel, not the date it last displayed. Use
            // the same fresh local day as the write, so today's click cannot reuse a
            // receipt from yesterday (or become duplicated when the screen reloads).
            val day = context.now.toLocalDateTime(context.zone).date
            // A check corrected to another day or deleted since stays as it is, and the click gets the next id.
            for (attempt in generateSequence(0) { it + 1 }) {
                val name = "case-neighbour:$checkId:$day" + if (attempt == 0) "" else ":$attempt"
                val recordId = UUID.nameUUIDFromBytes(name.toByteArray(Charsets.UTF_8)).toString()
                val previous = store.find(RecordKey(space, RecordKinds.pestTreatments.name, recordId))
                    ?: return@write listOf(CaseWrites.checkPlant(record(RecordKinds.plants, plantId),
                        context.copy(newId = { recordId }), role, day, null))
                val receipt = RecordReader(zone).decode<PestTreatment>(previous.data)
                if (receipt != null && receipt.isCheckOf(plantId) && receipt.occurredOn == day) break
            }
            emptyList()
        }
    }

    /** A case that is only watched goes back to treating, with nothing said about where the pest was seen. */
    suspend fun treatAgain(caseId: String) = write {
        val row = store.find(RecordKey(space, RecordKinds.pestCases.name, caseId)) ?: return@write emptyList()
        if (RecordReader(zone).decode<PestCase>(row.data)?.status != PestCaseStatus.Monitoring) emptyList()
        else listOf(CaseWrites.treatAgain(row, it, role, all(RecordKinds.pestTreatments)))
    }

    /** A sighting from the plant's “Found some” page. */
    suspend fun foundOnCase(caseId: String, plantId: String) = write { context ->
        CaseWrites.requireCheckablePlant(record(RecordKinds.plants, plantId), context, role)
        val case = record(RecordKinds.pestCases, caseId)
        require(RecordReader(zone).decode<PestCase>(case.data)?.isOpen == true)
        CaseWrites.seen(case, context, role, listOf(plantId), emptyList(), all(RecordKinds.timeline),
            all(RecordKinds.pestTreatments))
    }

    /** The plant was looked over and nothing was found. */
    suspend fun checkPlant(plantId: String, day: LocalDate, note: String, opening: String? = null, answers: EditAnswers = EditAnswers()) = write { context ->
        // The form's opening is also the check's id. A retry after a committed save adds no second one, and keeps what was changed since.
        val id = opening?.let { requireNotNull(guid(it)) }
        val previous = id?.let { store.find(RecordKey(space, RecordKinds.pestTreatments.name, it)) }
        if (previous != null) {
            CaseWrites.correctCheck(previous, record(RecordKinds.plants, plantId), context, role, day, note, answers)
        } else {
            val saving = if (id == null) context else context.copy(newId = { id })
            listOf(CaseWrites.checkPlant(record(RecordKinds.plants, plantId), saving, role, day, note))
        }
    }

    suspend fun trapCount(caseId: String, day: LocalDate, onTrap: Int?, newTrap: Boolean, note: String) = write {
        listOf(CaseWrites.trapCount(record(RecordKinds.pestCases, caseId), it, role, day, onTrap, newTrap, note))
    }

    suspend fun removeTreatment(treatmentId: String) = write {
        CaseWrites.removeTreatment(record(RecordKinds.pestTreatments, treatmentId), it, role, all(RecordKinds.timeline))
    }

    suspend fun deleteCase(caseId: String) = write {
        CaseWrites.deleteCase(
            record(RecordKinds.pestCases, caseId), it, role, all(RecordKinds.pestTreatments), all(RecordKinds.timeline),
        )
    }

    /** Returns the id of the new case. [photos] is what the photos on the form wait for, and [photoPlant] the plant they are of. */
    suspend fun openCase(
        form: CaseForm, planId: String?, photos: PhotoTarget? = null, photoPlant: String? = null, typedPlace: CaseTypedPlace? = null,
    ): String {
        val writes = writeWithPhotos(photoPlant, photos) { context, added ->
            val plan = planId?.let { record(RecordKinds.treatmentPlans, it) }
            val (located, newPlaces) = resolveCasePlace(form, typedPlace, context)
            CaseWrites.openCase(
                context, role, located, knownPlants(), plan, photoPlant.takeIf { added.isNotEmpty() }, added.map { it.id },
            ) + newPlaces + ofPlant(photoPlant, context, added) { _, _ -> emptyList() }
        }
        return (writes.first() as RecordWrite.New).record.key.id
    }

    /**
     * Saves the form over a case. [opened] is the stored case the form was filled in from, as JSON. Throws AskFirst when
     * the case was changed or deleted somewhere else since, and the person has to choose first.
     */
    suspend fun editCase(opened: String, form: CaseForm, answers: EditAnswers = EditAnswers(), typedPlace: CaseTypedPlace? = null) = write {
        val was = RawRecord.read(space, RecordKinds.pestCases.name, opened)
        val base = EditBase.of(store.find(was.key), was, answers, it)
        val openedForm = CaseWrites.form(was.data, zone)
        val merged = CaseWrites.merge(openedForm, form, CaseWrites.form(base.row.data, zone), answers, today())
        // Keep the stored id for untouched coverage (including an old address) or a winning remote edit.
        // An explicitly changed choice that won the merge must still resolve under the write lock.
        val changed = form.scope == PestScope.Room && (openedForm.scope != PestScope.Room || form.placeId != openedForm.placeId)
        val (located, newPlaces) = resolveCasePlace(merged, typedPlace, it, changed && merged.placeId == form.placeId)
        newPlaces + base.writes(
            CaseWrites.editCase(
                base.row, it, role, located, knownPlants(), all(RecordKinds.timeline), all(RecordKinds.pestTreatments),
            ),
            it,
        )
    }

    private suspend fun resolveCasePlace(form: CaseForm, typed: CaseTypedPlace?, ctx: WriteContext,
        checkSelection: Boolean = true): Pair<CaseForm, List<RecordWrite>> {
        if (form.scope != PestScope.Room || !checkSelection) return form to emptyList()
        val reader = RecordReader(zone)
        val places = Places(all(RecordKinds.places).mapNotNull { reader.placeForList(it.data) })
        if (typed == null || form.placeId != typed.marker) {
            val current = places.currentCasePlace(guid(form.placeId)) ?: throw CasePlaceGone()
            return form.copy(placeId = current) to emptyList()
        }
        if (typed.room == null && places.currentCasePlace(typed.parent) == null) throw CasePlaceGone()
        val result = typed.resolve(places, role, ctx)
        return form.copy(placeId = requireNotNull(result.id)) to result.writes
    }

    /** Returns the id of the new problem. [photos] is what the photos on the form wait for. */
    suspend fun openProblem(
        plantId: String, signs: List<ProblemSign>, day: LocalDate, note: String, lookAgainOn: LocalDate?,
        photos: PhotoTarget? = null,
    ): String {
        val writes = writeWithPhotos(plantId, photos) { context, added ->
            val plant = record(RecordKinds.plants, plantId)
            PhotoWrites(context, role).onLine(plant, added) +
                ProblemWrites.open(plant, context, role, day, signs, note, lookAgainOn, added.map { it.id })
        }
        return (writes.last() as RecordWrite.New).record.key.id
    }

    /**
     * Adds an update to the problem as it was when the form opened, which is [opened] as JSON. Throws AskFirst when the
     * problem was deleted somewhere else since. [photos] is what the photos on the form wait for. [stillAllowed] runs
     * under the write lock, so what it checks can't change before the save; when it answers false, nothing is written.
     */
    suspend fun addUpdate(
        opened: String, form: UpdateForm, photos: PhotoTarget? = null, answers: EditAnswers = EditAnswers(),
        stillAllowed: suspend () -> Boolean = { true },
    ): List<RecordWrite> {
        val was = RawRecord.read(space, RecordKinds.problems.name, opened)
        val plantId = checkNotNull(ProblemUpdateWrites.plantId(was.data)).lowercase()
        return writeWithPhotos(plantId, photos) { context, added ->
            if (!stillAllowed()) {
                emptyList<RecordWrite>()
            } else {
                val problem = EditBase.of(store.find(was.key), was, answers, context)
                // Also without photos, since nothing new goes on a plant that was deleted while the form was open
                val onPlant = PhotoWrites(context, role).onLine(record(RecordKinds.plants, plantId), added)
                onPlant + ProblemUpdateWrites.add(problem, context, role, form, added.map { it.id }, all(RecordKinds.timeline))
            }
        }
    }

    /** Saves the form over an update. The stored problem and update the form was filled in from are JSON, as in [editCase]. */
    suspend fun editUpdate(
        openedProblem: String, openedUpdate: String, form: UpdateForm, answers: EditAnswers = EditAnswers(),
    ) = write {
        val problem = RawRecord.read(space, RecordKinds.problems.name, openedProblem)
        val update = RawRecord.read(space, RecordKinds.problemUpdates.name, openedUpdate)
        ProblemUpdateWrites.edit(
            EditBase.of(store.find(problem.key), problem, answers, it), EditBase.of(store.find(update.key), update, answers, it),
            it, role, ProblemUpdateWrites.form(update.data), form, answers, all(RecordKinds.timeline),
        )
    }

    /** Deletes an update. Its photos stay on the plant's history. */
    suspend fun removeUpdate(updateId: String) = write {
        val update = record(RecordKinds.problemUpdates, updateId)
        val problem = ProblemUpdateWrites.problemId(update.data)?.let { id -> store.find(RecordKey(space, RecordKinds.problems.name, id)) }
        ProblemUpdateWrites.remove(update, problem, it, role, all(RecordKinds.timeline))
    }

    /** Saves the form over a problem. [opened] is the stored problem the form was filled in from, as in [editCase]. */
    suspend fun editProblem(opened: String, form: ProblemForm, answers: EditAnswers = EditAnswers()) = write {
        val was = RawRecord.read(space, RecordKinds.problems.name, opened)
        ProblemUpdateWrites.editProblem(
            EditBase.of(store.find(was.key), was, answers, it), it, role, ProblemUpdateWrites.problemForm(was.data), form,
            answers, all(RecordKinds.timeline),
        )
    }

    /** Deletes a problem and its updates. Their photos stay on the plant's history. */
    suspend fun removeProblem(problemId: String) = write {
        ProblemUpdateWrites.removeProblem(
            record(RecordKinds.problems, problemId), all(RecordKinds.problemUpdates), it, role, all(RecordKinds.timeline),
        )
    }

    /** Null means this tap closed the problem and may offer the follow-up about its plant. */
    data class KeptEnding(val outcome: CloseOutcome?)

    suspend fun close(problemId: String, day: LocalDate, outcome: CloseOutcome): KeptEnding? {
        var kept: KeptEnding? = null
        write { context ->
            val current = store.find(RecordKey(space, RecordKinds.problems.name, problemId))
            if (current == null || current.isDeleted()) {
                kept = KeptEnding(null)
                emptyList()
            } else if (current.data.webField("closedOn")?.let { it != JsonNull } == true) {
                kept = KeptEnding(current.data.closedOutcome())
                emptyList()
            } else ProblemWrites.close(current, context, role, day, outcome)
        }
        return kept
    }

    /**
     * Marks the plant of a problem as died, as the sheet on its page does. [opened] is the plant's record as the
     * question opened, and [cause] what the person wrote, which can be empty. Throws AskFirst when the plant was
     * changed somewhere else since, as the plant's page does.
     */
    suspend fun markDied(
        plantId: String, opened: String, cause: String, answers: EditAnswers = EditAnswers(),
    ) = write { context ->
        val was = RawRecord.read(space, RecordKinds.plants.name, opened)
        require(was.key.id == plantId) { "The plant is not the one the question is about." }
        val plants = all(RecordKinds.plants)
        val base = EditBase.of(plants.firstOrNull { it.key == was.key }, was, answers, context)
        val typed = requireNotNull(PlantDeparture.read(plantAsRead(was).data)) { "The plant can't be read." }
            .to(PlantStatus.Died).write("causeOfDeath", cause.trim())
        val stored = requireNotNull(PlantDeparture.read(plantAsRead(base.row).data)) { "The plant can't be read." }
        base.writes(
            FullPlantFormWrites.setStatus(base.row, typed.changesOnto(stored, answers), plants, role, context),
            context,
        )
    }

    suspend fun reopen(problemId: String) = write {
        ProblemWrites.reopen(record(RecordKinds.problems, problemId), it, role)
    }

    private suspend fun record(kind: RecordKind, id: String): RawRecord =
        store.find(RecordKey(space, kind.name, id)) ?: throw ProblemGoneException()

    /** Called under the same pull lock as the write, so a last-moment completion cannot retarget the tap. */
    private suspend fun requireCurrentStep(caseId: String, stepId: String, round: Int) {
        val reader = RecordReader(zone)
        val case = reader.decode<PestCase>(record(RecordKinds.pestCases, caseId).data) ?: throw ProblemGoneException()
        val treatments = all(RecordKinds.pestTreatments)
            .filter { (it.data.webField("caseId") as? JsonPrimitive)?.contentOrNull.equals(caseId, ignoreCase = true) }
            .mapNotNull { reader.decode<PestTreatment>(it.data) }
        if (!PestService.isCurrentStep(case, treatments, stepId, round)) throw ProblemGoneException()
    }

    private suspend fun all(kind: RecordKind) = store.list(space, kind.name)

    private suspend fun knownPlants() = all(RecordKinds.plants)
        .filterNot(RawRecord::isDeleted)
        .map { it.key.id }.toSet()

    /** The records of the photos that were [added] of the plant, and what [line] makes for its history. */
    private suspend fun ofPlant(
        plantId: String?, context: WriteContext, added: List<StoredPhoto>, line: (String, List<String>) -> List<RecordWrite>,
    ): List<RecordWrite> {
        if (plantId == null || added.isEmpty()) return emptyList()
        return PhotoWrites(context, role).onLine(record(RecordKinds.plants, plantId), added) + line(plantId, added.map { it.id })
    }

    private suspend fun write(build: suspend (WriteContext) -> List<RecordWrite>): List<RecordWrite> =
        store.saveWrites(::allowed, saved, ::ProblemGoneException) { build(context()) to Unit }.first

    /** With [photos] everything is saved at once with what waits for them, also when that is nothing. */
    private suspend fun writeWithPhotos(
        plantId: String?, photos: PhotoTarget?, build: suspend (WriteContext, List<StoredPhoto>) -> List<RecordWrite>,
    ): List<RecordWrite> {
        val save = saveWithPhotos
        if (photos == null || save == null) return write { build(it, emptyList()) }
        // A form with a waiting photo stays open until a real plant is chosen or the photo is removed.
        requireNotNull(plantId) { "A photo needs a plant." }
        var writes = emptyList<RecordWrite>()
        save(photos, plantId) { stored, added ->
            allowed()
            writes = build(context(), added)
            stored.recordsForWrites(writes, ::ProblemGoneException)
        }
        if (writes.isNotEmpty()) saved()
        return writes
    }

    private fun context() = WriteContext(space, clock.now(), zone, active.personId, newId)

    private fun allowed(): Boolean {
        if (!active.canEdit || !isCurrent()) throw NotAllowedException()
        return true
    }
}
