package app.stikling.core.today

import app.stikling.core.care.*
import app.stikling.core.model.*
import app.stikling.core.storage.*
import app.stikling.core.sync.RecordKind
import app.stikling.core.sync.RecordKinds
import kotlinx.datetime.*

class TodayLoader(private val store: RecordStore, private val person: RecordSpace) {
    init {
        require(person.owner == RecordOwner.Person)
    }

    suspend fun load(space: RecordSpace, today: LocalDate, zone: TimeZone, days: Int = 1): TodayData {
        require(space.owner == RecordOwner.Collection)
        val kinds = RecordKinds
        val reader = RecordReader(zone)
        val settings = settings(store, person, zone)
        val timeline = reader.read<TimelineEntry>(space, kinds.timeline)
        val latest = timeline.sortedWith(newestFirst).distinctBy { it.subjectId }.associateBy { it.subjectId }
        val before = today.atStartOfDayIn(zone)
        val activity = timeline.filter {
            it.occurredAt < before && (it.subjectType == SubjectType.Plant || it.subjectType == SubjectType.Propagation) &&
                (it.kind != TimelineKind.Change || it.isVisit)
        }.groupBy { it.subjectId }.mapValues { (_, entries) -> entries.maxOf { it.occurredAt } }
        val changes = timeline.filter {
            it.kind == TimelineKind.Change && it.subjectType == SubjectType.Plant && !it.isVisit
        }
        val stretches = reader.read<AwayStretch>(space, kinds.awayStretches)
        val backTimelines = (0 until maxOf(days, 1)).mapNotNull { AwayTime.backDay(stretches, today.plusDays(it)) }
            .distinct().associateWith { back ->
                val since = back.atStartOfDayIn(zone)
                (changes + timeline.filter { it.occurredAt >= since } + latest.values).distinctBy { it.id }
            }
        val photos = reader.read<Photo>(space, kinds.photos).filterNot { it.isReference }
            .groupBy { it.subjectId }.mapValues { (_, group) -> group.maxBy { it.takenAt } }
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
            ownCareKinds = reader.read<OwnCareKind>(space, kinds.ownCareKinds).sortedBy { it.name.sortName("en") },
            feeds = reader.read(space, kinds.feeds),
            newestPhotos = photos,
            stretches = stretches,
            lastActivity = activity,
            comingBack = timeline.filter {
                it.kind == TimelineKind.Note && it.comesBackOn != null && it.cameBackDoneOn == null
            },
            plantChanges = changes,
            lights = reader.read(space, kinds.growLights),
            potsById = reader.read<Pot>(space, kinds.pots).associateBy { it.id },
            pestCases = reader.read(space, kinds.pestCases),
            pestTreatments = reader.read(space, kinds.pestTreatments),
            orders = orderViews(
                reader.read(space, kinds.orders), reader.read(space, kinds.orderItems),
                reader.read(space, kinds.sellers, keepMerges = true),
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
        RecordReader(zone).read(space, RecordKinds.careLogs)

    /** The live history entries, read as [load] reads them, for a screen that wrote some since. */
    suspend fun timeline(space: RecordSpace, zone: TimeZone): List<TimelineEntry> =
        RecordReader(zone).read(space, RecordKinds.timeline)

    companion object {
        /** The person's settings, or the defaults when none are saved or they are deleted. */
        suspend fun settings(store: RecordStore, person: RecordSpace, zone: TimeZone): UserSettings =
            store.list(person, RecordKinds.settings.name).firstOrNull { it.key.id == SETTINGS_ID }
                ?.let { RecordReader(zone).decode<UserSettings>(it.data) } ?: UserSettings()
    }

    private suspend inline fun <reified T> RecordReader.read(
        space: RecordSpace, kind: RecordKind, keepMerges: Boolean = false,
    ): List<T> = store.list(space, kind.name).mapNotNull { raw ->
        decode<T>(raw.data, keepMerges)
    }
}

private val TimelineEntry.isVisit get() = event == TimelineEvent.LookedOver || event == TimelineEvent.Measured
internal val newestFirst = compareByDescending<TimelineEntry> { it.occurredAt }.thenByDescending { it.createdAt }
