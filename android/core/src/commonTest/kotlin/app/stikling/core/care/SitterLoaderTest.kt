package app.stikling.core.care

import app.stikling.core.model.SITTER_SHEET_ID
import app.stikling.core.storage.*
import app.stikling.core.sync.CollectionRole
import app.stikling.core.sync.RecordKinds
import app.stikling.core.today.TodayStore
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.*
import kotlin.test.*

class SitterLoaderTest {
    private val zone = TimeZone.UTC
    private fun id(n: Int) = "abcdef00-1234-4567-89ab-" + n.toString().padStart(12, '0')
    private fun row(n: Int, vararg fields: Pair<String, String>) = buildJsonObject {
        put("id", id(n)); fields.forEach { (k,v) -> put(k,v) }
    }
    private val words = object : SitterWords {
        override val language = "da"
        override val inches = true
        override fun text(resource: String, vararg args: String) = resource + args.joinToString(":")
        override fun count(resource: String, quantity: Int) = resource + quantity
        override fun day(date: LocalDate, long: Boolean) = date.toString()
        override fun length(cm: Double) = cm.toString()
        override fun weight(grams: Double) = grams.toString()
    }

    @Test fun oneReadPerKindKeepsTheWalkOrderAndFiltersOnlyHiddenCovers() = runTest {
        val records = buildJsonObject {
            put("plants", JsonArray(listOf(row(1,"nickname" to "Z", "placeId" to id(10), "coverPhotoId" to id(21)),
                row(2,"nickname" to "A", "placeId" to id(11), "coverPhotoId" to id(22)), row(3,"nickname" to "Elsewhere", "coverPhotoId" to id(23)))))
            put("propagations", JsonArray(listOf(row(4,"nickname" to "Cutting","placeId" to id(10), "coverPhotoId" to id(24)))))
            put("places", JsonArray(listOf(row(10,"name" to "Stue"), row(11,"name" to "Karm", "roomId" to id(10)))))
            put("photos", JsonArray(listOf(row(21,"deletedAt" to "2026-12-01T10:00:00Z"),
                JsonObject(row(22,"subjectType" to "Propagation") + ("isReference" to JsonPrimitive(true))),
                JsonObject(row(23,"subjectType" to "Pot") + ("isReference" to JsonPrimitive(true))))))
            put("awayStretches", JsonArray(listOf(row(30,"from" to "2026-12-10","until" to "2026-12-21","kind" to "Away"))))
        }
        val origin = TodayStore(records)
        var fixedReads = 0
        val proxy = object : RecordStore by origin {
            override suspend fun find(key: RecordKey): RawRecord? {
                assertEquals(RecordKey(origin.space, RecordKinds.sitterSheets.name, SITTER_SHEET_ID),key)
                fixedReads++
                return null
            }
        }
        val loader = SitterSheetLoader(proxy)
        assertFailsWith<IllegalArgumentException> { loader.load(origin.space, CollectionRole.Helper, zone) }
        assertEquals(0, fixedReads); assertTrue(origin.reads.isEmpty())
        val data = loader.load(origin.space, CollectionRole.Editor, zone)
        assertEquals(1, fixedReads); assertEquals(9,origin.reads.size)
        val p = SitterPageRules.build(data, LocalDate.parse("2026-12-12"), zone, words)
        assertEquals(listOf("Z","A","Cutting","Elsewhere"),p.candidates.map { it.name })
        val cards = p.groups.flatMap { it.cards }
        assertEquals(listOf(null,null,id(24),id(23)), cards.map { it.photoId })
        assertEquals(listOf("Stue","Stue · Karm","Stue",null), cards.map { it.place })
        assertEquals(listOf("2026-12-13","2026-12-17","2026-12-20"), p.dates.map { it.toString() })
        assertTrue(p.byVisit.all { it.count == 4 }); assertEquals("away/"+id(30),p.changeAwayRoute)
        val trip = data.collection.stretches.single()
        val quiet = trip.copy(id=id(31), kind=AwayKind.Quiet, from=LocalDate.parse("2026-12-08"), until=LocalDate.parse("2026-12-12"))
        val mixed = SitterPageRules.build(data.copy(collection=data.collection.copy(stretches=listOf(quiet, trip))), LocalDate.parse("2026-12-12"), zone, words)
        assertEquals(quiet.from, mixed.span?.from); assertEquals(trip.from,mixed.from); assertEquals(trip.until,mixed.until)
        assertEquals("away",mixed.changeAwayRoute)
        val hidden = SitterPageRules.build(data.copy(choices=data.choices.copy(hidePlaces=true, hidePhotos=true)), LocalDate.parse("2026-12-12"), zone, words)
        assertEquals(p.groups.map { it.heading },hidden.groups.map { it.heading })
        assertTrue(hidden.groups.flatMap { it.cards }.all { it.place == null && it.spot == null && it.photoId == null })
    }
}
