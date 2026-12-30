package app.stikling.core.plants

import app.stikling.core.care.CareKind
import app.stikling.core.model.Plant
import app.stikling.core.care.TimelineKind
import app.stikling.core.problems.PlantChange
import app.stikling.core.problems.PlantChangeKind
import kotlinx.datetime.LocalDate
import kotlinx.datetime.daysUntil

/** The diary is already restricted to the plant and grouped by local day, newest first. */
fun recentChanges(plant: Plant, diary: List<DiaryDay>, today: LocalDate, days: Int): List<PlantChange> {
    if (days <= 0) return emptyList()
    fun moved(kind: TimelineKind?, text: String?) = kind == TimelineKind.Change &&
        text.orEmpty().lines().map { it.trim() }.any { it.startsWith("Moved to ") || it.startsWith("Moved from ") }
    val arrival = plant.acquiredOn?.takeIf { it.text.trim().length == 10 }?.start
    val repot = diary.firstOrNull { day -> day.entries.any { it is DiaryCare && it.kind == CareKind.Repotted } }
    val move = if (plant.placeId == null) null else diary.firstOrNull { day ->
        day.lines.any { moved(it.kind, it.saved) } || day.entries.any { it is DiaryNote && moved(it.kind, it.text) }
    }
    return listOfNotNull(
        arrival?.let { PlantChange(PlantChangeKind.Arrived, it) },
        repot?.let { PlantChange(PlantChangeKind.Repotted, it.day) },
        move?.let { PlantChange(PlantChangeKind.Moved, it.day) },
    ).filter { it.day.daysUntil(today) in 0..days }.sortedBy { it.day }
}
