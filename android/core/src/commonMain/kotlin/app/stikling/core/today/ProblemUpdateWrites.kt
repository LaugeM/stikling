package app.stikling.core.today

import app.stikling.core.edits.EditAnswers
import app.stikling.core.edits.EditBase
import app.stikling.core.edits.FormEdits
import app.stikling.core.edits.isGone
import app.stikling.core.model.ProblemSign
import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.RecordOwner
import app.stikling.core.storage.webField
import app.stikling.core.sync.CollectionRole
import app.stikling.core.sync.RecordKinds
import app.stikling.core.sync.guid
import kotlinx.datetime.LocalDate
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
import kotlinx.serialization.json.put

/** What the form for an update holds. [trend] and [did] are the stored names, so one from a newer version stays. */
@Serializable
data class UpdateForm(
    val occurredOn: LocalDate, val trend: String?, val did: List<String>, val note: String?, val lookAgainOn: LocalDate?,
)

/** Why an update can't be saved, in the order the web lists them. */
enum class UpdateFormError { NeedsSomething, BeforeProblem, InFuture, LookAgainBefore }

/** What the form for a problem holds. [signs] are the stored names, so one from a newer version stays. */
@Serializable
data class ProblemForm(val startedOn: LocalDate, val signs: List<String>, val note: String?, val lookAgainOn: LocalDate?)

/** Why a problem can't be saved, in the order the web lists them. */
enum class ProblemFormError { NeedsSigns, StartInFuture, EndBeforeStart, LookAgainBefore }

/**
 * `ProblemService.EditAsync`, `RemoveAsync`, `AddUpdateAsync`, `EditUpdateAsync` and `RemoveUpdateAsync` in the web app's
 * Core. Only an editor writes.
 */
object ProblemUpdateWrites {
    private val edits = FormEdits(UpdateForm.serializer())
    private val problemEdits = FormEdits(ProblemForm.serializer())

    /** The form as it is filled in from a stored update. */
    fun form(update: JsonObject) = ProblemWrites.run {
        UpdateForm(update.date("occurredOn") ?: LocalDate(1, 1, 1), update.string("trend"), strings(update, "did"),
            update.string("note"), update.date("lookAgainOn"))
    }

    /** [photos] is how many are on the update's line, since they are enough to say. */
    fun errors(form: UpdateForm, startedOn: LocalDate, photos: Int, today: LocalDate): List<UpdateFormError> = buildList {
        if (form.trend == null && form.did.isEmpty() && ProblemWrites.clean(form.note) == null && photos == 0) add(UpdateFormError.NeedsSomething)
        if (form.occurredOn < startedOn) add(UpdateFormError.BeforeProblem)
        if (form.occurredOn > today) add(UpdateFormError.InFuture)
        if (form.lookAgainOn != null && form.lookAgainOn < form.occurredOn) add(UpdateFormError.LookAgainBefore)
    }

    /**
     * The names to store for the picked actions. A name this version doesn't know stays, and stands before the others,
     * which are in the order the choices are shown.
     */
    fun names(stored: List<String>, picked: Collection<UpdateAction>) =
        stored.filter { known(it) == null } + UpdateAction.entries.filter { it in picked }.map { it.name }

    /** The day to look again for a choice of 3, 7 or 14 days, or 0 for no. */
    fun lookAgainOn(day: LocalDate, choice: Int) = if (choice == 0) null else LocalDate.fromEpochDays(day.toEpochDays() + choice)

    /** The choice that is closest to the stored day. */
    fun lookAgainChoice(form: UpdateForm) = lookAgainChoice(form.occurredOn, form.lookAgainOn)

    /** The choice that is closest to looking again on [again], counted from [day]. */
    fun lookAgainChoice(day: LocalDate, again: LocalDate?): Int {
        val days = (again ?: return 0).toEpochDays() - day.toEpochDays()
        return lookAgainChoices.minBy { kotlin.math.abs(it - days) }
    }

    /** The form as it is filled in from a stored problem. */
    fun problemForm(problem: JsonObject) = ProblemWrites.run {
        ProblemForm(startedOn(problem), strings(problem, "signs"), problem.string("note"), problem.date("lookAgainOn"))
    }

    /** [closedOn] is the day the problem ended, null while it is open. */
    fun errors(form: ProblemForm, closedOn: LocalDate?, today: LocalDate): List<ProblemFormError> = buildList {
        if (form.signs.isEmpty()) add(ProblemFormError.NeedsSigns)
        if (form.startedOn > today) add(ProblemFormError.StartInFuture)
        if (closedOn != null && closedOn < form.startedOn) add(ProblemFormError.EndBeforeStart)
        if (form.lookAgainOn != null && form.lookAgainOn < form.startedOn) add(ProblemFormError.LookAgainBefore)
    }

    /** The names to store for the picked signs, in the same way as [names]. */
    fun signNames(stored: List<String>, picked: Collection<ProblemSign>) =
        stored.filter { sign(it) == null } + ProblemSign.entries.filter { it in picked }.map { it.name }

    /**
     * Saves the form over a problem and rewrites its opening line on the history, which keeps its photos. [opened] is what
     * the form was filled in from. Throws AskFirst when the person has to choose first, since it was changed meanwhile.
     */
    fun editProblem(
        problem: EditBase, context: WriteContext, role: CollectionRole, opened: ProblemForm, mine: ProblemForm,
        answers: EditAnswers, history: List<RawRecord>,
    ): List<RecordWrite> {
        editor(problem.row, context, role)
        val data = problem.row.data
        fun wrong(form: ProblemForm) = errors(form, closedOn(data), today(context))
        val form = problemEdits.merge(opened, mine, problemForm(data), answers, errors = ::wrong).let {
            it.copy(signs = it.signs.distinct(), note = ProblemWrites.clean(it.note))
        }
        require(wrong(form).isEmpty())
        val changed = changed(data, listOf(
            "startedOn" to JsonPrimitive(form.startedOn.toString()), "signs" to ProblemWrites.strings(form.signs),
            "note" to ProblemWrites.str(form.note), "lookAgainOn" to ProblemWrites.str(form.lookAgainOn?.toString()),
        ))
        if (problem.comesBack) return bringBack(problem, context, historyOn(problem.row, history), form, changed)
        if (changed.isEmpty()) return emptyList()
        return listOfNotNull(CaseWrites.edit(problem.row, context, changed), line(historyOn(problem.row, history), data, "timelineEntryId")?.let {
            rewrite(it, context, openedLines(form), form.startedOn)
        })
    }

    /**
     * Deletes a problem with its updates, and the lines they wrote on the history. A line with photos stays as a plain photo
     * entry. [updates] can hold those of other problems too.
     */
    fun removeProblem(
        problem: RawRecord, updates: List<RawRecord>, context: WriteContext, role: CollectionRole, history: List<RawRecord>,
    ): List<RecordWrite> {
        editor(problem, context, role)
        if (problem.data.isGone()) return emptyList()
        val own = updates.filter { ProblemWrites.run { it.data.string("problemId") }.equals(problem.key.id, ignoreCase = true) }
        val onPlant = historyOn(problem, history)
        return own.flatMap { remove(it, problem, context, role, onPlant) } + CaseWrites.delete(problem, context) +
            listOf("timelineEntryId", "closedTimelineEntryId").mapNotNull { line(onPlant, problem.data, it) }.map { takeOff(it, context) }
    }

    /** A new update. The problem comes back with it when it was deleted meanwhile, and one that was closed gets it all the same. */
    fun add(
        problem: EditBase, context: WriteContext, role: CollectionRole, form: UpdateForm, photoIds: List<String>,
        history: List<RawRecord>,
    ): List<RecordWrite> {
        editor(problem.row, context, role)
        return bringBack(problem, context, history) + newUpdate(problem.row.key.id, problem.row.data, context, form, photoIds)
    }

    internal fun newUpdate(
        problemId: String, parent: JsonObject, context: WriteContext, form: UpdateForm, photoIds: List<String>,
    ): List<RecordWrite> {
        require(errors(form, startedOn(parent), photoIds.size, today(context)).isEmpty())
        val did = form.did.distinct()
        val entry = ProblemWrites.timeline(parent, context, form.occurredOn, lines(form), photoIds)
        val update = ProblemWrites.newRecord(context, RecordKinds.problemUpdates.name) {
            put("problemId", problemId); put("occurredOn", form.occurredOn.toString()); put("trend", ProblemWrites.str(form.trend))
            put("did", ProblemWrites.strings(did)); put("note", ProblemWrites.str(ProblemWrites.clean(form.note)))
            put("lookAgainOn", ProblemWrites.str(form.lookAgainOn?.toString())); put("timelineEntryId", entry.record.key.id)
        }
        return listOf(entry, update)
    }

    /**
     * Saves the form over an update and rewrites its line on the history, which keeps its photos. [opened] is what the
     * form was filled in from. Throws AskFirst when the person has to choose first, since it was changed meanwhile.
     */
    fun edit(
        problem: EditBase, update: EditBase, context: WriteContext, role: CollectionRole, opened: UpdateForm, mine: UpdateForm,
        answers: EditAnswers, history: List<RawRecord>,
    ): List<RecordWrite> {
        editor(problem.row, context, role)
        val row = update.row
        require(row.key.space == context.space && row.key.kind == RecordKinds.problemUpdates.name)
        require(problemId(row.data) == problem.row.key.id) { "The update belongs to a different problem." }
        val parent = problem.row.data
        val onPlant = historyOn(problem.row, history)
        val line = line(onPlant, row.data, "timelineEntryId")
        val photos = line?.let { strings(it.data, "photoIds").size } ?: 0
        fun wrong(form: UpdateForm) = errors(form, startedOn(parent), photos, today(context))
        val form = edits.merge(opened, mine, form(row.data), answers, errors = ::wrong)
        require(wrong(form).isEmpty())

        val changed = changed(row.data, listOf(
            "occurredOn" to JsonPrimitive(form.occurredOn.toString()), "trend" to ProblemWrites.str(form.trend),
            "did" to ProblemWrites.strings(form.did.distinct()), "note" to ProblemWrites.str(ProblemWrites.clean(form.note)),
            "lookAgainOn" to ProblemWrites.str(form.lookAgainOn?.toString()),
        ))
        if (changed.isEmpty() && !update.comesBack) return bringBack(problem, context, onPlant)

        // The problem's own lines come first, as on the web
        val back = bringBack(problem, context, onPlant)
        val added = if (line == null && update.comesBack)
            ProblemWrites.timeline(parent, context, form.occurredOn, lines(form), emptyList()) else null
        val pointer = listOfNotNull(added?.let { "timelineEntryId" to JsonPrimitive(it.record.key.id) })
        val saved = update.writes(listOf(CaseWrites.edit(row, context, changed + pointer)), context)
        return back + saved + listOfNotNull(added ?: line?.let { rewrite(it, context, lines(form), form.occurredOn) })
    }

    /** Deletes an update and its own line on the history. A line with photos stays as a plain photo entry. A missing
     * parent proves no ownership of the linked line, so in that case only the update is removed. */
    fun remove(update: RawRecord, problem: RawRecord?, context: WriteContext, role: CollectionRole, history: List<RawRecord>): List<RecordWrite> {
        editor(update, context, role, RecordKinds.problemUpdates.name)
        if (update.data.isGone()) return emptyList()
        val parent = problem?.takeIf { it.key.space == context.space && it.key.kind == RecordKinds.problems.name &&
            it.key.id == problemId(update.data) && !it.data.isGone() }
        val onPlant = parent?.let { historyOn(it, history) }.orEmpty()
        return listOfNotNull(CaseWrites.delete(update, context), line(onPlant, update.data, "timelineEntryId")?.let { takeOff(it, context) })
    }

    private fun takeOff(line: RawRecord, context: WriteContext): RecordWrite =
        if (strings(line.data, "photoIds").isEmpty()) CaseWrites.delete(line, context)
        else CaseWrites.plainPhoto(line, context, "kind", "event", "text", "lines")

    /** Those of [values] that [data] doesn't hold. A field that was never written is the same as one that holds nothing. */
    private fun changed(data: JsonObject, values: List<Pair<String, JsonElement>>) = values.filter { (name, value) ->
        (data.webField(name) ?: if (value is JsonArray && value.isEmpty()) value else JsonNull) != value
    }

    /**
     * Deleting the problem took its lines off the history, so they are written again when it comes back. An opening line with
     * photos was kept as a plain photo entry, and it says again what was seen. [form] is what the problem says when it is
     * back, and [changed] what of that isn't stored.
     */
    private fun bringBack(
        problem: EditBase, context: WriteContext, history: List<RawRecord>, form: ProblemForm = problemForm(problem.row.data),
        changed: List<Pair<String, JsonElement>> = emptyList(),
    ): List<RecordWrite> {
        if (!problem.comesBack) return emptyList()
        val data = problem.row.data
        val added = mutableMapOf<String, RecordWrite.New>()
        val lines = openedLines(form)
        val opening = line(history, data, "timelineEntryId")
        if (opening == null) {
            added["timelineEntryId"] = ProblemWrites.timeline(data, context, form.startedOn, lines, emptyList())
        }
        val closed = closedOn(data)
        val outcome = ProblemWrites.run { data.string("outcome") }.let { name -> CloseOutcome.entries.firstOrNull { it.name == name } }
        if (closed != null && outcome != null && line(history, data, "closedTimelineEntryId") == null)
            added["closedTimelineEntryId"] = ProblemWrites.timeline(data, context, closed, ProblemWrites.closedLines(outcome), emptyList())
        val pointers = added.map { (field, entry) -> field to JsonPrimitive(entry.record.key.id) }
        return problem.writes(listOf(CaseWrites.edit(problem.row, context, changed + pointers)), context) + added.values +
            listOfNotNull(opening?.let { rewrite(it, context, lines, form.startedOn) })
    }

    private fun openedLines(form: ProblemForm) = ProblemWrites.openedLines(form.signs.mapNotNull(::sign), ProblemWrites.clean(form.note))

    private fun sign(name: String) = ProblemSign.parse(name)

    private fun rewrite(line: RawRecord, context: WriteContext, lines: List<ProblemWrites.Line>, day: LocalDate): RecordWrite {
        val moment = if (today(context) == day) context.now else day.atTime(12, 0).toInstant(context.zone, TransitionHandler.USE_OFFSET_BEFORE)
        return CaseWrites.edit(line, context, listOf(
            "text" to JsonPrimitive(lines.joinToString("\n") { it.english }), "lines" to JsonArray(lines.map { it.json() }),
            "occurredAt" to JsonPrimitive(ProblemWrites.stamp(moment, context.zone.offsetAt(moment))),
        ))
    }

    private fun lines(form: UpdateForm) = ProblemWrites.updateLines(
        UpdateTrend.entries.firstOrNull { it.name == form.trend }, form.did.distinct().mapNotNull(::known), ProblemWrites.clean(form.note),
    )

    private fun known(name: String) = UpdateAction.entries.firstOrNull { it.name == name }

    /** A stale link in a restored problem must not edit or remove a different plant's history. */
    private fun historyOn(problem: RawRecord, history: List<RawRecord>): List<RawRecord> {
        val subject = guid(plantId(problem.data)) ?: return emptyList()
        val type = ProblemWrites.historySubjectType(problem.data) ?: return emptyList()
        return history.filter { it.key.space == problem.key.space && it.key.kind == RecordKinds.timeline.name &&
            guid(plantId(it.data)) == subject && ProblemWrites.historySubjectType(it.data) == type }
    }

    private fun line(history: List<RawRecord>, record: JsonObject, field: String) = ProblemWrites.run {
        val id = record.string(field) ?: return@run null
        history.firstOrNull { it.key.id.equals(id, ignoreCase = true) && !it.data.present("deletedAt") }
    }

    fun id(record: JsonObject) = ProblemWrites.run { record.string("id") }

    /** The problem the stored update is on. */
    fun problemId(update: JsonObject) = guid(ProblemWrites.run { update.string("problemId") })

    /** The plant the stored [problem] is on. */
    fun plantId(problem: JsonObject) = ProblemWrites.run { problem.string("subjectId") }

    /** The day the stored [problem] began, which no update can be before. */
    fun startedOn(problem: JsonObject) = ProblemWrites.run { problem.date("startedOn") } ?: LocalDate(1, 1, 1)

    /** The day the stored [problem] ended, null while it is open. */
    fun closedOn(problem: JsonObject) = ProblemWrites.run { problem.date("closedOn") }

    private fun today(context: WriteContext) = context.now.toLocalDateTime(context.zone).date

    private fun strings(record: JsonObject, field: String) =
        (record.webField(field) as? JsonArray).orEmpty().filterIsInstance<JsonPrimitive>().filter { it.isString }.map { it.content }

    private fun editor(record: RawRecord, context: WriteContext, role: CollectionRole, kind: String = RecordKinds.problems.name) {
        require(record.key.space == context.space && context.space.owner == RecordOwner.Collection)
        require(record.key.kind == kind)
        require(role == CollectionRole.Editor) { "This role cannot change a problem." }
    }
}
