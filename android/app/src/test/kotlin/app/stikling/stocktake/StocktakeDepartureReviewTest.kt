package app.stikling.stocktake

import app.stikling.ActiveRecords
import app.stikling.core.model.PlantStatus
import app.stikling.core.storage.MainSpaces
import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.webField
import app.stikling.storage.contract.MemoryRecordStore
import kotlinx.coroutines.runBlocking
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test
import kotlin.time.Clock
import kotlin.time.Instant

class StocktakeDepartureReviewTest {
    @Test fun tryingAgainUsesOnlyTheReviewedResultAndNeverForgetsTheSalesDraftOrOverwritesOtherFields() = runBlocking {
        val store = MemoryRecordStore()
        val space = MainSpaces.collection
        val now = Instant.parse("2026-03-04T20:00:00Z")
        var saves = 0
        val session = StocktakeSession(store, ActiveRecords(), object : Clock { override fun now() = now }, TimeZone.UTC,
            { true }, { saves++ })
        fun id(n: Int) = "c0000000-0000-4000-8000-" + n.toString().padStart(12, '0')
        fun plant(room: Int) = RawRecord.read(space, "plants",
            """{"id":"${id(1)}","nickname":"Example plant","placeId":"${id(room)}","otherDevice":$room}""")
        fun room(n: Int) = RawRecord.read(space, "places", """{"id":"${id(n)}","name":"Room $n"}""")
        store.saveLocal(listOf(plant(11), room(11), room(12), room(13)))
        val first = session.load("en").summary.noPhoto.single().card
        val opened = checkNotNull(WalkDeparture.open(first, false))
        val sale = opened.copy(form = opened.form.to(PlantStatus.Sold).write("leftTo", "Example recipient"))
        store.saveLocal(listOf(plant(12)))
        suspend fun refused(draft: WalkDeparture): WalkResultChanged {
            val result = runCatching { session.depart(draft) }
            assertTrue(result.exceptionOrNull() is WalkResultChanged)
            assertEquals(0, saves)
            assertTrue(store.list(space, "timeline").isEmpty())
            return result.exceptionOrNull() as WalkResultChanged
        }
        fun review(d: WalkDeparture, moved: WalkResultChanged) = Json.decodeFromString<WalkDeparture>(
            Json.encodeToString(d.copy(reviewed = moved.result, reviewedLocation = moved.location)))
        val seen = review(sale, refused(sale))
        assertEquals("Room 12", seen.reviewedLocation)
        assertEquals(opened.original, seen.original)
        store.saveLocal(listOf(plant(13)))
        val again = review(seen, refused(seen))
        assertEquals("Room 13", again.reviewedLocation)
        assertTrue(session.depart(again))
        val record = store.list(space, "plants").single()
        assertEquals(JsonPrimitive("Sold"), record.data.webField("status"))
        assertEquals(JsonPrimitive("Example recipient"), record.data.webField("leftTo"))
        assertEquals(JsonPrimitive(13), record.data.webField("otherDevice"))
        assertEquals(1, saves)
    }
}
