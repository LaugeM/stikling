package app.stikling.core.timeline

import app.stikling.core.care.TimelineKind
import app.stikling.core.model.TimelineEvent
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.json.*

/**
 * `HistoryText` in Core, for reading. The app saves what it writes in a history in English, with the values of each
 * line beside it. Entries from before that have only the text, which is read back into lines here.
 */
object HistoryText {
    /**
     * `HistoryText.Show`: what a screen shows for an entry. [render] gives a line in the reader's language, or null for
     * one this version doesn't know. In English, the saved text stands unless [inches] asks for other lengths.
     */
    fun show(
        saved: String?, lines: List<JsonObject>, kind: TimelineKind?, event: TimelineEvent?, english: Boolean,
        inches: Boolean, render: (JsonObject) -> String?,
    ): String? {
        val text = saved.orEmpty()
        if (kind == TimelineKind.Note || kind == TimelineKind.Photo || text.isEmpty() && lines.isEmpty()) return saved
        if (english) {
            if (!inches || lines.isEmpty()) return saved
            return lines.map { render(it) ?: return saved }.joinToString("\n")
        }
        val stored = text.split('\n')
        if (lines.isNotEmpty()) {
            return lines.mapIndexed { i, line ->
                render(line) ?: if (stored.size == lines.size) stored[i] else return saved
            }.joinToString("\n")
        }
        // The note under a problem or a leaf is the person's own, so only the first line is read
        val read = if (event == TimelineEvent.Problem || event == TimelineEvent.NewLeaf) 1 else stored.size
        val parsed = parse(stored.take(read).joinToString("\n"))
        return stored.mapIndexed { i, line -> parsed.getOrNull(i)?.let(render) ?: line }.joinToString("\n")
    }

    /** Compiles the patterns, which [parse] otherwise does the first time it is used. */
    fun prepare() {
        templates
        careLine
    }

    /** `HistoryText.Parse`: one line for each line of the English [text], or null where no template matches. */
    fun parse(text: String): List<JsonObject?> = text.split('\n').map(::match)

    /**
     * A value in a template: T text, N number, M month, E enum, L enum in lower case, F enum with a small first
     * letter, and the lists A as they are, S as a sentence and B with small first letters.
     */
    private class Arg(val kind: Char, val type: String = "")

    private class Template(val key: String, val english: String, val args: List<Arg>, val count: Int, val one: Boolean) {
        /** Which value each group of [pattern] is. */
        val order: List<Int> = slot.findAll(english).map { it.groupValues[1].toInt() }.toList()
        val pattern: Regex = buildString {
            var at = 0
            for (found in slot.findAll(english)) {
                append(Regex.escape(english.substring(at, found.range.first)))
                append(group(args[found.groupValues[1].toInt()]))
                at = found.range.last + 1
            }
            append(Regex.escape(english.substring(at)))
        }.toRegex()
    }

    private val slot = Regex("""\{(\d+)\}""")

    private val months = listOf("january", "february", "march", "april", "may", "june", "july", "august",
        "september", "october", "november", "december")

    // The English words of the web app, in the order of each enum
    private val words: Map<String, List<Pair<String, String>>> = mapOf(
        "PlantStatus" to listOf("Active" to "In collection", "Died" to "Died", "GivenAway" to "Given away", "Sold" to "Sold"),
        "LeftBecause" to listOf("LostTrack" to "Lost track of it", "Culled" to "Culled", "Pests" to "Thrown out for pests"),
        "GrowingMedium" to listOf("Soil" to "Soil", "OrchidBark" to "Orchid bark", "Leca" to "LECA", "Pon" to "PON",
            "Perlite" to "Perlite", "Sphagnum" to "Sphagnum moss", "Water" to "Water", "CormRiser" to "Corm riser", "Other" to "Other"),
        "LightLevel" to listOf("Low" to "Low light", "Medium" to "Medium light", "BrightIndirect" to "Bright indirect",
            "DirectSun" to "Some direct sun"),
        "PropagationStage" to listOf("Started" to "Started", "Rooting" to "Rooting", "Rooted" to "Rooted", "Done" to "Done",
            "Failed" to "Failed"),
        "PropagationType" to listOf("Cutting" to "Cutting", "Corm" to "Corm", "Offset" to "Offset / pup", "Seed" to "Seed",
            "Division" to "Division", "AirLayer" to "Air layer", "Leaf" to "Leaf", "Other" to "Other"),
        "RootingAid" to listOf("RootingPowder" to "Rooting powder", "RootingGel" to "Rooting gel", "Cinnamon" to "Cinnamon",
            "WillowWater" to "Willow water", "HumidityDome" to "Humidity dome or bag", "HeatMat" to "Heat mat"),
        "CareKind" to listOf("Watered" to "Watered", "Fertilised" to "Fertilised", "ToppedUp" to "Topped up",
            "Flushed" to "Flushed", "Repotted" to "Repotted", "Pruned" to "Pruned", "Rotated" to "Rotated",
            "LeavesCleaned" to "Leaves cleaned", "Harvested" to "Harvested", "MoistureReading" to "Moisture reading"),
        "FailReason" to listOf("Rotted" to "rotted", "DriedOut" to "dried out", "Pests" to "pests", "Mould" to "mould",
            "NeverRooted" to "never rooted", "DontKnow" to "don't know"),
        "ProblemSign" to listOf("YellowLeaves" to "Yellow leaves", "BrownTips" to "Brown or crispy tips", "Drooping" to "Drooping",
            "Spots" to "Spots on leaves", "LeafDrop" to "Dropping leaves", "RootRot" to "Root rot", "MushyStem" to "Mushy stem",
            "Sunburn" to "Sunburn", "Leggy" to "Leggy or pale", "Edema" to "Bumps under the leaves", "PaleLeaves" to "Pale leaves",
            "PaleNewGrowth" to "New growth small and pale", "LostVariegation" to "Lost its variegation",
            "Speckled" to "Tiny speckles", "Sticky" to "Sticky leaves", "Curled" to "Curled or twisted", "Other" to "Something else"),
        "ProblemAction" to listOf("CutOffLeaves" to "Cut off leaves", "MovedIt" to "Moved it", "WateredLess" to "Watered less",
            "WateredMore" to "Watered more", "Repotted" to "Repotted", "CutAwayRoots" to "Cut away roots",
            "MoreLight" to "More light", "LessLight" to "Less light"),
        "ProblemTrend" to listOf("Better" to "Better", "Same" to "About the same", "Worse" to "Worse"),
        "ProblemOutcome" to listOf("GotBetter" to "Got better", "WentAway" to "Went away by itself", "DidntHelp" to "Nothing helped",
            "Died" to "It died"),
        "Variegation" to listOf("Reverted" to "Reverted", "Low" to "Low", "Medium" to "Medium", "High" to "High",
            "AllWhite" to "All white"),
        "Pest" to listOf("SpiderMites" to "Spider mites", "Thrips" to "Thrips", "FungusGnats" to "Fungus gnats",
            "Mealybugs" to "Mealybugs", "Scale" to "Scale", "Aphids" to "Aphids", "Whitefly" to "Whitefly", "Other" to "Other"),
    )

    private fun lowerFirst(text: String) = if (text.isEmpty()) text else text[0].lowercaseChar() + text.substring(1)

    /** The words a value of [arg] can be saved as, with the value's name. */
    private fun map(arg: Arg): Map<String, String> = buildMap {
        for ((name, word) in words.getValue(arg.type)) {
            val written = when (arg.kind) {
                'L' -> word.lowercase()
                'F', 'B' -> lowerFirst(word)
                else -> word
            }
            val value = "${arg.type}.$name"
            if (written !in this) put(written, value)
            if (arg.kind == 'S' && lowerFirst(word) !in this) put(lowerFirst(word), value)
        }
    }

    private fun oneOf(choices: Collection<String>) = choices.sortedByDescending { it.length }.joinToString("|") { Regex.escape(it) }

    private fun group(arg: Arg) = when (arg.kind) {
        'T' -> "([^\\n]+?)"
        'N' -> "(-?[0-9]+(?:\\.[0-9]+)?)"
        'M' -> "([A-Za-z]+ [0-9]{4})"
        'E', 'L', 'F' -> "(" + oneOf(map(arg).keys) + ")"
        else -> "([^\\n]*?)"
    }

    // As HistoryCatalog, in its order: the first template that fits a text wins
    private val templates: List<Template> by lazy {
        buildList {
            fun txt() = Arg('T')
            fun num() = Arg('N')
            fun month() = Arg('M')
            fun of(type: String) = Arg('E', type)
            fun add(key: String, english: String, vararg args: Arg) = add(Template(key, english, args.toList(), -1, false))
            fun plural(key: String, count: Int, one: String, other: String, vararg args: Arg) {
                add(Template(key, one, args.toList(), count, true))
                add(Template(key, other, args.toList(), count, false))
            }

            add("StatusChanged", "Status: {0} (was {1})", of("PlantStatus"), of("PlantStatus"))
            add("WhatHappened", "What happened: {0}", txt())
            add("LeftBecause", "Reason: {0}", of("LeftBecause"))
            add("DepartureSoldToFor", "Sold to {0} for {1}", txt(), txt())
            add("DepartureSoldTo", "Sold to {0}", txt())
            add("DepartureSoldFor", "Sold for {0}", txt())
            add("DepartureSwappedFor", "Swapped for {0}", txt())
            add("DepartureGivenToSwapped", "Given to {0} · swapped for {1}", txt(), txt())
            add("DepartureGivenTo", "Given to {0}", txt())
            add("RemovedFromRoom", "Removed from its room")
            add("RemovedFrom", "Removed from {0}", txt())
            add("PlacedIn", "Placed in {0}", txt())
            add("GotGrowLight", "Got a grow light: {0}", txt())
            add("GrowLightRemoved", "Grow light removed: {0}", txt())
            add("NowUnderGrowLight", "Now under a grow light: {0}", txt())
            add("NoLongerUnderGrowLight", "No longer under a grow light")
            add("MovedTo", "Moved to {0}", txt())
            add("MovedFromTo", "Moved from {0} to {1}", txt(), txt())
            add("MediumChanged", "Now grows in {0} (was {1})", of("GrowingMedium"), of("GrowingMedium"))
            add("HowManyChanged", "How many: {0} to {1}", num(), num())
            add("LightChangedFromUnset", "Light: {0} (was not set)", of("LightLevel"))
            add("LightChanged", "Light: {0} (was {1})", of("LightLevel"), of("LightLevel"))
            add("LightCleared", "Light setting cleared")
            add("PottedInto", "Potted into {0}", txt())
            add("TakenOutOfPot", "Taken out of its pot")
            add("NowStandsIn", "Now stands in {0}", txt())
            add("OuterPotRemoved", "No longer in an outer pot")
            add("NowInMix", "Now in {0}", txt())
            add("MixRemoved", "No longer in a saved mix")
            add("FedStopped", "No longer fed with the watering")
            add("FedEverySecond", "Fed with the watering: {0}, every second watering", txt())
            add("FedEveryThird", "Fed with the watering: {0}, every third watering", txt())
            add("FedEveryWatering", "Fed with the watering: {0}, every watering", txt())
            add("PotWentWithIt", "Its pot went with it")
            add("OuterPotWentWithIt", "Its outer pot went with it")
            add("PotsWentWithIt", "Its pot and outer pot went with it")
            add("PotsStayed", "Its pots stayed here")
            add("WateredInOuterPot", "Now watered in the outer pot")
            add("NotWateredInOuterPot", "No longer watered in the outer pot")
            add("OuterPotWick", "Now has a wick into the outer pot's water")
            add("OuterPotSubmerged", "Now sits in the outer pot's water")
            add("Tagged", "Tagged {0}", txt())
            add("Untagged", "No longer tagged {0}", txt())
            add("MarkedNeedsAHand", "Needs a hand: {0}", txt())
            add("NoLongerNeedsAHand", "No longer needs a hand: {0}", txt())
            add("PutInQuarantine", "Put in quarantine")
            add("OutOfQuarantine", "Out of quarantine")
            add("VerdictKept", "Kept: {0}", txt())
            add("VerdictKeptNoReason", "Kept")
            add("VerdictPassed", "Passed: {0}", txt())
            add("VerdictPassedNoReason", "Passed")
            add("VerdictUndecided", "Undecided: {0}", txt())
            add("VerdictUndecidedNoReason", "Undecided")
            add("VerdictCleared", "Keep or pass cleared")
            add("VerdictRated", "Rated {0} of 5", num())
            add("WentDormant", "Went dormant")
            add("WokeUp", "Woke up from dormancy")
            add("StartedMoveToSemiHydro", "Started the move to semi-hydro")
            add("StartedMoveTo", "Started the move to {0}", of("GrowingMedium"))
            add("RootsWashed", "Roots washed")
            add("FirstWaterRoot", "First new water root")
            add("FirstNewLeaf", "First new leaf")
            plural("SettledInSemiHydro", 0, "Settled in to semi-hydro after {0} week",
                "Settled in to semi-hydro after {0} weeks", num())
            plural("SettledIn", 1, "Settled in to {0} after {1} week", "Settled in to {0} after {1} weeks",
                of("GrowingMedium"), num())
            add("StoppedTrackingMoveSemiHydro", "Stopped tracking the move to semi-hydro")
            add("StoppedTrackingMove", "Stopped tracking the move to {0}", of("GrowingMedium"))
            add("StageChanged", "Stage: {0} (was {1})", of("PropagationStage"), of("PropagationStage"))
            add("CountChanged", "Count: {0} (was {1})", num(), num())
            add("PottedUpChanged", "Potted up: {0} (was {1})", num(), num())
            add("GivenAwayChanged", "Given away: {0} (was {1})", num(), num())
            add("FailedChanged", "Failed: {0} (was {1})", num(), num())
            add("NewSetup", "New setup: {0}", txt())
            add("FirstRootOnDay", "First root on day {0}", num())
            add("FirstRootCleared", "First root date cleared")
            add("FirstLeafOnDay", "First leaf on day {0}", num())
            add("FirstLeafCleared", "First leaf date cleared")
            add("SeedsCameUp", "Seeds: {0} of {1} came up", num(), num())
            add("SeedCountCleared", "Seed count cleared")
            add("CormSize", "Corm size: {0} mm", num())
            add("CormSizeCleared", "Corm size cleared")
            add("NoRootingAids", "No rooting aids")
            add("RootingAids", "Rooting aids: {0}", Arg('A', "RootingAid"))
            plural("CutEndDriedDays", 0, "Cut end dried: {0} day", "Cut end dried: {0} days", num())
            plural("CutEndDriedHours", 0, "Cut end dried: {0} hour", "Cut end dried: {0} hours", num())
            add("CutEndNotDried", "Cut end no longer dried first")
            add("AddedLivesElsewhere", "Added as a plant that lives with someone else")
            add("AddedToCollectionMonth", "Added to collection, {0}", month())
            add("AddedToCollectionYear", "Added to collection, {0}", num())
            add("AddedToCollection", "Added to collection")
            add("AddedPropagatedMonth", "Added as a propagated plant, {0}", month())
            add("AddedPropagatedYear", "Added as a propagated plant, {0}", num())
            add("AddedPropagated", "Added as a propagated plant")
            add("SplitOffFrom", "Split off from {0}", txt())
            add("PottedUpFromPropagation", "Potted up from a propagation")
            add("IdentifiedAs", "Identified as {0}", txt())
            add("PottedTogetherWith", "Potted together with {0}", txt())
            add("PottedInWithIt", "{0} potted in with it, {1} in the pot now", txt(), num())
            add("TakenOutOfSharedPot", "Taken out of the pot it shared")
            add("TakenOutOfPotOf", "Taken out of {0}'s pot", txt())
            add("PlantTakenOut", "{0} taken out, {1} in the pot now", txt(), num())
            add("SomeDied", "{0} died, {1} left", num(), num())
            add("GaveSomeAway", "Gave {0} away, {1} left", num(), num())
            add("GaveSomeTo", "Gave {0} to {1}, {2} left", num(), txt(), num())
            add("PottedUpOnTheirOwn", "Potted {0} up on their own: {1}", num(), txt())
            add("Started", "Started {0}× {1} in {2}", num(), Arg('L', "PropagationType"), of("GrowingMedium"))
            add("BatchOf", "{0}× {1} in {2}", num(), Arg('L', "PropagationType"), of("GrowingMedium"))
            add("PottedUp", "Potted up {0}: {1}", num(), txt())
            add("FailedWithReasonNote", "{0} failed: {1}, {2}", num(), of("FailReason"), txt())
            add("FailedWithReason", "{0} failed: {1}", num(), of("FailReason"))
            add("FailedWithNote", "{0} failed: {1}", num(), txt())
            add("Failed", "{0} failed", num())
            add("FinishedAll", "Finished: {0} potted up, {1} given away, {2} failed", num(), num(), num())
            add("FinishedPottedGiven", "Finished: {0} potted up, {1} given away", num(), num())
            add("FinishedPottedFailed", "Finished: {0} potted up, {1} failed", num(), num())
            add("FinishedGivenFailed", "Finished: {0} given away, {1} failed", num(), num())
            add("FinishedPotted", "Finished: {0} potted up", num())
            add("FinishedGiven", "Finished: {0} given away", num())
            add("FinishedFailed", "Finished: {0} failed", num())
            add("FinishedNothing", "Finished: nothing yet")
            add("SoldToWho", "Sold {0} to {1} for {2}", num(), txt(), num())
            add("SoldCuttings", "Sold {0} for {1}", num(), num())
            add("GaveToWho", "Gave {0} to {1}", num(), txt())
            add("GaveAway", "Gave {0} away", num())
            add("SplitOff", "Split {0} off into its own propagation", num())
            add("FloweringBuds", "Spike or buds")
            add("FloweringInFlower", "In flower")
            add("FloweringDone", "Done flowering")
            add("ProblemOpened", "Something's wrong: {0}", Arg('B', "ProblemSign"))
            add("ProblemUpdateTrendActions", "{0} · {1}", of("ProblemTrend"), Arg('S', "ProblemAction"))
            add("ProblemUpdateTrend", "{0}", of("ProblemTrend"))
            add("ProblemUpdateActions", "{0}", Arg('S', "ProblemAction"))
            add("ProblemUpdateEmpty", "Update on the problem")
            add("ProblemClosed", "Problem over: {0}", Arg('F', "ProblemOutcome"))
            add("ProblemReopened", "The problem came back")
            add("PestFound", "{0} found", of("Pest"))
            add("PestTreatedWith", "Treated for {0}: {1}", Arg('F', "Pest"), txt())
            add("PestTreated", "Treated for {0}", Arg('F', "Pest"))
            add("PestChecked", "Checked for {0}", Arg('F', "Pest"))
            add("NewLeaf", "New leaf: {0}", of("Variegation"))
            add("LookedOver", "Looked over")
            add("MovedHouse", "Moved house")
            add("ReceivedFrom", "From {0}", txt())
        }
    }

    private fun match(line: String): JsonObject? {
        for (template in templates) {
            val found = template.pattern.matchEntire(line) ?: continue
            read(template, found)?.let { return it }
        }
        return care(line)
    }

    private fun read(template: Template, found: MatchResult): JsonObject? {
        val args = arrayOfNulls<JsonObject>(template.args.size)
        template.order.forEachIndexed { group, index ->
            args[index] = value(template.args[index], found.groupValues[group + 1]) ?: return null
        }
        val all = args.map { it ?: return null }
        if (template.count >= 0) {
            val count = (all[template.count]["number"] as? JsonPrimitive)?.contentOrNull?.toDoubleOrNull()
            if ((count == 1.0) != template.one) return null
        }
        return line(template.key, all)
    }

    private fun value(arg: Arg, text: String): JsonObject? {
        return when (arg.kind) {
            'T' -> argument("text", JsonPrimitive(text))
            'N' -> number(text)
            'M' -> {
                val (name, year) = text.split(' ')
                val month = months.indexOf(name.lowercase())
                if (month < 0 || year == "0000") null
                else argument("day", JsonPrimitive("$year-${(month + 1).toString().padStart(2, '0')}-01"))
            }
            'E', 'L', 'F' -> map(arg)[text]?.let { argument("enum", JsonPrimitive(it)) }
            else -> {
                val known = map(arg)
                if (text.isEmpty()) null
                else argument("enums", JsonArray(text.split(", ").map { JsonPrimitive(known[it] ?: return null) }))
            }
        }
    }

    // Kept as the digits read, since a number of litres or a count shouldn't become a floating point one
    @OptIn(ExperimentalSerializationApi::class)
    private fun number(digits: String): JsonObject {
        val sign = if (digits.startsWith('-')) "-" else ""
        val plain = digits.removePrefix("-")
        val whole = plain.substringBefore('.').trimStart('0').ifEmpty { "0" }
        val rest = if ('.' in plain) "." + plain.substringAfter('.') else ""
        return argument("number", JsonUnquotedLiteral(sign + whole + rest))
    }

    private fun argument(field: String, value: JsonElement) = buildJsonObject {
        for (name in listOf("text", "enum", "enums", "number", "day")) put(name, if (name == field) value else JsonNull)
    }

    private fun line(key: String, args: List<JsonObject>) = buildJsonObject {
        put("key", key)
        put("args", JsonArray(args))
    }

    private val careLine: Regex by lazy {
        Regex("(" + oneOf(words.getValue("CareKind").map { it.second }) + ")" +
            "(?:: ([0-9]+)/10)?(?: with ([^\\n]+?))?(?: \\(([0-9]+(?:\\.[0-9]+)? (?:ml|L))\\))?(?:: ([^\\n]+?))?" +
            "(?: · EC ([0-9]+\\.[0-9]+))?(?: · pH ([0-9]+\\.[0-9]+))?")
    }

    // Products and notes read the same in every language, so what follows the colon is kept as the note
    private fun care(line: String): JsonObject? {
        val found = careLine.matchEntire(line) ?: return null
        val none = argument("", JsonNull)
        fun part(group: Int) = found.groups[group]?.value
        val kind = words.getValue("CareKind").first { it.second == found.groupValues[1] }.first
        val water = part(4)?.let {
            val (amount, unit) = it.split(' ')
            number(if (unit == "ml") thousandth(amount) else amount)
        }
        return line("Care", listOf(
            argument("enum", JsonPrimitive("CareKind.$kind")),
            part(2)?.let(::number) ?: none,
            part(3)?.let { argument("text", JsonPrimitive(it)) } ?: none,
            water ?: none,
            none,
            part(5)?.let { argument("text", JsonPrimitive(it)) } ?: none,
            part(6)?.let(::number) ?: none,
            part(7)?.let(::number) ?: none,
        ))
    }

    /** Millilitres as litres, by moving the point. */
    private fun thousandth(amount: String): String {
        val whole = amount.substringBefore('.').padStart(4, '0')
        val fraction = if ('.' in amount) amount.substringAfter('.') else ""
        val moved = whole.dropLast(3) + "." + whole.takeLast(3) + fraction
        return moved.trimEnd('0').trimEnd('.')
    }
}
