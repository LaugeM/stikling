package app.stikling.core

import kotlinx.datetime.LocalDate
import kotlinx.datetime.daysUntil
import kotlinx.serialization.Serializable

@Serializable
data class PropagationAge(val startedOn: LocalDate) {
    fun daysSinceStart(today: LocalDate): Int = startedOn.daysUntil(today).coerceAtLeast(0)
}
