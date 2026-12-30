package app.stikling.core.pests

import app.stikling.core.measurements.*
import app.stikling.core.model.*
import app.stikling.core.plantform.formText
import app.stikling.core.storage.*
import app.stikling.core.sync.CollectionRole
import app.stikling.core.sync.HelperSync
import app.stikling.core.today.*
import kotlinx.datetime.LocalDate
import kotlinx.datetime.toLocalDateTime
import kotlinx.serialization.json.*

/** Writes from PestFoundService and the two photo additions that are not on CaseWrites. No photo is deleted. */
class PestWrites(
    private val context: WriteContext,
    private val role: CollectionRole,
    private val english: (String) -> String = { name -> Pest.entries.firstOrNull { it.name == name }?.let(CaseWrites::pestEnglish) ?: name },
) {
    private val today get() = context.now.toLocalDateTime(context.zone).date

    private fun check(row: RawRecord, kind: String) {
        require(context.space.owner == RecordOwner.Collection && row.key.kind == kind && row.key.space == context.space)
        require(HelperSync.maySend("pestCases", "{}", context.createdBy.orEmpty(), role)) { "Only an editor may change a case." }
        require(row.live(context)) { "The record has been deleted." }
        when (kind) {
            "pestCases" -> { row.data.requiredDay("startedOn"); planSteps(row.data.webField("planSteps")) }
            "pestTreatments" -> row.data.requiredDay("occurredOn")
        }
    }

    private fun checkedCase(case: RawRecord): FoundCase {
        check(case, "pestCases")
        return FoundCase(case)
    }

    private fun validate(case: FoundCase, picked: List<String> = case.picked) {
        require(CaseWrites.errors(case.form(picked), today).isEmpty()) { "The case is not valid." }
    }

    private fun matching(case: RawRecord, plant: String, lines: List<RawRecord>): List<RawRecord> =
        lines.scoped(context, "timeline").filter { row ->
            val d = row.data
            row.live(context) && d.idAt("subjectId") == plant && d.idAt("pestCaseId") == case.key.id &&
                (d.webField("event") as? JsonPrimitive)?.takeIf { it.isString }?.let {
                    DotNetEnum.parse(it.content, TimelineEvent.entries)
                } == TimelineEvent.Pest && d.idAt("pestTreatmentId") == null
        }.map { Triple(it, it.data.instant("occurredAt", context), it.data.instant("createdAt", context)) }
            .sortedWith(compareByDescending<Triple<RawRecord, kotlin.time.Instant, kotlin.time.Instant>> { it.second }
                .thenByDescending { it.third }).map { it.first }

    private fun takeOff(case: RawRecord, plant: String, lines: List<RawRecord>) = matching(case, plant, lines).map { line ->
        if (line.data.ids("photoIds").isEmpty()) remove(line, context)
        else edit(line, buildJsonObject {
            put("kind", "Photo"); for (key in listOf("event", "text", "lines", "pestCaseId")) put(key, JsonNull)
        }, context, firstSave = false)
    }

    private fun history(pest: String, key: String, what: String? = null): ProblemWrites.Line {
        val args = buildList {
            add(ProblemWrites.arg(enum = "Pest.$pest")); if (what != null) add(ProblemWrites.arg(text = what))
        }
        val label = english(pest)
        val lower = label.replaceFirstChar { it.lowercaseChar() }
        val text = if (Pest.entries.none { it.name == pest }) key else when (key) {
            "PestFound" -> "$label found"
            "PestChecked" -> "Checked for $lower"
            "PestTreatedWith" -> "Treated for $lower: $what"
            else -> "Treated for $lower"
        }
        return ProblemWrites.Line(key, text, args)
    }

    private fun entry(case: RawRecord, plant: String, day: LocalDate, line: ProblemWrites.Line,
                      photos: List<String> = emptyList(), treatment: String? = null, c: WriteContext = context): RecordWrite.New {
        // Problem entries and pest entries have the same shape. Only the event and pest links differ.
        require(day.year in 1..9999) { "A history date must fit DateOnly." }
        val made = ProblemWrites.timeline(buildJsonObject { put("subjectId", plant) }, c, day, listOf(line), photos)
        val fields = made.record.data.toMutableMap()
        fields["event"] = JsonPrimitive("Pest"); fields["pestCaseId"] = JsonPrimitive(case.key.id)
        fields["pestTreatmentId"] = ProblemWrites.str(treatment)
        return RecordWrite.New(RawRecord.read(c.space, "timeline", JsonObject(fields).toString()))
    }

    // Only copy service changes back. Preserve the raw spellings, unknown fields and timestamp offset.
    private fun rebase(original: RawRecord, view: RawRecord, change: RecordWrite.Edit): RecordWrite.Edit {
        val after = view.edit(change.edits).data
        val before = view.data
        return edit(original, JsonObject(after.filter { (k,v) -> k != "updatedAt" && v != before[k] }), context)
    }

    /** Mark once, on the given day, including the case changes already implemented by CaseWrites.seen. */
    fun mark(case: RawRecord, plantId: String, on: LocalDate): List<RecordWrite> {
        val p = checkedCase(case)
        val plant = id(plantId)
        if (plant in p.found) return emptyList()
        validate(p, if (p.scope == "PickedPlants" && plant !in p.picked) p.picked + plant else p.picked)
        val view = p.view()
        val writes = CaseWrites.seen(view, context, role, listOf(plant), emptyList(), emptyList(), emptyList())
        val key = (writes.first() as RecordWrite.New).record.key.id
        return listOf(entry(case, plant, on, history(p.pest, "PestFound"), c = context.copy(newId = { key })),
            rebase(case, view, writes.last() as RecordWrite.Edit))
    }

    /** Unmark repairs any orphaned history and always touches the case, even if the mark was absent. */
    fun unmark(case: RawRecord, plantId: String, lines: List<RawRecord>): List<RecordWrite> {
        val p = checkedCase(case); val plant = id(plantId)
        validate(p)
        val found = p.found.toMutableList()
        val changed = found.remove(plant)
        return takeOff(case, plant, lines) + edit(case, buildJsonObject {
            if (changed) put("foundOnPlantIds", stringArray(found))
        }, context)
    }

    /** Only monitoring cases can resume. Returning to active stops the old plan even if its steps are complete. */
    fun resume(case: RawRecord): List<RecordWrite> {
        val p = checkedCase(case)
        if (p.status != "Monitoring") return emptyList()
        validate(p)
        val view = p.view()
        return listOf(rebase(case, view, CaseWrites.treatAgain(view, context, role, emptyList()) as RecordWrite.Edit))
    }

    /**
     * Reconcile a caller's full case draft with the original sightings. Supply the actual stored row (or null for
     * an absent record), and live and deleted plant candidates. An existing row keeps fields missing from the draft.
     */
    fun save(draft: RawRecord, stored: RawRecord?, foundBefore: List<String>, plants: List<RawRecord>,
             lines: List<RawRecord>): List<RecordWrite> {
        val p = checkedCase(draft)
        validate(p)
        require(stored == null || stored.key == draft.key)
        val known = plants.scoped(context, "plants").filter { it.live(context) }.map { it.key.id }.toSet()
        val before = foundBefore.map(::id)
        val wanted = p.found.filter { (p.scope != "PickedPlants" || it in p.picked) && (it in known || it in before) }.distinct()
        val isNew = stored == null || !stored.live(context)
        val day = if (isNew) p.started else today
        val values = caseKeys.associateWith { key ->
            if (key == "foundOnPlantIds") stringArray(wanted) else caseValue(p.data, key)
        }
        fun forWrite(key: String, value: JsonElement) =
            if (key == "planSteps") planSteps(value, context.newId) else value
        val first: RecordWrite = if (stored == null) {
            val stamped = draft.edit(edit(draft, JsonObject(emptyMap()), context).edits).data
            val body = buildJsonObject {
                for ((key, value) in values) put(key, forWrite(key, value))
                put("id", draft.key.id)
                for (key in baseKeys.drop(1)) put(key, stamped.webField(key) ?: JsonNull)
                for ((key, value) in p.data) if ((caseKeys + baseKeys).none { it.isWebField(key) }) put(key, value)
            }
            RecordWrite.New(RawRecord.read(context.space, "pestCases", body.toString()))
        } else {
            // Compare effective values, not JSON spellings. Never let a shadowed alias in the submitted draft win.
            val old = stored.data
            val fields = buildJsonObject {
                for ((key, value) in values) {
                    if ((key == "foundOnPlantIds" || p.data.webField(key) != null) && value != caseValue(old, key))
                        put(key, forWrite(key, value))
                }
                if (!stored.live(context)) put("deletedAt", JsonNull)
            }
            edit(stored, fields, context)
        }
        return buildList {
            add(first)
            for (plant in wanted.filterNot { it in before }) add(entry(draft, plant, day, history(p.pest, "PestFound")))
            for (plant in before.filterNot { it in wanted }.distinct()) addAll(takeOff(draft, plant, lines))
        }
    }

    /** A check or treatment with pictures has its own new history line. Repeated photo ids are retained here. */
    fun addLine(case: RawRecord, treatment: RawRecord, plantId: String, photos: List<String>): List<RecordWrite> {
        check(case, "pestCases")
        check(treatment, "pestTreatments")
        if (photos.isEmpty()) return emptyList()
        val p = case.data.enumName("pest", Pest.entries)
        val d = treatment.data
        val kind = d.enumName("kind", PestTreatmentKind.entries)
        val what = formText(d.text("what"))
        val line = when {
            kind == "Checked" -> history(p, "PestChecked")
            what != null -> history(p, "PestTreatedWith", what)
            else -> history(p, "PestTreated")
        }
        return listOf(entry(case, id(plantId), d.requiredDay("occurredOn"), line, photos, treatment.key.id))
    }

    /** Add distinct photos to the newest eligible found line, creating one on the case start day only if needed. */
    fun addToFoundLine(case: RawRecord, plantId: String, photos: List<String>, lines: List<RawRecord>): List<RecordWrite> {
        check(case, "pestCases")
        if (photos.isEmpty()) return emptyList()
        val plant = id(plantId)
        val incoming = photos.map { requireNotNull(app.stikling.core.sync.guid(it)) }.distinct()
        val found = matching(case, plant, lines).firstOrNull()
        if (found != null) {
            val existing = found.data.ids("photoIds")
            val added = incoming.filterNot { it in existing }
            if (added.isEmpty()) return emptyList()
            return listOf(edit(found, buildJsonObject { put("photoIds", stringArray(existing + added)) }, context, firstSave = false))
        }
        return listOf(entry(case, plant, case.data.requiredDay("startedOn"),
            history(case.data.enumName("pest", Pest.entries), "PestFound"), incoming))
    }
}
