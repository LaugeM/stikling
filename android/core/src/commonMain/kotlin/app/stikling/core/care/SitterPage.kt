package app.stikling.core.care

import app.stikling.core.measurements.*
import app.stikling.core.model.*
import app.stikling.core.storage.webField
import app.stikling.core.today.*
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.daysUntil
import kotlinx.serialization.json.*
import kotlin.math.abs

/** Platform resource and unit formatting. Resource names refer to the Android mapping for this page. */
interface SitterWords {
    val language: String
    val inches: Boolean
    fun text(resource: String, vararg args: String): String
    fun count(resource: String, quantity: Int): String
    fun day(date: LocalDate, long: Boolean = false): String
    fun length(cm: Double): String
    fun weight(grams: Double): String
}

data class SitterCandidate(val id: String, val isPlant: Boolean, val name: String, val place: String?,
                           val onSheet: Boolean, val topWatered: Boolean, val waterBy: SitterMethod?, val waterByNumber: Int? = waterBy?.ordinal)
data class SitterCard(
    val candidate: SitterCandidate, val label: String, val species: String?, val room: String?, val spot: String?,
    val place: String?, val photoId: String?, val how: String?, val water: String?, val meter: String?,
    val weight: String?, val pace: String?, val help: String?, val note: String?, val checkNote: String?,
    val visits: List<LocalDate>, val dueBeforeYouGo: Boolean,
)
data class SitterGroup(val heading: String, val cards: List<SitterCard>)
data class SitterBox(val check: List<String>, val steps: List<Pair<String?, String>>, val topUp: String?)
data class SitterVisit(val day: LocalDate, val groups: List<SitterGroup>) {
    val count get() = groups.sumOf { it.cards.size }
}
data class SitterPage(
    val choices: SitterChoices, val span: AwaySpan?, val title: String, val header: String, val generalNote: String?,
    val box: SitterBox, val dates: List<LocalDate>, val candidates: List<SitterCandidate>, val groups: List<SitterGroup>,
    val byVisit: List<SitterVisit>, val dueBeforeYouGo: List<String>, val anyPace: Boolean,
) {
    /** Quiet stretches can overlap the trip; the displayed absence dates exclude quiet-only days. */
    val from get() = span?.trip?.from
    val until get() = span?.trip?.until
    val hasDates get() = dates.isNotEmpty()
    val changeAwayRoute get() = span?.stretches?.singleOrNull()?.let { "away/" + it.id } ?: "away"
    val showOwnWordsInput get() = choices.useOwnWords
    val showMeterLocationInput get() = choices.hasMeter
    val showPhotos get() = !choices.hidePhotos
    val showNoPace get() = !anyPace && groups.any { g -> g.cards.any { it.candidate.isPlant } }
}

/** All work is done on the loaded snapshot. The sheet recommends checking, never watering on a date. */
object SitterPageRules {
    private fun clean(value: String?) = value?.let(DotNetText::trim)?.ifEmpty { null }
    private fun JsonObject.number(field: String) = webField(field)?.takeUnless { it == JsonNull }?.let {
        requireNotNull(it.jsonPrimitive.doubleOrNull) { "Invalid number: " + field }
    }
    private fun botanical(s: Subject, language: String): String? {
        if (clean(s.nickname) == null) return null
        val stripped = when (s) {
            is Plant -> s.copy(nickname = null)
            is Propagation -> s.copy(nickname = null)
        }
        if (listOf(s.genus, s.cultivar, s.nameNote).all { clean(it) == null } &&
            (clean(s.species) == null || s.nameQualifier in listOf(NameQualifier.Sp, NameQualifier.Unknown))) return null
        return stripped.displayName(language)
    }

    /** With a meter an equally near visit later in the week wins. Without one no early visit is suggested. */
    fun map(visits: List<LocalDate>, firstDue: LocalDate, usualDays: Int, meter: Boolean): List<LocalDate> {
        val result = mutableListOf<LocalDate>()
        var due = firstDue
        var start = 0
        while (start < visits.size && due <= visits.last()) {
            val next = if (meter) (start until visits.size).minWith(compareBy<Int> { abs(due.daysUntil(visits[it])) }.thenByDescending { visits[it] })
                else (start until visits.size).first { visits[it] >= due }
            result += visits[next]
            start = next + 1
            due = visits[next].plusDays(maxOf(1, usualDays))
        }
        return result
    }

    private data class Item(
        val subject: Subject, val raw: JsonObject, val pick: SitterCandidate, val room: String?, val spot: String?,
        val form: WateringForm, val learned: Pair<Int, LocalDate>?,
    )
    private enum class Water { Tap, Demineralised, Rain }

    fun build(input: SitterData, today: LocalDate, zone: TimeZone, words: SitterWords): SitterPage {
        val s = input.choices
        val data = input.collection
        val lang = words.language
        fun t(key: String, vararg args: String) = words.text(sitterResource(key), *args)
        val trip = AwayTime.spans(data.stretches).firstOrNull { it.kind == AwayKind.Away && it.until > today }
        val span = trip?.trip
        val dates = span?.let { SitterVisits.dates(s.visits ?: VisitPattern.None, it.from, it.until) }.orEmpty()
        val left = s.leftOff.toSet()
        val round = WateringRound(data, today, zone)
        val own = clean(s.ownWords).takeIf { s.useOwnWords }
        val candidates = (data.activePlants + data.activeCuttings).map { subject ->
            val plant = subject as? Plant
            val form = plant?.let { WateringForms.of(it, data.potsById) } ?: if ((subject as Propagation).medium == GrowingMedium.Water)
                WateringForm.InWater else WateringForm.TopWatered
            val room = data.places.roomOf(subject.placeId)
            val actual = data.places.find(subject.placeId)
            val raw = input.extra[SitterSubjectId(if (plant != null) SubjectType.Plant else SubjectType.Propagation, subject.id)] ?: JsonObject(emptyMap())
            val methodNumber = if (plant != null) raw.enumNumber("waterBy", SitterMethod.entries, null, true) else null
            val method = methodNumber?.let(SitterMethod.entries::getOrNull)
            val pick = SitterCandidate(subject.id, plant != null, subject.displayName(lang, list = plant == null),
                data.places.nameOf(subject.placeId)?.replace(" / ", " · "), subject.id !in left,
                plant != null && form == WateringForm.TopWatered, method, methodNumber)
            val g = plant?.let(round::guessFor)
            val learned = g?.takeIf { it.mode == WateringMode.Interval || it.mode == WateringMode.Meter }
                ?.let { guess -> guess.usualDays?.let { days -> guess.checkOn?.let { days to it } } }
            Item(subject, raw, pick, room?.name, actual?.takeIf { it.roomId != null && it.id != room?.id }?.name, form, learned)
        }.sortedWith(compareBy<Item>({ it.room == null }, { it.room.orEmpty().sitterOrder(lang) }, { !it.pick.isPlant },
            { it.spot != null }, { it.spot.orEmpty().sitterOrder(lang) }, { it.pick.name.sitterOrder(lang) }))
        val included = candidates.filter { it.pick.onSheet }
        val usualNumber = s.method?.ordinal ?: s.unknownDefaultMethod
        fun differs(number: Int) = own != null || number != usualNumber
        fun methodName(number: Int) = (SitterMethod.entries.getOrNull(number) ?: SitterMethod.Bottom).name
        val methods = included.mapNotNull { item -> item.pick.waterByNumber?.takeIf { item.pick.topWatered && differs(it) } }
            .distinct().sorted()
        val checks = if (s.hasMeter) {
            val where = clean(s.meterWhere)?.trimEnd('.')
            listOf(if (where == null) t("SitterMeter") else t("SitterMeterIn", where),
                t(if (words.inches) "SitterNoReading_Inches" else "SitterNoReading"))
        } else listOf(t(if (words.inches) "SitterFinger_Inches" else "SitterFinger"))
        val default = (s.method ?: SitterMethod.Bottom).name
        val steps = if (s.hideHowWatered) emptyList() else buildList<Pair<String?,String>> {
            add((if (methods.isEmpty()) null else if (own != null) t("SitterUsualWay") else t("Method" + default)) to (own ?: t("MethodSteps" + default)))
            methods.forEach { add(t("Method" + methodName(it)) to t("MethodSteps" + methodName(it))) }
        }
        val box = SitterBox(checks, steps, if (!s.hideHowWatered && included.any { it.form != WateringForm.TopWatered }) t("SitterTopUpOnly") else null)
        val cards = included.map { item ->
            val (subject, raw, p, room, spot, form, pace) = item
            val before = pace != null && form != WateringForm.InWater && dates.isNotEmpty() && span != null && pace.second < span.from
            val ownDates = if (pace != null && form != WateringForm.InWater && dates.isNotEmpty() && span != null)
                map(dates, if (before) span.from.plusDays(pace.first) else pace.second, pace.first, s.hasMeter) else dates
            val how = if (s.hideHowWatered) null else when (form) {
                WateringForm.InWater -> t("SitterTopUpWater")
                WateringForm.Reservoir -> raw.number("reservoirFillCm")?.let { t("SitterTopUpReservoirTo", words.length(it)) } ?: t("SitterTopUpReservoir")
                WateringForm.TopWatered -> p.waterByNumber?.takeIf(::differs)?.let { t("Method" + methodName(it)) }
            }
            val paceLine = if (s.hidePace) null else when {
                form == WateringForm.InWater -> t("SitterPaceInWater")
                !p.isPlant -> t("SitterPaceEveryVisit")
                pace == null -> t("SitterPaceUnknown")
                form == WateringForm.Reservoir -> t("SitterPaceReservoir", pace.first.toString())
                else -> t("SitterPaceKnown", pace.first.toString())
            }
            val dry = raw.number("dryWeightGrams")?.let(words::weight); val wet = raw.number("wateredWeightGrams")?.let(words::weight)
            val weight = when { !p.isPlant -> null; dry != null && wet != null -> t("SitterWeightBoth", dry, wet)
                dry != null -> t("SitterWeightDry", dry); wet != null -> t("SitterWeightWatered", wet); else -> null }
            val water = if (p.isPlant && !s.hideHowWatered) when (raw.tolerantValue("waterType", Water.entries)) {
                Water.Demineralised -> t("SitterUseDemineralised"); Water.Rain -> t("SitterUseRain"); else -> null
            } else null
            val number = clean(clean(raw.text("collectionNumber"))?.lowercase()?.removePrefix("#"))
            SitterCard(p, number?.let { "#" + it + " " + p.name } ?: p.name, botanical(subject, lang),
                room, spot.takeUnless { s.hidePlaces }, if (s.hidePlaces || room == null) null else listOfNotNull(room, spot).joinToString(" · "),
                raw.idAt("coverPhotoId")?.takeUnless { s.hidePhotos || it in input.hiddenCoverIds }, how, water,
                if (s.hasMeter && p.topWatered) t("SitterMeterAt", ((subject as Plant).waterAt ?: 3).toString()) else null,
                weight, paceLine, (subject as? Plant)?.let { NeedsAHand.line(it, lang) }?.let { t("SitterAskHelp", it) },
                clean(raw.text("sitterNote")).takeUnless { s.hideNotes }, if (dates.isEmpty()) t("SitterEveryVisit") else if (ownDates.isEmpty()) t("SitterFineUntilBack") else null,
                ownDates, before)
        }
        fun group(from: List<SitterCard>) = from.groupBy { it.room ?: t("SitterElsewhere") }.map { SitterGroup(it.key, it.value) }
        val header = buildList {
            if (span != null) add(t("SitterDates", words.day(span.from), words.day(span.until)))
            val plants = cards.count { it.candidate.isPlant }
            if (plants > 0) add(words.count(sitterResource("SitterPlants_One"), plants))
            val props = included.mapNotNull { it.subject as? Propagation }
            if (props.isNotEmpty()) add(words.count(sitterResource(if (props.all { it.type == PropagationType.Cutting }) "SitterCuttings_One" else "SitterPropagations_One"), props.size))
            if (dates.isNotEmpty()) add(t(when(s.visits) {
                VisitPattern.EveryDay -> "SitterVisitEveryDay"; VisitPattern.EveryTwoDays -> "SitterVisitEveryTwo"
                VisitPattern.EveryThreeDays -> "SitterVisitEveryThree"; VisitPattern.TwiceAWeek -> "SitterVisitTwiceAWeek"
                else -> "SitterVisitWeekly"
            }))
        }.joinToString(" · ")
        return SitterPage(s, trip, t("SitterTitle"), header, clean(s.generalNote), box, dates, candidates.map { it.pick },
            group(cards), dates.map { d -> SitterVisit(d, group(cards.filter { d in it.visits })) },
            cards.filter { it.dueBeforeYouGo }.map { it.candidate.name }, included.any { it.learned != null })
    }
}
