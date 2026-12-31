package app.stikling.core.plants

import app.stikling.core.model.Place
import app.stikling.core.today.sortName

data class ColdGroup(val outdoors: Boolean, val room: Place?, val rows: List<PlantRow>)
data class ColdNight(val groups: List<ColdGroup>, val unknown: Int)

/** ColdNight.Mind counts spots under their rooms and treats an outdoor spot separately from its indoor room. */
fun PlantList.coldNight(night: Double, language: String): ColdNight {
    val active = rows.filter { it.active }
    val groups = active.filter { (it.plant.lowestTemperature ?: return@filter false) > night }
        .groupBy { row ->
            val outside = places.isOutdoors(row.plant.placeId)
            outside to row.room.takeUnless { outside }
        }.map { (place, plants) ->
            ColdGroup(place.first, place.second, plants.sortedWith(
                compareByDescending<PlantRow> { it.plant.lowestTemperature }.thenBy { it.plant.sortName(language) }))
        }.sortedWith(compareBy({ !it.outdoors }, { it.room == null }, { it.room?.name?.sortName(language) }))
    return ColdNight(groups, active.count { it.plant.lowestTemperature == null })
}
