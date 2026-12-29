package app.stikling.numbers

import android.content.res.Resources
import app.stikling.ActiveRecords
import app.stikling.core.money.MoneyPage
import app.stikling.core.stats.PlantStatsLoader
import app.stikling.core.stats.ResultsPage
import app.stikling.core.stats.YearPage
import app.stikling.core.storage.RecordStore
import app.stikling.orders.readSpendingPage
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone

internal enum class NumbersPage { Money, Results, Year }
internal sealed interface NumbersData {
    data class Money(val page: MoneyPage) : NumbersData
    data class Results(val page: ResultsPage) : NumbersData
    data class Year(val page: YearPage) : NumbersData
}

/** The owner is captured by the route, but the store can take time to open. Never read or return a stale collection. */
internal suspend fun <T> readCurrentNumbers(owner: ActiveRecords, current: () -> ActiveRecords?,
    open: suspend () -> RecordStore, read: suspend (RecordStore) -> T): T? {
    if (owner != current()) return null
    val store = open()
    if (owner != current()) return null
    val value = read(store)
    return value.takeIf { owner == current() }
}

internal suspend fun readNumbers(store: RecordStore, owner: ActiveRecords, resources: Resources,
    language: String, zone: TimeZone, today: LocalDate, page: NumbersPage, year: Int?): NumbersData {
    val stats = PlantStatsLoader(store, owner.space, zone)
    return when (page) {
        NumbersPage.Money -> NumbersData.Money(readSpendingPage(store, owner, resources, language, zone, today))
        NumbersPage.Results -> NumbersData.Results(stats.results())
        NumbersPage.Year -> NumbersData.Year(stats.year(year, today, language,
            if (language == "da") setOf("Died", "Død") else setOf("Died")))
    }
}
