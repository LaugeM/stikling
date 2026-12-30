package app.stikling.plants

import app.stikling.ActiveRecords
import app.stikling.account.Login
import app.stikling.core.care.CareKind
import app.stikling.core.model.PlantStatus
import app.stikling.core.plantform.PlantDeparture
import app.stikling.core.plants.DiaryCare
import app.stikling.core.plants.DiaryEntry
import app.stikling.core.plants.DiaryNote
import app.stikling.core.storage.MainSpaces
import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.RecordSpace
import app.stikling.core.storage.RecordStore
import app.stikling.core.storage.isDeleted
import app.stikling.core.sync.CollectionRole
import app.stikling.core.timeline.BringBack
import app.stikling.core.timeline.BringBackChoice
import app.stikling.core.today.HarvestUnit
import app.stikling.core.today.PlantCareEntry
import app.stikling.storage.contract.MemoryRecordStore
import app.stikling.today.TodayRecords
import app.stikling.today.TodayRecords.day
import app.stikling.today.TodayRecords.id
import app.stikling.today.TodayRecords.put
import app.stikling.today.TodayRecords.record
import java.io.IOException
import kotlin.time.Clock
import kotlin.time.Instant
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

/** The plant page against the in-memory store, with no Android. Today is Thursday 17 December 2026. */
class PlantPageSessionTest {
    private val store = MemoryRecordStore()
    private val clock = object : Clock {
        override fun now(): Instant = TodayRecords.now
    }
    private var made = 0
    private var told = 0
    private var current = true
    private val fern = """{"id":"${id(1)}","nickname":"Fern","future":{"kept":true}}"""
    private val helper = ActiveRecords(Login(null), id(98), id(99), CollectionRole.Helper)
    private val viewer = ActiveRecords(Login(null), id(98), id(97), CollectionRole.Viewer)

    private suspend fun page(over: RecordStore = store, active: ActiveRecords = ActiveRecords()) = PlantPageSession(
        over, clock, TimeZone.UTC, "en", id(1), active, isCurrent = { current }, saved = { told++ }, newId = { id(9000 + ++made) },
    ).also { it.load() }

    private suspend fun rows(kind: String, space: RecordSpace = MainSpaces.collection) = store.list(space, kind).map { it.data }
    private fun live(rows: List<JsonObject>) = rows.filter { it["deletedAt"] == null || it["deletedAt"] == JsonNull }
    private fun JsonObject.text(name: String) = (this[name] as? JsonPrimitive)?.contentOrNull
    private fun PlantPageSession.entry(id: String): DiaryEntry = state.page!!.diary.flatMap { it.entries }.first { it.id == id }
    private suspend fun pending() = store.pending(MainSpaces.collection, setOf("timeline", "careLogs", "photos", "measurements", "plants"), 100, null)
        .mapNotNull { it.record?.key?.kind }

    @Test
    fun aPlantLeftOpenAcrossATimezoneChangeUsesTheNewLocalDay() = runBlocking {
        store.put("plants", fern)
        val fixed = object : Clock { override fun now() = Instant.parse("2026-03-16T23:30:00Z") }
        var zone = TimeZone.of("America/New_York")
        val page = PlantPageSession(store, fixed, zone, "en", id(1), ActiveRecords(), { true }, {},
            currentZone = { zone })
        page.load()
        assertEquals(LocalDate.parse("2026-03-16"), page.state.today)
        zone = TimeZone.of("Europe/Copenhagen")
        page.load()
        val dayInCopenhagen = LocalDate.parse("2026-03-17")
        assertEquals(dayInCopenhagen, page.state.today)
        assertTrue(page.logCare(PlantCareEntry(page.state.today, CareKind.Rotated)))
        assertEquals(dayInCopenhagen.toString(), rows("careLogs").single().text("occurredOn"))
    }

    @Test
    fun aNoteForTodayAndForAnEarlierDayIsSavedAsTheWebSavesIt() = runBlocking {
        store.put("plants", fern)
        val page = page()

        assertTrue(page.addNote("  A new leaf.  ", day(0)))
        assertTrue(page.addNote("It drooped.", day(-3)))

        val (first, second) = rows("timeline")
        assertEquals("A new leaf.", first.text("text"))
        assertEquals("Note", first.text("kind"))
        assertEquals("Plant", first.text("subjectType"))
        assertEquals(id(1), first.text("subjectId"))
        assertEquals(TodayRecords.now, Instant.parse(first.text("occurredAt")!!))
        assertEquals(Instant.parse("${day(-3)}T12:00:00Z"), Instant.parse(second.text("occurredAt")!!))
        assertEquals(listOf(day(0), day(-3)), page.state.page!!.diary.map { it.day })
        assertEquals(JustSaved.Note, page.state.saved)
        assertEquals(2, page.state.writes)
        assertEquals(2, told)
    }

    @Test
    fun anEmptyNoteAndANoteFromTomorrowAreRefused() = runBlocking {
        store.put("plants", fern)
        val page = page()

        assertFalse(page.addNote("   ", day(0)))
        assertEquals(SaveProblem.Refused, page.state.problem)
        assertFalse(page.addNote("Later", day(1)))

        assertTrue(rows("timeline").isEmpty())
        assertEquals(0, page.state.writes)
        assertEquals(0, told)
    }

    @Test
    fun oneTapLogsTheWateringOnceAndUndoTakesItAndItsFeedAway() = runBlocking {
        store.put("products", """{"id":"${id(20)}","name":"Silica"}""")
        store.put("feeds", """{"id":"${id(21)}","name":"Aroid feed","products":[{"productId":"${id(20)}","name":"Silica","amount":0.5}]}""")
        store.put("plants", """{"id":"${id(1)}","nickname":"Fern","wateringFeedId":"${id(21)}","wateringFeedEvery":1}""")
        val page = page()

        assertTrue(page.water(CareKind.Watered))
        val saved = page.state.saved as JustSaved.Watering
        assertEquals("Aroid feed", saved.withFeed)
        assertEquals(listOf("Watered", "Fertilised"), rows("careLogs").map { it.text("kind") })
        assertTrue(rows("careLogs").all { it.text("occurredOn") == day(0).toString() && it.text("plantId") == id(1) })

        assertTrue(page.water(CareKind.Watered))
        assertEquals(2, rows("careLogs").size)

        assertTrue(page.undoWatering(saved.logId))
        assertTrue(live(rows("careLogs")).isEmpty())
        assertEquals(JustSaved.Undone, page.state.saved)
        assertNull(page.state.page!!.lastWatering)
    }

    @Test
    fun aPlantThatLeftTakesTheOnesInItsPotAlongAndCanComeBack() = runBlocking {
        store.put("plants", fern, """{"id":"${id(2)}","nickname":"Moss","pottedWithPlantId":"${id(1)}"}""", """{"id":"${id(3)}","nickname":"Mint"}""")
        val page = page()
        suspend fun status() = rows("plants").sortedBy { it.text("id") }.map { it.text("status") ?: "Active" }

        val form = page.state.departure!!.to(PlantStatus.GivenAway).write("leftTo", "A neighbour")
        assertTrue(page.setStatus(form.changes))

        assertEquals(listOf("GivenAway", "GivenAway", "Active"), status())
        val gone = rows("plants").single { it.text("id") == id(1) }
        assertEquals("A neighbour", gone.text("leftTo"))
        assertEquals("""{"kept":true}""", gone["future"].toString())
        assertEquals(JustSaved.Status, page.state.saved)
        assertTrue(rows("timeline").isNotEmpty())

        assertTrue(page.setStatus(PlantDeparture.back))
        assertEquals(listOf("Active", "Active", "Active"), status())
        assertEquals(2, told)
    }

    @Test
    fun aHelperCantMarkAPlantAsGone() = runBlocking {
        store.saveLocal(listOf(record("plants", fern, helper.space)))
        val page = page(active = helper)

        assertFalse(page.setStatus(buildJsonObject { put("status", "Died") }))

        assertEquals(SaveProblem.Refused, page.state.problem)
        assertNull(rows("plants", helper.space).single().text("status"))
    }

    @Test
    fun aSecondTapWhileTheFirstIsSavedDoesNothing() = runBlocking {
        store.put("plants", fern)
        val gate = CompletableDeferred<Unit>()
        val slow = object : RecordStore by store {
            override suspend fun <T> withPullLock(block: suspend () -> T): T {
                gate.await()
                return store.withPullLock(block)
            }
        }
        val page = page(slow)

        val first = async { page.addNote("Once", day(0)) }
        while (!page.state.busy) yield()
        assertFalse(page.addNote("Once", day(0)))
        gate.complete(Unit)

        assertTrue(first.await())
        assertEquals(1, rows("timeline").size)
        assertFalse(page.state.busy)
    }

    @Test
    fun aPlantThatIsWateredAnotherWayNowIsNotLoggedTheOldWay() = runBlocking {
        store.put("plants", fern)
        val page = page()
        store.put("plants", """{"id":"${id(1)}","nickname":"Fern","waterInOuterPot":true}""")

        assertFalse(page.water(CareKind.Watered))

        assertTrue(rows("careLogs").isEmpty())
        // The page is read again, so the button now says what the plant gets
        assertTrue(page.water(CareKind.ToppedUp))
        assertEquals("ToppedUp", rows("careLogs").single().text("kind"))
    }

    @Test
    fun aPlantThatLeftIsNotWatered() = runBlocking {
        store.put("plants", """{"id":"${id(1)}","nickname":"Fern","status":"GivenAway"}""")
        val page = page()

        assertFalse(page.water(CareKind.Watered))
        assertTrue(page.addNote("Doing well there.", day(0)))

        assertTrue(rows("careLogs").isEmpty())
    }

    @Test
    fun aRestoredWateringStillOffersUndoOfTheOriginalWritingAndItsFeed() = runBlocking {
        for (kind in listOf(CareKind.Watered, CareKind.ToppedUp)) {
            for (withFeed in listOf(false, true)) {
                val records = MemoryRecordStore()
                val base = if (withFeed) ""","wateringFeedId":"${id(21)}","wateringFeedEvery":1""" else ""
                records.put("plants", """{"id":"${id(1)}","nickname":"Fern"$base}""")
                records.put("products", """{"id":"${id(20)}","name":"Silica"}""")
                records.put("feeds", """{"id":"${id(21)}","name":"Aroid feed","products":[{"productId":"${id(20)}","name":"Silica","amount":0.5}]}""")
                val entry = PlantCareEntry(day(0), kind)
                val oldPage = page(records)
                assertTrue(oldPage.logCare(entry, id(71)))
                val expected = oldPage.state.saved as JustSaved.Watering
                assertEquals(JustSaved.Watering(id(71), if (withFeed) "Aroid feed" else null), expected)
                val before = records.list(MainSpaces.collection, "careLogs")
                val restored = page(records)
                assertTrue(restored.logCare(entry, id(71)))
                assertEquals(before, records.list(MainSpaces.collection, "careLogs"))
                assertEquals(expected, restored.state.saved)
                assertTrue(restored.undoWatering(id(71)))
                assertTrue(records.list(MainSpaces.collection, "careLogs").all { it.isDeleted() })
                assertTrue(restored.logCare(entry, id(71)))
                assertFalse(restored.state.saved is JustSaved.Watering)
                assertTrue(records.list(MainSpaces.collection, "careLogs").all { it.isDeleted() })
            }
        }
    }

    @Test
    fun aHelperDoesNotReceiveUndoForAnotherPersonsAlreadyStoredWatering() = runBlocking {
        store.saveLocal(listOf(
            RawRecord.read(helper.space, "plants", fern),
            RawRecord.read(helper.space, "careLogs", """{"id":"${id(71)}","plantId":"${id(1)}","createdBy":"${id(55)}","kind":"Watered","occurredOn":"${day(0)}"}"""),
        ))
        val page = page(active = helper)
        val entry = PlantCareEntry(day(0), CareKind.Watered)
        assertTrue(page.logCare(entry, id(71)))
        assertFalse(page.state.saved is JustSaved.Watering)
        assertEquals(1, rows("careLogs", helper.space).size)
        assertTrue(page.logCare(entry, id(72)))
        assertTrue(page.logCare(entry, id(72)))
        assertEquals(JustSaved.Watering(id(72), null), page.state.saved)
        assertEquals(2, rows("careLogs", helper.space).size)
    }

    @Test
    fun lostReceiptCannotDuplicateCareEvenWhenItsOriginalWasDeletedSince() = runBlocking {
        store.put("plants", fern)
        val entry = PlantCareEntry(day(0), CareKind.Rotated, notes = "One turn")
        val key = id(71)
        assertTrue(page().logCare(entry, key))
        assertTrue(page().logCare(entry, key))
        assertEquals(1, rows("careLogs").size)
        val row = rows("careLogs").single()
        store.put("careLogs", JsonObject(row + ("deletedAt" to JsonPrimitive(TodayRecords.now.toString()))).toString())
        assertTrue(page().logCare(entry, key))
        assertTrue(live(rows("careLogs")).isEmpty())
        assertTrue(page().logCare(entry, id(72)))
        assertEquals(1, live(rows("careLogs")).size)
    }

    @Test
    fun careKeepsEveryFieldThatWasTyped() = runBlocking {
        store.put("plants", fern)
        val page = page()
        val dose = buildJsonObject { put("productId", id(20)); put("name", "Silica"); put("amount", 0.5) }

        assertTrue(page.logCare(PlantCareEntry(day(-1), CareKind.Fertilised, products = listOf(dose), feedId = id(21), feedName = "Mix",
            waterLitres = "0.75", ec = "1.2", ph = "6", notes = "Half")))
        assertTrue(page.logCare(PlantCareEntry(day(0), CareKind.Harvested, harvestAmount = "40", harvestUnit = HarvestUnit.Grams)))
        assertTrue(page.logReservoir(50, day(0), "Topped"))

        val (feed, harvest, level) = rows("careLogs")
        assertEquals("Fertilised", feed.text("kind"))
        assertEquals(day(-1).toString(), feed.text("occurredOn"))
        assertEquals(listOf("0.75", "1.2", "6", "Half", "Mix", id(21)),
            listOf("waterLitres", "ec", "ph", "notes", "feedName", "feedId").map { feed.text(it) })
        assertEquals("0.5", feed["products"]!!.jsonArray.single().jsonObject.text("amount"))
        assertEquals(listOf("40", "Grams"), listOf("harvestAmount", "harvestUnit").map { harvest.text(it) })
        assertEquals(listOf("50", "Reservoir level", "Topped"), listOf("reservoirLevel", "ownKindName", "notes").map { level.text(it) })
        assertTrue((page.entry(level.text("id")!!) as DiaryCare).isReservoirReading)
    }

    @Test
    fun correctingCareChangesOnlyTheFieldsOfTheForm() = runBlocking {
        store.put("plants", fern)
        store.put("careLogs", """{"id":"${id(30)}","plantId":"${id(1)}","kind":"Fertilised","occurredOn":"${day(-2)}","feedName":"Mix","waterLitres":1,
            "products":[{"name":"Silica","amount":0.5}],"future":7}""")
        val page = page()
        val form = CareForm.of(page.entry(id(30)) as DiaryCare).copy(day = day(-3), water = "1,5", notes = "Weak")

        assertTrue(page.correctCare(id(30)) { form.entry(day(0)) })

        val log = rows("careLogs").single()
        assertEquals(listOf(day(-3).toString(), "1.5", "Weak", "Mix", "7", "Fertilised"),
            listOf("occurredOn", "waterLitres", "notes", "feedName", "future", "kind").map { log.text(it) })
        assertEquals("Silica", log["products"]!!.jsonArray.single().jsonObject.text("name"))
        assertEquals(JustSaved.Correction, page.state.saved)
    }

    @Test
    fun aNoteIsSetToComeBackAndACorrectionThatLeavesThatAloneKeepsItDone() = runBlocking {
        store.put("plants", fern)
        val page = page()

        assertTrue(page.addNote("Repot.", day(0), bringBack = BringBackChoice(BringBack.SameDayNextYear)))
        assertEquals("2027-12-17", rows("timeline").single().text("comesBackOn"))
        val id = rows("timeline").single().text("id")!!

        // Another device moved the day and ticked it off while the sheet was open
        store.put("timeline", JsonObject(rows("timeline").single() +
            mapOf("comesBackOn" to JsonPrimitive("2026-12-01"), "cameBackDoneOn" to JsonPrimitive("2026-12-02"))).toString())
        assertTrue(page.correctNote(id, bringBack = { BringBackChoice.of(it.comesBackOn) }) { now, _ -> "Repot soon." to day(0) })

        val entry = rows("timeline").single()
        assertEquals(listOf("Repot soon.", "2026-12-01", "2026-12-02"),
            listOf("text", "comesBackOn", "cameBackDoneOn").map { entry.text(it) })
        assertEquals(LocalDate(2026, 12, 1), (page.entry(id) as DiaryNote).comesBackOn)

        assertTrue(page.correctNote(id, bringBack = { BringBackChoice(BringBack.OnADay, day(30)) }) { _, _ -> "Repot soon." to day(0) })
        assertEquals(day(30).toString(), rows("timeline").single().text("comesBackOn"))
        assertNull(rows("timeline").single().text("cameBackDoneOn"))
    }

    @Test
    fun aDayToComeBackThatHasPassedIsNotSavedOnANewNote() = runBlocking {
        store.put("plants", fern)
        val page = page()

        assertFalse(page.addNote("Repot.", day(0), bringBack = BringBackChoice(BringBack.OnADay, day(0))))
        assertTrue(rows("timeline").isEmpty())
    }

    private suspend fun photoNote() {
        store.put("plants", """{"id":"${id(1)}","nickname":"Fern","coverPhotoId":"${id(41)}","future":{"kept":true}}""")
        store.put("photos", """{"id":"${id(41)}","subjectType":"Plant","subjectId":"${id(1)}","takenAt":"${day(-2)}T09:00:00Z"}""")
        store.put("timeline", """{"id":"${id(50)}","subjectType":"Plant","subjectId":"${id(1)}","kind":"Photo","text":"Old",
            "occurredAt":"${day(-2)}T09:00:00Z","photoIds":["${id(41)}"],"future":1}""")
    }

    @Test
    fun aCorrectedEntryKeepsItsEarlierVersionAndTakesItsPhotoAlong() = runBlocking {
        photoNote()
        val page = page()

        assertTrue(page.correctNote(id(50)) { _, _ -> "New" to day(-4) })

        val entry = rows("timeline").single()
        assertEquals("New", entry.text("text"))
        assertEquals("1", entry.text("future"))
        assertEquals("Old", entry["edits"]!!.jsonArray.single().jsonObject.text("text"))
        assertEquals(Instant.parse("${day(-4)}T12:00:00Z"), Instant.parse(rows("photos").single().text("takenAt")!!))
        assertEquals("Old", (page.entry(id(50)) as DiaryNote).earlier.single().text)
    }

    @Test
    fun aDeletedEntryTakesItsPhotosAndTheCoverWithIt() = runBlocking {
        photoNote()
        val page = page()

        assertTrue(page.delete(page.entry(id(50))))

        assertTrue(live(rows("timeline")).isEmpty())
        assertTrue(live(rows("photos")).isEmpty())
        val plant = rows("plants").single()
        assertEquals(JsonNull, plant["coverPhotoId"])
        assertEquals("""{"kept":true}""", plant["future"].toString())
        assertEquals(setOf("timeline", "photos", "plants"), pending().toSet())
        assertTrue(page.state.page!!.row.pictures.isEmpty())
    }

    @Test
    fun anEntryDeletedSomewhereElseIsNotCorrected() = runBlocking {
        photoNote()
        val page = page()
        val broken = object : RecordStore by store {
            override suspend fun list(space: RecordSpace, kind: String) = if (kind == "timeline") emptyList() else store.list(space, kind)
        }

        assertFalse(page(broken).correctNote(id(50)) { _, _ -> "New" to day(0) })
        assertEquals("Old", rows("timeline").single().text("text"))
        assertTrue(page.state.page!!.diary.isNotEmpty())
    }

    @Test
    fun aHelperWritesNotesAndCareButChangesNobodyElsesAndAViewerWritesNothing() = runBlocking {
        for (who in listOf(helper, viewer)) store.saveLocal(listOf(record("plants", fern, who.space),
            record("careLogs", """{"id":"${id(30)}","plantId":"${id(1)}","kind":"Watered","occurredOn":"${day(-1)}","createdBy":"${id(50)}"}""", who.space)))
        val help = page(active = helper)
        assertTrue(help.addNote("Looks fine.", day(0)))
        assertTrue(help.water(CareKind.Watered))
        assertEquals(id(98), rows("timeline", helper.space).single().text("createdBy"))
        assertFalse(help.delete(help.entry(id(30))))
        assertFalse(help.correctCare(id(30)) { PlantCareEntry(day(0), CareKind.Watered) })
        assertEquals(2, live(rows("careLogs", helper.space)).size)

        val view = page(active = viewer)
        assertFalse(view.addNote("No", day(0)))
        assertFalse(view.water(CareKind.Watered))
        assertFalse(view.delete(view.entry(id(30))))
        assertTrue(rows("timeline", viewer.space).isEmpty())
        assertEquals(1, live(rows("careLogs", viewer.space)).size)
    }

    @Test
    fun aWriteThatWasOnItsWayWhenTheCollectionChangedIsNotSaved() = runBlocking {
        store.put("plants", fern)
        val changing = object : RecordStore by store {
            override suspend fun <T> withPullLock(block: suspend () -> T): T {
                current = false
                return store.withPullLock(block)
            }
        }
        val page = page(changing)

        assertFalse(page.addNote("For the other one", day(0)))

        assertTrue(rows("timeline").isEmpty())
        assertEquals(0, told)
        assertEquals(SaveProblem.Failed, page.state.problem)
    }

    @Test
    fun aDatabaseErrorSavesNothingAndKeepsThePage() = runBlocking {
        store.put("plants", fern)
        var broken = false
        val failing = object : RecordStore by store {
            override suspend fun saveLocal(records: List<RawRecord>) = throw IOException("full")
            override suspend fun list(space: RecordSpace, kind: String) = if (broken) throw IOException("gone") else store.list(space, kind)
        }
        val page = page(failing)

        assertFalse(page.water(CareKind.Watered))
        assertEquals(SaveProblem.Failed, page.state.problem)
        assertEquals(0, page.state.writes)
        broken = true
        assertFalse(page.addNote("Text", day(0)))
        assertEquals(PlantPagePhase.Ready, page.state.phase)
        assertEquals("Fern", page.state.page!!.row.plant.nickname)
        assertTrue(rows("careLogs").isEmpty())

        assertEquals(PlantPagePhase.Failed, page(failing).state.phase)
    }

    @Test
    fun aPlantThatWasDeletedIsGone() = runBlocking {
        store.put("plants", """{"id":"${id(1)}","nickname":"Fern","deletedAt":"2026-12-01T10:00:00Z"}""")
        assertEquals(PlantPagePhase.Gone, page().state.phase)
    }
}
