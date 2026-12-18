package app.stikling.today

import app.stikling.core.model.SETTINGS_ID
import app.stikling.core.storage.MainSpaces
import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.RecordSpace
import app.stikling.core.storage.RecordStore
import kotlin.time.Instant
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.LocalDate
import kotlinx.datetime.plus

/** Made-up records for the Today tests, on one fixed Thursday. */
internal object TodayRecords {
    val today = LocalDate(2026, 12, 17)
    val now = Instant.parse("2026-12-17T12:00:00Z")

    fun day(offset: Int): LocalDate = today.plus(offset, DateTimeUnit.DAY)

    fun id(number: Int) = "00000000-0000-4000-8000-${number.toString().padStart(12, '0')}"

    fun record(kind: String, json: String, space: RecordSpace = MainSpaces.collection) =
        RawRecord.read(space, kind, json)

    suspend fun RecordStore.put(kind: String, vararg json: String) = saveLocal(json.map { record(kind, it) })

    suspend fun RecordStore.wateringReminderOn() = saveLocal(
        listOf(record("settings", """{"id":"$SETTINGS_ID","wateringReminder":true}""", MainSpaces.person)),
    )

    fun monstera(number: Int = 1) = """{"id":"${id(number)}","genus":"monstera","species":"deliciosa"}"""

    /** Watered every week, the last time [ago] days back: enough for the reminder to have learned a pace. */
    suspend fun RecordStore.weeklyWatering(plant: Int = 1, ago: Int = 20) = put(
        "careLogs",
        *(0..4).map {
            val on = day(-ago - it * 7)
            """{"id":"${id(1000 + plant * 10 + it)}","plantId":"${id(plant)}","occurredOn":"$on","kind":"Watered"}"""
        }.toTypedArray(),
    )
}
