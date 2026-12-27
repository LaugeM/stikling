package app.stikling.problems

import app.stikling.ActiveRecords
import app.stikling.core.edits.EditAnswers
import app.stikling.core.edits.EditBase
import app.stikling.core.measurements.MeasurementForm
import app.stikling.core.model.PestTreatmentKind
import app.stikling.core.problems.ProblemBook
import app.stikling.core.problems.ProblemReader
import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.RecordKey
import app.stikling.core.storage.RecordStore
import app.stikling.core.sync.CollectionRole
import app.stikling.core.sync.RecordKind
import app.stikling.core.sync.RecordKinds
import app.stikling.core.today.CaseForm
import app.stikling.core.today.CaseLogKind
import app.stikling.core.today.CaseWrites
import app.stikling.core.today.CloseOutcome
import app.stikling.core.today.ProblemWrites
import app.stikling.core.today.PutOffs
import app.stikling.core.today.RecordWrite
import app.stikling.core.today.RoundWrites
import app.stikling.core.today.UpdateAction
import app.stikling.core.today.UpdateTrend
import app.stikling.core.today.WriteContext
import app.stikling.core.model.ProblemSign
import kotlin.time.Clock
import kotlin.uuid.Uuid
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime

/** A treatment or check as the form on a case holds it. */
internal data class TreatInput(
    val kind: PestTreatmentKind,
    val day: LocalDate,
    val what: String = "",
    val note: String = "",
    val nextDue: LocalDate? = null,
    val daysBeforeEating: Int? = null,
    val recipeId: String? = null,
    val release: Boolean = false,
    val stepId: String? = null,
    val round: Int = 0,
)

/** A record the screen meant to change is no longer stored. */
internal class ProblemGoneException : Exception()

/** The collection changed, or the person may no longer write. Nothing is saved. */
internal class NotAllowedException : Exception()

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
) {
    private val space = active.space

    /** The pages only offer their buttons to an editor. */
    val canEdit get() = active.canEdit

    private val role get() = active.role ?: CollectionRole.Editor

    fun today(): LocalDate = clock.now().toLocalDateTime(zone).date

    suspend fun load(): ProblemBook = ProblemReader(store, space, active.person, zone).load(today(), language)

    suspend fun treat(caseId: String, input: TreatInput) = write {
        val case = record(RecordKinds.pestCases, caseId)
        val recipe = input.recipeId?.let { record(RecordKinds.treatmentRecipes, it) }
        val check = input.kind == PestTreatmentKind.Checked
        listOf(
            ProblemWrites.log(
                case, it, role, if (check) CaseLogKind.Checked else CaseLogKind.Treated, input.day, note = input.note,
                what = input.what.takeUnless { check }, nextDueOn = input.nextDue.takeUnless { check },
                daysBeforeEating = input.daysBeforeEating.takeUnless { check || input.release },
                recipe = recipe.takeUnless { check || input.release }, release = input.release && !check,
                step = input.stepId.takeUnless { check }, round = input.round,
            ),
        )
    }

    suspend fun skip(caseId: String, stepId: String, round: Int) = write {
        listOf(CaseWrites.skip(record(RecordKinds.pestCases, caseId), it, role, stepId, round))
    }

    /** A step moved to another day, which is stored as a put-off of the step. */
    suspend fun moveStep(caseId: String, stepId: String, round: Int, to: LocalDate) = write {
        require(to >= today())
        record(RecordKinds.pestCases, caseId)
        val key = PutOffs.planStep(caseId, stepId, round)
        val existing = store.find(RecordKey(space, RecordKinds.putOffs.name, PutOffs.id(key)))
        listOf(RoundWrites.putOff(key, to, existing, it))
    }

    suspend fun followPlan(caseId: String, planId: String, on: LocalDate) = write {
        val case = record(RecordKinds.pestCases, caseId)
        listOf(CaseWrites.followPlan(case, it, role, record(RecordKinds.treatmentPlans, planId), on))
    }

    suspend fun stopPlan(caseId: String) = write {
        listOf(CaseWrites.stopPlan(record(RecordKinds.pestCases, caseId), it, role))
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

    /** Returns the id of the new case. */
    suspend fun openCase(form: CaseForm, planId: String?): String {
        val writes = write {
            CaseWrites.openCase(it, role, form, knownPlants(), planId?.let { id -> record(RecordKinds.treatmentPlans, id) })
        }
        return (writes.first() as RecordWrite.New).record.key.id
    }

    /**
     * Saves the form over a case. [opened] is the stored case the form was filled in from, as JSON. Throws AskFirst when
     * the case was changed or deleted somewhere else since, and the person has to choose first.
     */
    suspend fun editCase(opened: String, form: CaseForm, answers: EditAnswers = EditAnswers()) = write {
        val was = RawRecord.read(space, RecordKinds.pestCases.name, opened)
        val base = EditBase.of(store.find(was.key), was, answers, it)
        val merged = CaseWrites.merge(
            CaseWrites.form(was.data, zone), form, CaseWrites.form(base.row.data, zone), answers, today(),
        )
        base.writes(
            CaseWrites.editCase(
                base.row, it, role, merged, knownPlants(), all(RecordKinds.timeline), all(RecordKinds.pestTreatments),
            ),
            it,
        )
    }

    /** Returns the id of the new problem. */
    suspend fun openProblem(
        plantId: String, signs: List<ProblemSign>, day: LocalDate, note: String, lookAgainOn: LocalDate?,
    ): String {
        val writes = write {
            ProblemWrites.open(record(RecordKinds.plants, plantId), it, role, day, signs, note, lookAgainOn)
        }
        return (writes.last() as RecordWrite.New).record.key.id
    }

    suspend fun addUpdate(
        problemId: String, day: LocalDate, trend: UpdateTrend?, did: List<UpdateAction>, note: String,
        lookAgainOn: LocalDate?,
    ) = write {
        ProblemWrites.addUpdate(record(RecordKinds.problems, problemId), it, role, day, trend, did, note, lookAgainOn)
    }

    suspend fun close(problemId: String, day: LocalDate, outcome: CloseOutcome) = write {
        ProblemWrites.close(record(RecordKinds.problems, problemId), it, role, day, outcome)
    }

    suspend fun reopen(problemId: String) = write {
        ProblemWrites.reopen(record(RecordKinds.problems, problemId), it, role)
    }

    private suspend fun record(kind: RecordKind, id: String): RawRecord =
        store.find(RecordKey(space, kind.name, id)) ?: throw ProblemGoneException()

    private suspend fun all(kind: RecordKind) = store.list(space, kind.name)

    private suspend fun knownPlants() = all(RecordKinds.plants)
        .filterNot(MeasurementForm::isDeleted)
        .map { it.key.id }.toSet()

    /**
     * Works the records out from what is stored now and saves them, with no pull in between.
     */
    private suspend fun write(build: suspend (WriteContext) -> List<RecordWrite>): List<RecordWrite> {
        allowed()
        return store.withPullLock {
            val writes = build(WriteContext(space, clock.now(), zone, active.personId, newId))
            allowed()
            // In one go, so a case is never left half changed
            val changed = LinkedHashMap<RecordKey, RawRecord>()
            for (write in writes) when (write) {
                is RecordWrite.New -> changed[write.record.key] = write.record
                is RecordWrite.Edit -> {
                    val base = changed[write.key] ?: store.find(write.key) ?: throw ProblemGoneException()
                    changed[write.key] = base.editToSave(write.edits)
                }
            }
            if (changed.isNotEmpty()) {
                store.saveLocal(changed.values.toList())
                saved()
            }
            writes
        }
    }

    private fun allowed() {
        if (!active.canEdit || !isCurrent()) throw NotAllowedException()
    }
}
