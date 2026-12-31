package app.stikling.core.today

import app.stikling.core.care.*
import app.stikling.core.timeline.isWaiting
import app.stikling.core.model.*
import app.stikling.core.settings.SettingsReader
import app.stikling.core.storage.*
import app.stikling.core.sync.RecordKind
import app.stikling.core.sync.RecordKinds
import app.stikling.core.sync.guid
import app.stikling.core.sync.latestSettings
import app.stikling.core.sync.string
import kotlinx.datetime.*

/**
 * Reads what Today, the rounds and the daily notification show. A record this version can't decode,
 * e.g. one a newer version wrote, is left out and counted. What a saved value is worked out from is
 * read strictly, with [checkWatering] and [checkWait].
 */
class TodayLoader(
    private val store: RecordStore,
    private val person: RecordSpace,
    /** Shared by screens that show the same collection, so each only decodes what has changed. */
    private val kept: ReadRecords = ReadRecords(),
) {
    init {
        require(person.owner == RecordOwner.Person)
    }

    suspend fun load(space: RecordSpace, today: LocalDate, zone: TimeZone, days: Int = 1): TodayData {
        require(space.owner == RecordOwner.Collection)
        val kinds = RecordKinds
        val reader = Reading(store, zone, kept)
        val settings = reader.settings(person)
        val timeline = reader.read<TimelineEntry>(space, kinds.timeline)
        val latest = timeline.sortedWith(newestFirst).distinctBy { it.subjectId }.associateBy { it.subjectId }
        val before = today.atStartOfDayIn(zone)
        val activity = TimelineActivity.lastBefore(timeline, before)
        val changes = timeline.filter {
            it.kind == TimelineKind.Change && it.subjectType == SubjectType.Plant && !it.isVisit
        }
        // Named by the key it is stored under, which is what Change opens it by
        val stretches = reader.read<AwayStretch>(space, kinds.awayStretches) { raw, stretch -> stretch.copy(id = raw.key.id) }
        val backTimelines = (0 until maxOf(days, 1)).mapNotNull { AwayTime.backDay(stretches, today.plusDays(it)) }
            .distinct().associateWith { back ->
                val since = back.atStartOfDayIn(zone)
                (changes + timeline.filter { it.occurredAt >= since } + latest.values).distinctBy { it.id }
            }
        val allPhotos = reader.read<Photo>(space, kinds.photos)
        val photos = allPhotos.filterNot { it.isReference }
        val newest = photos.groupBy { it.subjectId }.mapValues { (_, group) -> group.maxBy { it.takenAt } }
        val pollen = reader.read<Pollen>(space, kinds.pollen)
        // The flowerings and crosses are only read when there is pollen to offer, as on the web
        val anyPollen = pollen.any { !it.isUsedUp }
        return TodayData(
            plants = reader.read(space, kinds.plants),
            propagations = reader.read(space, kinds.propagations),
            settings = settings,
            putOffs = PutOffs(reader.read(space, kinds.putOffs), today),
            latest = latest,
            propagationCareLogs = reader.read(space, kinds.propagationCareLogs),
            problems = reader.read(space, kinds.problems),
            problemUpdates = reader.read(space, kinds.problemUpdates),
            places = Places(reader.read(space, kinds.places, keepMerges = true)),
            careIntervals = reader.read(space, kinds.careIntervals),
            careLogs = reader.read(space, kinds.careLogs),
            ownCareKinds = reader.read<OwnCareKind>(space, kinds.ownCareKinds),
            feeds = reader.read(space, kinds.feeds),
            newestPhotos = newest,
            photos = photos,
            entries = timeline,
            referencePhotoIds = allPhotos.filter { it.isReference }.map { it.id }.toSet(),
            stretches = stretches,
            lastActivity = activity,
            comingBack = timeline.filter { it.isWaiting },
            plantChanges = changes,
            lights = reader.read(space, kinds.growLights),
            potsById = reader.read<Pot>(space, kinds.pots).associateBy { it.id },
            pestCases = reader.read(space, kinds.pestCases),
            pestTreatments = reader.read(space, kinds.pestTreatments),
            orders = orderViews(
                reader.read(space, kinds.orders), reader.read(space, kinds.orderItems),
                // Deleted ones too, for the name an order from one is shown under
                reader.read(space, kinds.sellers, keepDeleted = true),
            ),
            stocktakeEntries = reader.read(space, kinds.stocktakeEntries),
            backTimelines = backTimelines,
            floweringMarks = if (anyPollen) reader.read(space, kinds.floweringMarks) else emptyList(),
            pollen = pollen,
            crosses = if (anyPollen) reader.read(space, kinds.crosses) else emptyList(),
            // The one sheet record under its fixed id. Without it, or with it deleted, the defaults apply.
            sitterSheet = reader.read<SitterSheet>(space, kinds.sitterSheets).firstOrNull { it.id == SITTER_SHEET_ID }
                ?: SitterSheet(),
            // Promises are only read when the line is on, so a collection without any pays nothing for it
            promises = if (settings.promisesOnToday == true) reader.read(space, kinds.promises) else emptyList(),
            // Last, so every read above is counted
            unreadable = reader.unreadable,
        )
    }

    /** Recheck a card before answering it, including a change of watering form or a plant that has left. */
    suspend fun currentSubject(space: RecordSpace, subject: Subject, zone: TimeZone): Subject? {
        val reader = RecordReader(zone)
        return when (subject) {
            is Plant -> store.find(RecordKey(space, RecordKinds.plants.name, subject.id))
                ?.let { reader.decode<Plant>(it.data) }
            is Propagation -> store.find(RecordKey(space, RecordKinds.propagations.name, subject.id))
                ?.let { reader.decode<Propagation>(it.data) }
        }
    }

    /** The live care logs, read as [load] reads them, for a screen that wrote some since. */
    suspend fun careLogs(space: RecordSpace, zone: TimeZone): List<CareLog> =
        Reading(store, zone, kept).read(space, RecordKinds.careLogs)

    /** The live history entries, read as [load] reads them, for a screen that wrote some since. */
    suspend fun timeline(space: RecordSpace, zone: TimeZone): List<TimelineEntry> =
        Reading(store, zone, kept).read(space, RecordKinds.timeline)

    data class WateringInputs(val form: WateringForm, val feed: Feed?)

    /**
     * Throws when the care log of a watering, or the feed with it, would be worked out from a record
     * that can't be read. Returns the current form and recipe, not the ones loaded when the round opened.
     * Call it right before the write, under the pull lock.
     */
    suspend fun checkWatering(space: RecordSpace, plant: Plant, zone: TimeZone): WateringInputs {
        val reader = RecordReader(zone)
        val pots = listOfNotNull(plant.innerPotId, plant.outerPotId).distinct().mapNotNull { id ->
            store.find(RecordKey(space, RecordKinds.pots.name, id))?.let { reader.decode<Pot>(it.data) }
        }.associateBy { it.id }
        val form = WateringForms.of(plant, pots)
        val id = plant.wateringFeedId ?: return WateringInputs(form, null)
        val feed = store.find(RecordKey(space, RecordKinds.feeds.name, id))?.let { reader.decode<Feed>(it.data) }
        reader.mustRead<CareLog>(space, RecordKinds.careLogs, plant.id) { guid(it.dataAsRead()["plantId"].string) == plant.id }
        return WateringInputs(form, feed)
    }

    /** The same for the wait after Looked over, which is worked out from the plant's history. */
    suspend fun checkWait(space: RecordSpace, plant: Plant, zone: TimeZone) {
        val reader = RecordReader(zone)
        reader.mustRead<Pot>(space, RecordKinds.pots) { it.key.id == plant.innerPotId || it.key.id == plant.outerPotId }
        reader.mustRead<CareLog>(space, RecordKinds.careLogs, plant.id) { guid(it.dataAsRead()["plantId"].string) == plant.id }
        reader.mustRead<TimelineEntry>(space, RecordKinds.timeline, plant.id) { guid(it.dataAsRead()["subjectId"].string) == plant.id }
        reader.mustRead<AwayStretch>(space, RecordKinds.awayStretches)
        reader.mustRead<Place>(space, RecordKinds.places, keepMerges = true)
        reader.mustRead<GrowLight>(space, RecordKinds.growLights)
    }

    companion object {
        /** The person's settings. One that isn't saved or can't be read has its default. */
        suspend fun settings(store: RecordStore, person: RecordSpace, zone: TimeZone): UserSettings =
            Reading(store, zone, ReadRecords()).settings(person)
    }

    private suspend inline fun <reified T> RecordReader.mustRead(
        space: RecordSpace, kind: RecordKind, id: String? = null, keepMerges: Boolean = false, needed: (RawRecord) -> Boolean = { true },
    ) {
        val stored = when {
            id == null -> store.list(space, kind.name)
            kind == RecordKinds.timeline -> store.forSubject(space, kind.name, id)
            else -> store.mentioning(space, kind.name, id)
        }
        for (raw in stored) {
            if (needed(raw)) {
                val _ = decode<T>(raw.data, keepMerges)
            }
        }
    }
}

/** One read for showing. It counts what it leaves out, and only a decoding error leaves a record out. */
private class Reading(val store: RecordStore, val zone: TimeZone, val kept: ReadRecords) {
    val records = RecordReader(zone)
    var unreadable = 0

    suspend inline fun <reified T : Any> read(
        space: RecordSpace, kind: RecordKind, keepMerges: Boolean = false, keepDeleted: Boolean = false,
        crossinline then: (RawRecord, T) -> T = { _, value -> value },
    ): List<T> {
        val read = kept.read(store, space, zone, kind.name) { raw ->
            records.decode<T>(raw.data, keepMerges, keepDeleted)?.let { then(raw, it) }
        }
        unreadable += read.unreadable
        return read.values
    }

    suspend fun settings(person: RecordSpace): UserSettings {
        val reader = SettingsReader(store.latestSettings(person, zone)?.data)
        return reader.today().also { if (reader.unreadable) unreadable++ }
    }
}

private val TimelineEntry.isVisit get() = event == TimelineEvent.LookedOver || event == TimelineEvent.Measured
internal val newestFirst = compareByDescending<TimelineEntry> { it.occurredAt }.thenByDescending { it.createdAt }
