package app.stikling.core.problems

import app.stikling.core.storage.webField
import app.stikling.core.feeds.FeedScreenRules
import app.stikling.core.feeds.enumValue
import app.stikling.core.care.SubjectType
import app.stikling.core.care.TimelineEntry
import app.stikling.core.care.TimelineKind
import app.stikling.core.model.PestCase
import app.stikling.core.model.PestTreatment
import app.stikling.core.model.PestTreatmentKind
import app.stikling.core.model.Plant
import app.stikling.core.model.Problem
import app.stikling.core.plants.PlantPicture
import app.stikling.core.model.ProblemUpdate
import app.stikling.core.model.historyLines
import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.RecordSpace
import app.stikling.core.storage.RecordStore
import app.stikling.core.sync.RecordKinds
import app.stikling.core.sync.guid
import app.stikling.core.sync.timestamp
import app.stikling.core.today.PestCaseView
import app.stikling.core.today.Mentions
import app.stikling.core.today.PestService
import app.stikling.core.today.ProblemWrites
import app.stikling.core.today.Places
import app.stikling.core.today.TodayData
import app.stikling.core.today.TodayLoader
import app.stikling.core.today.day
import app.stikling.core.today.lookAgainGap
import app.stikling.core.today.sortName
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlin.time.Instant

/** One ingredient of a recipe, or of the copy a treatment keeps. The units are the stored names. */
data class IngredientRead(val name: String, val amount: String?, val unit: String, val per: String, val perUnit: String)

/** The recipe that was actually chosen, including ingredient fields this version does not display. */
class RecipeRead private constructor(val snapshot: JsonObject) {
    val id = requireNotNull(guid(snapshot.string("id")))
    val name = snapshot.string("name")?.trim().orEmpty()
    val ingredients = snapshot.objects("ingredients").map(::readIngredient)
    val method = snapshot.string("method")
    val daysBeforeEating = snapshot.number("daysBeforeEating")

    companion object {
        /** Store only the fields a treatment copies, never the whole catalogue. */
        fun capture(fields: JsonObject) = RecipeRead(JsonObject(
            listOf("id", "name", "ingredients", "method", "daysBeforeEating").mapNotNull { name ->
                (if (name == "id") fields["id"] else fields.webField(name))?.let { name to it }
            }.toMap(),
        ))
    }
}

data class PlanStepRead(val id: String, val daysAfter: Int, val what: String?, val recipeId: String?, val notes: String?)

data class PlanRead(val id: String, val name: String, val steps: List<PlanStepRead>, val repeatAfterDays: Int?)

data class TreatmentRead(
    val treatment: PestTreatment, val what: String?, val notes: String?, val recipeId: String?,
    val ingredients: List<IngredientRead>, val isRelease: Boolean, val newTrap: Boolean, val photos: Int,
    val treatedPlantIds: List<String>? = null,
    /** The records named with an @ in its notes, as they were saved with it. */
    val mentions: List<JsonObject> = emptyList(),
)

/** A photo taken for a case, and the treatment or check it was taken with, if any. */
data class CasePhoto(
    val id: String, val plant: Plant, val treatmentId: String?, val takenAt: Instant?, val description: String?,
) {
    /** The picture shown when a thumbnail on the case is opened. */
    fun picture(plantName: String) = PlantPicture(id, takenAt, listOfNotNull(plantName, description).joinToString(" · "))
}

data class CaseRead(
    val view: PestCaseView, val notes: String?, val resolvedOn: LocalDate?, val planId: String?,
    val steps: List<PlanStepRead>, val treatments: List<TreatmentRead>,
    /** The photos on the plants' histories that were taken for this case, the newest line first. */
    val photos: List<CasePhoto>,
    /** The case as it is stored, which its form keeps to know what is changed somewhere else meanwhile. */
    val stored: JsonObject,
) {
    val id get() = view.case.id
    val treated get() = treatments.any { !it.treatment.skipped && it.treatment.kind == PestTreatmentKind.Treated }
}

data class UpdateRead(
    val id: String, val occurredOn: LocalDate, val trend: String?, val did: List<String>, val note: String?,
    val lookAgainOn: LocalDate?, val createdAt: Instant,
    /** The ids of the photos on the history line it wrote. */
    val photoIds: List<String>,
    /** The update as it is stored, which its form keeps to know what is changed somewhere else meanwhile. */
    val stored: JsonObject,
)

data class ProblemRead(
    val problem: Problem, val plant: Plant?, val note: String?, val outcome: String?, val updates: List<UpdateRead>,
    /** How many days after its newest word the next look was asked for, as one of the choices, or null. */
    val lookAgainGap: Int?,
    /** The ids of the photos on the lines for when it was opened and when it was over. */
    val openedPhotoIds: List<String>, val closedPhotoIds: List<String>,
    val stored: JsonObject,
    /** What happened to the plant in the days before it started, the oldest first. Null once the problem is over. */
    val leadUp: List<LeadUpItem>? = null,
    /** The plant as it is stored, for the question about marking it as died when the problem ends that way. */
    val plantStored: JsonObject? = null,
    /** Live photos belonging to the plant (not reference photos), in the order of its problem journal. */
    val journalPhotos: List<PlantPicture> = emptyList(),
    val changes: List<ProblemLogLine.Change> = emptyList(),
) {
    /** The same ordered lines drive both the page and its photo album. */
    val journal: List<ProblemLogLine> by lazy { problemLog(this) }
    val id get() = problem.id
    val isOpen get() = problem.closedOn == null
}

/** Everything the pest and problem screens show, read in one go. */
data class ProblemBook(
    val today: LocalDate,
    /** Open and closed cases, the newest first. */
    val cases: List<CaseRead>,
    /** Open and closed problems that are not deleted, the newest first. */
    val problems: List<ProblemRead>,
    /** Every plant that is not deleted, in name order. */
    val plants: List<Plant>,
    val places: Places,
    val recipes: List<RecipeRead>,
    val plans: List<PlanRead>,
    val neighbours: (PestCase) -> List<CaseNeighbour> = { emptyList() },
    /** What the symptom check knows about a plant, by its id. Null for a plant that is gone. It takes some working out. */
    val symptoms: (plantId: String) -> SymptomContext? = { null },
)

/**
 * Reads the pest and problem records. Any record that can't be read fails the whole read, so nothing is shown or
 * written from half the records.
 */
class ProblemReader(
    private val store: RecordStore,
    private val space: RecordSpace,
    private val person: RecordSpace,
    private val zone: TimeZone,
) {
    suspend fun load(today: LocalDate, language: String): ProblemBook =
        ProblemReader(ProblemBookRows(store), space, person, zone).read(today, language)

    private suspend fun read(today: LocalDate, language: String): ProblemBook {
        val data: TodayData = TodayLoader(store, person).load(space, today, zone)

        val rawCases = raw(RecordKinds.pestCases.name)
        val rawTreatments = raw(RecordKinds.pestTreatments.name)
        val rawProblems = raw(RecordKinds.problems.name)
        val rawUpdates = raw(RecordKinds.problemUpdates.name)
        val rawPlants = raw(RecordKinds.plants.name)
        val linePhotos = mutableMapOf<String, MutableSet<String>>()
        val entryPhotos = mutableMapOf<Triple<SubjectType, String, String>, List<String>>()
        val caseLines = mutableMapOf<String, MutableList<JsonObject>>()
        // Today already decoded these entries. Keep the saved translation parts of eligible changes only.
        val problemPlantIds = data.problems.asSequence().filterNot { it.isDeleted }.map { it.subjectId }.toHashSet()
        val plain = data.entries.asSequence().filter {
            it.subjectId in problemPlantIds && !it.isDeleted && it.subjectType == SubjectType.Plant &&
                it.kind == TimelineKind.Change && it.event == null
        }.associateBy { it.id }
        val changesByPlant = mutableMapOf<String, MutableList<ProblemLogLine.Change>>()
        for (entry in store.list(space, RecordKinds.timeline.name)) {
            val fields = entry.data
            if (fields.string("deletedAt") != null) continue
            plain[entry.key.id]?.let { change ->
                changesByPlant.getOrPut(change.subjectId) { mutableListOf() } +=
                    ProblemLogLine.Change(change, change.occurredAt.day(zone), historyLines(fields))
            }
            val photos = fields.strings("photoIds")
            if (photos.isNotEmpty()) {
                val subject = guid(fields.string("subjectId"))
                val type = ProblemWrites.historySubjectType(fields)
                if (subject != null && type != null) entryPhotos[Triple(type, subject, entry.key.id)] = photos
            }
            fields.string("pestTreatmentId")?.let { linePhotos.getOrPut(it.lowercase()) { mutableSetOf() } += photos }
            if (photos.isNotEmpty()) fields.string("pestCaseId")?.let { caseLines.getOrPut(it.lowercase()) { mutableListOf() } += fields }
        }
        val stored = if (caseLines.isEmpty()) emptyMap() else live(RecordKinds.photos.name).associate { it.key.id to it.data }
        val plants = data.plants.filterNot { it.isDeleted }.sortedBy { it.sortName(language) }
        val plantsById = plants.associateBy { it.id }

        val treatments = data.pestTreatments.filterNot { it.isDeleted }
            .sortedWith(compareByDescending<PestTreatment> { it.occurredOn }.thenByDescending { it.createdAt })
            .groupBy { it.caseId }
        val recipes = live(RecordKinds.treatmentRecipes.name).map { RecipeRead.capture(it.data) }
            .sortedBy { it.name.sortName(language) }
        val recipeNames = recipes.associate { it.id.lowercase() to it.name }
        val cases = PestService.describe(data, today, language, closed = true).map { view ->
            val fields = rawCases.getValue(view.case.id)
            CaseRead(
                view, fields.string("notes"), fields.day("resolvedOn"), fields.string("planId"),
                fields.objects("planSteps").map(::step).map { named(it, recipeNames) },
                treatments[view.case.id].orEmpty().map { treatment ->
                    val row = rawTreatments.getValue(treatment.id)
                    TreatmentRead(
                        treatment, row.string("what"), row.string("notes"), row.string("recipeId"),
                        row.objects("ingredients").map(::readIngredient), row.flag("isRelease"), row.flag("newTrap"),
                        linePhotos[treatment.id]?.size ?: 0,
                        (row.webField("treatedPlantIds") as? JsonArray)?.map { it.jsonPrimitive.content.lowercase() },
                        Mentions.stored(row),
                    )
                },
                photos(caseLines[view.case.id].orEmpty(), plantsById, stored),
                fields,
            )
        }

        val leadUp = ProblemLeadUp(
            data, store.list(space, RecordKinds.timeline.name), store.list(space, RecordKinds.careLogs.name),
            store.list(space, RecordKinds.ownCareKinds.name), store.list(space, RecordKinds.placeReadings.name), zone,
        )
        val updates = data.problemUpdates.filterNot { it.isDeleted }.groupBy { it.problemId }
        val problems = data.problems.filterNot { it.isDeleted }
            .sortedWith(compareByDescending<Problem> { it.startedOn }.thenByDescending { it.createdAt })
            .map { problem ->
                val fields = rawProblems.getValue(problem.id)
                val type = ProblemWrites.historySubjectType(fields)
                fun photosOf(record: JsonObject, line: String): List<String> {
                    val id = guid(record.string(line)) ?: return emptyList()
                    return type?.let { entryPhotos[Triple(it, problem.subjectId, id)] }.orEmpty()
                }
                ProblemRead(
                    problem, plantsById[problem.subjectId], fields.string("note"), fields.closedOutcome()?.name,
                    updates[problem.id].orEmpty()
                        .sortedWith(compareByDescending<ProblemUpdate> { it.occurredOn }
                            .thenByDescending { it.createdAt })
                        .map { update ->
                            val row = rawUpdates.getValue(update.id)
                            UpdateRead(
                                update.id, update.occurredOn, row.string("trend"), row.strings("did"),
                                row.string("note"), update.lookAgainOn, update.createdAt,
                                photosOf(row, "timelineEntryId"), row,
                            )
                        },
                    lookAgainGap(problem, updates[problem.id].orEmpty()),
                    photosOf(fields, "timelineEntryId"), photosOf(fields, "closedTimelineEntryId"), fields,
                    plantsById[problem.subjectId]?.takeIf { problem.closedOn == null }?.let { leadUp.of(problem, it) },
                    plantsById[problem.subjectId]?.let { plant -> rawPlants[plant.id] },
                    changes = if (type != SubjectType.Plant) emptyList() else
                        changesByPlant[problem.subjectId].orEmpty().filter {
                            it.day >= problem.startedOn && it.day <= (problem.closedOn ?: today)
                        },
                )
            }

        val ordered = problems.associate { it.id to it.photoOrder() }
        val wanted = ordered.values.flatten().toSet()
        val journalRows = when {
            wanted.isEmpty() -> emptyMap()
            caseLines.isNotEmpty() -> stored
            else -> live(RecordKinds.photos.name).asSequence().filter { it.key.id in wanted }.associate { it.key.id to it.data }
        }
        val withPhotos = problems.map { row ->
            if (ProblemWrites.historySubjectType(row.stored) != SubjectType.Plant) return@map row
            val photos = ordered.getValue(row.id).mapNotNull { id ->
                val data = journalRows[id] ?: return@mapNotNull null
                if (data.flag("isReference") || ProblemWrites.historySubjectType(data) != SubjectType.Plant ||
                    guid(data.string("subjectId")) != row.problem.subjectId) return@mapNotNull null
                PlantPicture(id, timestamp(data.string("takenAt"), zone), data.string("description")?.takeIf { it.isNotBlank() })
            }
            if (photos.isEmpty()) row else row.copy(journalPhotos = photos)
        }
        val plans = live(RecordKinds.treatmentPlans.name).map { row ->
            val fields = row.data
            PlanRead(
                row.key.id, fields.string("name")?.trim().orEmpty(), fields.objects("steps").map(::step),
                fields.number("repeatAfterDays"),
            )
        }.sortedBy { it.name.sortName(language) }
        val needs = store.list(space, RecordKinds.plants.name).associate { it.key.id to PlantNeeds.of(it.data) }
        val nearby by lazy { CaseNeighbourhood(plants, data.places, data.pestCases, data.pestTreatments, language) }
        return ProblemBook(today, cases, withPhotos, plants, data.places, recipes, plans, { nearby.of(it) }) { id ->
            plantsById[id]?.let { SymptomGathering.of(it, needs.getValue(it.id), data, today, zone) }
        }
    }

    private suspend fun raw(kind: String) = store.list(space, kind).associate { it.key.id to it.data }

    private suspend fun live(kind: String): List<RawRecord> =
        store.list(space, kind).filter { it.data.string("deletedAt") == null }

    /** The photos on the [lines] of a case, each once. Those of a plant that is gone, and photos that are gone, are left out. */
    private fun photos(lines: List<JsonObject>, plants: Map<String, Plant>, stored: Map<String, JsonObject>): List<CasePhoto> {
        fun at(line: JsonObject, name: String) = timestamp(line.string(name), zone) ?: Instant.DISTANT_PAST
        return lines.sortedWith(compareByDescending<JsonObject> { at(it, "occurredAt") }.thenByDescending { at(it, "createdAt") })
            .flatMap { line ->
                val plant = plants[line.string("subjectId")?.lowercase()] ?: return@flatMap emptyList()
                line.strings("photoIds").mapNotNull { rawId ->
                    val id = guid(rawId) ?: return@mapNotNull null
                    val photo = stored[id] ?: return@mapNotNull null
                    CasePhoto(id, plant, guid(line.string("pestTreatmentId")), timestamp(photo.string("takenAt"), zone),
                        photo.string("description")?.trim()?.takeIf(String::isNotEmpty))
                }
            }.distinctBy { it.id }
    }

    /** A step with no name of its own goes by its recipe's, which is what the web writes there when one is picked. */
    private fun named(step: PlanStepRead, recipeNames: Map<String, String>) =
        if (!step.what.isNullOrBlank()) step else step.copy(what = recipeNames[step.recipeId])

    private fun step(fields: JsonObject) = PlanStepRead(
        fields.string("id")?.lowercase().orEmpty(), fields.number("daysAfter") ?: 0, fields.string("what"),
        fields.string("recipeId")?.lowercase(), fields.string("notes"),
    )
}

/** ProblemService.Log: opening first and closing last on their day; observations and changes share a time order. */
sealed class ProblemLogLine(
    val day: LocalDate, internal val rank: Int, internal val at: Instant, val photoIds: List<String>, val key: String,
) {
    class Opened(row: ProblemRead) :
        ProblemLogLine(row.problem.startedOn, 0, row.problem.createdAt, row.openedPhotoIds, "opening")
    class Observation(val update: UpdateRead) :
        ProblemLogLine(update.occurredOn, 1, update.createdAt, update.photoIds, "observation:${update.id}")
    class Change(val entry: TimelineEntry, day: LocalDate, val lines: List<JsonObject>) :
        ProblemLogLine(day, 1, entry.occurredAt, emptyList(), "change:${entry.id}")
    class Closed(day: LocalDate, photos: List<String>) :
        ProblemLogLine(day, 2, Instant.DISTANT_FUTURE, photos, "closing")
}

private fun problemLog(row: ProblemRead): List<ProblemLogLine> = buildList<ProblemLogLine> {
    add(ProblemLogLine.Opened(row))
    row.updates.asReversed().forEach { add(ProblemLogLine.Observation(it)) }
    addAll(row.changes)
    row.problem.closedOn?.let { add(ProblemLogLine.Closed(it, row.closedPhotoIds)) }
}.sortedWith(compareBy(ProblemLogLine::day, ProblemLogLine::rank, ProblemLogLine::at))

private fun ProblemRead.photoOrder(): List<String> = journal.flatMap { it.photoIds }.mapNotNull(::guid).distinct()

/** Display the same dose and water units as the catalogue. Never rewrite the raw ingredients to format a label. */
fun readIngredient(fields: JsonObject): IngredientRead {
    fun unit(key: String, allowed: List<String>) = try {
        fields.enumValue(key, allowed).jsonPrimitive.content.takeIf { it in allowed }
    } catch (_: IllegalArgumentException) { null }
    val dose = unit("unit", FeedScreenRules.doseUnits)
    val water = unit("perUnit", FeedScreenRules.waterUnits)
    val amount = (fields.webField("amount") as? JsonPrimitive)?.takeIf { it.content != "null" }?.content
    return IngredientRead(fields.string("name").orEmpty(), amount?.takeIf { dose != null && water != null },
        dose.orEmpty(), (fields.webField("per") as? JsonPrimitive)?.content ?: "1", water.orEmpty())
}

/** The summary and its details use the same rows. The next load reads the store afresh. */
private class ProblemBookRows(private val store: RecordStore) : RecordStore by store {
    private val rows = mutableMapOf<Pair<RecordSpace, String>, List<RawRecord>>()

    override suspend fun list(space: RecordSpace, kind: String): List<RawRecord> =
        rows[space to kind] ?: store.list(space, kind).also { rows[space to kind] = it }
}

internal fun JsonObject.string(key: String) = (webField(key) as? JsonPrimitive)?.takeIf { it.isString }?.content
internal fun JsonObject.number(key: String) = (webField(key) as? JsonPrimitive)?.takeIf { !it.isString }?.intOrNull
internal fun JsonObject.flag(key: String) = (webField(key) as? JsonPrimitive)?.booleanOrNull == true
internal fun JsonObject.day(key: String) = string(key)?.let(LocalDate::parse)
internal fun JsonObject.items(key: String): List<JsonElement> = (webField(key) as? JsonArray).orEmpty()
internal fun JsonObject.objects(key: String) = items(key).filterIsInstance<JsonObject>()
internal fun JsonObject.strings(key: String) =
    items(key).filterIsInstance<JsonPrimitive>().filter { it.isString }.map { it.content }
