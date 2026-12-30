package app.stikling.core.today

import app.stikling.core.edits.EditAnswers
import app.stikling.core.edits.EditBase
import app.stikling.core.edits.FormEdits
import app.stikling.core.model.ProblemSign
import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.RecordOwner
import app.stikling.core.storage.setEdits
import app.stikling.core.storage.webField
import app.stikling.core.sync.CollectionRole
import app.stikling.core.sync.RecordKinds
import kotlinx.datetime.LocalDate
import kotlinx.datetime.atTime
import kotlinx.datetime.offsetAt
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

/** `ProblemService.AddUpdateAsync`, `EditUpdateAsync` and `RemoveUpdateAsync` in the web app's Core. Only an editor writes. */
object ProblemUpdateWrites {
    private val edits = FormEdits(UpdateForm.serializer())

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
    fun lookAgainChoice(form: UpdateForm): Int {
        val days = (form.lookAgainOn ?: return 0).toEpochDays() - form.occurredOn.toEpochDays()
        return lookAgainChoices.minBy { kotlin.math.abs(it - days) }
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
        val parent = problem.row.data
        val line = line(history, row.data, "timelineEntryId")
        val photos = line?.let { strings(it.data, "photoIds").size } ?: 0
        fun wrong(form: UpdateForm) = errors(form, startedOn(parent), photos, today(context))
        val form = edits.merge(opened, mine, form(row.data), answers, errors = ::wrong)
        require(wrong(form).isEmpty())

        val values = listOf<Pair<String, JsonElement>>(
            "occurredOn" to JsonPrimitive(form.occurredOn.toString()), "trend" to ProblemWrites.str(form.trend),
            "did" to ProblemWrites.strings(form.did.distinct()), "note" to ProblemWrites.str(ProblemWrites.clean(form.note)),
            "lookAgainOn" to ProblemWrites.str(form.lookAgainOn?.toString()),
        )
        // A field that was never written is the same as one that holds nothing
        val changed = values.filter { (name, value) ->
            (row.data.webField(name) ?: if (value is JsonArray && value.isEmpty()) value else JsonNull) != value
        }
        if (changed.isEmpty() && !update.comesBack) return bringBack(problem, context, history)

        // The problem's own lines come first, as on the web
        val back = bringBack(problem, context, history)
        val added = if (line == null && update.comesBack)
            ProblemWrites.timeline(parent, context, form.occurredOn, lines(form), emptyList()) else null
        val pointer = listOfNotNull(added?.let { "timelineEntryId" to JsonPrimitive(it.record.key.id) })
        val saved = update.writes(listOf(CaseWrites.edit(row, context, changed + pointer)), context)
        return back + saved + listOfNotNull(added ?: line?.let { rewrite(it, context, lines(form), form.occurredOn) })
    }

    /** Deletes an update and its line on the history. A line with photos stays as a plain photo entry. */
    fun remove(update: RawRecord, context: WriteContext, role: CollectionRole, history: List<RawRecord>): List<RecordWrite> {
        editor(update, context, role, RecordKinds.problemUpdates.name)
        if (ProblemWrites.run { update.data.present("deletedAt") }) return emptyList()
        val line = line(history, update.data, "timelineEntryId")
        return listOfNotNull(CaseWrites.delete(update, context), line?.let {
            if (strings(it.data, "photoIds").isEmpty()) CaseWrites.delete(it, context)
            else CaseWrites.plainPhoto(it, context, "kind", "event", "text", "lines")
        })
    }

    /**
     * Deleting the problem took its lines off the history, so they are written again when it comes back. An opening line with
     * photos was kept as a plain photo entry, and it says again what was seen.
     */
    private fun bringBack(problem: EditBase, context: WriteContext, history: List<RawRecord>): List<RecordWrite> {
        if (!problem.comesBack) return emptyList()
        val data = problem.row.data
        val added = mutableMapOf<String, RecordWrite.New>()
        val signs = strings(data, "signs").mapNotNull { name -> ProblemSign.entries.firstOrNull { it.name == name } }
        val lines = ProblemWrites.openedLines(signs, ProblemWrites.run { clean(data.string("note")) })
        val opening = line(history, data, "timelineEntryId")
        if (opening == null) {
            added["timelineEntryId"] = ProblemWrites.timeline(data, context, startedOn(data), lines, emptyList())
        }
        val closed = ProblemWrites.run { data.date("closedOn") }
        val outcome = ProblemWrites.run { data.string("outcome") }.let { name -> CloseOutcome.entries.firstOrNull { it.name == name } }
        if (closed != null && outcome != null && line(history, data, "closedTimelineEntryId") == null)
            added["closedTimelineEntryId"] = ProblemWrites.timeline(data, context, closed, ProblemWrites.closedLines(outcome), emptyList())
        val pointers = added.flatMap { (field, entry) -> data.setEdits(field, JsonPrimitive(entry.record.key.id)) }
        return problem.writes(listOf(RecordWrite.Edit(problem.row.key, pointers)), context) + added.values +
            listOfNotNull(opening?.let { rewrite(it, context, lines, startedOn(data)) })
    }

    private fun rewrite(line: RawRecord, context: WriteContext, lines: List<ProblemWrites.Line>, day: LocalDate): RecordWrite {
        val moment = if (today(context) == day) context.now else day.atTime(12, 0).toInstant(context.zone)
        return CaseWrites.edit(line, context, listOf(
            "text" to JsonPrimitive(lines.joinToString("\n") { it.english }), "lines" to JsonArray(lines.map { it.json() }),
            "occurredAt" to JsonPrimitive(ProblemWrites.stamp(moment, context.zone.offsetAt(moment))),
        ))
    }

    private fun lines(form: UpdateForm) = ProblemWrites.updateLines(
        UpdateTrend.entries.firstOrNull { it.name == form.trend }, form.did.distinct().mapNotNull(::known), ProblemWrites.clean(form.note),
    )

    private fun known(name: String) = UpdateAction.entries.firstOrNull { it.name == name }

    private fun line(history: List<RawRecord>, record: JsonObject, field: String) = ProblemWrites.run {
        val id = record.string(field) ?: return@run null
        history.firstOrNull { it.key.id.equals(id, ignoreCase = true) && !it.data.present("deletedAt") }
    }

    fun id(record: JsonObject) = ProblemWrites.run { record.string("id") }

    /** The plant the stored [problem] is on. */
    fun plantId(problem: JsonObject) = ProblemWrites.run { problem.string("subjectId") }

    /** The day the stored [problem] began, which no update can be before. */
    fun startedOn(problem: JsonObject) = ProblemWrites.run { problem.date("startedOn") } ?: LocalDate(1, 1, 1)

    private fun today(context: WriteContext) = context.now.toLocalDateTime(context.zone).date

    private fun strings(record: JsonObject, field: String) =
        (record.webField(field) as? JsonArray).orEmpty().filterIsInstance<JsonPrimitive>().filter { it.isString }.map { it.content }

    private fun editor(record: RawRecord, context: WriteContext, role: CollectionRole, kind: String = RecordKinds.problems.name) {
        require(record.key.space == context.space && context.space.owner == RecordOwner.Collection)
        require(record.key.kind == kind)
        require(role == CollectionRole.Editor) { "This role cannot change a problem." }
    }
}
