package app.stikling.core.propagations

import app.stikling.core.edits.AskFirst
import app.stikling.core.edits.EditAnswers
import app.stikling.core.edits.EditChoice
import app.stikling.core.edits.EditQuestion
import app.stikling.core.photos.StoredPhoto
import app.stikling.core.plantform.*
import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.RecordOwner
import app.stikling.core.storage.RecordSpace
import app.stikling.core.sync.CollectionRole
import app.stikling.core.sync.RecordKinds
import app.stikling.core.sync.hasValue
import app.stikling.core.today.WriteContext
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.*
import kotlin.test.*
import kotlin.time.Instant

class BatchFormSaveTest {
    private val space = RecordSpace(RecordOwner.Collection, "synthetic")
    private val now = Instant.parse("2026-01-06T10:00:00Z")
    private val today = LocalDate(2026, 1, 6)
    private val units = PlantFormUnits()
    private var next = 900
    private val ctx = WriteContext(space, now, TimeZone.UTC, null) { id(next++) }
    private fun id(n: Int) = "abcdef00-1234-4567-89ab-" + n.toString().padStart(12, '0')

    private fun row(kind: String, n: Int, json: String) = RawRecord.read(space, kind,
        """{"id":"${id(n)}","createdAt":"2026-01-01T00:00:00+00:00","updatedAt":"2026-01-01T00:00:00+00:00","deletedAt":null,$json}""")

    private val kinds = listOf("plants", "propagations", "places", "pots", "soilMixes", "soilBatches", "batchMixings", "feeds", "sellers",
        "ownFields", "growLights", "wishes", "seedLots", "crosses", "photos")
    private fun records(vararg rows: RawRecord, inches: Boolean = false) = PlantFormRecords(space, TimeZone.UTC,
        kinds.associateWith { kind -> rows.filter { it.key.kind == kind } },
        if (inches) RawRecord.read(space, "settings", """{"id":"${id(999)}","lengths":"Inches"}""") else null)
    private fun after(before: PlantFormRecords, saved: List<RawRecord>) =
        records(*(before.all.values.flatten().filter { old -> saved.none { it.key == old.key } } + saved).toTypedArray())

    private fun data(from: PlantFormRecords, request: BatchFormRequest) = assertNotNull(from.batch(request, now, "en"))
    private fun new(from: PlantFormRecords, request: BatchFormRequest = BatchFormRequest()) = from.newBatch(id(500), data(from, request), request, now)
    private fun edit(from: PlantFormRecords, n: Int = 1) = from.editBatch(data(from, BatchFormRequest(id(n))))
    private fun plan(draft: BatchFormDraft, from: PlantFormRecords, photos: List<StoredPhoto> = emptyList(), answers: EditAnswers = EditAnswers(), offeredWishId: String? = null) =
        BatchFormSave.plan(draft, from, photos, CollectionRole.Editor, ctx, { "" }, offeredWishId, answers)
    private fun asked(draft: BatchFormDraft, from: PlantFormRecords, answers: EditAnswers = EditAnswers()) =
        assertFailsWith<AskFirst> { plan(draft, from, answers = answers) }.question
    private fun conflicts(draft: BatchFormDraft, from: PlantFormRecords) = assertIs<EditQuestion.Newer>(asked(draft, from)).conflicts
    private fun saved(draft: BatchFormDraft, from: PlantFormRecords, photos: List<StoredPhoto> = emptyList(), offeredWishId: String? = null) =
        assertIs<PlantFormOutcome.Save>(plan(draft, from, photos, offeredWishId = offeredWishId)).records
    private fun problems(draft: BatchFormDraft, from: PlantFormRecords) = assertIs<PlantFormOutcome.Refused>(plan(draft, from)).errors
    private fun List<RawRecord>.of(kind: String) = filter { it.key.kind == kind }
    private val List<RawRecord>.batch get() = of("propagations").single().data

    private val cutting = """"nickname":"Cuttings","type":"Cutting","medium":"Water","startedOn":"2026-01-02","initialCount":3,"stage":"Started""""

    @Test
    fun aTraitTakenOffHereStaysOffWhenItIsSpelledDifferentlyByNow() {
        val opened = records(row("propagations", 1, "$cutting,\"traits\":[\" Dark  leaves \",\"Silver\"]"))
        val now = records(row("propagations", 1, "$cutting,\"traits\":[\"Dark leaves\",\"Silver\"],\"notes\":\"Theirs\""))
        val draft = edit(opened).edit { it.toggle("traits", "dark leaves") }
        assertEquals(listOf("Silver"), saved(draft, now).batch.batchList("traits"))
    }

    @Test
    fun aPlantDeletedWhileTheBatchWasOpenDoesNotSetAMinimumCount() {
        val batch = row("propagations", 1, "$cutting,\"pottedUpCount\":1")
        val child = row("plants", 2, """"genus":"Podus","fromPropagationId":"${id(1)}"""")
        val opened = edit(records(batch, child)).edit { it.number("pottedUpCount", "0", units) }
        val deleted = RawRecord.read(space, "plants", JsonObject(child.data +
            ("DeletedAt" to JsonPrimitive("2026-01-05T00:00:00Z"))).toString())

        assertIs<PlantFormOutcome.Refused>(plan(opened, records(batch, child)))
        assertEquals(0, saved(opened, records(batch, deleted)).batch.batchCount("pottedUpCount"))
    }

    @Test
    fun aSellerAContainerAndARoomTypedAsNewAreSavedWithThePropagation() {
        val from = records()
        val draft = new(from).edit { it.write("nickname", " Cuttings ").typeRoom("Kitchen").copy(seller = "Market") }.copy(container = "Jam jar")
        val all = saved(draft, from)
        assertEquals(id(500), all.of("propagations").single().key.id)
        assertEquals("Cuttings", all.batch.batchText("nickname"))
        assertEquals(all.of("places").single().key.id, all.batch.batchId("placeId"))
        assertEquals(all.of("sellers").single().key.id, all.batch.batchId("sellerId"))
        assertEquals("Market", all.batch.batchText("source"))
        assertEquals(all.of("pots").single().key.id, all.batch.batchId("containerPotId"))
        assertEquals("Jam jar", all.batch.batchText("container"))
        assertEquals("Created", all.of("timeline").single().data.batchText("kind"))
    }

    @Test
    fun aPropagationFromAPlantTakesItsNameNumberAndPlace() {
        val from = records(row("plants", 2, """"genus":"Podus","species":"prima","collectionNumber":"42","placeId":"${id(3)}""""),
            row("places", 3, """"name":"Kitchen""""))
        val request = BatchFormRequest(parentId = id(2))
        val draft = new(from, request)
        assertTrue(draft.nameCollapsed(data(from, request)))
        assertFalse(draft.changed)
        assertEquals("42a", draft.form.text("collectionNumber"))
        val all = saved(draft, from)
        assertEquals(id(3), all.batch.batchId("placeId"))
        assertEquals("prima", all.batch.batchText("species"))
        assertEquals(setOf(id(2), id(500)), all.of("timeline").map { it.data.batchId("subjectId") }.toSet())
    }

    @Test
    fun anotherParentReplacesOnlyTheNumberThatWasSuggested() {
        val from = records(row("plants", 2, """"genus":"Podus","collectionNumber":"42""""), row("plants", 3, """"genus":"Podus","collectionNumber":"7""""))
        val request = BatchFormRequest(parentId = id(2))
        val opened = data(from, request)
        val draft = new(from, request)
        assertEquals("7a", draft.pickParent(id(3), opened, from.places).form.text("collectionNumber"))
        val typed = draft.edit { it.write("collectionNumber", "99") }
        assertEquals("99", typed.pickParent(id(3), opened, from.places).form.text("collectionNumber"))
    }

    @Test
    fun aParentThatLivesElsewhereIsSavedWithThePropagation() {
        val from = records()
        assertNull(OtherParent.of(id(600), "", "prima", "", " ", "Friend"))
        val parent = assertNotNull(OtherParent.of(id(600), "Podus", "prima", "", "", "Friend"))
        val draft = new(from).addParent(parent, data(from, BatchFormRequest()), from.places)
        val all = saved(draft, from)
        val plant = all.of("plants").single()
        assertEquals(id(600), plant.key.id)
        assertEquals("Friend", plant.data.batchText("livesWith"))
        assertEquals(JsonPrimitive(true), plant.data["livesElsewhere"])
        assertEquals(id(600), all.batch.batchId("parentPlantId"))
        assertEquals("Podus", all.batch.batchText("genus"))
        // Not saved when another parent was picked after all
        val without = draft.pickParent(null, data(from, BatchFormRequest()), from.places)
        assertTrue(saved(without, from).of("plants").isEmpty())
    }

    @Test
    fun addingATraitKeepsTheOtherPhonesListUnderItsStoredSpelling() {
        val opened = records(row("propagations", 1, "$cutting,\"Traits\":[\"Fast\"]"))
        val draft = edit(opened).edit { it.toggle("traits", "Variegated") }
        val otherPhone = row("propagations", 1, "$cutting,\"Traits\":[\"Fast\",\"Tall\"],\"futureSize\":7")
        val result = saved(draft, records(otherPhone)).batch
        assertEquals(listOf("Fast", "Tall", "Variegated"), result.batchList("traits"))
        assertEquals(listOf("Fast", "Tall", "Variegated").map(::JsonPrimitive), result.getValue("Traits").jsonArray.toList())
        assertEquals(JsonPrimitive(7), result["futureSize"])
    }

    @Test
    fun anEditChangesOnlyWhatThePersonChanged() {
        val opened = records(row("propagations", 1, "$cutting,\"traits\":[\"Fast\"],\"future\":{\"a\":1}"))
        val draft = edit(opened).edit { it.write("notes", "Mine").toggle("traits", "Variegated") }
        val elsewhere = row("propagations", 1, "$cutting,\"traits\":[\"Fast\",\"Tall\"],\"sitterNote\":\"Theirs\",\"future\":{\"a\":2}")
        val all = saved(draft, records(elsewhere))
        assertEquals(elsewhere.data.filterKeys { it !in setOf("notes", "traits", "updatedAt") },
            all.batch.filterKeys { it in elsewhere.data && it !in setOf("notes", "traits", "updatedAt") })
        assertEquals("Mine", all.batch.batchText("notes"))
        assertEquals(listOf("Fast", "Tall", "Variegated"), all.batch.batchList("traits"))
        // Notes and traits are not told in the history, but a new medium is
        assertTrue(all.of("timeline").isEmpty())
        val moved = saved(draft.edit { it.pick("medium", "Perlite") }, records(elsewhere))
        assertEquals("Change", moved.of("timeline").single().data.batchText("kind"))
    }

    @Test
    fun aPropagationDeletedElsewhereComesBackWithTheChangesOnceThatIsAnswered() {
        val draft = edit(records(row("propagations", 1, cutting))).edit { it.write("notes", "Mine") }
        val deleted = RawRecord.read(space, "propagations", """{"id":"${id(1)}","deletedAt":"2026-01-05T00:00:00+00:00","updatedAt":"2026-01-05T00:00:00+00:00"}""")
        assertEquals(EditQuestion.Deleted, asked(draft, records(deleted)))
        assertEquals(EditQuestion.Deleted, asked(draft, records()))
        val all = assertIs<PlantFormOutcome.Save>(plan(draft, records(deleted), answers = EditAnswers(bringBack = true))).records
        assertFalse(all.batch.hasValue("deletedAt"))
        assertTrue(all.batch.batchText("updatedAt")!! > "2026-01-05T00:00:00")
        assertEquals("Cuttings", all.batch.batchText("nickname"))
        assertEquals("Mine", all.batch.batchText("notes"))
    }

    @Test
    fun aFieldChangedInBothIsAskedAbout() {
        val draft = edit(records(row("propagations", 1, cutting))).edit { it.write("notes", "Mine").write("nickname", "Fred") }
        val from = records(row("propagations", 1, "$cutting,\"notes\":\"Theirs\",\"sitterNote\":\"Theirs\""))
        val conflict = conflicts(draft, from).single()
        assertEquals(listOf("notes"), conflict.unit.fields)

        fun after(choice: EditChoice) =
            assertIs<PlantFormOutcome.Save>(plan(draft, from, answers = EditAnswers().pick(conflict, choice))).records.batch
        for ((choice, notes) in listOf(EditChoice.Mine to "Mine", EditChoice.Newer to "Theirs")) {
            assertEquals(notes, after(choice).batchText("notes"))
            assertEquals("Fred", after(choice).batchText("nickname"))
            assertEquals("Theirs", after(choice).batchText("sitterNote"))
        }
    }

    @Test
    fun aNameIsNeverMixedFromTwoDevices() {
        val opened = records(row("propagations", 1, "$cutting,\"genus\":\"Podus\",\"species\":\"prima\""))
        val draft = edit(opened).edit { it.write("species", "secunda") }
        val from = records(row("propagations", 1, "$cutting,\"genus\":\"Altera\",\"species\":\"prima\""))
        val conflict = conflicts(draft, from).single()
        assertEquals("genus", conflict.unit.fields.first())
        val all = assertIs<PlantFormOutcome.Save>(plan(draft, from, answers = EditAnswers().pick(conflict, EditChoice.Mine))).records
        assertEquals("Podus" to "secunda", all.batch.batchText("genus") to all.batch.batchText("species"))
    }

    @Test
    fun aContainerAndASellerAreAskedAboutByName() {
        val draft = edit(records(row("propagations", 1, cutting))).edit { it.copy(seller = "Market") }.copy(container = "Jam jar")
        val from = records(row("propagations", 1, "$cutting,\"container\":\"Clear box\",\"source\":\"Seed shop\""))
        val asked = conflicts(draft, from)
        assertEquals(setOf("container", "parentPlantId"), asked.map { it.unit.fields.first() }.toSet())
        val answers = asked.fold(EditAnswers()) { all, one -> all.pick(one, if (one.unit.fields.first() == "container") EditChoice.Mine else EditChoice.Newer) }
        val all = assertIs<PlantFormOutcome.Save>(plan(draft, from, answers = answers)).records
        assertEquals("Jam jar", all.batch.batchText("container"))
        assertEquals(all.of("pots").single().key.id, all.batch.batchId("containerPotId"))
        assertEquals("Seed shop", all.batch.batchText("source"))
    }

    @Test
    fun aNewerCountThatDoesNotFitIsAskedAbout() {
        val draft = edit(records(row("propagations", 1, cutting))).edit { it.number("initialCount", "1", units) }
        val from = records(row("propagations", 1, "$cutting,\"failedCount\":2"))
        val question = assertIs<EditQuestion.Newer>(asked(draft, from))
        assertEquals(listOf("failedCount"), question.conflicts.map { it.unit.fields.single() })
        assertEquals(listOf<Any>(BatchFormProblem.CountBelowUsed), question.reasons.map { (it as PlantFormError).problem })
    }

    @Test
    fun savingTheSameNewFormTwiceMakesOnePropagation() {
        val from = records()
        val draft = new(from).edit { it.write("nickname", "Cuttings") }
        val stored = after(from, saved(draft, from))
        assertTrue(stored.isBatchStored(id(500)))
        assertEquals(PlantFormOutcome.SavedBefore, plan(draft, stored))
        val more = saved(draft.edit { it.write("notes", "Later") }, stored)
        assertEquals("Later", more.batch.batchText("notes"))
        assertEquals(id(500), more.of("propagations").single().key.id)
    }

    @Test
    fun theWishItIsForIsGotUnlessThePersonSaysNo() {
        val wish = row("wishes", 5, """"name":"Podus","genus":"Podus"""")
        val from = records(wish)
        val draft = new(from).edit { it.write("genus", "Podus") }
        val offered = draft.wish(data(from, BatchFormRequest())) { genus, species -> genus to species }?.key?.id
        assertEquals(wish.key.id, offered)
        val got = saved(draft, from, offeredWishId = offered).of("wishes").single().data
        assertEquals(id(500), got.batchId("propagationId"))
        assertEquals("2026-01-06", got.batchText("gotOn"))
        assertTrue(saved(draft.copy(markWishGot = false), from, offeredWishId = offered).of("wishes").isEmpty())
    }

    @Test
    fun aDifferentWishIsNeverSelectedDuringTheWrite() {
        fun wish(n: Int) = row("wishes", n, """"name":"Podus","genus":"Podus"""")
        fun photo(n: Int, subject: Int) = row("photos", n,
            """"subjectId":"${id(subject)}","subjectType":"Wish","takenAt":"2026-01-01T01:00:00Z"""")
        val first = wish(5)
        val another = wish(6)
        val initial = records(first, photo(7, 5))
        val draft = new(initial).edit { it.write("genus", "Podus") }
        assertNull(draft.wishId) // an ordinary new cutting
        fun offered(from: PlantFormRecords) = draft.wish(data(from, BatchFormRequest())) { g, s -> g to s }?.key?.id
        val shown = offered(initial)
        assertEquals(first.key.id, shown)
        for (field in listOf("deletedAt", "gotOn")) {
            val value = if (field == "deletedAt") "2026-01-05T00:00:00Z" else "2026-01-05"
            val unavailable = RawRecord.read(space, "wishes", JsonObject(first.data + (field to JsonPrimitive(value))).toString())
            val latest = records(unavailable, another, photo(7, 5), photo(8, 6))
            val writes = saved(draft, latest, offeredWishId = shown)
            assertEquals(id(500), writes.batch.batchId("id"))
            assertTrue(writes.of("wishes").isEmpty())
            assertTrue(writes.of("photos").isEmpty())
        }
        val noneShown = offered(records())
        assertNull(noneShown)
        val later = records(another, photo(8, 6))
        val writes = saved(draft, later, offeredWishId = noneShown)
        assertEquals(id(500), writes.batch.batchId("id"))
        assertTrue(writes.of("wishes").isEmpty())
        assertTrue(writes.of("photos").isEmpty())
    }

    @Test
    fun aNumberThatCantBeReadStopsTheSaveOnlyWhereItIsAskedFor() {
        val from = records()
        val draft = new(from).edit { it.write("nickname", "Cuttings").number("waterChangeDays", "abc", units) }
        assertEquals(listOf(PlantFormError(PlantFormProblem.NotANumber, "waterChangeDays")), problems(draft, from))
        assertEquals("Soil", saved(draft.edit { it.pick("medium", "Soil") }, from).batch.batchText("medium"))
        val blank = new(from).edit { it.write("nickname", "Cuttings").number("initialCount", "", units) }
        assertEquals(listOf(PlantFormError(PlantFormProblem.NotANumber, "initialCount")), problems(blank, from))
    }

    @Test
    fun theFormSaysWhichFieldIsWrong() {
        val from = records(row("propagations", 1, "$cutting,\"pottedUpCount\":2"), row("plants", 2, """"genus":"Podus","fromPropagationId":"${id(1)}""""))
        assertEquals(listOf(PlantFormError(BatchFormProblem.NameNeeded, "genus")), problems(new(from), from))
        val few = edit(from).edit { it.number("initialCount", "1", units) }
        assertEquals(listOf(PlantFormError(BatchFormProblem.CountBelowUsed, "initialCount", 2)), problems(few, from))
        val none = edit(from).edit { it.number("pottedUpCount", "0", units) }
        assertEquals(listOf(PlantFormError(BatchFormProblem.PottedUpBelowPlants, "pottedUpCount", 1)), problems(none, from))
        val failed = edit(from).edit { it.number("failedCount", "-1", units) }
        assertEquals(listOf(PlantFormError(BatchFormProblem.CountsNegative, "failedCount")), problems(failed, from))
        val given = edit(from).edit { it.number("givenAwayCount", "-1", units) }
        assertEquals(listOf(PlantFormError(BatchFormProblem.CountsNegative, "givenAwayCount")), problems(given, from))
    }

    @Test
    fun dryingIsTypedInHoursOrDays() {
        val from = records()
        val named = new(from).edit { it.write("nickname", "Cuttings") }
        val draft = named.dry(first = true, amount = "2", inDays = true)
        assertEquals(48, saved(draft, from).batch.batchCount("driedForHours"))
        assertNull(saved(draft.dry(first = false), from).batch.batchCount("driedForHours"))
        assertEquals(listOf(PlantFormError(BatchFormProblem.DryTime, "driedForHours")), problems(draft.dry(amount = "x"), from))
        val stored = edit(records(row("propagations", 1, "$cutting,\"driedForHours\":48")))
        assertEquals(Triple(true, "2", true), Triple(stored.dryFirst, stored.dryAmount, stored.dryInDays))
        assertFalse(stored.changed)
    }

    @Test
    fun aCormIsMeasuredInThePersonsUnit() {
        val from = records(inches = true)
        val draft = new(from).edit { it.write("nickname", "Corms").pick("type", "Corm").number("cormSizeMm", "0,5", from.settings.units) }
        assertEquals("12.7", saved(draft, from).batch["cormSizeMm"].toString())
    }

    @Test
    fun likeLastTimeFillsInHowItWasStarted() {
        val from = records(row("propagations", 1, "$cutting,\"genus\":\"Podus\",\"container\":\"Jam jar\",\"driedForHours\":24"))
        val opened = data(from, BatchFormRequest())
        val draft = new(from).edit { it.write("genus", "podus") }
        val last = assertNotNull(draft.lastTime(opened))
        val same = draft.useLastTime(last, opened)
        assertEquals("Jam jar", same.container)
        assertEquals(24, same.driedForHours)
        assertTrue(same.dryInDays)
        assertNull(same.lastTime(opened))
    }

    @Test
    fun emptyingAContainerFromLastTimeClearsBothContainerFields() {
        val from = records(
            row("propagations", 1, "$cutting,\"genus\":\"Podus\",\"container\":\"Jam jar\",\"containerPotId\":\"${id(7)}\""),
            row("pots", 7, "\"name\":\"Jam jar\",\"forPropagation\":true"))
        val opened = data(from, BatchFormRequest())
        val draft = new(from).edit { it.write("genus", "podus") }
        val used = draft.useLastTime(assertNotNull(draft.lastTime(opened)), opened)

        val kept = saved(used, from).batch
        assertEquals(id(7), kept.batchId("containerPotId"))
        assertEquals("Jam jar", kept.batchText("container"))
        val cleared = saved(used.copy(container = ""), from).batch
        assertNull(cleared.batchId("containerPotId"))
        assertNull(cleared.batchText("container"))
    }

    @Test
    fun numericRootingAidsSurviveAnotherAidBeingTicked() {
        for (stored in listOf("[4]", "[\"Cinnamon\",99]")) {
            val from = records(row("propagations", 1, "$cutting,\"rootingAids\":$stored"))
            val draft = edit(from).edit { it.toggle("rootingAids", "HeatMat") }
            val aids = saved(draft, from).batch.getValue("rootingAids").jsonArray
            assertTrue(aids.contains(JsonPrimitive("HeatMat")), stored)
            if (stored == "[4]") assertTrue(aids.contains(JsonPrimitive("HumidityDome")), stored)
            else {
                assertTrue(aids.contains(JsonPrimitive("Cinnamon")), stored)
                assertTrue(aids.contains(JsonPrimitive(99)), stored)
            }
            val untouched = saved(edit(from).edit { it.write("notes", "Mine") }, from).batch
            assertEquals(Json.parseToJsonElement(stored), untouched["rootingAids"], stored)
        }
    }

    @Test
    fun arrivalProblemsThisVersionDoesNotKnowSurviveAChange() {
        val from = records(row("propagations", 1, "$cutting,\"arrivalProblems\":[\"Pests\",\"Frostbite\"]"))
        fun after(name: String) = saved(edit(from).edit { it.toggle("arrivalProblems", name) }, from).batch.getValue("arrivalProblems").jsonArray.toSet()
        assertEquals(setOf("Pests", "Frostbite", "Damaged").map(::JsonPrimitive).toSet<JsonElement>(), after("Damaged"))
        assertEquals(setOf<JsonElement>(JsonPrimitive("Frostbite")), after("Pests"))
    }

    @Test
    fun aFirstRootOrLeafOnAWrongDayIsSaidAtItsOwnBox() {
        val from = records(row("propagations", 1, cutting))
        fun wrong(vararg days: Pair<String, String>) = problems(edit(from).edit { form ->
            days.fold(form) { now, (key, day) -> now.pick(key, day) }
        }, from)
        fun before(key: String) = PlantFormError(BatchFormProblem.SignBeforeStart, key)
        fun future(key: String) = PlantFormError(BatchFormProblem.SignFuture, key)
        assertEquals(listOf(before("firstLeafOn")), wrong("firstLeafOn" to "2026-01-01"))
        assertEquals(listOf(before("firstRootOn")), wrong("firstRootOn" to "2026-01-01"))
        assertEquals(listOf(before("firstRootOn"), before("firstLeafOn")), wrong("firstRootOn" to "2026-01-01", "firstLeafOn" to "2026-01-01"))
        assertEquals(listOf(future("firstLeafOn")), wrong("firstRootOn" to "2026-01-03", "firstLeafOn" to "2099-01-01"))
        assertEquals(listOf(before("firstLeafOn"), future("firstRootOn")), wrong("firstRootOn" to "2099-01-01", "firstLeafOn" to "2026-01-01"))
    }

    @Test
    fun photosFollowThePropagationAndMoveTheDayItWasStarted() {
        val from = records()
        val photo = StoredPhoto(id(700), 800, 600, null, null, Instant.parse("2026-01-03T12:00:00Z"))
        val draft = new(from).edit { it.write("nickname", "Cuttings") }.followPhotos(LocalDate(2026, 1, 3), today)
        val all = saved(draft, from, listOf(photo))
        assertEquals("2026-01-03", all.batch.batchText("startedOn"))
        assertEquals(id(700), all.batch.batchId("coverPhotoId"))
        val stored = all.of("photos").single().data
        assertEquals(id(500), stored.batchId("subjectId"))
        assertEquals("Propagation", stored.batchText("subjectType"))
        assertEquals("2026-01-06", draft.keepToday(today).followPhotos(LocalDate(2026, 1, 3), today).form.text("startedOn"))
    }

    @Test
    fun aRecordThatCantBeReadIsLeftOutAndDoesNotStopTheForm() {
        val from = records(row("plants", 2, """"genus":"Podus""""), row("propagations", 3, cutting.replace("\"initialCount\":3", "\"initialCount\":\"many\"")))
        val opened = data(from, BatchFormRequest())
        assertTrue(opened.propagations.isEmpty())
        assertEquals("Cuttings", saved(new(from).edit { it.write("nickname", "Cuttings") }, from).batch.batchText("nickname"))
    }

    /** The propagation the new form [draft] makes, with [changes] made to it somewhere else afterwards. */
    private fun madeAndChanged(draft: BatchFormDraft, vararg changes: Pair<String, String?>): PlantFormRecords {
        val before = records()
        val made = saved(draft, before)
        val row = made.of("propagations").single()
        val changed = RawRecord.read(space, "propagations", JsonObject(row.data + changes.associate { it.first to JsonPrimitive(it.second) } +
            ("updatedAt" to JsonPrimitive("2026-01-06T12:00:00Z"))).toString())
        return after(after(before, made), listOf(changed))
    }

    @Test
    fun aNewFormSavedAgainAsksAboutWhatWasChangedElsewhereAfterTheFirstSave() {
        val draft = new(records()).edit { it.write("nickname", "Cuttings") }

        val now = madeAndChanged(draft, "nickname" to "Newer", "notes" to "Newer")
        val conflict = conflicts(draft, now).single()
        assertEquals("nickname", conflict.unit.name)

        for ((choice, name) in listOf(EditChoice.Mine to "Cuttings", EditChoice.Newer to "Newer")) {
            val answered = plan(draft, now, answers = EditAnswers().pick(conflict, choice))
            val stored = when (answered) {
                is PlantFormOutcome.Save -> after(now, answered.records)
                else -> now.also { assertEquals(PlantFormOutcome.SavedBefore, answered) }
            }.raw(RecordKinds.propagations).single().data
            assertEquals(name to "Newer", stored.batchText("nickname") to stored.batchText("notes"))
        }
    }

    @Test
    fun aRestoredNewFormAsksOnlyAboutWhatWasTypedAfterTheFirstSave() {
        val sent = new(records()).edit { it.write("nickname", "Cuttings").write("notes", "Sent") }
        val now = madeAndChanged(sent, "nickname" to "Newer", "notes" to "Newer")

        val typed = sent.edit { it.write("notes", "Typed later") }.continued(edit(now, 500), sent)

        val question = assertIs<EditQuestion.Newer>(asked(typed, now))
        assertEquals(listOf("notes"), question.conflicts.map { it.unit.name })
        val saved = assertIs<PlantFormOutcome.Save>(plan(typed, now, answers = EditAnswers().pick(question.conflicts.single(), EditChoice.Mine)))
        assertEquals("Newer" to "Typed later", saved.records.batch.batchText("nickname") to saved.records.batch.batchText("notes"))
    }
}
