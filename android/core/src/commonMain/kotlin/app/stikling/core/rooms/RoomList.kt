package app.stikling.core.rooms

import app.stikling.core.lights.RoomCondition
import app.stikling.core.lights.RoomMeasure
import app.stikling.core.lights.RoomClimate
import app.stikling.core.lights.roomClimate
import app.stikling.core.lights.lightPreference
import app.stikling.core.model.Place
import app.stikling.core.model.Plant
import app.stikling.core.model.Propagation
import app.stikling.core.model.Subject
import app.stikling.core.model.RecordReader
import app.stikling.core.shelves.ShelfPicture
import app.stikling.core.shelves.shelfPhotosOf
import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.RecordSpace
import app.stikling.core.storage.RecordStore
import app.stikling.core.sync.RecordKind
import app.stikling.core.sync.RecordKinds
import app.stikling.core.today.Places
import app.stikling.core.today.displayName
import app.stikling.core.today.sortName
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone

/** A spot inside a room, e.g. "On top of the PC" in the living room. */
data class RoomSpot(val id: String, val name: String, val place: String, val plants: Int, val propagations: Int) {
    val total get() = plants + propagations
}

/** A room, and the spots inside it. [plants] counts the ones in the room itself, not its spots. */
data class Room(
    val id: String,
    val name: String,
    val spots: List<RoomSpot>,
    val plants: Int,
    val propagations: Int,
    val leftOn: LocalDate? = null,
) {
    /** Plants in the room itself and in every spot inside it. */
    val allPlants get() = plants + spots.sumOf { it.plants }

    val allPropagations get() = propagations + spots.sumOf { it.propagations }

    val total get() = allPlants + allPropagations

    companion object {
        /**
         * Every room, sorted, with the spots inside it, counting what is in each. A room or spot with
         * nothing in it is kept, since one can be made before anything is placed there. Screens that
         * only want what is in use use [inUse].
         */
        fun list(
            places: Places, plants: List<Plant>, propagations: List<Propagation>, language: String,
            fromBeforeMove: Boolean = false,
        ): List<Room> {
            val rooms = if (fromBeforeMove) places.rooms.filter { it.leftOn != null } else places.currentRooms
            if (rooms.isEmpty()) return emptyList()
            // How many point at each place, counting what points at a merged place towards the one it went into
            val plantsIn = tally(places, plants.filter { !it.isDeleted && !it.livesElsewhere }.map { it.placeId })
            val propagationsIn = tally(places, propagations.filter { !it.isDeleted }.map { it.placeId })

            fun count(tally: Map<String, Int>, place: Place) = tally[place.id] ?: 0

            return rooms.map { room ->
                Room(
                    room.id,
                    room.name,
                    places.spotsIn(room.id).map { spot ->
                        RoomSpot(
                            spot.id, spot.name, places.nameOf(spot.id) ?: "",
                            count(plantsIn, spot), count(propagationsIn, spot),
                        )
                    }.sortedWith(compareBy { it.name.sortName(language) }),
                    count(plantsIn, room),
                    count(propagationsIn, room),
                    room.leftOn,
                )
            }.sortedWith(compareBy { it.name.sortName(language) })
        }

        /** The rooms and spots with something in them, for filters where an empty one is no use. */
        fun inUse(rooms: List<Room>): List<Room> =
            rooms.map { it.copy(spots = it.spots.filter { spot -> spot.total > 0 }) }
                .filter { it.total > 0 }

        private fun tally(places: Places, placeIds: List<String?>): Map<String, Int> =
            placeIds.mapNotNull { places.find(it)?.id }.groupingBy { it }.eachCount()
    }
}

/** A plant on a room's page, with the spot it stands in when the page is of the room. */
data class RoomPagePlant(val plant: Plant, val spotName: String?, val spotId: String?)

/** A propagation on a room's page, with the spot it stands in when the page is of the room. */
data class RoomPagePropagation(val propagation: Propagation, val spotName: String?, val spotId: String?)

/** RoomPage.razor shows the first six cards in each place, plants before cuttings. */
data class RoomPageGroup(val spot: RoomSpot?, val cards: List<Subject>) {
    fun shown(expanded: Boolean) = if (expanded) cards else cards.take(6)
}

/** Everything the page of a room or spot shows. */
data class RoomPageView(
    val place: Place,
    /** The whole name, "Living room / On top of the PC" for a spot. */
    val name: String,
    /** The room of a spot. Null for a room. */
    val room: Place?,
    val roomIsOutdoors: Boolean,
    /** The spots of a room. Empty for a spot. */
    val spots: List<RoomSpot>,
    val plants: List<RoomPagePlant>,
    val propagations: List<RoomPagePropagation>,
    /** What a person has set on the place itself. */
    val details: PlaceDetails = PlaceDetails(),
    /** The same for the room of a spot, which the spot shows what it has none of from. */
    val roomDetails: PlaceDetails? = null,
    /** The place as it is stored, which a form keeps while it is open. */
    val record: RawRecord? = null,
    /** Null until About asks for the latest readings. An empty map means none was measured. */
    val climate: RoomClimate? = null,
    /** The shelf photos of the place, counting its spots, newest first. The page shows the first six and All photos. */
    val photos: List<ShelfPicture> = emptyList(),
    val hasGrowLights: Boolean = false,
) {
    val conditions: Map<RoomMeasure, RoomCondition>? get() = climate?.latest

    val hasRound: Boolean get() = place.leftOn == null && room?.leftOn == null &&
        (plants.isNotEmpty() || propagations.isNotEmpty())

    /** Group once by resolved ids: two spots can acquire the same name on different devices. */
    val groups: List<RoomPageGroup> by lazy {
        if (spots.isEmpty() && plants.isEmpty() && propagations.isEmpty()) return@lazy emptyList()
        val byPlant = plants.groupBy({ it.spotId }, { it.plant })
        val byCutting = propagations.groupBy({ it.spotId }, { it.propagation })
        (listOf(null) + spots).map { spot ->
            RoomPageGroup(spot, byPlant[spot?.id].orEmpty() + byCutting[spot?.id].orEmpty())
        }
    }
}

/** Read-only projection, shared by the editor's shortcut on Today and the count shown on Rooms. */
fun countStillToPlace(places: Places, plants: List<Plant>, cuttings: List<Propagation>): Int =
    plants.count { !it.isDeleted && it.inCollection && places.roomOf(it.placeId)?.leftOn != null } +
        cuttings.count { !it.isDeleted && it.isActive && places.roomOf(it.placeId)?.leftOn != null }

data class RoomIndex(val rooms: List<Room>, val stillToPlace: Int, val oldRooms: List<Room>) {
    val soleRoomId: String? get() = rooms.singleOrNull()?.id?.takeIf { oldRooms.isEmpty() && stillToPlace == 0 }
}

/** Reads the rooms and spots of one collection, and what stands in them. Nothing is written. */
class RoomReader(private val store: RecordStore, private val space: RecordSpace, private val zone: TimeZone) {

    /**
     * Every room in use, with the spots inside it, including the ones with nothing in them. Plants no
     * longer in the collection and finished propagations aren't counted, as on the web's Rooms page and
     * on a room's own page.
     */
    suspend fun list(language: String): List<Room> = index(language).rooms

    suspend fun index(language: String): RoomIndex {
        val reader = RecordReader(zone)
        val places = Places(reader.read(RecordKinds.places, keepMerges = true))
        val plants = reader.read<Plant>(RecordKinds.plants)
        val cuttings = reader.read<Propagation>(RecordKinds.propagations)
        val activePlants = plants.filter { it.inCollection }
        val activeCuttings = cuttings.filter { it.isActive }
        return RoomIndex(
            Room.list(places, activePlants, activeCuttings, language),
            countStillToPlace(places, plants, cuttings),
            Room.list(places, activePlants, activeCuttings, language, fromBeforeMove = true),
        )
    }

    /**
     * What a room or spot's own page shows: the place, what stands in it (and, for a room, in its
     * spots) and its spots. Null when the place isn't there. The id of a merged place gives the
     * place it went into. [opened] is the place as a form about it read it, for one that is deleted
     * while the form is open.
     */
    suspend fun page(id: String, language: String, opened: RawRecord? = null, withReadings: Boolean = false): RoomPageView? {
        val reader = RecordReader(zone)
        var stored = store.list(space, RecordKinds.places.name)
        var places = Places(reader.decodeAll(stored, keepMerges = true))
        if (opened != null && places.find(id) == null) {
            stored = stored.filter { it.key != opened.key } + opened
            places = Places(reader.decodeAll(stored, keepMerges = true))
        }
        val place = places.find(id) ?: return null
        fun detailsOf(placeId: String) =
            stored.firstOrNull { it.key.id == placeId }?.let { PlaceDetails.of(it.data) } ?: PlaceDetails()

        // A spot whose room was removed on another device is shown as a room of its own
        val room = if (place.roomId != null) places.find(place.roomId) else null

        // Plants no longer in the collection and finished propagations aren't listed, the same as
        // in the Plants and Propagations lists
        fun spotOf(placeId: String?): Place? {
            if (room != null) return null
            val at = places.find(placeId) ?: return null
            return at.takeUnless { it.id == place.id }
        }

        val lightLevels = mutableListOf<Int>()
        val plants = store.list(space, RecordKinds.plants.name).mapNotNull { raw ->
            val plant = reader.decodeOne<Plant>(raw)
            if (withReadings) lightPreference(raw.data, plant, reader, places, place.id)?.let(lightLevels::add)
            plant
        }.filter { !it.isDeleted && it.inCollection && places.isIn(it.placeId, place.id) }
            .map { plant ->
                val spot = spotOf(plant.placeId)
                RoomPagePlant(plant, spot?.name, spot?.id)
            }
            .sortedWith(
                compareBy<RoomPagePlant> { it.spotName != null }
                    .thenBy { it.spotName?.sortName(language) }
                    .thenBy { it.plant.displayName(language).sortName(language) },
            )
        val propagations = reader.read<Propagation>(RecordKinds.propagations)
            .filter { !it.isDeleted && it.isActive && places.isIn(it.placeId, place.id) }
            .map { cutting ->
                val spot = spotOf(cutting.placeId)
                RoomPagePropagation(cutting, spot?.name, spot?.id)
            }
            .sortedWith(
                compareBy<RoomPagePropagation> { it.spotName != null }
                    .thenBy { it.spotName?.sortName(language) }
                    .thenBy { it.propagation.displayName(language).sortName(language) },
            )

        val spots = if (room != null) emptyList() else
            places.spotsIn(place.id).map { spot ->
                RoomSpot(
                    spot.id, spot.name, places.nameOf(spot.id) ?: "",
                    plants.count { places.find(it.plant.placeId)?.id == spot.id },
                    propagations.count { places.find(it.propagation.placeId)?.id == spot.id },
                )
            }.sortedWith(compareBy { it.name.sortName(language) })

        return RoomPageView(
            place, places.nameOf(place.id) ?: place.name, room, room?.outdoors == true, spots, plants, propagations,
            detailsOf(place.id), room?.let { detailsOf(it.id) }, stored.firstOrNull { it.key.id == place.id },
            if (withReadings) roomClimate(places, place, store.list(space, RecordKinds.placeReadings.name), zone,
                lightLevels) else null,
            shelfPhotosOf(places, store.list(space, RecordKinds.photos.name), place.id, space, zone),
            app.stikling.core.lights.RoomScreenEdits.lamps(place.id,places,store.list(space,"growLights"),zone).isNotEmpty(),
        )
    }

    private suspend inline fun <reified T> RecordReader.read(
        kind: RecordKind, keepMerges: Boolean = false,
    ): List<T> = decodeAll(store.list(space, kind.name), keepMerges)

    private inline fun <reified T> RecordReader.decodeAll(
        records: List<RawRecord>, keepMerges: Boolean = false,
    ): List<T> = records.mapNotNull { raw -> decodeOne<T>(raw, keepMerges) }

    private inline fun <reified T> RecordReader.decodeOne(raw: RawRecord, keepMerges: Boolean = false): T? =
        try {
            decode<T>(raw.data, keepMerges)
        } catch (e: IllegalArgumentException) {
            // One unreadable record doesn't stop the rest loading
            null
        }
}
