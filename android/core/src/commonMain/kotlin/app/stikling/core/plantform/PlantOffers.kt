package app.stikling.core.plantform

import app.stikling.core.storage.RecordSpace
import app.stikling.core.storage.RecordStore
import app.stikling.core.sync.RecordKinds
import app.stikling.core.sync.hasValue
import app.stikling.core.sync.latestSettings
import app.stikling.core.today.RoundSchedule
import app.stikling.core.model.Weekday
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/** What the sheets on a plant's page have to pick from. It is read when one opens, since the page itself doesn't need it. */
class PlantOffers internal constructor(
    val records: PlantFormRecords,
    val choices: PlantFormChoices,
    /** The plant as its form opens it, for the actions that change it the same way. */
    val draft: PlantFormDraft,
    /** Null when no days are set for the round. */
    val nextRoundDay: LocalDate?,
    /** The note its parents have, when the plant has none of its own. */
    val carriedNote: String?,
) {
    companion object {
        /** Null when the plant is gone. Throws when it can't be read. */
        suspend fun read(store: RecordStore, space: RecordSpace, person: RecordSpace, zone: TimeZone, plantId: String, language: String, today: LocalDate): PlantOffers? {
            val records = PlantFormRecords.read(store, space, person, zone)
            val draft = records.edit(plantId) ?: return null
            val settings = store.latestSettings(person, zone)?.data?.takeUnless { it.hasValue("deletedAt") }
            val days = (settings?.get("roundDays") as? JsonArray)?.mapNotNull { day ->
                (day as? JsonPrimitive)?.contentOrNull?.let { name -> Weekday.entries.firstOrNull { it.name == name } }
            }
            val carried = if (formText(draft.choice("nameNote")) != null) null else LineageNotes(records.raw(RecordKinds.plants), records.raw(RecordKinds.propagations),
                store.list(space, RecordKinds.seedLots.name), store.list(space, RecordKinds.crosses.name)).carried(plantId)
            return PlantOffers(records, records.choices(language), draft, RoundSchedule.next(days, today), carried)
        }
    }
}
