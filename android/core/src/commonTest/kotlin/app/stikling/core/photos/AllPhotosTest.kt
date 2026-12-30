package app.stikling.core.photos

import app.stikling.core.goldenVectors
import app.stikling.core.model.Photo
import app.stikling.core.model.Plant
import app.stikling.core.model.Place
import app.stikling.core.model.Propagation
import app.stikling.core.model.RecordReader
import app.stikling.core.respelledRows
import app.stikling.core.sync.wireJson
import app.stikling.core.today.Places
import kotlinx.datetime.TimeZone
import kotlinx.datetime.UtcOffset
import kotlinx.datetime.asTimeZone
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

open class AllPhotosTest {
    protected open fun spell(rows: JsonObject) = rows

    @Test
    fun thePageMatchesCore() {
        val cases = wireJson.parseToJsonElement(goldenVectors("all-photos")).jsonObject.getValue("cases").jsonArray
        assertTrue(cases.isNotEmpty())
        for (case in cases.map { it.jsonObject }) {
            val name = case.getValue("name").jsonPrimitive.content
            val input = case.getValue("input").jsonObject
            val collection = spell(input.getValue("collection").jsonObject)
            val reader = RecordReader(TimeZone.UTC)
            fun rows(kind: String) = collection[kind]?.jsonArray.orEmpty().map { it.jsonObject }
            // Every record goes to the rule, gone ones included, which leaves them out itself
            val places = Places(rows("places").mapNotNull {
                reader.decode<Place>(it, keepMerges = true, keepDeleted = true)
            })
            val plants = rows("plants").mapNotNull { reader.decode<Plant>(it, keepDeleted = true) }
            val propagations = rows("propagations").mapNotNull { reader.decode<Propagation>(it, keepDeleted = true) }
            val photos = rows("photos").mapNotNull { reader.decode<Photo>(it, keepDeleted = true) }
            val asked = input.getValue("filter").jsonObject
            val filter = AllPhotosFilter(asked.text("plantId"), asked.text("roomId"), asked.text("tag"))
            val zone = UtcOffset(hours = input.getValue("zoneHours").jsonPrimitive.int).asTimeZone()
            val tiles = AllPhotos.tiles(photos, plants, propagations, places, filter)
            val expected = case.getValue("expected").jsonObject
            assertEquals(expected.getValue("filterEmpty").jsonPrimitive.boolean, filter.isEmpty, name)
            assertEquals(expected.getValue("tiles"), buildJsonArray {
                for (tile in tiles) addJsonObject {
                    put("photo", tile.photo.id)
                    put("kind", tile.kind.name)
                    put("subject", tile.subjectId)
                    put("name", tile.name)
                }
            }, name)
            assertEquals(expected.getValue("rooms"), buildJsonArray {
                for (room in AllPhotos.roomsWithPhotos(tiles, plants, propagations, places)) add(room.id)
            }, name)
            assertEquals(expected.getValue("months"), buildJsonArray {
                for (month in AllPhotos.months(photos, plants, propagations, places, zone, filter)) addJsonObject {
                    put("year", month.year)
                    put("month", month.month)
                    putJsonArray("photos") { for (tile in month.photos) add(tile.photo.id) }
                }
            }, name)
        }
    }

    private fun JsonObject.text(name: String): String? = this[name]?.let { (it as? JsonPrimitive)?.contentOrNull }
}

/** The same vectors with every field name spelled another way, so a read by an exact name shows. */
class RespelledAllPhotosTest : AllPhotosTest() {
    override fun spell(rows: JsonObject) = rows.respelledRows()
}
