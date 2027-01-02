package app.stikling.core.photos

import app.stikling.core.care.SubjectType
import app.stikling.core.model.Photo
import app.stikling.core.model.Plant
import app.stikling.core.model.Place
import app.stikling.core.model.Propagation
import app.stikling.core.tags.TagPageRules
import app.stikling.core.today.Places
import app.stikling.core.today.displayName
import kotlinx.datetime.number
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime

/** One photo on the All photos page, with whose it is. */
data class PhotoTile(val photo: Photo, val kind: SubjectType, val subjectId: String, val name: String)

/** The photos taken in one month, newest first. */
data class PhotoMonth(val year: Int, val month: Int, val photos: List<PhotoTile>)

/**
 * What the All photos page is narrowed to. A plant shows only its own photos, not its cuttings'.
 * A room includes its spots. A tag is on plants only, so cuttings are left out under one.
 */
data class AllPhotosFilter(val plantId: String? = null, val roomId: String? = null, val tag: String? = null) {
    val isEmpty get() = plantId == null && roomId == null && cleanTag(tag) == null
}

/** `PlantTags.Clean`: a typed tag tidied, or null when nothing worth keeping was typed. */
internal fun cleanTag(tag: String?): String? = TagPageRules.clean(tag)

/** `PlantTags.Same`: two tags are the same when they only differ in case or spacing. */
internal fun sameTag(a: String?, b: String?): Boolean = TagPageRules.same(a, b)

/**
 * Every photo of the plants and cuttings, by month, newest first. Worked out from what is stored, nothing is kept.
 */
object AllPhotos {
    fun tags(plants: List<Plant>, pictured: Set<String>) = plants.asSequence().filter { it.id in pictured }
        .flatMap { it.tags }.mapNotNull(TagPageRules::clean).distinctBy(TagPageRules::identity).toList()


    /**
     * The tiles for plants and cuttings that still exist. Reference photos, deleted photos and photos of
     * anything else are left out. Months follow the given zone, the same one the history uses for dates.
     */
    fun tiles(
        photos: List<Photo>, plants: List<Plant>, propagations: List<Propagation>,
        places: Places, filter: AllPhotosFilter = AllPhotosFilter(), language: String = "en",
    ): List<PhotoTile> {
        val tag = cleanTag(filter.tag)
        val plantsById = plants.filterNot { it.isDeleted }.associateBy { it.id }
        val propagationsById = propagations.filterNot { it.isDeleted }.associateBy { it.id }
        val tiles = mutableListOf<PhotoTile>()
        for (photo in photos) {
            if (photo.isDeleted || photo.isReference) continue
            when (photo.subjectType) {
                SubjectType.Plant -> {
                    val plant = plantsById[photo.subjectId] ?: continue
                    if (filter.plantId != null && plant.id != filter.plantId) continue
                    if (filter.roomId != null && !places.isIn(plant.placeId, filter.roomId)) continue
                    if (tag != null && plant.tags.none { sameTag(it, tag) }) continue
                    tiles += PhotoTile(photo, SubjectType.Plant, plant.id, plant.displayName(language))
                }
                SubjectType.Propagation -> {
                    val propagation = propagationsById[photo.subjectId] ?: continue
                    if (filter.plantId != null || tag != null) continue
                    if (filter.roomId != null && !places.isIn(propagation.placeId, filter.roomId)) continue
                    tiles += PhotoTile(photo, SubjectType.Propagation, propagation.id, propagation.displayName(language))
                }
                else -> continue
            }
        }
        return tiles
    }

    /** The rooms that have at least one of the photos in them, in the order of the rooms. A room includes its spots. */
    fun roomsWithPhotos(
        tiles: List<PhotoTile>, plants: List<Plant>, propagations: List<Propagation>, places: Places,
    ): List<Place> {
        // Many photos are of the same few plants, and those stand in even fewer places
        val pictured = tiles.mapTo(HashSet()) { it.kind to it.subjectId }
        val used = buildSet {
            for (plant in plants) if ((SubjectType.Plant to plant.id) in pictured) add(plant.placeId)
            for (propagation in propagations)
                if ((SubjectType.Propagation to propagation.id) in pictured) add(propagation.placeId)
        }
        return places.rooms.filter { room -> used.any { places.isIn(it, room.id) } }
    }

    /** The tiles grouped by the month they were taken in the given zone, newest first. */
    fun months(
        photos: List<Photo>, plants: List<Plant>, propagations: List<Propagation>,
        places: Places, zone: TimeZone, filter: AllPhotosFilter = AllPhotosFilter(), language: String = "en",
    ): List<PhotoMonth> = group(tiles(photos, plants, propagations, places, filter, language), zone)

    fun group(tiles: List<PhotoTile>, zone: TimeZone): List<PhotoMonth> {
        val byMonth = tiles.groupBy {
            val local = it.photo.takenAt.toLocalDateTime(zone)
            local.year to local.month.number
        }
        return byMonth.keys
            .sortedWith(compareByDescending<Pair<Int, Int>> { it.first }.thenByDescending { it.second })
            .map { key -> PhotoMonth(key.first, key.second, byMonth.getValue(key).sortedByDescending { it.photo.takenAt }) }
    }
}
