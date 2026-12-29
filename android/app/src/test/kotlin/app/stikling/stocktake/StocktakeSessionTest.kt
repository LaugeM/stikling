package app.stikling.stocktake

import app.stikling.ActiveRecords
import app.stikling.account.Login
import app.stikling.core.edits.*
import app.stikling.core.model.PlantStatus
import app.stikling.core.model.StocktakeAnswer
import app.stikling.core.shelves.StocktakePageRules
import app.stikling.core.storage.*
import app.stikling.core.settings.DateStyle
import kotlinx.datetime.LocalDate
import app.stikling.core.sync.CollectionRole
import app.stikling.storage.contract.MemoryRecordStore
import kotlin.time.Clock
import kotlin.time.Instant
import kotlinx.coroutines.runBlocking
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class StocktakeSessionTest {
    private val space = MainSpaces.collection
    private val memory = MemoryRecordStore()
    private var current = true
    private var beforeCommit = {}
    private var beforeFind: (suspend (RecordKey) -> Unit)? = null
    private var failAfter = false
    private var commits = 0
    private var notices = 0
    private val store = object : RecordStore by memory {
        override suspend fun find(key: RecordKey): RawRecord? {
            beforeFind?.invoke(key)
            return memory.find(key)
        }
        override suspend fun saveRestore(records: List<RawRecord>, originals: Map<RecordKey, RawRecord?>,
            batch: RestoreBatch?, checkActive: () -> Unit) {
            memory.saveRestore(records, originals, batch) { beforeCommit(); checkActive() }
            commits++
            if (failAfter) error("The acknowledgement was lost.")
        }
    }
    private var now = Instant.parse("2026-02-20T12:00:00Z")
    private val clock = object : Clock { override fun now() = now }
    private fun session(owner: ActiveRecords = ActiveRecords()) = StocktakeSession(store, owner, clock, TimeZone.UTC,
        { current }, { notices++ })
    private fun id(n: Int) = "abcdef00-1234-4567-89ab-" + n.toString().padStart(12, '0')
    private fun plant(n: Int = 1, vararg fields: Pair<String, JsonElement>) =
        RawRecord.read(space, "plants", JsonObject(mapOf("id" to JsonPrimitive(id(n)),
            "nickname" to JsonPrimitive("Mint"), *fields)).toString())
    private suspend fun liveMarks() = memory.list(space, "stocktakeEntries").filter { it.data["deletedAt"].let { d -> d == null || d == JsonNull } }
    private suspend fun tap(answer: StocktakeAnswer): WalkAnswer {
        val page = session().load("en")
        val card = page.rooms.single().cards.single()
        return WalkAnswer(card, page.today, answer)
    }
    private suspend fun departure(): WalkDeparture {
        val card = session().load("en").rooms.single().cards.single()
        val opened = checkNotNull(WalkDeparture.open(card, true, id(100)))
        return opened.copy(form = opened.initial.to(PlantStatus.Sold).write("leftTo","A friend"))
    }

    @Test fun markingTwiceWithTheSameTapDoesNotClearTheFirstAnswer() = runBlocking {
        memory.saveLocal(listOf(plant()))
        val action = tap(StocktakeAnswer.Here)
        session().answer(action)
        session().answer(action)
        assertEquals(1, commits)
        assertEquals("Here", liveMarks().single().data.getValue("answer").jsonPrimitive.content)
        assertTrue(memory.list(space, "timeline").isEmpty())
    }

    @Test fun aRestoredClearDoesNotRecreateTheAnswerOrClearYesterday() = runBlocking {
        memory.saveLocal(listOf(plant()))
        session().answer(tap(StocktakeAnswer.LabelLost))
        now = Instant.parse("2026-02-21T12:00:00Z")
        session().answer(tap(StocktakeAnswer.Here))
        val action = tap(StocktakeAnswer.Here)
        failAfter = true
        assertTrue(runCatching { session().answer(action) }.isFailure)
        failAfter = false
        session().answer(Json.decodeFromString<WalkAnswer>(Json.encodeToString(action)))
        assertEquals("LabelLost", liveMarks().single().data.getValue("answer").jsonPrimitive.content)
        assertEquals(3, commits)
    }

    @Test fun aNewAnswerFromAnotherDeviceIsNotOverwrittenByAnOldTap() = runBlocking {
        memory.saveLocal(listOf(plant()))
        val old = tap(StocktakeAnswer.LabelLost)
        session().answer(tap(StocktakeAnswer.NotFound))
        assertTrue(runCatching { session().answer(old) }.exceptionOrNull() is WalkChanged)
        assertEquals(1, commits)
    }

    @Test fun aTapCannotWriteAfterMidnightOrAfterThePlantWasRemoved() = runBlocking {
        memory.saveLocal(listOf(plant()))
        val old = tap(StocktakeAnswer.Here)
        now = Instant.parse("2026-02-21T12:00:00Z")
        assertTrue(runCatching { session().answer(old) }.exceptionOrNull() is WalkChanged)
        val next = tap(StocktakeAnswer.Here)
        memory.saveLocal(listOf(plant(1, "deletedAt" to JsonPrimitive(now.toString()))))
        assertTrue(runCatching { session().answer(next) }.exceptionOrNull() is WalkGone)
        assertEquals(0, commits)
    }

    @Test fun aDepartureAndItsCompanionShareOneCommitAndOneRetryReceipt() = runBlocking {
        memory.saveLocal(listOf(plant(), plant(2, "pottedWithPlantId" to JsonPrimitive(id(1)))))
        val action = departure()
        failAfter = true
        assertTrue(runCatching { session().depart(action) }.isFailure)
        failAfter = false
        session().depart(Json.decodeFromString<WalkDeparture>(Json.encodeToString(action)))
        assertEquals(1, commits)
        assertEquals(2, memory.list(space,"timeline").size)
        assertNotNull(memory.find(RecordKey(space,"timeline",action.requestId)))
        assertTrue(memory.list(space,"plants").all { it.data["status"] == JsonPrimitive("Sold") })
    }

    @Test fun aChangedPotRejectsTheOldDepartureButNewUnrelatedWordsSurvive() = runBlocking {
        memory.saveLocal(listOf(plant()))
        val action = departure()
        memory.saveLocal(listOf(plant(1, "innerPotId" to JsonPrimitive(id(8)))))
        assertTrue(runCatching { session().depart(action) }.exceptionOrNull() is WalkChanged)
        assertEquals(0, commits)
        memory.saveLocal(listOf(plant(1, "futureField" to JsonPrimitive("Keep me"))))
        session().depart(action)
        assertEquals(JsonPrimitive("Keep me"), memory.find(RecordKey(space,"plants",id(1)))!!.data["futureField"])
    }

    @Test fun switchingTheCollectionJustBeforeCommitRollsBackAllRecords() = runBlocking {
        memory.saveLocal(listOf(plant()))
        val action = departure()
        beforeCommit = { current = false }
        assertTrue(runCatching { session().depart(action) }.isFailure)
        assertEquals(0, commits)
        assertTrue(memory.list(space,"timeline").isEmpty())
        assertNull(memory.find(RecordKey(space,"plants",id(1)))!!.data["status"])
    }

    @Test fun neitherAHelperNorAViewerCanReadOrSaveAnAnswer() = runBlocking {
        memory.saveLocal(listOf(plant()))
        val action = tap(StocktakeAnswer.Here)
        for (role in listOf(CollectionRole.Helper, CollectionRole.Viewer)) {
            val denied = session(ActiveRecords(login = Login(null), role = role))
            assertTrue(runCatching { denied.load("en") }.isFailure)
            assertTrue(runCatching { denied.answer(action) }.isFailure)
        }
        assertEquals(0, commits)
    }

    @Test fun conflictingIdAliasesNeverReachNavigationOrAnotherPlantsAnswer() = runBlocking {
        val a = id(1); val b = id(2)
        for (fields in listOf(""""id":"$a","ID":"$b"""", """"ID":"$b","id":"$a"""")) {
            val ambiguous = RawRecord.read(space, "plants", """{$fields,"nickname":"Mint A"}""")
            memory.saveLocal(listOf(ambiguous, plant(2, "nickname" to JsonPrimitive("Rose B"))))
            val loaded = runCatching { session().load("en") }
            if (loaded.isSuccess) {
                val shown = loaded.getOrThrow().rooms.single().cards.first { it.name == "Mint A" }
                val target = WalkAnswer(shown, loaded.getOrThrow().today, StocktakeAnswer.NotFound)
                assertTrue(runCatching { session().answer(target) }.isFailure)
            }
            assertTrue("An ambiguous plant must not be exposed as a link or written: " + liveMarks().map { it.data["plantId"] },
                loaded.isFailure && liveMarks().isEmpty())
        }
        memory.saveLocal(listOf(plant(1, "ID" to JsonPrimitive(a.uppercase()))))
        val page = session().load("en")
        val shown = page.rooms.single().cards.first { it.raw.key.id == a }
        assertEquals(a, shown.plant.id)
        session().answer(WalkAnswer(shown, page.today, StocktakeAnswer.NotFound))
        assertEquals(JsonPrimitive(a), liveMarks().single().data["plantId"])
    }

    @Test fun anUncertainDepartureNeverAcknowledgesAnEditedBuyerOrPrice() = runBlocking {
        memory.saveLocal(listOf(plant()))
        val d = departure()
        val first = d.copy(form = d.form.write("leftTo", "Buyer A").price("12.5", false)).submitted()
        failAfter = true
        assertTrue(runCatching { session().depart(first) }.isFailure)
        val reopened = Json.decodeFromString<WalkDeparture>(Json.encodeToString(first))
        failAfter = false
        for (form in listOf(reopened.form.write("leftTo","Buyer B"), reopened.form.price("20",false))) {
            val other = reopened.copy(form = form).submitted()
            assertTrue("Do not confirm another intent.", runCatching { session().depart(other) }.isFailure)
            assertEquals(JsonPrimitive("Buyer A"), memory.find(RecordKey(space,"plants",id(1)))!!.data["leftTo"])
            assertEquals("12.5", memory.find(RecordKey(space,"plants",id(1)))!!.data["soldPrice"]!!.jsonPrimitive.content)
        }
        session().depart(reopened)
        assertEquals(1, commits)
        assertEquals(1, memory.list(space, "timeline").size)
    }

    @Test fun changingEitherConcretePotThatWasGoingAlongRejectsTheOldDeparture() = runBlocking {
        for (outer in listOf(false,true)) {
            val original = plant(1, "innerPotId" to JsonPrimitive(id(10)), "outerPotId" to JsonPrimitive(id(20)))
            memory.saveLocal(listOf(original))
            val d = departure()
            val attempt = d.copy(form = d.form.pick("potsTaken", if (outer) "All" else "Inner")).submitted()
            memory.saveLocal(listOf(plant(1, "innerPotId" to JsonPrimitive(id(if (outer) 10 else 11)),
                "outerPotId" to JsonPrimitive(id(if (outer) 21 else 20)))))
            assertTrue("The newly assigned pot must not go along.", runCatching { session().depart(attempt) }.isFailure)
            assertEquals(0, commits)
            assertTrue(memory.list(space,"timeline").isEmpty())
        }
    }

    @Test fun theSamePotGuidAndAnUnrelatedOuterPotChangeDoNotBlockAnInnerPotSale() = runBlocking {
        memory.saveLocal(listOf(plant(1, "innerPotId" to JsonPrimitive(id(10)), "outerPotId" to JsonPrimitive(id(20)))))
        val d = departure()
        val attempt = d.copy(form = d.form.pick("potsTaken", "Inner")).submitted()
        memory.saveLocal(listOf(plant(1, "INNERPOTID" to JsonPrimitive(id(10).uppercase()), "outerPotId" to JsonPrimitive(id(21)))))
        session().depart(attempt)
        val kept = memory.find(RecordKey(space,"plants",id(1)))!!.data
        assertEquals(JsonPrimitive("Sold"), kept["status"])
        assertEquals(JsonPrimitive("Inner"), kept["potsTaken"])
        assertEquals(JsonPrimitive(id(21)), kept["outerPotId"])
    }
    @Test fun anOldClearCannotDeleteAnotherDevicesHiddenAnswerForTheSameDay() = runBlocking {
        memory.saveLocal(listOf(plant()))
        session().answer(tap(StocktakeAnswer.Here))
        val action = tap(StocktakeAnswer.Here)
        val hidden = RawRecord.read(space, "stocktakeEntries",
            """{"id":"${id(50)}","plantId":"${id(1)}","on":"2026-02-20","answer":"LabelLost","updatedAt":"2026-02-20T08:00:00Z"}""")
        memory.saveLocal(listOf(hidden))
        assertTrue(runCatching { session().answer(action) }.exceptionOrNull() is WalkChanged)
        assertEquals(2, liveMarks().size)
        assertEquals(1, commits)
    }
    @Test fun aDeletedPlantNeedsAnExplicitChoiceBeforeTheSameAtomicDepartureRuns() = runBlocking {
        memory.saveLocal(listOf(plant(1, "futureField" to JsonPrimitive("kept"))))
        val action = departure()
        val deleted = RawRecord.read(space, "plants",
            """{"id":"${id(1)}","deletedAt":"2026-02-20T13:00:00Z","updatedAt":"2026-02-20T13:00:00Z"}""")
        memory.saveLocal(listOf(deleted))
        assertEquals(EditQuestion.Deleted, (runCatching { session().depart(action) }.exceptionOrNull() as AskFirst).question)
        assertEquals(0, commits)
        assertEquals(deleted, memory.find(deleted.key))
        val answers = EditAnswers(bringBack = true)
        val attempt = action.submitted(answers)
        failAfter = true
        assertTrue(runCatching { session().depart(attempt, answers) }.isFailure)
        failAfter = false
        assertTrue(session().depart(attempt, answers))
        val back = memory.find(deleted.key)!!
        assertEquals(JsonNull, back.data.webField("deletedAt"))
        assertEquals(JsonPrimitive("kept"), back.data["futureField"])
        assertEquals(JsonPrimitive("Sold"), back.data["status"])
        assertEquals(1, commits)
    }

    @Test fun newerChoiceDoesNotAnnounceAGonePlantWhenItActuallyStayedInTheCollection() = runBlocking {
        memory.saveLocal(listOf(plant()))
        val action = departure()
        val concurrent = plant(1, "leftTo" to JsonPrimitive("B"))
        memory.saveLocal(listOf(concurrent))
        val ask = runCatching { session().depart(action) }.exceptionOrNull() as AskFirst
        val conflict = (ask.question as EditQuestion.Newer).conflicts.single()
        val keep = EditAnswers().pick(conflict, EditChoice.Newer)
        assertFalse(session().depart(action.submitted(keep), keep))
        assertEquals(0, commits)
        assertEquals(concurrent, memory.find(concurrent.key))
    }

    @Test fun anEditAfterPlanningButBeforeMaterialisingItsWritesCannotBeOverwritten() = runBlocking {
        val original = plant()
        memory.saveLocal(listOf(original))
        val action = departure()
        val concurrent = plant(1, "leftTo" to JsonPrimitive("New buyer"))
        beforeFind = { key ->
            if (key == original.key) {
                beforeFind = null
                memory.saveLocal(listOf(concurrent))
            }
        }
        assertTrue("A transaction based on a now stale source must be refused",
            runCatching { session().depart(action) }.isFailure)
        assertEquals(concurrent, memory.find(original.key))
        assertTrue(memory.list(space, "timeline").isEmpty())
        assertEquals(0, commits)
    }

    @Test fun restoredActionsAreBoundToTheirOwnCollectionEvenWithTheSamePlantId() = runBlocking {
        memory.saveLocal(listOf(plant()))
        val tap = tap(StocktakeAnswer.NotFound)
        val form = departure()
        val signedIn = ActiveRecords(login = Login(null), personId = id(7), collectionId = id(8), role = CollectionRole.Editor)
        val neighbour = RawRecord.read(signedIn.space, "plants", plant(1, "nickname" to JsonPrimitive("Other mint")).json)
        memory.saveLocal(listOf(neighbour))
        val other = session(signedIn)
        assertTrue(runCatching { other.answer(Json.decodeFromString<WalkAnswer>(Json.encodeToString(tap))) }.exceptionOrNull() is WalkChanged)
        assertTrue(runCatching { other.depart(Json.decodeFromString<WalkDeparture>(Json.encodeToString(form))) }.exceptionOrNull() is WalkChanged)
        assertEquals(0, commits)
        assertEquals(neighbour, memory.find(neighbour.key))
        assertTrue(memory.list(signedIn.space, "stocktakeEntries").isEmpty())
    }

    @Test fun restoredCoPlantedPlantCannotBeSoldByTheOldSheetButCanFollowAfterReopening() = runBlocking {
        val host = plant()
        // The soft-deleted companion still has its link, as it can in a local collection.
        val gone = plant(2, "pottedWithPlantId" to JsonPrimitive(id(1)),
            "deletedAt" to JsonPrimitive("2026-02-20T08:00:00Z"))
        memory.saveLocal(listOf(host, gone))
        val old = departure()
        val restored = plant(2, "pottedWithPlantId" to JsonPrimitive(id(1)), "deletedAt" to JsonNull)
        memory.saveLocal(listOf(restored))
        val queued = memory.pending(space, setOf("plants", "timeline"), 100, null)
        assertTrue("A restored companion was not part of the original sale.",
            runCatching { session().depart(old) }.exceptionOrNull() is WalkChanged)
        assertEquals(0, commits)
        assertEquals(host, memory.find(host.key))
        assertEquals(restored, memory.find(restored.key))
        assertTrue(memory.list(space, "timeline").isEmpty())
        assertEquals(queued, memory.pending(space, setOf("plants", "timeline"), 100, null))
        assertTrue(session().depart(departure()))
        assertEquals(1, commits)
        assertTrue(memory.list(space, "plants").all { it.data.webField("status") == JsonPrimitive("Sold") })
        assertEquals(2, memory.list(space, "timeline").size)
    }

    @Test fun resultDatesUseActivePersonsNewestSettingAndPhotosNeverHaveAMarkedDate() = runBlocking {
        val active = ActiveRecords(login = Login(null), personId = id(7), collectionId = id(8), role = CollectionRole.Editor)
        val day = LocalDate(2026, 2, 20)
        fun preference(owner: RecordSpace, number: Int, date: String, style: DateStyle) =
            RawRecord.read(owner, "settings",
                """{"id":"${id(number)}","updatedAt":"2026-02-20T$date:00Z","dates":"${style.name}"}""")
        fun inActive(row: RawRecord) = RawRecord.read(active.space, row.key.kind, row.json)
        fun mark(plant: Int, n: Int, answer: String) = RawRecord.read(active.space, "stocktakeEntries",
            """{"id":"${id(n)}","plantId":"${id(plant)}","on":"$day","answer":"$answer"}""")
        memory.saveLocal(listOf(preference(MainSpaces.person, 4, "11:00", DateStyle.MonthFirst)))
        memory.saveLocal(listOf(preference(active.person, 5, "08:00", DateStyle.DayFirst),
            preference(active.person, 6, "10:00", DateStyle.YearFirst)))
        memory.saveLocal(listOf(inActive(plant(1)), inActive(plant(2)), mark(1,10,"NotFound"), mark(2,11,"LabelLost")))
        val opened = session(active)
        assertEquals(DateStyle.YearFirst, opened.dateStyle())
        val result = opened.load("da").summary
        assertEquals(day, result.notFound.single().markedOn)
        assertEquals(day, result.labelLost.single().markedOn)
        assertTrue(result.noPhoto.size == 2 && result.noPhoto.all { it.markedOn == null })
        assertEquals("2026-02-20", stocktakeResultDate(result.notFound.single().markedOn!!, opened.dateStyle(), "da"))
        assertEquals("2026-02-20", stocktakeResultDate(result.labelLost.single().markedOn!!, opened.dateStyle(), "en"))
        assertEquals(DateStyle.MonthFirst, session().dateStyle())
        memory.saveLocal(listOf(preference(active.person, 9, "12:00", DateStyle.DayFirst)))
        assertEquals(DateStyle.DayFirst, opened.dateStyle())
        assertEquals(0, commits)
    }

    @Test fun allThreeDateStylesRespectBothWebLanguages() {
        val day = LocalDate(2026, 9, 19)
        assertEquals("19 Sep 2026", stocktakeResultDate(day, DateStyle.DayFirst, "en"))
        assertEquals("Sep 19, 2026", stocktakeResultDate(day, DateStyle.MonthFirst, "en"))
        assertEquals("2026-09-19", stocktakeResultDate(day, DateStyle.YearFirst, "en"))
        assertEquals("19. sep. 2026", stocktakeResultDate(day, DateStyle.DayFirst, "da"))
        assertEquals("sep. 19, 2026", stocktakeResultDate(day, DateStyle.MonthFirst, "da"))
        assertEquals("2026-09-19", stocktakeResultDate(day, DateStyle.YearFirst, "da"))
    }


    private fun place(n: Int, room: Int? = null) = RawRecord.read(space, "places", buildJsonObject {
        put("id", id(n)); put("name", "Same label")
        room?.let { put("roomId", id(it)) }
    }.toString())

    @Test fun restoredRoomTapsCannotSetOrClearAMarkAfterASpotChangesRooms() = runBlocking {
        memory.saveLocal(listOf(plant(1,"placeId" to JsonPrimitive(id(30))), place(10), place(20), place(30,10)))
        val oldSet = tap(StocktakeAnswer.NotFound)
        memory.saveLocal(listOf(place(30,20))) // Even the plant bytes and all three names are unchanged.
        assertTrue(runCatching { session().answer(Json.decodeFromString<WalkAnswer>(Json.encodeToString(oldSet))) }
            .exceptionOrNull() is WalkChanged)
        assertTrue(liveMarks().isEmpty())
        session().answer(tap(StocktakeAnswer.Here))
        val oldClear = tap(StocktakeAnswer.Here)
        memory.saveLocal(listOf(place(30,10)))
        assertTrue(runCatching { session().answer(oldClear) }.exceptionOrNull() is WalkChanged)
        assertEquals(JsonPrimitive("Here"), liveMarks().single().data.webField("answer"))
    }

    @Test fun anOldMissingResultCannotMarkAPlantGoneAfterAnotherDeviceFoundIt() = runBlocking {
        memory.saveLocal(listOf(plant()))
        session().answer(tap(StocktakeAnswer.NotFound))
        val old = departure()
        session().answer(tap(StocktakeAnswer.Here))
        assertTrue(runCatching { session().depart(Json.decodeFromString<WalkDeparture>(Json.encodeToString(old))) }
            .exceptionOrNull() is WalkChanged)
        assertEquals(plant(), memory.find(plant().key))
        assertTrue(memory.list(space,"timeline").isEmpty())
        assertEquals(JsonPrimitive("Here"), liveMarks().single().data.webField("answer"))
        val fresh = session().load("en").summary.noPhoto.single().card
        assertTrue(session().depart(checkNotNull(WalkDeparture.open(fresh, false))))
    }

    @Test fun aRestoredGoneSheetDoesNotFollowASpotMovedToAnotherRoom() = runBlocking {
        val placed = plant(1,"placeId" to JsonPrimitive(id(30)))
        memory.saveLocal(listOf(placed, place(10), place(20), place(30,10)))
        val old = departure()
        memory.saveLocal(listOf(place(30,20)))
        assertTrue(runCatching { session().depart(Json.decodeFromString<WalkDeparture>(Json.encodeToString(old))) }
            .exceptionOrNull() is WalkChanged)
        assertEquals(placed, memory.find(placed.key))
        assertTrue(memory.list(space,"timeline").isEmpty())
    }


    @Test fun aPhotoAddedAfterTheNoPhotoResultPreventsThatOldDeparture() = runBlocking {
        memory.saveLocal(listOf(plant()))
        val card = session().load("en").summary.noPhoto.single().card
        val old = checkNotNull(WalkDeparture.open(card, false))
        val image = RawRecord.read(space,"photos","""{"id":"${id(9)}","subjectType":"Plant","subjectId":"${id(1)}"}""")
        memory.saveLocal(listOf(image))
        assertTrue(runCatching { session().depart(old) }.exceptionOrNull() is WalkChanged)
        assertTrue(session().load("en").summary.noPhoto.isEmpty())
        assertEquals(plant(),memory.find(plant().key))
        assertEquals(image,memory.find(image.key))
        assertTrue(memory.list(space,"timeline").isEmpty())
    }

    @Test fun neitherHereNorSoldCommitsAfterSyncDeletesTheRoomOrSpotSeenOnTheWalk() = runBlocking {
        for ((assigned, deleted) in listOf(10 to 10, 11 to 11, 11 to 10)) {
            val plant = plant(1,"placeId" to JsonPrimitive(id(assigned)))
            val room = place(10)
            val spot = place(11,10)
            memory.saveLocal(listOf(plant,room,spot))
            val page = session().load("da")
            val shown = page.summary.noPhoto.single().card
            val tap = WalkAnswer(shown,page.today,StocktakeAnswer.Here)
            val form = checkNotNull(WalkDeparture.open(shown,false))
            val sale = form.copy(form = form.form.to(PlantStatus.Sold).write("leftTo","A friend"))
            val location = if (deleted == 10) room else spot
            val tombstone = RawRecord.read(space,"places",JsonObject(location.data + mapOf(
                "updatedAt" to JsonPrimitive("2026-02-20T12:00:00Z"),
                "deletedAt" to JsonPrimitive("2026-02-20T12:00:00Z"),"DeletedAt" to JsonNull)).toString())
            memory.saveLocal(listOf(tombstone))
            assertTrue(runCatching { session().answer(tap) }.exceptionOrNull() is WalkChanged)
            assertTrue(runCatching { session().depart(sale) }.exceptionOrNull() is WalkChanged)
            assertEquals(0,commits)
            assertTrue(memory.list(space,"stocktakeEntries").isEmpty())
            assertTrue(memory.list(space,"timeline").isEmpty())
            assertEquals(plant,memory.find(plant.key))
            assertEquals(tombstone,memory.find(tombstone.key))
        }
    }
}
