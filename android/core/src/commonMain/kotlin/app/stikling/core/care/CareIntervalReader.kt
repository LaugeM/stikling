package app.stikling.core.care

import app.stikling.core.model.CareInterval
import app.stikling.core.model.Feed
import app.stikling.core.model.OwnCareKind
import app.stikling.core.model.Place
import app.stikling.core.model.Plant
import app.stikling.core.model.Propagation
import app.stikling.core.model.RecordReader
import app.stikling.core.rooms.Room
import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.RecordOwner
import app.stikling.core.storage.RecordSpace
import app.stikling.core.storage.RecordStore
import app.stikling.core.sync.RecordKinds
import app.stikling.core.today.CareIntervals
import app.stikling.core.today.Places
import app.stikling.core.today.sortName
import kotlinx.datetime.TimeZone

/** Consistent snapshot for the care intervals list and edit screens. */
data class CareIntervalData(
    val intervals: List<CareInterval>,
    val rawIntervals: Map<String, RawRecord>,
    val plants: List<Plant>,
    val activePlants: List<Plant>,
    val places: Places,
    val rooms: List<Room>,
    val tags: List<String>,
    val feeds: List<Feed>,
    val ownKinds: List<OwnCareKind>,
    val rawOwnKinds: List<RawRecord>,
    val selectableOwnKinds: List<OwnCareKind>,
    val careLogs: List<CareLog>,
)

/** Reads every record the care interval list and form need. Any unreadable record fails the load. */
class CareIntervalReader(
    private val store: RecordStore,
    private val space: RecordSpace,
    private val zone: TimeZone,
) {
    init {
        require(space.owner == RecordOwner.Collection)
    }

    suspend fun load(language: String): CareIntervalData {
        val reader = RecordReader(zone)
        val rawIntervals = store.list(space, RecordKinds.careIntervals.name)
        val intervals = rawIntervals.mapNotNull { reader.decode<CareInterval>(it.data) }
            .sortedBy { it.createdAt }
        val plants = store.list(space, RecordKinds.plants.name)
            .mapNotNull { reader.decode<Plant>(it.data) }
        val activePlants = plants.filter { it.inCollection }.sortedBy { it.sortName(language) }
        val places = Places(
            store.list(space, RecordKinds.places.name)
                .mapNotNull { reader.decode<Place>(it.data, keepMerges = true) },
        )
        val propagations = store.list(space, RecordKinds.propagations.name)
            .mapNotNull { reader.decode<Propagation>(it.data) }
        val rooms = Room.list(places, plants, propagations, language)
        val tags = CareIntervals.tagsInUse(plants, language)
        val feeds = store.list(space, RecordKinds.feeds.name)
            .mapNotNull { reader.decode<Feed>(it.data) }
            .filter { !it.name.isNullOrBlank() }
            .sortedBy { it.name.orEmpty().sortName(language) }
        val rawOwnKinds = store.list(space, RecordKinds.ownCareKinds.name)
        val ownKinds = rawOwnKinds.mapNotNull { reader.decode<OwnCareKind>(it.data) }
            .sortedBy { it.name.sortName(language) }
        val selectableOwnKinds = ownKinds.filter { it.countsAs != CareKind.Watered }
        val careLogs = store.list(space, RecordKinds.careLogs.name)
            .mapNotNull { reader.decode<CareLog>(it.data) }
        return CareIntervalData(
            intervals = intervals,
            rawIntervals = rawIntervals.associateBy { it.key.id },
            plants = plants,
            activePlants = activePlants,
            places = places,
            rooms = rooms,
            tags = tags,
            feeds = feeds,
            ownKinds = ownKinds,
            rawOwnKinds = rawOwnKinds,
            selectableOwnKinds = selectableOwnKinds,
            careLogs = careLogs,
        )
    }
}
