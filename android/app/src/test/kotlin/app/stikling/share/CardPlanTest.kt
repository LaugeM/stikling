package app.stikling.share

import app.stikling.core.stats.YearPhoto
import app.stikling.core.storage.MainSpaces
import app.stikling.core.storage.RawRecord
import app.stikling.sharing.ownPhoto
import app.stikling.sharing.previewNames
import kotlinx.datetime.LocalDate
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.*
import org.junit.Test

class CardPlanTest {
    private val photos = List(301) { CardPhoto(YearPhoto("$it"), "Day $it") }
    private val source = CardSource("Mint", "Mentha", CardWords("Old", 8, "days"), photos, "7", 0)

    @Test fun longHistoryKeepsBothEndsAndLimitsSelection() {
        val ids = spread(photos)
        assertEquals(60, ids.distinct().size)
        assertEquals("0", ids.first())
        assertEquals("300", ids.last())
        assertEquals(ids, togglePhoto(ids, "1"))
        assertEquals(ids.drop(1) + "1", togglePhoto(togglePhoto(ids, "0"), "1"))
        assertEquals(ids.take(2), togglePhoto(ids.take(2), "0"))
    }

    @Test fun selectionOrderNeverChangesChronologyOrTheLastHold() {
        for (speed in Speed.entries) {
            val video = source.plan(CardMode.Video, "9:16", speed, " New ", " Edit ", listOf("8", "2", "5"))
            assertEquals(listOf("2", "5", "8"), video.shots.map { it.id })
            assertEquals(listOf(0L, speed.hold, 2 * speed.hold), video.shots.map { it.startMillis })
            assertEquals(speed.hold + 1500, video.shots.last().holdMillis)
            assertTrue(speed.fade <= 200 && speed.fade <= speed.hold / 3)
            assertEquals("Day 2", video.cards.first().card.heading)
            assertTrue(video.cards.all { it.card.title == "New" && it.card.line == "Edit" && it.card.figures.isEmpty() })
        }
    }

    @Test fun noPhotoUsesTheFigureAndBeforeAfterUsesDates() {
        val one = source.plan(CardMode.Picture, "2:3", Speed.Normal, "", "", emptyList()).cards.single()
        assertTrue(one.pin)
        assertEquals("Mint", one.card.title)
        assertNull(one.card.line)
        assertEquals(8, one.card.figures.single().value)
        val pair = source.plan(CardMode.Pair, "4:5", Speed.Normal, "", "", listOf("9", "2")).cards.single()
        assertEquals("Day 2  /  Day 9", pair.card.heading)
        assertEquals(listOf("2","9"), pair.photos.map { it.id })
    }

    @Test fun methodPicksTheNearestRootPhotoAndUsesTheFigureAlongsidePhotos() {
        val cutting = source.copy(photos = photos.take(5).mapIndexed { i, photo ->
            photo.copy(day = LocalDate(2026, 1, 1 + 3 * i))
        }, method = Method("Cutting", "Water", LocalDate(2026, 1, 8)))
        val ids = cutting.methodPhotos()
        assertEquals(listOf("0", "2", "4"), ids)
        val card = cutting.plan(CardMode.Method, "2:3", Speed.Normal, "", "Cutting\nWater", ids).cards.single()
        assertEquals(ids, card.photos.map { it.id })
        assertEquals(8, card.card.figures.single().value)
        assertEquals("Cutting\nWater", card.card.line)
    }

    @Test fun privateWordsAndReferencePhotosStayOut() {
        val data = Json.parseToJsonElement("""{"genus":"mint","notes":"private","place":"private","seller":"private","price":91}""").jsonObject
        val names = previewNames(data, "Unnamed", "Unknown")
        assertEquals("Mint", names.name)
        assertFalse(names.toString().contains("private"))
        val id = "00000000-0000-4000-8000-000000000057"
        fun photo(extra: String) = RawRecord.read(MainSpaces.collection, "photos",
            """{"id":"$id","description":"private","frame":{"x":0.2,"zoom":2},$extra}""")
        assertFalse(photo(""""isReference":true""").ownPhoto("Plant"))
        assertFalse(photo(""""deletedAt":"2026-02-01T00:00:00Z"""").ownPhoto("Plant"))
        assertFalse(photo(""""subjectType":"Propagation"""").ownPhoto("Plant"))
        assertEquals(YearPhoto(id, .2, .5, 2.0), photo(""""isReference":false""").crop())
    }
}
