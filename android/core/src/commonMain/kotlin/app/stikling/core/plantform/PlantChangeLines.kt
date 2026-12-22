package app.stikling.core.plantform

import app.stikling.core.model.DotNetText
import app.stikling.core.model.GrowLight
import app.stikling.core.model.GrowingMedium
import app.stikling.core.model.PlantStatus
import app.stikling.core.today.Places
import kotlinx.datetime.LocalDate
import kotlinx.datetime.daysUntil
import kotlinx.serialization.json.*

/**
 * What the form knows the names of. A pot, mix or feed without a name is left unsaid, and a self-watering
 * pot changes how a plant is watered.
 */
class PlantLookups(
    val places: Places = Places(),
    val lights: List<GrowLight> = emptyList(),
    val potName: (String) -> String? = { null },
    val mixName: (String) -> String? = { null },
    val feedName: (String) -> String? = { null },
    val selfWatering: (String) -> Boolean = { false },
)

/** A line of history: the key and values each device shows in its own language, and the English saved with them. */
internal class PlantLine(val key: String, val english: String, vararg val args: JsonObject) {
    fun json() = buildJsonObject {
        put("key", key)
        put("args", JsonArray(args.toList()))
    }
}

private fun arg(key: String, value: JsonPrimitive) = buildJsonObject {
    for (field in listOf("text", "enum", "enums", "number", "day")) put(field, if (field == key) value else JsonNull)
}
private fun text(value: String) = arg("text", JsonPrimitive(value))
private fun number(value: Int) = arg("number", JsonPrimitive(value))
private fun day(value: LocalDate) = arg("day", JsonPrimitive(value.toString()))
private fun choice(type: String, name: String) = arg("enum", JsonPrimitive("$type.$name"))

// The English words of the web app's Labels, which the saved text holds
private fun word(status: PlantStatus) = when (status) {
    PlantStatus.Active -> "In collection"
    PlantStatus.GivenAway -> "Given away"
    else -> status.name
}
private fun word(medium: GrowingMedium) = when (medium) {
    GrowingMedium.OrchidBark -> "Orchid bark"
    GrowingMedium.Leca -> "LECA"
    GrowingMedium.Pon -> "PON"
    GrowingMedium.Sphagnum -> "Sphagnum moss"
    GrowingMedium.CormRiser -> "Corm riser"
    else -> medium.name
}
private fun word(light: LightName) = when (light) {
    LightName.Low -> "Low light"
    LightName.Medium -> "Medium light"
    LightName.BrightIndirect -> "Bright indirect"
    LightName.DirectSun -> "Some direct sun"
}
private fun word(reason: LeftBecauseName) = when (reason) {
    LeftBecauseName.LostTrack -> "Lost track of it"
    LeftBecauseName.Culled -> "Culled"
    LeftBecauseName.Pests -> "Thrown out for pests"
}

/** `HistoryText` and the first entry of a new plant. */
internal object PlantHistoryLines {
    private val months = listOf("January", "February", "March", "April", "May", "June", "July", "August",
        "September", "October", "November", "December")

    fun first(plant: PlantRow): List<PlantLine> {
        if (plant.flag("livesElsewhere")) return listOf(PlantLine("AddedLivesElsewhere", "Added as a plant that lives with someone else"))
        val propagated = plant.text("origin") == "Propagated"
        val key = if (propagated) "AddedPropagated" else "AddedToCollection"
        val added = if (propagated) "Added as a propagated plant" else "Added to collection"
        val acquired = plant.text("acquiredOn")
        val line = when (acquired?.length) {
            4 -> requireNotNull(plant.looseStart("acquiredOn")).year.let { PlantLine(key + "Year", "$added, $it", number(it)) }
            7 -> requireNotNull(plant.looseStart("acquiredOn")).let {
                PlantLine(key + "Month", "$added, ${months[it.month.ordinal]} ${it.year.toString().padStart(4, '0')}", day(it))
            }
            else -> PlantLine(key, added)
        }
        return listOfNotNull(line, PlantLine("PutInQuarantine", "Put in quarantine").takeIf { plant.text("quarantinedSince") != null })
    }

    /** `PlantChanges.Lines`, in the same order. */
    fun changes(before: PlantRow, after: PlantRow, lookups: PlantLookups): List<PlantLine> = buildList {
        val statusChanged = before.status != after.status
        if (statusChanged)
            add(PlantLine("StatusChanged", "Status: ${word(after.status)} (was ${word(before.status)})",
                choice("PlantStatus", after.status.name), choice("PlantStatus", before.status.name)))

        val cause = after.text("causeOfDeath")
        if (cause != null && before.text("causeOfDeath") != cause)
            add(PlantLine("WhatHappened", "What happened: $cause", text(cause)))

        val reason = after.tolerant("leftBecause", LeftBecauseName.entries)
        if (reason != null && before.tolerant("leftBecause", LeftBecauseName.entries) != reason)
            add(PlantLine("LeftBecause", "Reason: ${word(reason)}", choice("LeftBecause", reason.name)))

        if (after.text("leftTo") != before.text("leftTo") || after.text("leftFor") != before.text("leftFor") || statusChanged)
            departure(after)?.let(::add)

        location(before.id("placeId"), after.id("placeId"), lookups.places)?.let(::add)

        if (before.medium != after.medium)
            add(PlantLine("MediumChanged", "Now grows in ${word(after.medium)} (was ${word(before.medium)})",
                choice("GrowingMedium", after.medium.name), choice("GrowingMedium", before.medium.name)))

        if (before.howMany != after.howMany)
            add(PlantLine("HowManyChanged", "How many: ${before.howMany} to ${after.howMany}",
                number(before.howMany), number(after.howMany)))

        val wasLight = before.text("light")?.let { LightName.valueOf(it) }
        val light = after.text("light")?.let { LightName.valueOf(it) }
        if (wasLight != light)
            add(when {
                light == null -> PlantLine("LightCleared", "Light setting cleared")
                wasLight == null -> PlantLine("LightChangedFromUnset", "Light: ${word(light)} (was not set)",
                    choice("LightLevel", light.name))
                else -> PlantLine("LightChanged", "Light: ${word(light)} (was ${word(wasLight)})",
                    choice("LightLevel", light.name), choice("LightLevel", wasLight.name))
            })

        fun pot(key: String, name: (String) -> String?, into: Pair<String, String>, outOf: Pair<String, String>) {
            val now = after.id(key)
            if (before.id(key) == now) return
            if (now == null) add(PlantLine(outOf.first, outOf.second))
            else name(now)?.let { add(PlantLine(into.first, "${into.second} $it", text(it))) }
        }
        pot("innerPotId", lookups.potName, "PottedInto" to "Potted into", "TakenOutOfPot" to "Taken out of its pot")
        pot("outerPotId", lookups.potName, "NowStandsIn" to "Now stands in", "OuterPotRemoved" to "No longer in an outer pot")
        pot("soilMixId", lookups.mixName, "NowInMix" to "Now in", "MixRemoved" to "No longer in a saved mix")

        wateringFeed(before, after, lookups.feedName)?.let(::add)

        if (before.potsTaken != after.potsTaken && after.hasLeft)
            add(when {
                after.potsTaken == "Inner" -> PlantLine("PotWentWithIt", "Its pot went with it")
                after.potsTaken == "All" && after.text("innerPotId") == null ->
                    PlantLine("OuterPotWentWithIt", "Its outer pot went with it")
                after.potsTaken == "All" -> PlantLine("PotsWentWithIt", "Its pot and outer pot went with it")
                else -> PlantLine("PotsStayed", "Its pots stayed here")
            })

        val wick = PlantLine("OuterPotWick", "Now has a wick into the outer pot's water")
        if (before.flag("waterInOuterPot") != after.flag("waterInOuterPot")) {
            add(if (after.flag("waterInOuterPot")) PlantLine("WateredInOuterPot", "Now watered in the outer pot")
                else PlantLine("NotWateredInOuterPot", "No longer watered in the outer pot"))
            if (after.outerPotWateringShown == "Wick") add(wick)
        } else if (before.outerPotWateringShown != after.outerPotWateringShown && after.outerPotWateringShown != null) {
            add(if (after.outerPotWateringShown == "Wick") wick
                else PlantLine("OuterPotSubmerged", "Now sits in the outer pot's water"))
        }

        labels(before, after, "tags", "Tagged" to "Tagged", "Untagged" to "No longer tagged")
        labels(before, after, "needsAHand", "MarkedNeedsAHand" to "Needs a hand:", "NoLongerNeedsAHand" to "No longer needs a hand:")

        val wasQuarantined = before.text("quarantinedSince") != null
        val quarantined = after.text("quarantinedSince") != null
        if (wasQuarantined != quarantined)
            add(if (quarantined) PlantLine("PutInQuarantine", "Put in quarantine") else PlantLine("OutOfQuarantine", "Out of quarantine"))

        // A plant that died or left stops being dormant, and the status change already says so
        val dormant = after.text("dormantSince") != null
        if ((before.text("dormantSince") != null) != dormant && !after.gone)
            add(if (dormant) PlantLine("WentDormant", "Went dormant") else PlantLine("WokeUp", "Woke up from dormancy"))

        verdict(before, after)
        transition(before, after)
    }

    private fun departure(plant: PlantRow): PlantLine? {
        val to = formText(plant.text("leftTo"))
        val forWhat = formText(plant.text("leftFor"))
        if (to == null && forWhat == null) return null
        return when (plant.status) {
            PlantStatus.Sold -> when {
                to == null -> PlantLine("DepartureSoldFor", "Sold for $forWhat", text(requireNotNull(forWhat)))
                forWhat != null -> PlantLine("DepartureSoldToFor", "Sold to $to for $forWhat", text(to), text(forWhat))
                else -> PlantLine("DepartureSoldTo", "Sold to $to", text(to))
            }
            PlantStatus.GivenAway -> when {
                to == null -> PlantLine("DepartureSwappedFor", "Swapped for $forWhat", text(requireNotNull(forWhat)))
                forWhat != null -> PlantLine("DepartureGivenToSwapped", "Given to $to \u00b7 swapped for $forWhat", text(to), text(forWhat))
                else -> PlantLine("DepartureGivenTo", "Given to $to", text(to))
            }
            else -> null
        }
    }

    private fun location(before: String?, after: String?, places: Places): PlantLine? {
        if (before == after) return null
        val from = before?.let(places::nameOf)
        val to = after?.let(places::nameOf)
        // Two ids with one name are a place and the one it was merged into, which is no move
        if (after != null && (to == null || formTextKey(from) == formTextKey(to))) return null
        return when {
            to == null && from == null -> PlantLine("RemovedFromRoom", "Removed from its room")
            to == null -> PlantLine("RemovedFrom", "Removed from $from", text(requireNotNull(from)))
            before == null -> PlantLine("PlacedIn", "Placed in $to", text(to))
            from == null -> PlantLine("MovedTo", "Moved to $to", text(to))
            else -> PlantLine("MovedFromTo", "Moved from $from to $to", text(from), text(to))
        }
    }

    /** `GrowLights.MoveLines`: what a move says about the lamps over the two places. */
    fun lamps(before: String?, after: String?, lookups: PlantLookups): List<PlantLine> {
        fun lighting(placeId: String?): List<GrowLight> {
            val place = lookups.places.find(placeId) ?: return emptyList()
            val roomId = lookups.places.roomOf(place.id)?.id
            return lookups.lights.filter { light ->
                val lit = if (light.isDeleted) null else lookups.places.find(light.placeId)
                lit != null && (lit.id == place.id || lit.id == roomId)
            }
        }
        val was = lighting(before)
        val now = lighting(after)
        val names = now.joinToString(", ") { it.name }
        return when {
            was.isNotEmpty() && now.isEmpty() -> listOf(PlantLine("NoLongerUnderGrowLight", "No longer under a grow light"))
            was.isEmpty() && now.isNotEmpty() -> listOf(PlantLine("NowUnderGrowLight", "Now under a grow light: $names", text(names)))
            else -> emptyList()
        }
    }

    private fun wateringFeed(before: PlantRow, after: PlantRow, feedName: (String) -> String?): PlantLine? {
        fun every(plant: PlantRow) = if (plant.id("wateringFeedId") == null) null
            else (plant.whole("wateringFeedEvery") ?: 1).coerceIn(1, 3)
        val every = every(after)
        val feed = after.id("wateringFeedId")
        if (before.id("wateringFeedId") == feed && every(before) == every) return null
        if (feed == null) return PlantLine("FedStopped", "No longer fed with the watering")
        val name = feedName(feed) ?: return null
        val (key, how) = when (every) {
            2 -> "FedEverySecond" to "every second watering"
            3 -> "FedEveryThird" to "every third watering"
            else -> "FedEveryWatering" to "every watering"
        }
        return PlantLine(key, "Fed with the watering: $name, $how", text(name))
    }

    private fun MutableList<PlantLine>.labels(before: PlantRow, after: PlantRow, key: String,
                                              added: Pair<String, String>, removed: Pair<String, String>) {
        val was = PlantRecordRules.labels(before.texts(key))
        val now = PlantRecordRules.labels(after.texts(key))
        fun others(of: List<String>, than: List<String>) =
            of.filter { tag -> than.none { DotNetText.ignoreCaseKey(it) == DotNetText.ignoreCaseKey(tag) } }
        others(now, was).forEach { add(PlantLine(added.first, "${added.second} $it", text(it))) }
        others(was, now).forEach { add(PlantLine(removed.first, "${removed.second} $it", text(it))) }
    }

    private fun MutableList<PlantLine>.verdict(before: PlantRow, after: PlantRow) {
        val was = before.tolerant("verdict", VerdictName.entries)
        val now = after.tolerant("verdict", VerdictName.entries)
        if (now == null) {
            if (was != null) add(PlantLine("VerdictCleared", "Keep or pass cleared"))
            return
        }
        val reason = formText(after.text("verdictReason"))
        if (was != now || formText(before.text("verdictReason")) != reason) {
            val (key, english) = when (now) {
                VerdictName.Keep -> "VerdictKept" to "Kept"
                VerdictName.Pass -> "VerdictPassed" to "Passed"
                VerdictName.Undecided -> "VerdictUndecided" to "Undecided"
            }
            add(if (reason == null) PlantLine(key + "NoReason", english) else PlantLine(key, "$english: $reason", text(reason)))
        }
        val rating = after.whole("verdictRating")
        if (before.whole("verdictRating") != rating && rating != null)
            add(PlantLine("VerdictRated", "Rated $rating of 5", number(rating)))
    }

    private fun MutableList<PlantLine>.transition(before: PlantRow, after: PlantRow) {
        val medium = (after.text("transitionTo") ?: before.text("transitionTo"))?.let { GrowingMedium.valueOf(it) }
        // Without a medium the line says semi-hydro, which is what the move is for
        fun move(key: String, english: String) = if (medium != null)
            PlantLine(key, "$english ${word(medium)}", choice("GrowingMedium", medium.name))
        else PlantLine(key + "SemiHydro", "$english semi-hydro")

        val since = after.day("transitionSince")
        // A second move after a settled one has a new start day too
        if (since != null && before.day("transitionSince") != since)
            add(if (medium != null) move("StartedMoveTo", "Started the move to")
                else PlantLine("StartedMoveToSemiHydro", "Started the move to semi-hydro"))
        fun step(key: String, line: String, english: String) {
            if (before.text(key) == null && after.text(key) != null) add(PlantLine(line, english))
        }
        step("rootsWashedOn", "RootsWashed", "Roots washed")
        step("firstWaterRootOn", "FirstWaterRoot", "First new water root")
        step("firstNewLeafOn", "FirstNewLeaf", "First new leaf")
        if (!before.transitionSettled && after.transitionSettled) {
            val root = requireNotNull(after.day("firstWaterRootOn"))
            val leaf = requireNotNull(after.day("firstNewLeafOn"))
            val weeks = maxOf(1, requireNotNull(since).daysUntil(maxOf(root, leaf)) / 7)
            val after_ = if (weeks == 1) "after $weeks week" else "after $weeks weeks"
            add(if (medium != null) PlantLine("SettledIn", "Settled in to ${word(medium)} $after_",
                    choice("GrowingMedium", medium.name), number(weeks))
                else PlantLine("SettledInSemiHydro", "Settled in to semi-hydro $after_", number(weeks)))
        }
        if (before.day("transitionSince") != null && since == null && !before.transitionSettled)
            add(move("StoppedTrackingMove", "Stopped tracking the move to"))
    }

    /** "Identified as ..." when a name that was unsure has been found out. */
    fun identified(before: PlantRow, after: PlantRow): PlantLine? {
        if (before.tolerant("nameQualifier", SurenessName.entries) == null ||
            after.tolerant("nameQualifier", SurenessName.entries) != null) return null
        val genus = formText(after.text("genus"))?.let { it.first().uppercaseChar() + DotNetText.lower(it.drop(1)) }
        val species = formText(after.text("species"))?.let(DotNetText::lower)
        val cultivar = formText(after.text("cultivar"))?.trim('\'', '"')?.ifEmpty { null }
        val botanical = listOfNotNull(genus, species, cultivar?.let { "'$it'" }, formText(after.text("nameNote")))
        // A valid plant without any part of a botanical name has a nickname
        val name = if (botanical.isEmpty()) formText(after.text("nickname")).orEmpty() else botanical.joinToString(" ")
        return PlantLine("IdentifiedAs", "Identified as $name", text(name))
    }
}
