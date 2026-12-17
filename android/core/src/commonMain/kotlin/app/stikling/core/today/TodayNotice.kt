package app.stikling.core.today

import app.stikling.core.care.*
import app.stikling.core.model.*
import kotlin.time.Instant
import kotlinx.datetime.*

data class NoticeDay(val day: LocalDate, val text: String)

object TodayNotice {
    const val DAYS_AHEAD = 30

    fun days(
        data: TodayData, now: Instant, zone: TimeZone, days: Int = DAYS_AHEAD, language: String = "en",
    ): List<NoticeDay> {
        val today = now.day(zone)
        val factors = mutableMapOf<Int, Double?>()
        return (0 until days).mapNotNull { offset ->
            val day = today.plusDays(offset)
            val sections = TodaySections.forDay(data, day, zone, now, language, factors)
            text(sections)?.let { NoticeDay(day, it) }
        }
    }

    fun text(sections: TodaySections): String? = join(parts(sections), sections.language)

    fun join(parts: List<String>, language: String = "en"): String? {
        if (parts.isEmpty()) return null
        val shown = if (parts.size <= 5) parts else
            parts.take(4) + TodayStrings.format(language, "NoticeAndMore", parts.size - 4)
        return shown.joinToString(" · ")
    }

    fun parts(sections: TodaySections, leaveOut: Set<String> = emptySet()): List<String> = with(sections) {
        if (away) return emptyList()
        val parts = mutableListOf<String>()
        fun add(key: String, vararg args: Any) {
            parts.add(TodayStrings.format(language, "Notice$key", *args))
        }
        fun count(key: String, size: Int) {
            if (size > 0) add(key + if (size == 1) "_One" else "_Other", size)
        }
        fun one(key: String, size: Int, name: () -> String) {
            if (size == 1) add(key + "One", name())
            if (size > 1) add(key + "Many", size)
        }

        if (holding && "plants" !in leaveOut) add("BackToLookOver", backRows.size)
        if (roundSuggestion != null && "round" !in leaveOut) add("GoRound", roundSuggestion.room.name)
        if ("pests" !in leaveOut) {
            count("TreatmentDue", dueTreatments.size)
            count("Check", dueChecks.size)
            count("Ready", readyNow.size)
            count("PlanDone", planDoneNow.size)
        }
        if ("plants" !in leaveOut) {
            one("Flagged", flaggedNow.size) { flaggedNow.first().name }
            one("LookAgain", lookAgainNow.size) { lookAgainNow.first().plant.displayName(language) }
            one("Quarantine", quarantineNow.size) { quarantineNow.first().displayName(language) }
            one("Transition", transitionNow.size) { transitionNow.first().displayName(language) }
            one("Rest", restNow.size) { restNow.first().plant.displayName(language) }
        }
        if (!holding) {
            if ("soil" !in leaveOut) {
                val soil = waterNow.filter { it.guess.form == WateringForm.TopWatered }
                one("Soil", soil.size) { soil.first().plant.displayName(language) }
            }
            if ("care" !in leaveOut) for (group in careNow) {
                val plants = group.items.map { it.plant }.distinctBy { it.id }
                if (plants.size == 1) add("CareOne", group.label, plants.first().displayName(language))
                else add("CareMany", group.label, plants.size)
            }
            if ("propagations" !in leaveOut) {
                one("Check", checksNow.size) { checksNow.first().propagation.displayName(language, true) }
            }
        }
        if (photoRoundShows && "photos" !in leaveOut) count("Photo", photosDue.size)
        parts
    }
}
