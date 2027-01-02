package app.stikling.propagations

import app.stikling.ActiveRecords
import app.stikling.account.Login
import app.stikling.core.edits.AskFirst
import app.stikling.core.edits.EditAnswers
import app.stikling.core.edits.EditQuestion
import app.stikling.core.measurements.MeasureDraft
import app.stikling.core.model.GrowingMedium
import app.stikling.core.model.PropagationCareKind
import app.stikling.core.model.PropagationStage
import app.stikling.core.plantform.PlantFlag
import app.stikling.core.propagations.BatchAction
import app.stikling.core.propagations.BatchEndChange
import app.stikling.core.propagations.OutcomeFailure
import app.stikling.core.propagations.PotUpRequest
import app.stikling.core.propagations.PropagationDate
import app.stikling.core.propagations.PropagationMilestone
import app.stikling.core.storage.MainSpaces
import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.RecordKey
import app.stikling.core.storage.RecordStore
import app.stikling.core.sync.CollectionRole
import app.stikling.core.timeline.BringBack
import app.stikling.core.timeline.BringBackChoice
import app.stikling.core.today.NoteShown
import app.stikling.edits.deletedElsewhere
import app.stikling.edits.SheetCopy
import app.stikling.storage.contract.MemoryRecordStore
import kotlin.time.Clock
import kotlin.time.Instant
import kotlinx.coroutines.runBlocking
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

/** The sheets' writes against the in-memory store. Today is 22 December 2026. */
class PropagationSessionTest {
    private val store = MemoryRecordStore()
    private val clock = object : Clock {
        override fun now(): Instant = Instant.parse("2026-12-22T12:00:00Z")
    }
    private val today = LocalDate(2026, 12, 22)
    private var made = 0
    private var saves = 0
    private var current = true
    private val person = id(900)

    private fun id(number: Int) = "00000000-0000-4000-8000-${number.toString().padStart(12, '0')}"

    private fun session(active: ActiveRecords = ActiveRecords(), records: RecordStore = store) = PropagationSession(
        records, active, clock, TimeZone.UTC, "en", isCurrent = { current }, saved = { saves++ },
        newId = { id(5000 + ++made) },
    )

    private fun helper() = ActiveRecords(Login(person), person, id(901), CollectionRole.Helper)

    private fun viewer() = ActiveRecords(Login(person), person, id(901), CollectionRole.Viewer)

    private suspend fun put(kind: String, json: String, active: ActiveRecords = ActiveRecords()) =
        store.saveLocal(listOf(RawRecord.read(if (kind == "settings") active.person else active.space, kind, json)))

    private suspend fun batch(extra: String = "", active: ActiveRecords = ActiveRecords()) = put(
        "propagations",
        """{"id":"${id(1)}","nickname":"Basil","type":"Cutting","medium":"Water","stage":"Started",
            "initialCount":3,"startedOn":"2026-12-02","unknown":{"number":1.00},
            "updatedAt":"2026-12-10T08:00:00Z","createdAt":"2026-12-02T08:00:00Z"$extra}""",
        active,
    )

    private suspend fun list(kind: String, active: ActiveRecords = ActiveRecords()) =
        store.list(active.space, kind).map { it.data }

    private suspend fun stored(active: ActiveRecords = ActiveRecords()): RawRecord =
        store.find(RecordKey(active.space, "propagations", id(1)))!!

    private suspend fun queued(active: ActiveRecords = ActiveRecords()) =
        store.pending(active.space, setOf("propagations", "timeline", "plants", "places", "propagationCareLogs"), 100, null)
            .map { it.key.kind }.sorted()

    private fun text(value: JsonElement?) = (value as? JsonPrimitive)?.contentOrNull

    private suspend fun fails(block: suspend () -> Unit) {
        try {
            block()
        } catch (_: Exception) {
            return
        }
        fail("It should have been refused")
    }

    @Test
    fun aBatchDeletedInALaterSpellingIsSaidToBeGone() = runBlocking {
        batch(""","deletedAt":null,"DeletedAt":"2026-12-20T08:00:00Z"""")
        val before = stored().json
        assertTrue(runCatching { session().load(id(1)) }.exceptionOrNull() is BatchGoneException)
        assertTrue(runCatching { session().act(id(1), BatchAction.Delete) }.exceptionOrNull() is BatchGoneException)
        assertEquals(before, stored().json)
        assertEquals(0, saves)
    }

    @Test
    fun reviewIdenticalConcurrentDateAndRemovalAreNotConflictsButADifferentSecondChangeIs() = runBlocking {
        val s = session()
        val a = LocalDate(2026, 12, 3); val b = LocalDate(2026, 12, 4); val c = LocalDate(2026, 12, 5)
        fun field(d: LocalDate) = ""","FirstLeafOn":"$d""""
        batch(field(b))
        s.saveDate(id(1), PropagationDate.FirstLeaf, b, SeenCuttingDate(a))
        assertEquals(b.toString(), text(stored().data["FirstLeafOn"]))
        suspend fun held(opened: SeenCuttingDate): SeenCuttingDate {
            try { s.removeDate(id(1), PropagationDate.FirstLeaf, opened) }
            catch (e: CuttingDateChanged) {
                assertEquals(PropagationDate.FirstLeaf, e.field)
                assertTrue(e.removing)
                return e.found
            }
            error("Expected the removal to stop without writing")
        }
        val first = held(SeenCuttingDate(a))
        assertEquals(b, first.day)
        batch(field(c))
        val second = held(first)
        assertEquals(c, second.day)
        batch() // It has already been cleared elsewhere; the first deliberate retry is enough.
        s.removeDate(id(1), PropagationDate.FirstLeaf, second)
        assertNull(text(stored().data["firstLeafOn"]))
    }

    @Test
    fun aBatchThatALaterSpellingBroughtBackIsThereAsOnTheWeb() = runBlocking {
        batch(""","deletedAt":"2026-12-20T08:00:00Z","DeletedAt":null""")
        session().load(id(1))
        session().act(id(1), BatchAction.Delete)

        // Sync reads the exact name, the web the last one
        val data = stored().data
        assertTrue(text(data["deletedAt"])!!.startsWith("2026-12-22"))
        assertEquals(text(data["deletedAt"]), text(data["DeletedAt"]))
        assertEquals(1, saves)
    }

    @Test
    fun aCarriedNoteIsWrittenOnlyWhereThereIsNoneAndTheAnswerSaysWhich() = runBlocking {
        batch()
        assertTrue(session().setNameNote(id(1), "Sumatra 12"))
        assertEquals("Sumatra 12", text(stored().data["nameNote"]))
        assertEquals(false, session().setNameNote(id(1), "Java 3"))
        assertEquals("Sumatra 12", text(stored().data["nameNote"]))
    }

    @Test
    fun aFirstRootInALaterSpellingIsNotSaidToBeNew() = runBlocking {
        batch(""","firstRootOn":null,"FirstRootOn":"2026-12-08"""")
        assertNull(session().setStage(id(1), PropagationStage.Rooting).firstRootDay)
    }

    @Test
    fun movingToRootingSavesTheStageTheFirstRootAndOneHistoryLine() = runBlocking {
        batch()
        val noted = session().setStage(id(1), PropagationStage.Rooting)

        val data = stored().data
        assertEquals("Rooting", text(data["stage"]))
        assertEquals("2026-12-22", text(data["firstRootOn"]))
        assertTrue(stored().json.contains(""""unknown":{"number":1.00}"""))
        assertEquals(20, noted.firstRootDay)
        val line = list("timeline").single()
        assertEquals("Change", text(line["kind"]))
        assertEquals(id(1), text(line["subjectId"]))
        assertEquals("Stage: Rooting (was Started)\nFirst root on day 20", text(line["text"]))
        assertEquals(1, saves)
    }

    @Test
    fun aFirstLeafIsSavedOnItsDayAndARemovedOneLeavesNoHistory() = runBlocking {
        batch()
        val noted = session().saveDate(id(1), PropagationDate.FirstLeaf, LocalDate(2026, 12, 12))
        assertEquals("2026-12-12", text(stored().data["firstLeafOn"]))
        assertEquals(10, noted.firstLeafDay)
        assertEquals("First leaf on day 10", text(list("timeline").single()["text"]))

        // Changing the day is no longer the first one, so there is nothing to tell
        assertNull(session().saveDate(id(1), PropagationDate.FirstLeaf, LocalDate(2026, 12, 13)).firstLeafDay)
        val before = list("timeline").size
        session().removeDate(id(1), PropagationDate.FirstLeaf)
        assertEquals(JsonNull, stored().data["firstLeafOn"])
        assertEquals(before, list("timeline").size)
    }

    @Test
    fun aFirstSeedlingIsKeptAsTheDateAlone() = runBlocking {
        batch(""","type":"Seed"""")
        val noted = session().saveDate(id(1), PropagationDate.FirstGerminated, LocalDate(2026, 12, 9))
        assertEquals("2026-12-09", text(stored().data["firstGerminatedOn"]))
        assertEquals("Started", text(stored().data["stage"]))
        assertEquals(7, noted.firstSeedlingDay)
        assertTrue(list("timeline").isEmpty())
    }

    @Test
    fun aDayBeforeTheStartOrAfterTodayIsRefused() = runBlocking {
        batch()
        val before = stored().json
        fails { session().saveDate(id(1), PropagationDate.FirstRoot, LocalDate(2026, 12, 1)) }
        fails { session().saveDate(id(1), PropagationDate.FirstRoot, LocalDate(2026, 12, 23)) }
        fails { session().logCare(id(1), PropagationCareKind.ChangedWater, LocalDate(2026, 12, 23), null, null) }
        assertEquals(before, stored().json)
        assertEquals(0, saves)
    }

    @Test
    fun aNoteGoesOnTheTimelineWithItsDayAndWhoWroteIt() = runBlocking {
        val helper = helper()
        batch(active = helper)
        session(helper).addNote(id(1), "  Roots showing  ", LocalDate(2026, 12, 20))

        val note = list("timeline", helper).single()
        assertEquals("Note", text(note["kind"]))
        assertEquals("Roots showing", text(note["text"]))
        assertEquals(person, text(note["createdBy"]))
        assertEquals("Propagation", text(note["subjectType"]))
        assertTrue(text(note["occurredAt"])!!.startsWith("2026-12-20"))
        assertEquals(listOf("timeline"), queued(helper).filter { it != "propagations" })
    }

    @Test
    fun careIsSavedWithItsFeedAndAHelperRemovesOnlyTheirOwn() = runBlocking {
        val helper = helper()
        batch(active = helper)
        put("feeds", """{"id":"${id(30)}","name":"Weak feed","items":[]}""", helper)
        put("propagationCareLogs",
            """{"id":"${id(40)}","propagationId":"${id(1)}","occurredOn":"2026-12-05","kind":"ChangedWater",
                "createdBy":"${id(902)}"}""", helper)
        session(helper).logCare(id(1), PropagationCareKind.ChangedWater, today, null, id(30))

        val added = list("propagationCareLogs", helper).single { text(it["createdBy"]) == person }
        assertEquals("ChangedWater", text(added["kind"]))
        assertEquals("2026-12-22", text(added["occurredOn"]))
        assertEquals(id(30), text(added["feedId"]))
        assertEquals("Weak feed", text(added["feedName"]))

        val rows = session(helper).load(id(1)).care
        assertEquals(listOf(true, false), rows.map { it.mayRemove })
        fails { session(helper).removeCare(id(40)) }
        session(helper).removeCare(rows[0].id)
        assertEquals(1, session(helper).load(id(1)).care.size)
    }

    @Test
    fun aViewerChangesNothingAndAHelperCanNotChangeTheStageOrPotUp() = runBlocking {
        for (active in listOf(viewer(), helper())) batch(active = active)
        val request = PotUpRequest(1, today, "Basil", medium = GrowingMedium.Soil)
        for (active in listOf(viewer(), helper())) {
            fails { session(active).setStage(id(1), PropagationStage.Rooting) }
            fails { session(active).saveDate(id(1), PropagationDate.FirstLeaf, today) }
            fails { session(active).potUp(id(1), request, null) }
        }
        fails { session(viewer()).addNote(id(1), "Hello", null) }
        fails { session(viewer()).logCare(id(1), PropagationCareKind.ChangedWater, today, null, null) }
        assertTrue(list("timeline", viewer()).isEmpty())
        assertTrue(list("propagationCareLogs", viewer()).isEmpty())
        assertTrue(list("plants", helper()).isEmpty())
        assertEquals(0, saves)
    }

    @Test
    fun pottingUpTwoMakesPlantsInANewRoomAndSpotAndCountsThem() = runBlocking {
        batch()
        val potted = session().potUp(
            id(1), PotUpRequest(2, today, "Basil", medium = GrowingMedium.Soil), "Kitchen / Window",
        )

        val places = list("places").associateBy { text(it["name"]) }
        val window = places.getValue("Window")
        assertEquals(text(places.getValue("Kitchen")["id"]), text(window["roomId"]))
        val plants = list("plants")
        assertEquals(listOf("Basil 1", "Basil 2"), plants.map { text(it["nickname"]) }.sortedBy { it })
        assertTrue(plants.all { text(it["placeId"]) == text(window["id"]) && text(it["medium"]) == "Soil" })
        assertTrue(plants.all { text(it["fromPropagationId"]) == id(1) })
        assertEquals(2, stored().data["pottedUpCount"]!!.jsonPrimitive.int)
        assertEquals("Started", text(stored().data["stage"]))
        assertEquals(2, potted.plants.size)
        assertTrue(potted.first)
        assertEquals(20, potted.days)
        assertTrue("plants" in queued() && "places" in queued() && "timeline" in queued())
    }

    @Test
    fun pottingAllInOnePotMakesOnePlantAndFinishesTheBatch() = runBlocking {
        batch()
        val potted = session().potUp(
            id(1), PotUpRequest(3, today, "Basil", medium = GrowingMedium.Leca, onePot = true), null,
        )
        assertEquals(1, list("plants").size)
        assertEquals("Leca", text(list("plants").single()["medium"]))
        assertEquals(1, potted.plants.size)
        assertEquals("Done", text(stored().data["stage"]))
        assertEquals("2026-12-22", text(stored().data["finishedOn"]))
    }

    @Test
    fun pottingInWithAPlantCountsThemThereAndMakesNoRoom() = runBlocking {
        batch()
        put("plants", """{"id":"${id(20)}","nickname":"Old pot","count":1}""")
        val potted = session().potUp(
            id(1), PotUpRequest(2, today, "Basil", medium = GrowingMedium.Soil, intoPlantId = id(20)), "Kitchen",
        )
        val plants = list("plants").associateBy { text(it["id"]) }
        assertEquals(3, plants.getValue(id(20))["count"]!!.jsonPrimitive.int)
        val child = plants.getValue(potted.plants.single().first)
        assertEquals(id(20), text(child["pottedWithPlantId"]))
        assertEquals("2026-12-22", text(child["pottedWithSince"]))
        assertEquals(2, child["count"]!!.jsonPrimitive.int)
        assertTrue(list("places").isEmpty())
        assertEquals(2, stored().data["pottedUpCount"]!!.jsonPrimitive.int)
    }

    @Test
    fun nothingIsSavedWhenTheCollectionClosesInTheMiddle() = runBlocking {
        batch()
        val before = stored().json
        // The collection closes after the write has started reading, before it saves
        val closing = object : RecordStore by store {
            override suspend fun list(space: app.stikling.core.storage.RecordSpace, kind: String): List<RawRecord> {
                current = false
                return store.list(space, kind)
            }
        }
        fails { session(records = closing).potUp(id(1), PotUpRequest(1, today, "Basil"), "Kitchen") }
        assertEquals(before, stored().json)
        assertTrue(list("plants").isEmpty())
        assertTrue(list("places").isEmpty())

        fails { session().setStage(id(1), PropagationStage.Rooting) }
        assertEquals(before, stored().json)
        assertEquals(0, saves)
    }

    @Test
    fun aDatabaseErrorKeepsNothingHalfDone() = runBlocking {
        batch()
        val before = stored().json
        val failing = object : RecordStore by store {
            override suspend fun saveLocal(records: List<RawRecord>) = error("The database is full")
        }
        fails { session(records = failing).potUp(id(1), PotUpRequest(1, today, "Basil"), "Kitchen") }
        fails { session(records = failing).addNote(id(1), "Hello", null) }
        assertEquals(before, stored().json)
        assertTrue(list("plants").isEmpty())
        assertEquals(0, saves)
    }

    @Test
    fun aRoomThatCanNotBeReadStopsThePotUp() = runBlocking {
        batch()
        put("places", """{"id":"${id(50)}","name":17,"leftOn":"not a day"}""")
        fails { session().load(id(1)) }
        fails { session().potUp(id(1), PotUpRequest(1, today, "Basil"), "Kitchen") }
        assertTrue(list("plants").isEmpty())
        assertEquals(1, list("places").size)
    }

    @Test
    fun theSheetOffersRoomsPlantsOfTheSameGenusFirstPotsAndMixes() = runBlocking {
        batch(""","genus":"Ocimum"""")
        put("plants", """{"id":"${id(20)}","nickname":"Fern","genus":"Nephrolepis"}""")
        put("plants", """{"id":"${id(21)}","nickname":"Big basil","genus":"ocimum"}""")
        put("places", """{"id":"${id(50)}","name":"Kitchen"}""")
        put("pots", """{"id":"${id(60)}","colour":"White","material":"Ceramic","topCm":12,"selfWatering":{}}""")
        put("pots", """{"id":"${id(61)}","name":"Outer","group":"Outer"}""")
        put("pots", """{"id":"${id(62)}","name":"Jar","forPropagation":true,"group":"Standalone"}""")
        put("soilMixes", """{"id":"${id(70)}","name":"Aroid","unit":"Parts",
            "ingredients":[{"name":"Bark","amount":2},{"name":"Perlite","amount":1}]}""")
        put("settings", """{"id":"${id(80)}","lengths":"Inches","updatedAt":"2026-12-01T00:00:00Z"}""")

        val data = session().load(id(1))
        assertEquals(listOf("Big basil" to true, "Fern" to false), data.plants.map { it.name to it.sameGenus })
        assertEquals(listOf(id(60)), data.pots.map { it.id })
        assertTrue(data.pots.single().selfWatering)
        assertEquals("2 × Bark, 1 × Perlite", data.mixes.single().recipe)
        assertEquals(listOf("Kitchen"), data.rooms.map { it.name })
        assertTrue(data.inches)
    }

    @Test
    fun markingSomeAndThenAllFailedWritesTheCountsAndTheHistory() = runBlocking {
        batch()
        session().end(id(1), BatchEndChange.Failed(1, OutcomeFailure.Rotted, "left too wet", today))

        var data = stored().data
        assertEquals(1, data["failedCount"]!!.jsonPrimitive.int)
        assertEquals("Started", text(data["stage"]))
        var line = list("timeline").single()
        assertEquals("Failed", text(line["event"]))
        assertEquals("Rotted", text(line["failReason"]))
        assertEquals("1 failed: rotted, left too wet", text(line["text"]))

        session().end(id(1), BatchEndChange.Failed(2, null, null, today))
        data = stored().data
        assertEquals(3, data["failedCount"]!!.jsonPrimitive.int)
        assertEquals("Failed", text(data["stage"]))
        assertEquals("2026-12-22", text(data["finishedOn"]))
        assertEquals(2, list("timeline").size)
        assertEquals("2 failed\nFinished: 3 failed", text(list("timeline")[1]["text"]))
        assertEquals(2, saves)
    }

    @Test
    fun givingAwayWithAPriceWritesThePriceAndTheHistory() = runBlocking {
        batch()
        session().end(id(1), BatchEndChange.Given(2, "Mette", true, "125.50", today))

        val data = stored().data
        assertEquals(2, data["givenAwayCount"]!!.jsonPrimitive.int)
        assertEquals("Started", text(data["stage"]))
        val line = list("timeline").single()
        assertEquals("GaveAway", text(line["event"]))
        assertEquals("125.50", text(line["price"]))
        assertEquals("Sold 2 to Mette for 125.5", text(line["text"]))
        assertEquals(1, saves)
    }

    @Test
    fun aSplitMakesANewBatchAndLowersTheCount() = runBlocking {
        batch()
        val child = id(77)
        session().end(id(1), BatchEndChange.Split(2, PropagationStage.Rooting, today, child, "en"))

        val batches = list("propagations")
        assertEquals(2, batches.size)
        val made = batches.single { text(it["id"]) == child }
        assertEquals("2", text(made["initialCount"]))
        assertEquals("Rooting", text(made["stage"]))
        assertEquals("Basil", text(made["nickname"]))
        assertEquals(id(1), text(made["splitFromId"]))
        val parent = stored().data
        assertEquals(2, parent["splitOffCount"]!!.jsonPrimitive.int)
        assertEquals("Started", text(parent["stage"]))
        val lines = list("timeline")
        assertEquals(2, lines.size)
        assertEquals(listOf(id(1), child), lines.mapNotNull { text(it["subjectId"]) }.sorted())
        assertTrue(text(lines.single { text(it["subjectId"]) == child }["text"])!!.contains("Split off from"))
        assertEquals(1, saves)
    }

    @Test
    fun aViewerIsRefusedAndADeletedBatchCannotBeSaved() = runBlocking {
        val viewer = viewer()
        batch(active = viewer)
        fails { session(viewer).end(id(1), BatchEndChange.Failed(1, null, null, today)) }
        fails { session(viewer).end(id(1), BatchEndChange.Given(1, null, false, null, today)) }
        fails { session(viewer).end(id(1), BatchEndChange.Split(1, PropagationStage.Rooting, today, id(78), "en")) }
        assertTrue(list("timeline", viewer).isEmpty())
        assertEquals(0, saves)

        batch()
        put("propagations", """{"id":"${id(1)}","nickname":"Basil","type":"Cutting","medium":"Water","stage":"Started",
            "initialCount":3,"startedOn":"2026-12-02","deletedAt":"2026-12-21T08:00:00Z",
            "updatedAt":"2026-12-21T08:00:00Z","createdAt":"2026-12-02T08:00:00Z"}""")
        fails { session().loadEnd(id(1)) }
        fails { session().end(id(1), BatchEndChange.Failed(1, null, null, today)) }
        assertTrue(list("timeline").isEmpty())
        assertEquals(0, saves)
    }

    @Test
    fun deletingItLeavesItsPhotosItsHistoryAndItsPlants() = runBlocking {
        batch()
        put("photos", """{"id":"${id(30)}","subjectId":"${id(1)}","subjectType":"Propagation"}""")
        put("timeline", """{"id":"${id(31)}","subjectId":"${id(1)}","subjectType":"Propagation","text":"New roots"}""")
        put("propagationCareLogs", """{"id":"${id(32)}","propagationId":"${id(1)}","kind":"Watered"}""")
        put("plants", """{"id":"${id(33)}","nickname":"Sprig","fromPropagationId":"${id(1)}"}""")
        val kinds = listOf("photos", "timeline", "propagationCareLogs", "plants")
        val before = kinds.map { list(it) }

        session().act(id(1), BatchAction.Delete)

        assertNotNull(text(stored().data["deletedAt"]))
        assertEquals("""{"number":1.00}""", stored().data["unknown"].toString())
        assertEquals(before, kinds.map { list(it) })
        assertEquals(1, saves)
        // It is gone now, so nothing more can be done with it
        try {
            session().act(id(1), BatchAction.WakeUp)
            fail("It should be gone")
        } catch (_: BatchGoneException) {
        }
        assertEquals(1, saves)
    }

    @Test
    fun anActionThatNoLongerFitsWritesNothing() = runBlocking {
        batch(""","attention":{"reason":"Look closer","since":"2026-12-10"}""")
        val before = stored().json
        try {
            session().act(id(1), BatchAction.Flag(null, PlantFlag("Change the water")))
            fail("Another device raised a flag")
        } catch (_: BatchChangedException) {
        }
        assertEquals(before, stored().json)
        batch(active = helper())
        try {
            session(helper()).act(id(1), BatchAction.Hide(true))
            fail("A helper can't change it")
        } catch (_: IllegalArgumentException) {
        }
        assertEquals(0, saves)
    }

    @Test
    fun aNoteWhoseAnswerWasLostIsNotSavedTwice() = runBlocking {
        store.saveLocal(listOf(RawRecord.read(MainSpaces.collection, "propagations",
            """{"id":"${id(600)}","nickname":"Basil","type":"Cutting","medium":"Water","initialCount":1,
                "startedOn":"2026-03-01","stage":"Started"}""")))
        val tall = MeasureDraft(typed = mapOf("Height" to "12"))

        for ((number, note) in listOf("Words" to tall, "" to tall).withIndex()) {
            session().addNote(id(600), note.first, null, note.second, id(610 + number))
            session().addNote(id(600), note.first, null, note.second, id(610 + number))
        }

        assertEquals(2, store.list(MainSpaces.collection, "timeline").size)
        assertEquals(2, store.list(MainSpaces.collection, "measurements").size)
    }

    @Test
    fun aPropagationDeletedUnderAnotherSpellingGetsNoNote() = runBlocking {
        store.saveLocal(listOf(RawRecord.read(MainSpaces.collection, "propagations",
            """{"id":"${id(600)}","nickname":"Basil","type":"Cutting","medium":"Water","initialCount":1,
                "startedOn":"2026-03-01","stage":"Started","DeletedAt":"2026-03-02T00:00:00Z"}""")))

        assertTrue(runCatching { session().addNote(id(600), "Words", null) }.exceptionOrNull() is BatchGoneException)

        assertTrue(store.list(MainSpaces.collection, "timeline").isEmpty())
    }

    private suspend fun entry(
        number: Int, extra: String = "", kind: String = "Note", on: String = "2026-12-05",
        active: ActiveRecords = ActiveRecords(),
    ) =
        put("timeline", """{"id":"${id(number)}","subjectType":"Propagation","subjectId":"${id(1)}","kind":"$kind",
            "text":"Words","occurredAt":"${on}T12:00:00Z","createdAt":"2026-12-05T12:00:00Z",
            "updatedAt":"2026-12-05T12:00:00Z"$extra}""", active)

    private suspend fun storedEntry(number: Int, active: ActiveRecords = ActiveRecords()) =
        store.find(RecordKey(active.space, "timeline", id(number)))!!

    @Test
    fun aCorrectionIsMadeFromWhatIsStoredNow() = runBlocking {
        batch()
        entry(70)
        // Another device rewrote the text after the sheet was opened, and only the day was changed here
        entry(70, ""","Text":"Newer words","unknown":{"number":1.00}""")

        session().correctEntry(id(1), id(70)) { it.text to LocalDate(2026, 12, 7) }

        val data = storedEntry(70).data
        assertEquals("Newer words", session().entry(id(1), id(70))!!.text)
        assertTrue(text(data["occurredAt"])!!.startsWith("2026-12-07"))
        assertTrue(storedEntry(70).json.contains(""""unknown":{"number":1.00}"""))
        assertEquals(1, saves)

        session().correctEntry(id(1), id(70)) { it.text to it.day!! }
        assertEquals(1, saves)
    }

    @Test
    fun theMeasurementsOfAnEntryAreCorrectedAndOutliveItsText() = runBlocking {
        batch()
        val day = LocalDate(2026, 12, 5)
        session().addNote(id(1), "Words", day, MeasureDraft(typed = mapOf("Height" to "12", "Leaves" to "3")), id(70))
        suspend fun values() = list("measurements").filter { text(it["deletedAt"]) == null }
            .associate { text(it["kind"]) to text(it["value"]) }

        session().correctEntry(id(1), id(70), MeasureDraft(typed = mapOf("Height" to "14"))) { it.text to day }
        assertEquals(mapOf("Height" to "14", "Leaves" to "3"), values())

        session().correctEntry(id(1), id(70)) { "" to day }
        val corrected = session().entry(id(1), id(70))!!
        assertTrue(corrected.isMeasured && corrected.canCorrect)
        assertEquals(mapOf("Height" to "14", "Leaves" to "3"), values())

        session().deleteEntry(id(1), id(70))
        assertNull(session().entry(id(1), id(70)))
        assertTrue(values().isEmpty())
    }

    @Test
    fun aNoteOnAPropagationIsSetToComeBackAndTakenBackAgain() = runBlocking {
        batch()
        val day = LocalDate(2026, 12, 5)
        session().addNote(id(1), "Check the roots", day, id = id(70), bringBack = BringBackChoice(BringBack.SameDayNextYear))
        assertEquals("2027-12-05", text(storedEntry(70).data["comesBackOn"]))
        assertEquals(LocalDate(2027, 12, 5), session().entry(id(1), id(70))!!.comesBackOn)

        session().correctEntry(id(1), id(70), bringBack = { BringBackChoice() }) { it.text to day }
        assertNull(text(storedEntry(70).data["comesBackOn"]))
    }

    @Test
    fun anEntryWithoutTheExactNameIsDeletedForSyncToo() = runBlocking {
        batch(""","deletedAt":"2026-12-20T08:00:00Z","DeletedAt":null,"coverPhotoId":"${id(80)}"""")
        entry(70, ""","DeletedAt":null,"photoIds":["${id(80)}"]""")
        put("photos", """{"id":"${id(80)}","subjectType":"Propagation","subjectId":"${id(1)}","DeletedAt":null}""")

        session().deleteEntry(id(1), id(70))

        assertTrue(text(storedEntry(70).data["deletedAt"])!!.startsWith("2026-12-22"))
        assertTrue(text(list("photos").single()["deletedAt"])!!.startsWith("2026-12-22"))
        // The batch lost its cover and is still there, for sync as well
        assertEquals(listOf(JsonNull, JsonNull), listOf(stored().data["coverPhotoId"], stored().data["deletedAt"]))
    }

    @Test
    fun anEntryDeletedElsewhereIsGoneAndIsNotBroughtBack() = runBlocking {
        batch()
        entry(70, ""","deletedAt":null,"DeletedAt":"2026-12-20T08:00:00Z"""")
        val before = storedEntry(70).json

        assertNull(session().entry(id(1), id(70)))
        assertTrue(
            runCatching { session().correctEntry(id(1), id(70)) { "Other" to today } }.exceptionOrNull() is EntryGoneException,
        )
        session().deleteEntry(id(1), id(70))

        assertEquals(before, storedEntry(70).json)
        assertEquals(0, saves)
    }

    @Test
    fun theRecoveredCorrectionWarnsAboutDeletedPhotosAndNeverReplacesALiveEntry() = runBlocking {
        val folder = java.nio.file.Files.createTempDirectory("correction").toFile()
        try {
            val copy = SheetCopy(folder)
            batch()
            entry(70, ""","photoIds":["${id(80)}"]""")
            session().openedEntry(id(1), id(70), copy)
            store.deletedElsewhere(mapOf("timeline" to id(70)), by = person, at = Instant.parse("2026-12-22T12:01:00Z"))
            val reopened = SheetCopy(folder, copy.token)
            val restored = session().openedEntry(id(1), id(70), reopened, restoring = true)!!
            assertTrue(restored.entry.hasPhotos)
            entry(70, on = "2026-12-09")
            val live = session().openedEntry(id(1), id(70), reopened, restoring = true)!!
            assertEquals(LocalDate(2026, 12, 9), live.entry.day)
            assertFalse(live.entry.hasPhotos)
            assertNull(session().openedEntry(id(2), id(70), reopened, restoring = true))
        } finally {
            folder.deleteRecursively()
        }
    }

    @Test
    fun aFullDiskStillLetsThePersonCorrectAnEntry() = runBlocking {
        batch()
        entry(70)
        val file = java.io.File.createTempFile("full", null)
        try {
            val opened = session().openedEntry(id(1), id(70), SheetCopy(file))
            assertEquals("Words", opened?.entry?.text)
        } finally {
            file.delete()
        }
        Unit
    }

    @Test
    fun aMeasurementIsKeptBetweenTheTwoPartsOfAPull() = runBlocking {
        batch()
        entry(70, ""","event":"Measured"""", kind = "Change")
        put("measurements", """{"id":"${id(71)}","entryId":"${id(70)}","subjectType":"Propagation","subjectId":"${id(1)}",
            "kind":"Height","value":12,"measuredAt":"2026-12-05T12:00:00Z","updatedAt":"2026-12-05T12:00:00Z"}""")
        val folder = java.nio.file.Files.createTempDirectory("measured").toFile()
        try {
            val copy = SheetCopy(folder)
            val at = Instant.parse("2026-12-22T12:01:00Z")
            val first = session().openedEntry(id(1), id(70), copy)!!
            assertEquals(1, first.stored.measurements.size)
            store.deletedElsewhere(mapOf("measurements" to id(71)), by = person, at = at)
            val between = session().openedEntry(id(1), id(70), copy, restoring = true)!!
            store.deletedElsewhere(mapOf("timeline" to id(70)), by = person, at = at)
            val reopened = session().openedEntry(id(1), id(70), SheetCopy(folder, copy.token), restoring = true)!!
            assertEquals(1, between.stored.measurements.size)
            assertEquals(1, reopened.stored.measurements.size)
        } finally {
            folder.deleteRecursively()
        }
        Unit
    }

    @Test
    fun aPartialPullKeepsTheMissingMeasurementOnlyForTheSameEntryVersion() = runBlocking {
        batch()
        entry(70)
        suspend fun measure(number: Int, kind: String) = put("measurements",
            """{"id":"${id(number)}","entryId":"${id(70)}","subjectType":"Propagation","subjectId":"${id(1)}",
                "kind":"$kind","value":12,"measuredAt":"2026-12-05T12:00:00Z","updatedAt":"2026-12-05T12:00:00Z"}""")
        measure(71, "Height")
        measure(72, "Width")
        val first = session().openedEntry(id(1), id(70))!!
        store.deletedElsewhere(mapOf("measurements" to id(71)), by = person, at = Instant.parse("2026-12-22T12:01:00Z"))
        val between = session().openedEntry(id(1), id(70), previous = first.stored)!!
        assertEquals(2, between.stored.measurements.size)
        assertEquals(1, between.entry.measures.size)
        entry(70, on = "2026-12-09")
        val newer = session().openedEntry(id(1), id(70), previous = between.stored)!!
        assertEquals(listOf(id(72)), newer.stored.measurements.map { it.key.id })
    }

    @Test
    fun fullDeletionKeepsTheNewerPropagationDay() = runBlocking {
        batch()
        entry(70)
        val opened = session().openedEntry(id(1), id(70))!!
        entry(70, ""","deletedAt":"2026-12-10T12:00:00Z"""", on = "2026-12-08")
        session().correctEntry(id(1), id(70), was = NoteShown("Words"), opened = opened,
            answers = EditAnswers(bringBack = true)) { "Two roots" to it.day!! }
        assertTrue(text(storedEntry(70).data["occurredAt"])!!.startsWith("2026-12-08"))
    }

    private fun bringsBack(measured: Boolean) = runBlocking {
        batch()
        entry(70, ""","createdBy":"$person","unknown":{"number":1.00}""")
        if (measured) put("measurements", """{"id":"${id(71)}","entryId":"${id(70)}","subjectType":"Propagation","subjectId":"${id(1)}",
            "kind":"Height","value":12,"measuredAt":"2026-12-05T12:00:00Z","updatedAt":"2026-12-05T12:00:00Z"}""")
        val opened = session().openedEntry(id(1), id(70))!!
        store.deletedElsewhere(if (measured) mapOf("timeline" to id(70), "measurements" to id(71)) else mapOf("timeline" to id(70)),
            by = id(902), at = Instant.parse("2026-12-22T12:01:00Z"))
        suspend fun save(answers: EditAnswers) =
            session().correctEntry(id(1), id(70), was = NoteShown("Words"), opened = opened, answers = answers) { "Two roots" to it.day!! }

        val asked = runCatching { save(EditAnswers()) }.exceptionOrNull()
        assertEquals(EditQuestion.Deleted, (asked as AskFirst).question)
        save(EditAnswers(bringBack = true))

        // The creator from the server takes precedence over the local copy
        assertEquals(listOf("Two roots", id(1), "Propagation", "Note", id(902), null),
            listOf("text", "subjectId", "subjectType", "kind", "createdBy", "deletedAt").map { text(storedEntry(70).data[it]) })
        assertTrue(text(storedEntry(70).data["occurredAt"])!!.startsWith("2026-12-05"))
        assertTrue(storedEntry(70).json.contains(""""unknown":{"number":1.00}"""))
        assertEquals(if (measured) listOf("12" to null) else emptyList<Any>(),
            list("measurements").map { text(it["value"]) to text(it["deletedAt"]) })
    }

    @Test
    fun aNoteThatASyncDeletedComesBackWithWhatWasTyped() = bringsBack(measured = false)

    @Test
    fun aNoteThatASyncDeletedComesBackWithItsMeasurement() = bringsBack(measured = true)

    @Test
    fun aLowercaseMeasurementRegeneratesItsHistory() = restoreMeasurement("measured")

    @Test
    fun aPaddedMeasurementRegeneratesItsHistory() = restoreMeasurement(" measured ")

    private fun restoreMeasurement(event: String) = runBlocking {
        batch()
        entry(70, ""","event":"$event"""", kind = "Change")
        val opened = session().openedEntry(id(1), id(70))!!
        assertTrue(opened.entry.canCorrect && opened.entry.isMeasured)
        store.deletedElsewhere(mapOf("timeline" to id(70)), by = person, at = Instant.parse("2026-12-22T12:01:00Z"))
        session().correctEntry(id(1), id(70), MeasureDraft(typed = mapOf("Height" to "14")),
            opened = opened, answers = EditAnswers(bringBack = true)) { null to it.day!! }
        val saved = storedEntry(70).data
        assertTrue(text(saved["text"])!!.contains("14"))
        assertTrue(saved["lines"].toString().contains("14"))
        assertEquals("14", text(list("measurements").single()["value"]))
    }

    @Test
    fun aMeasurementRecognisedByTheEditorCannotClearTheFirstRoot() = runBlocking {
        batch(""","firstRootOn":"2026-12-05"""")
        entry(70, ""","event":"measured","lines":[{"key":"FirstRootOnDay","args":[{"number":3}]}]""", kind = "Change")
        assertTrue(session().entry(id(1), id(70))!!.canCorrect)
        assertTrue(session().undoneByDelete(id(1), id(70)).isEmpty())
        session().deleteEntry(id(1), id(70))
        assertEquals("2026-12-05", text(stored().data["firstRootOn"]))
    }

    @Test
    fun deletingAndBringingBackANoteLeavesTheBatchDatesAlone() = runBlocking {
        batch(""","firstRootOn":"2026-12-05"""")
        entry(70, ""","lines":[{"key":"FirstRootOnDay","args":[{"number":3}]}]""")
        val opened = session().openedEntry(id(1), id(70))!!
        assertTrue(opened.entry.canCorrect)
        assertTrue(session().undoneByDelete(id(1), id(70)).isEmpty())
        session().deleteEntry(id(1), id(70))
        assertEquals("2026-12-05", text(stored().data["firstRootOn"]))

        store.deletedElsewhere(mapOf("timeline" to id(70)), by = id(902), at = Instant.parse("2026-12-22T12:01:00Z"))
        assertNull(storedEntry(70).data["lines"])
        suspend fun save(answers: EditAnswers) = session().correctEntry(
            id(1), id(70), opened = opened, answers = answers,
        ) { it.text to LocalDate(2026, 12, 7) }
        val asked = runCatching { save(EditAnswers()) }.exceptionOrNull()
        assertEquals(EditQuestion.Deleted, (asked as AskFirst).question)

        batch(""","firstRootOn":"2026-12-06","firstLeafOn":"2026-12-09"""")
        val newer = stored().json
        save(EditAnswers(bringBack = true))
        assertEquals(LocalDate(2026, 12, 7), session().entry(id(1), id(70))!!.day)
        assertEquals(newer, stored().json)
    }

    @Test
    fun deletingTheEntryThatSawTheFirstRootTakesItsDateOffAndSaysSoFirst() = runBlocking {
        batch(""","firstRootOn":"2026-12-22"""")
        // Linked to a plant, so it is more than a quiet line and can be deleted, though not corrected
        entry(
            70, ""","lines":[{"key":"FirstRootOnDay","args":[{"number":20}]}],"relatedId":"${id(20)}","relatedType":"Plant"""",
            kind = "Change", on = "2026-12-22",
        )
        val opened = session().entry(id(1), id(70))!!
        assertTrue(opened.canChange && !opened.canCorrect)

        assertEquals(listOf(PropagationMilestone.FirstRoot), session().undoneByDelete(id(1), id(70)))
        assertEquals("2026-12-22", text(stored().data["firstRootOn"]))

        session().deleteEntry(id(1), id(70))
        assertEquals(JsonNull, stored().data["firstRootOn"])
        assertEquals("Started", text(stored().data["stage"]))
        assertNotNull(text(storedEntry(70).data["deletedAt"]))
        assertEquals(1, saves)

        // A retry after a stop finds it deleted and leaves the batch alone
        session().deleteEntry(id(1), id(70))
        assertEquals(1, saves)
    }

    @Test
    fun aHelperChangesOnlyTheirOwnNoteAndAViewerNothing() = runBlocking {
        val helper = helper()
        batch(active = helper)
        entry(70, ""","createdBy":"$person"""", active = helper)
        entry(71, ""","createdBy":"${id(902)}"""", active = helper)

        assertTrue(session(helper).entry(id(1), id(70))!!.canCorrect)
        assertFalse(session(helper).entry(id(1), id(71))!!.canChange)
        fails { session(helper).correctEntry(id(1), id(71)) { "Mine now" to today } }
        fails { session(helper).deleteEntry(id(1), id(71)) }
        session(helper).correctEntry(id(1), id(70)) { "Mine" to it.day!! }
        session(helper).deleteEntry(id(1), id(70))
        assertEquals("Mine", text(storedEntry(70, helper).data["text"]))
        assertNotNull(text(storedEntry(70, helper).data["deletedAt"]))
        assertNull(text(storedEntry(71, helper).data["deletedAt"]))

        val viewer = viewer()
        batch(active = viewer)
        entry(72, ""","createdBy":"$person"""", active = viewer)
        fails { session(viewer).correctEntry(id(1), id(72)) { "No" to today } }
        fails { session(viewer).deleteEntry(id(1), id(72)) }
        assertEquals("Words", text(storedEntry(72, viewer).data["text"]))
    }
}
