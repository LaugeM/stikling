package app.stikling.core.search

import app.stikling.core.care.CareKind
import app.stikling.core.care.SubjectType
import app.stikling.core.care.TimelineKind
import app.stikling.core.storage.webField
import app.stikling.core.model.*
import app.stikling.core.names.PlantNames
import app.stikling.core.plants.PlantPicture
import app.stikling.core.plants.countedTags
import app.stikling.core.plants.isDeletedForSearch
import app.stikling.core.plants.normalizeTags
import app.stikling.core.pots.LibraryPot
import app.stikling.core.storage.RecordOwner
import app.stikling.core.storage.RecordSpace
import app.stikling.core.storage.RecordStore
import app.stikling.core.storage.select
import app.stikling.core.sync.RecordKinds
import app.stikling.core.sync.guid
import app.stikling.core.sync.string
import app.stikling.core.sync.timestamp
import app.stikling.core.today.Places
import app.stikling.core.today.careLogFields
import app.stikling.core.today.displayName
import kotlin.time.Clock
import kotlin.time.Instant
import app.stikling.core.measurements.EntryMeasure
import app.stikling.core.measurements.MeasurementAmount
import app.stikling.core.measurements.MeasurementForm
import app.stikling.core.timeline.HistoryWrites
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.atTime
import kotlinx.datetime.TransitionHandler
import kotlinx.datetime.toInstant
import kotlinx.datetime.toLocalDateTime
import kotlinx.serialization.json.*

private const val RESERVOIR_READING_ID = "3271b0ba-716f-4e1d-9872-565911c5d149"

private fun measuredRow(values: List<EntryMeasure>, danish: Boolean) = HistoryWrites.measuredLine(values.map {
    HistoryWrites.Held(it.kind, it.name.orEmpty(), it.length, MeasurementAmount.readStored(it.value))
}, danish)

/** Loaded search index alongside the cover photos for plants and propagations. */
class SearchCatalog(
    val index: SearchIndex,
    /** Cover photo by plant or propagation id, chosen the same way as the list screens. */
    val covers: Map<String, PlantPicture>,
)

/**
 * Loads one collection's searchable records once into an in-memory [SearchCatalog].
 */
class SearchLoader(
    private val store: RecordStore,
    private val space: RecordSpace,
    private val zone: TimeZone,
    private val now: () -> Instant = Clock.System::now,
    /** What the app wrote in the history of a plant or a propagation, in the reader's language. It is saved in English. */
    private val written: (SubjectType, saved: String?, lines: List<JsonObject>, TimelineEvent?) -> String? =
        { _, saved, _, _ -> saved },
    /** A pot's name with its size, in the reader's language and unit. */
    private val potTitle: (LibraryPot) -> String = { it.name.orEmpty() },
    /** What people call a plant, which finds it too. */
    private val everyday: (genus: String?, species: String?, cultivar: String?) -> String? = { _, _, _ -> null },
) {
    init {
        require(space.owner == RecordOwner.Collection)
    }

    suspend fun load(language: String): SearchCatalog {
        val currentNow = now()
        val today = currentNow.toLocalDateTime(zone).date
        val reader = RecordReader(zone)

        val places = Places(store.list(space, RecordKinds.places.name).mapNotNull { raw ->
            try {
                reader.decode<Place>(raw.data, keepMerges = true)
            } catch (_: IllegalArgumentException) {
                null
            }
        })

        val textFields = live(RecordKinds.ownFields.name) { id, data ->
            val kind = data.text("kind")
            val name = data.text("name") ?: return@live null
            when {
                kind.equals("Text", true) -> SearchOwnField(id, name, isChoice = false, holdsLink = data.flag("isLink"))
                kind.equals("Choice", true) -> SearchOwnField(id, name, isChoice = true, holdsLink = false)
                else -> null
            }
        }

        // Removed kinds too, so their entries show the last name they had
        val ownCareKinds = store.select(space, RecordKinds.ownCareKinds.name) { record ->
            record.data.text("name")?.let { record.key.id to it }
        }.toMap()

        val plants = live(RecordKinds.plants.name) { id, data -> readPlant(id, data) }
        val propagations = live(RecordKinds.propagations.name) { id, data -> readPropagation(id, data) }

        val photos = live(RecordKinds.photos.name) { id, data ->
            if (data.flag("isReference")) return@live null
            val subjectId = guid(data.text("subjectId")) ?: return@live null
            val subjectType = data.text("subjectType")
            if (subjectType != null &&
                !subjectType.equals("Plant", true) &&
                !subjectType.equals("Propagation", true)
            ) {
                return@live null
            }
            subjectId to PlantPicture(id, timestamp(data.text("takenAt"), zone), data.text("description"))
        }.groupBy({ it.first }, { it.second })

        val covers = buildMap {
            for (row in plants) {
                val list = photos[row.plant.id].orEmpty().sortedByDescending { it.takenAt }
                val cover = list.firstOrNull { it.id == row.coverPhotoId } ?: list.firstOrNull()
                if (cover != null) put(row.plant.id, cover)
            }
            for (row in propagations) {
                val list = photos[row.propagation.id].orEmpty().sortedByDescending { it.takenAt }
                val cover = list.firstOrNull { it.id == row.coverPhotoId } ?: list.firstOrNull()
                if (cover != null) put(row.propagation.id, cover)
            }
        }

        val docs = mapOf(
            SearchKind.Place to placeDocs(places, language),
            SearchKind.Plant to plants.map { plantDoc(it, textFields, language) },
            SearchKind.Propagation to propagations.map { propagationDoc(it, language) },
            SearchKind.Wish to live(RecordKinds.wishes.name) { id, data -> wishDoc(id, data, language) },
            SearchKind.Pot to live(RecordKinds.pots.name) { id, data -> potDoc(id, data, language) },
            SearchKind.Mix to catalogueDocs(RecordKinds.soilMixes.name, SearchKind.Mix, "SearchUnnamedMix", language),
            SearchKind.Feed to catalogueDocs(RecordKinds.feeds.name, SearchKind.Feed, "SearchUnnamedFeed", language),
            SearchKind.Product to catalogueDocs(RecordKinds.products.name, SearchKind.Product, "SearchUnnamedProduct", language),
            SearchKind.TreatmentRecipe to catalogueDocs(RecordKinds.treatmentRecipes.name, SearchKind.TreatmentRecipe, "SearchUnnamedRecipe", language),
            SearchKind.Tag to tagDocs(plants, language),
        )

        val notes = loadNotes(
            plants = plants,
            propagations = propagations,
            ownCareKinds = ownCareKinds,
            language = language,
            now = currentNow,
            today = today,
        )

        return SearchCatalog(SearchIndex(docs, notes, language), covers)
    }

    private suspend fun <T : Any> live(kind: String, read: (String, JsonObject) -> T?): List<T> =
        store.select(space, kind) { record ->
            val data = record.data
            if (data.isDeletedForSearch()) null else read(record.key.id, data)
        }

    private fun readPlant(id: String, data: JsonObject): PlantData {
        val status = data.enumOrDefault("status", PlantStatus.Active) ?: PlantStatus.Active
        val plant = Plant(
            id = id,
            nickname = data.text("nickname"),
            genus = data.text("genus"),
            species = data.text("species"),
            cultivar = data.text("cultivar"),
            nameQualifier = DotNetEnum.parse(data.text("nameQualifier") ?: "", NameQualifier.entries),
            nameNote = data.text("nameNote"),
            placeId = guid(data.text("placeId")),
            status = status,
            pottedWithPlantId = guid(data.text("pottedWithPlantId")),
            livesElsewhere = data.flag("livesElsewhere"),
            tags = (data.webField("tags") as? JsonArray)?.mapNotNull { it.string }.orEmpty(),
        )
        val ownFields = (data.webField("ownFields") as? JsonObject)?.entries?.mapNotNull { (k, v) ->
            val fieldId = guid(k) ?: return@mapNotNull null
            val text = v.string ?: return@mapNotNull null
            fieldId to text
        }?.toMap().orEmpty()
        return PlantData(
            plant = plant,
            livesWith = data.text("livesWith"),
            collectionNumber = data.text("collectionNumber"),
            notes = data.rawText("notes"),
            ownFields = ownFields,
            coverPhotoId = guid(data.text("coverPhotoId")),
            countedTags = countedTags(data),
        )
    }

    private fun readPropagation(id: String, data: JsonObject): PropagationData {
        val stage = data.enumOrDefault("stage", PropagationStage.Started) ?: PropagationStage.Started
        val type = data.enumOrDefault("type", PropagationType.Cutting) ?: PropagationType.Other
        val medium = data.enumOrDefault("medium", GrowingMedium.Water) ?: GrowingMedium.Other
        val propagation = Propagation(
            id = id,
            nickname = data.text("nickname"),
            genus = data.text("genus"),
            species = data.text("species"),
            cultivar = data.text("cultivar"),
            nameQualifier = DotNetEnum.parse(data.text("nameQualifier") ?: "", NameQualifier.entries),
            nameNote = data.text("nameNote"),
            placeId = guid(data.text("placeId")),
            stage = stage,
            type = type,
            medium = medium,
        )
        return PropagationData(
            propagation = propagation,
            source = data.text("source"),
            collectionNumber = data.text("collectionNumber"),
            notes = data.rawText("notes"),
            coverPhotoId = guid(data.text("coverPhotoId")),
        )
    }

    private fun plantDoc(row: PlantData, textFields: List<SearchOwnField>, language: String): SearchIndex.Doc {
        val plant = row.plant
        val title = plant.displayName(language)
        val botanical = botanicalName(plant)
        val meta = if (plant.livesElsewhere) {
            row.livesWith?.let { SearchStrings.format(language, "SearchLivesWith", it) }
                ?: SearchStrings.format(language, "SearchNotYours")
        } else {
            null
        }
        val item = SearchItem(
            kind = SearchKind.Plant,
            id = plant.id,
            title = title,
            subtitle = subtitle(plant.nickname, botanical),
            meta = meta,
            gone = !plant.inCollection && !plant.livesElsewhere,
            italicTitle = isBotanicalTitle(plant),
        )
        val names = foldNames(title, plant.nickname, plant.genus, plant.species, plant.cultivar, plant.nameNote, botanical, everydayName(plant))
        val extras = mutableListOf<SearchIndex.Extra>()
        for (tag in normalizeTags(plant.tags)) {
            extras += SearchIndex.Extra(containsFolded(tag), SearchStrings.format(language, "SearchTag", tag))
        }
        normalizeCode(row.collectionNumber)?.let { code ->
            extras += SearchIndex.Extra(
                matches = { word -> matchesCode(code, word) },
                reason = SearchStrings.format(language, "SearchNumber", code),
            )
        }
        for (field in textFields) {
            val value = row.ownFields[field.id]
            if (!value.isNullOrBlank()) {
                extras += SearchIndex.Extra(
                    matches = containsFolded(value),
                    reason = "${field.name} ${displayOwnField(field, value)}",
                )
            }
        }
        if (!row.notes.isNullOrBlank()) {
            extras += SearchIndex.Extra(
                matches = containsFolded(row.notes),
                reason = SearchStrings.format(language, "SearchInNotes"),
                isNotes = true,
            )
        }
        return SearchIndex.Doc(item, names, extras)
    }

    private fun propagationDoc(row: PropagationData, language: String): SearchIndex.Doc {
        val propagation = row.propagation
        val title = propagation.displayName(language)
        val botanical = botanicalName(propagation)
        val item = SearchItem(
            kind = SearchKind.Propagation,
            id = propagation.id,
            title = title,
            subtitle = subtitle(propagation.nickname, botanical),
            meta = null,
            gone = !propagation.isActive,
            italicTitle = isBotanicalTitle(propagation),
        )
        val names = foldNames(
            title, propagation.nickname, propagation.genus, propagation.species,
            propagation.cultivar, propagation.nameNote, botanical, row.source, everydayName(propagation),
        )
        val extras = mutableListOf<SearchIndex.Extra>()
        val mediumText = SearchStrings.medium(language, propagation.medium)
        extras += SearchIndex.Extra(
            matches = containsFolded(mediumText),
            reason = SearchStrings.format(language, "SearchMedium", mediumText),
        )
        normalizeCode(row.collectionNumber)?.let { code ->
            extras += SearchIndex.Extra(
                matches = { word -> matchesCode(code, word) },
                reason = SearchStrings.format(language, "SearchNumber", code),
            )
        }
        if (!row.notes.isNullOrBlank()) {
            extras += SearchIndex.Extra(
                matches = containsFolded(row.notes),
                reason = SearchStrings.format(language, "SearchInNotes"),
                isNotes = true,
            )
        }
        return SearchIndex.Doc(item, names, extras)
    }

    private fun everydayName(subject: Subject): String? = everyday(
        subject.genus, PlantNames.speciesToLookUp(subject.species, subject.nameQualifier?.name), subject.cultivar,
    )

    /** One result per tag in use on any plant, also a gone one, written as it was first met. */
    private fun tagDocs(plants: List<PlantData>, language: String): List<SearchIndex.Doc> =
        plants.flatMap { it.countedTags }.groupBy { it.lowercase() }.values.map { uses ->
            val name = uses.first()
            val count = SearchStrings.format(
                language, if (uses.size == 1) "SearchTagPlants_One" else "SearchTagPlants_Other", uses.size,
            )
            SearchIndex.Doc(SearchItem(kind = SearchKind.Tag, id = name, title = name, meta = count), foldNames(name), emptyList())
        }

    private fun wishDoc(id: String, data: JsonObject, language: String): SearchIndex.Doc {
        // Only its names are read into a plant, which writes a botanical name the same way
        val wish = Plant(
            id = id,
            genus = data.text("genus"),
            species = data.text("species"),
            cultivar = data.text("cultivar"),
            nameQualifier = DotNetEnum.parse(data.text("nameQualifier") ?: "", NameQualifier.entries),
            nameNote = data.text("nameNote"),
        )
        val botanical = botanicalName(wish)
        val name = data.text("name")
        val title = botanical ?: name ?: SearchStrings.format(
            language,
            if (wish.nameQualifier == NameQualifier.Unknown) "WishNameUnknown" else "WishUnnamed",
        )
        val item = SearchItem(kind = SearchKind.Wish, id = id, title = title, gone = data.day("gotOn") != null)
        val names = foldNames(
            title, name, wish.genus, wish.species, wish.cultivar, wish.nameNote, botanical, data.text("foundAt"),
        )
        val notes = data.rawText("notes")
        val extras = if (notes.isNullOrBlank()) {
            emptyList()
        } else {
            listOf(SearchIndex.Extra(containsFolded(notes), SearchStrings.format(language, "SearchInNotes"), isNotes = true))
        }
        return SearchIndex.Doc(item, names, extras)
    }

    /** Null for a pot that can't be read, so it doesn't stop the search. */
    private fun potDoc(id: String, data: JsonObject, language: String): SearchIndex.Doc? {
        val pot: LibraryPot
        val title: String
        try {
            pot = LibraryPot.from(data)
            title = potTitle(pot)
        } catch (_: IllegalArgumentException) {
            return null
        }
        val notes = pot.notes
        val extras = if (notes.isNullOrBlank()) {
            emptyList()
        } else {
            listOf(SearchIndex.Extra(containsFolded(notes), SearchStrings.format(language, "SearchInNotes"), isNotes = true))
        }
        return SearchIndex.Doc(SearchItem(kind = SearchKind.Pot, id = id, title = title), foldNames(title, pot.name), extras)
    }

    // The four search documents in SearchService.cs: notes match as notes, while a
    // soil mix's ingredient line and a treatment recipe's method are primary text.
    private suspend fun catalogueDocs(recordKind: String, kind: SearchKind, fallback: String, language: String) =
        live(recordKind) { id, record ->
            val title = record.text("name") ?: SearchStrings.format(language, fallback)
            val mix = if (kind == SearchKind.Mix) try {
                app.stikling.core.feeds.SoilMixDraft(record)
            } catch (_: IllegalArgumentException) {
                null // A damaged saved mix does not take down unrelated search results.
            } else null
            // Shown as "2,5 × bark" in Danish, and still found by typing 2.5
            val ingredients = mix?.recipe(language)?.ifBlank { null }
            val method = if (kind == SearchKind.TreatmentRecipe) record.text("method") else null
            val notes = record.text("notes")?.takeUnless { kind == SearchKind.TreatmentRecipe }
            val extras = if (notes == null) emptyList() else listOf(
                SearchIndex.Extra(containsFolded(notes), SearchStrings.format(language, "SearchInNotes"), isNotes = true),
            )
            SearchIndex.Doc(SearchItem(kind, id, title, meta = ingredients), foldNames(title, ingredients, mix?.recipe("en"), method), extras)
        }

    private fun placeDocs(places: Places, language: String): List<SearchIndex.Doc> = buildList {
        for (room in places.rooms) {
            val meta = SearchStrings.format(language, if (room.roomId != null) "SearchSpot" else "SearchRoom")
            add(placeDoc(room, meta))
            for (spot in places.spotsIn(room.id)) {
                add(placeDoc(spot, SearchStrings.format(language, "SearchSpotIn", room.name)))
            }
        }
    }

    private fun placeDoc(place: Place, meta: String) = SearchIndex.Doc(
        item = SearchItem(kind = SearchKind.Place, id = place.id, title = place.name, meta = meta),
        names = foldNames(place.name),
        extras = emptyList(),
    )

    private suspend fun loadNotes(
        plants: List<PlantData>,
        propagations: List<PropagationData>,
        ownCareKinds: Map<String, String>,
        language: String,
        now: Instant,
        today: LocalDate,
    ): List<SearchIndex.NoteDoc> {
        val plantsById = plants.associate { it.plant.id to it.plant.displayName(language) }
        val propagationsById = propagations.associate { it.propagation.id to (it.propagation to it.propagation.displayName(language)) }

        fun owner(type: SubjectType, id: String): Pair<SubjectType, String>? = when (type) {
            SubjectType.Plant -> plantsById[id]?.let { type to it }
            SubjectType.Propagation -> propagationsById[id]?.let { type to it.second }
            else -> null
        }

        fun momentOn(day: LocalDate): Instant =
            if (day == today) now else day.atTime(12, 0).toInstant(zone, TransitionHandler.USE_OFFSET_BEFORE)

        val careLogs = live(RecordKinds.careLogs.name) { id, stored ->
            val data = careLogFields(stored)
            val plantId = guid(data.text("plantId")) ?: return@live null
            val day = data.day("occurredOn") ?: return@live null
            val kind = data.enumOrDefault("kind", CareKind.Watered) ?: CareKind.Watered
            CareLogData(
                id = id,
                plantId = plantId,
                occurredOn = day,
                kind = kind,
                ownKindId = guid(data.text("ownKindId")),
                ownKindName = data.text("ownKindName"),
                reservoirLevel = (data["reservoirLevel"] as? JsonPrimitive)?.intOrNull,
                notes = data.rawText("notes"),
            )
        }

        val careNotesByPlantDay = careLogs.groupBy { it.plantId to it.occurredOn }
            .mapValues { (_, list) ->
                list.mapNotNull { log ->
                    SearchText.fold(SearchIndex.collapse(log.notes ?: "")).ifEmpty { null }
                }
            }

        val notes = mutableListOf<SearchIndex.NoteDoc>()
        fun addNote(
            id: String,
            source: NoteSource,
            date: Instant,
            ownerType: SubjectType?,
            ownerId: String,
            ownerName: String,
            label: String,
            text: String?,
            extras: List<SearchIndex.Extra> = emptyList(),
            opens: String = ownerId,
            showsNumbers: Boolean = false,
        ) {
            if (text.isNullOrBlank()) return
            val joined = SearchIndex.collapse(text)
            if (joined.isNotEmpty()) {
                notes += SearchIndex.NoteDoc(id, source, date, ownerType, ownerId, ownerName, label, joined, extras, opens, showsNumbers)
            }
        }

        // Each own kind by the name it goes by now, as on the history
        val measured = MeasurementForm.byEntry(store.list(space, RecordKinds.measurements.name), zone, isDanish(language),
            MeasurementForm.kindNames(store.list(space, RecordKinds.ownMeasureKinds.name)))

        val timeline = live(RecordKinds.timeline.name) { id, stored ->
            val data = timelineFields(stored)
            val subjectId = guid(data.text("subjectId")) ?: return@live null
            val subjectType = data.enumOrDefault("subjectType", SubjectType.Plant) ?: return@live null
            val kind = data.enumOrDefault("kind", TimelineKind.Created) ?: return@live null
            val event = DotNetEnum.parse(data.text("event") ?: "", TimelineEvent.entries)
            val occurredAt = timestamp(data.text("occurredAt"), zone) ?: MIN_INSTANT
            TimelineData(id, subjectType, subjectId, kind, event, occurredAt, data.rawText("text"),
                historyLines(data))
        }

        for (entry in timeline) {
            if (entry.kind != TimelineKind.Note && entry.kind != TimelineKind.Change) continue
            if (entry.event == TimelineEvent.Problem || entry.subjectType == SubjectType.Pot) continue
            val (ownerType, ownerName) = owner(entry.subjectType, entry.subjectId) ?: continue
            // An entry of measurements is written again from them, since its own line keeps the name a kind had
            val values = measured[entry.id].takeIf { entry.kind == TimelineKind.Change && entry.event == TimelineEvent.Measured }
            val shown = if (entry.kind == TimelineKind.Note) entry.text.orEmpty()
                else if (values == null) written(ownerType, entry.text, entry.lines, entry.event).orEmpty()
                else measuredRow(values, isDanish(language)).let { row ->
                    written(ownerType, row.rawText("text"), (row["lines"] as JsonArray).map { it.jsonObject }, entry.event).orEmpty()
                }
            if (entry.kind == TimelineKind.Change && entry.subjectType == SubjectType.Plant) {
                val folded = SearchText.fold(SearchIndex.collapse(shown))
                val day = entry.occurredAt.toLocalDateTime(zone).date
                val careNotes = careNotesByPlantDay[entry.subjectId to day].orEmpty()
                if (careNotes.any { it in folded }) continue
            }
            val label = SearchStrings.format(
                language,
                if (entry.kind == TimelineKind.Note) "SearchLabelNote" else "SearchLabelUpdate",
            )
            addNote(entry.id, NoteSource.Timeline, entry.occurredAt, ownerType, entry.subjectId, ownerName, label, shown,
                showsNumbers = entry.kind == TimelineKind.Change)
        }

        for (log in careLogs) {
            val plantName = plantsById[log.plantId] ?: continue
            val label = careLabel(log, ownCareKinds, language)
            addNote(log.id, NoteSource.PlantCare, momentOn(log.occurredOn), SubjectType.Plant, log.plantId, plantName, label, log.notes)
        }

        val propCareLogs = live(RecordKinds.propagationCareLogs.name) { id, data ->
            val propId = guid(data.text("propagationId")) ?: return@live null
            val day = data.day("occurredOn") ?: return@live null
            val kind = data.enumOrDefault("kind", PropagationCareKind.Watered) ?: PropagationCareKind.Watered
            PropCareData(id, propId, day, kind, data.rawText("notes"))
        }

        for (log in propCareLogs) {
            val (cutting, name) = propagationsById[log.propagationId] ?: continue
            if (!cutting.isActive) continue
            val label = SearchStrings.propagationCareKind(language, log.kind)
            addNote(log.id, NoteSource.PropagationCare, momentOn(log.occurredOn), SubjectType.Propagation, cutting.id, name, label, log.notes)
        }

        val problemLabel = SearchStrings.format(language, "SearchLabelProblem")
        val problems = live(RecordKinds.problems.name) { id, data ->
            val subjectId = guid(data.text("subjectId")) ?: return@live null
            val subjectType = data.enumOrDefault("subjectType", SubjectType.Plant) ?: return@live null
            val (ownerType, ownerName) = owner(subjectType, subjectId) ?: return@live null
            val day = data.day("startedOn") ?: return@live null
            ProblemData(id, ownerType, subjectId, ownerName, day, data.rawText("note"))
        }
        for (problem in problems) {
            addNote(problem.id, NoteSource.Problem, momentOn(problem.startedOn), problem.ownerType, problem.ownerId,
                problem.ownerName, problemLabel, problem.note, opens = problem.id)
        }

        val problemsById = problems.associateBy { it.id }
        live(RecordKinds.problemUpdates.name) { id, data ->
            val problem = problemsById[guid(data.text("problemId"))] ?: return@live null
            val day = data.day("occurredOn") ?: return@live null
            Triple(id, problem, day to data.rawText("note"))
        }.forEach { (id, problem, update) ->
            addNote(id, NoteSource.ProblemUpdate, momentOn(update.first), problem.ownerType, problem.ownerId,
                problem.ownerName, problemLabel, update.second, opens = problem.id)
        }

        val pestsLabel = SearchStrings.format(language, "SearchLabelPests")
        val cases = live(RecordKinds.pestCases.name) { id, data ->
            val pest = data.enumOrDefault("pest", Pest.SpiderMites) ?: return@live null
            val day = data.day("startedOn") ?: return@live null
            val pestName = SearchStrings.pest(language, pest)
            val plantIds = (data.webField("plantIds") as? JsonArray).orEmpty().mapNotNull { guid(it.string) }
            // A case with one plant is named for the plant, and left out when that plant is gone
            val only = plantIds.singleOrNull()
            val ownerName = if (only == null) pestName else plantsById[only] ?: return@live null
            PestData(id, only?.let { SubjectType.Plant }, only ?: id, ownerName, pestName, day, data.rawText("notes"))
        }
        for (case in cases) {
            val extra = SearchIndex.Extra(containsFolded(case.pestName), SearchStrings.format(language, "SearchPest", case.pestName))
            addNote(case.id, NoteSource.PestCase, momentOn(case.startedOn), case.ownerType, case.ownerId, case.ownerName,
                pestsLabel, case.notes, listOf(extra), opens = case.id)
        }

        val casesById = cases.associateBy { it.id }
        live(RecordKinds.pestTreatments.name) { id, data ->
            val case = casesById[guid(data.text("caseId"))] ?: return@live null
            val day = data.day("occurredOn") ?: return@live null
            val text = listOfNotNull(data.rawText("notes"), data.rawText("what"), data.rawText("method"))
                .filter { it.isNotBlank() }.joinToString(" ")
            Triple(id, case, day to text)
        }.forEach { (id, case, treatment) ->
            addNote(id, NoteSource.PestTreatment, momentOn(treatment.first), case.ownerType, case.ownerId, case.ownerName,
                pestsLabel, treatment.second, opens = case.id)
        }

        return notes
    }
}

private class PlantData(
    val plant: Plant,
    val livesWith: String?,
    val collectionNumber: String?,
    val notes: String?,
    val ownFields: Map<String, String>,
    val coverPhotoId: String?,
    val countedTags: List<String>,
)

private class PropagationData(
    val propagation: Propagation,
    val source: String?,
    val collectionNumber: String?,
    val notes: String?,
    val coverPhotoId: String?,
)

private class SearchOwnField(
    val id: String,
    val name: String,
    val isChoice: Boolean,
    val holdsLink: Boolean,
)

private class CareLogData(
    val id: String,
    val plantId: String,
    val occurredOn: LocalDate,
    val kind: CareKind,
    val ownKindId: String?,
    val ownKindName: String?,
    val reservoirLevel: Int?,
    val notes: String?,
)

private class TimelineData(
    val id: String,
    val subjectType: SubjectType,
    val subjectId: String,
    val kind: TimelineKind,
    val event: TimelineEvent?,
    val occurredAt: Instant,
    val text: String?,
    val lines: List<JsonObject>,
)

private class ProblemData(
    val id: String,
    val ownerType: SubjectType,
    val ownerId: String,
    val ownerName: String,
    val startedOn: LocalDate,
    val note: String?,
)

private class PestData(
    val id: String,
    val ownerType: SubjectType?,
    val ownerId: String,
    val ownerName: String,
    val pestName: String,
    val startedOn: LocalDate,
    val notes: String?,
)

private class PropCareData(
    val id: String,
    val propagationId: String,
    val occurredOn: LocalDate,
    val kind: PropagationCareKind,
    val notes: String?,
)

private fun foldNames(vararg parts: String?): String =
    SearchText.fold(parts.filter { !it.isNullOrBlank() }.joinToString(" "))

private fun containsFolded(text: String?): (String) -> Boolean {
    val folded = SearchText.fold(text)
    return { word -> word in folded }
}

private fun subtitle(nickname: String?, botanical: String?): String? =
    if (!nickname.isNullOrBlank() && botanical != null) botanical else null

private fun botanicalName(subject: Subject): String? {
    val g = subject.genus?.trim()?.lowercase()?.replaceFirstChar { it.uppercaseChar() }?.ifEmpty { null }
    val s = subject.species?.trim()?.lowercase()?.takeUnless {
        it.isEmpty() || subject.nameQualifier == NameQualifier.Sp || subject.nameQualifier == NameQualifier.Unknown
    }
    val qualifier = when {
        subject.nameQualifier == NameQualifier.Cf && s != null -> "cf."
        subject.nameQualifier == NameQualifier.Aff && s != null -> "aff."
        subject.nameQualifier == NameQualifier.Sp && g != null -> "sp."
        else -> null
    }
    val variety = subject.cultivar?.trim()?.trim('\'', '"')?.takeIf { it.isNotEmpty() }?.let { "'$it'" }
    return listOfNotNull(g, qualifier, s, variety, subject.nameNote?.trim()?.ifEmpty { null })
        .joinToString(" ").ifEmpty { null }
}

private fun isBotanicalTitle(subject: Subject): Boolean {
    if (!subject.nickname.isNullOrBlank()) return false
    val hasSpecies = subject.species?.trim()?.takeUnless {
        it.isEmpty() || subject.nameQualifier == NameQualifier.Sp || subject.nameQualifier == NameQualifier.Unknown
    } != null
    return !subject.genus.isNullOrBlank() || hasSpecies
}

private fun normalizeCode(code: String?): String? {
    var text = (code ?: "").trim().lowercase()
    if (text.startsWith('#')) text = text.substring(1).trim()
    return text.ifEmpty { null }
}

private fun matchesCode(code: String, search: String): Boolean {
    val word = normalizeCode(search) ?: return false
    return word.all { it in 'a'..'z' || it in '0'..'9' || it == '-' } && code.startsWith(word)
}

private fun displayOwnField(field: SearchOwnField, stored: String): String {
    if (field.isChoice) {
        return stored.split('\n').map { it.trim() }.filter { it.isNotEmpty() }.joinToString(", ")
    }
    if (field.holdsLink) {
        shortLinkAddress(stored)?.let { return it }
    }
    return stored
}

private fun shortLinkAddress(stored: String): String? {
    val trimmed = stored.trim()
    val schemeEnd = trimmed.indexOf("://")
    if (schemeEnd <= 0) return null
    val scheme = trimmed.substring(0, schemeEnd).lowercase()
    if (scheme != "http" && scheme != "https") return null
    val rest = trimmed.substring(schemeEnd + 3)
    val hostEnd = rest.indexOfAny(charArrayOf('/', '?', '#'))
    val host = if (hostEnd < 0) rest else rest.substring(0, hostEnd)
    if (host.isEmpty()) return null
    val withoutWww = if (rest.startsWith("www.", ignoreCase = true)) rest.substring(4) else rest
    return withoutWww.trimEnd('/')
}

private fun careLabel(log: CareLogData, ownCareKinds: Map<String, String>, language: String): String {
    if (log.ownKindId == RESERVOIR_READING_ID) {
        val level = log.reservoirLevel
        return if (level != null) {
            SearchStrings.format(language, "ReservoirReadingNamed", SearchStrings.reservoirLevel(language, level).lowercase())
        } else {
            SearchStrings.format(language, "ReservoirReadingName")
        }
    }
    val id = log.ownKindId
    if (id != null) {
        ownCareKinds[id]?.trim()?.ifEmpty { null }?.let { return it }
        log.ownKindName?.trim()?.ifEmpty { null }?.let { return it }
        if (log.kind == CareKind.Rotated) return SearchStrings.format(language, "LabelCare")
    }
    return SearchStrings.careKind(language, log.kind)
}

private fun JsonObject.text(name: String): String? = webField(name).string?.trim()?.ifEmpty { null }
private fun JsonObject.rawText(name: String): String? = webField(name).string
private fun JsonObject.flag(name: String): Boolean = (webField(name) as? JsonPrimitive)?.booleanOrNull == true
private fun JsonObject.day(name: String): LocalDate? = text(name)?.let {
    try { LocalDate.parse(it) } catch (_: IllegalArgumentException) { null }
}
private inline fun <reified T : Enum<T>> JsonObject.enumOrDefault(name: String, default: T): T? {
    val value = webField(name)
    if (value == null || value is JsonNull) return default
    // The web also takes the number of a value, and so does the Plants list
    return (value as? JsonPrimitive)?.let { DotNetEnum.parse(it.content, enumValues<T>().asList(), ignoreCase = true) }
}
