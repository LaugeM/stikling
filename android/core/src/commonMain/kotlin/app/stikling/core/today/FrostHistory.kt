package app.stikling.core.today

import app.stikling.core.care.*
import app.stikling.core.model.*
import kotlinx.datetime.*

/** The part of SpotHistory used for putting plants back outside. */
internal class FrostHistory(private val places: Places) {
    private val known = places.namesEverUsed()
    private val learned = mutableMapOf<String, String>()
    private data class Stay(
        val entered: String, val follows: Boolean = false, var left: String? = null, var until: LocalDate? = null,
    )

    fun stoodOutside(plants: List<Plant>, index: TodayIndex, frost: LocalDate, zone: TimeZone): List<Plant> {
        val outside = places.live.filter { places.isOutdoors(it.id) && !places.isFrostFree(it.id) }
        if (outside.isEmpty()) return emptyList()
        val drafts = plants.sortedBy { it.id }.associateWith { plant ->
            val entries = index.plantChangesBySubject[plant.id].orEmpty()
                .filter { !it.isDeleted && it.kind == TimelineKind.Change && it.subjectType == SubjectType.Plant }
                .sortedWith(compareBy({ it.occurredAt }, { it.createdAt }, { it.id }))
            val stays = mutableListOf<Stay>()
            var current: Stay? = null
            for (entry in entries) {
                for ((from, to) in moves(entry)) {
                    if (from != null && current == null) current = Stay(from).also(stays::add)
                    current?.left = from
                    current?.until = entry.occurredAt.day(zone)
                    current = to?.let { Stay(it, from != null).also(stays::add) }
                }
            }
            stays
        }
        learn(drafts)
        val since = frost.minus(1, DateTimeUnit.YEAR)
        return drafts.filter { (plant, stays) ->
            val ids = stays.map { stay ->
                val id = resolve(stay.entered) ?: resolve(stay.left)
                val now = places.find(plant.placeId)?.id
                if (stay.until == null && now != null &&
                    (id == null || cleanPlace(stay.entered).equals(cleanPlace(places.nameOf(now)), true))
                ) now else id
            }
            stays.indices.any { i ->
                val end = stays[i].until ?: return@any false
                end > since && end <= frost && outside.any { place ->
                    places.isIn(ids[i], place.id) &&
                        !(stays.getOrNull(i + 1)?.follows == true && places.isIn(ids[i + 1], place.id))
                }
            }
        }.keys.toList()
    }

    private fun resolve(name: String?): String? {
        val clean = cleanPlace(name)?.lowercase() ?: return null
        known[clean]?.let { return it }
        learned[clean]?.let { return it }
        val room = clean.substringBefore(" / ")
        val id = known[room] ?: learned[room] ?: return null
        return places.live.firstOrNull {
            places.find(it.roomId)?.id == id && cleanPlace(it.name).equals(clean.substringAfter(" / "), true)
        }?.id ?: id
    }

    // A stay may have opened under an earlier room name. Learn aliases across the whole collection.
    private fun learn(drafts: Map<Plant, List<Stay>>) {
        val pairs = drafts.flatMap { (plant, stays) ->
            stays.map {
                Triple(cleanPlace(it.entered)?.lowercase(), cleanPlace(it.left)?.lowercase(),
                    if (it.until == null) places.find(plant.placeId)?.id else null)
            }
        }
        do {
            val size = learned.size
            for ((a, b, here) in pairs) {
                val first = resolve(a)
                val last = resolve(b) ?: here
                if (first == null && last != null && a != null) learned[a] = last
                if (last == null && first != null && b != null) learned[b] = first
            }
        } while (learned.size > size)
        val unclear = pairs.mapNotNull { (a, b, here) ->
            val other = resolve(b) ?: here
            a?.takeIf { it in learned && other != null && learned[it] != other }
        }
        unclear.forEach(learned::remove)
    }

    private fun moves(entry: TimelineEntry): List<Pair<String?, String?>> {
        entry.lines?.let { lines ->
            return lines.mapNotNull { line ->
                val args = line.args.mapNotNull { it.text }
                when (line.key) {
                    "MovedFromTo" -> if (args.size == 2) args[0] to args[1] else null
                    "MovedTo", "PlacedIn" -> args.singleOrNull()?.let { null to it }
                    "RemovedFrom" -> args.singleOrNull()?.let { it to null }
                    "RemovedFromRoom" -> null to null
                    else -> null
                }
            }
        }
        return entry.text.orEmpty().split('\n').mapNotNull { text ->
            when {
                text == "Removed from its room" -> null to null
                text.startsWith("Removed from ") -> text.removePrefix("Removed from ") to null
                text.startsWith("Placed in ") -> null to text.removePrefix("Placed in ")
                text.startsWith("Moved to ") -> null to text.removePrefix("Moved to ")
                text.startsWith("Moved from ") -> splitMove(text.removePrefix("Moved from "))
                else -> null
            }
        }
    }

    private fun splitMove(text: String): Pair<String, String>? =
        Regex(" to ").findAll(text).map { text.take(it.range.first) to text.drop(it.range.last + 1) }
            .maxByOrNull { (from, to) -> listOfNotNull(resolve(from), resolve(to)).size }
}
