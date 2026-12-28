package app.stikling.core.plantform

import app.stikling.core.model.PlantStatus
import app.stikling.core.storage.*
import app.stikling.core.sync.CollectionRole
import app.stikling.core.sync.RecordKinds
import app.stikling.core.today.*
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.*
import kotlin.test.*
import kotlin.time.Instant

/** What an action from the plant's page does when the plant isn't as it was when the page was read. The writes have vectors. */
class PlantActionPlanTest {
    private val space = RecordSpace(RecordOwner.Collection, "sample")
    private val now = Instant.parse("2026-12-17T09:00:00Z")
    private val today = LocalDate(2026, 12, 17)
    private fun id(n: Int) = "00000000-0000-4000-8000-${n.toString().padStart(12, '0')}"
    private var made = 0

    private fun records(vararg plants: String, places: List<String> = emptyList()): PlantFormRecords {
        val kinds = with(RecordKinds) { listOf(this.plants, propagations, this.places, pots, soilMixes, soilBatches, batchMixings, feeds, sellers, ownFields, growLights) }
        return PlantFormRecords(space, TimeZone.UTC, kinds.associate { kind ->
            kind.name to when (kind) {
                RecordKinds.plants -> plants.map { RawRecord.read(space, "plants", it) }
                RecordKinds.places -> places.map { RawRecord.read(space, "places", it) }
                else -> emptyList()
            }
        }, null)
    }

    private fun plan(action: PlantAction, records: PlantFormRecords, role: CollectionRole = CollectionRole.Editor, danish: Boolean = false) =
        PlantActionPlan.plan(action, id(1), records, role, WriteContext(space, now, TimeZone.UTC, null) { id(900 + ++made) }, danish) { "a pot" }

    /** Plant 1 as it is stored after the action, and the lines that went in the history. */
    private fun after(action: PlantAction, records: PlantFormRecords, plant: Int = 1): JsonObject {
        val writes = assertIs<PlantActionOutcome.Save>(plan(action, records)).writes
        return writes.fold(records.raw(RecordKinds.plants).first { it.key.id == id(plant) }) { row, write ->
            when {
                write is RecordWrite.Edit && write.key == row.key -> row.edit(write.edits)
                write is RecordWrite.New && write.record.key == row.key -> write.record
                else -> row
            }
        }.data
    }

    /** Every record after the action, so the new plants and history can be read as well as the edited original. */
    private fun applied(action: PlantAction, records: PlantFormRecords): List<RawRecord> {
        val writes = assertIs<PlantActionOutcome.Save>(plan(action, records)).writes
        val state = records.raw(RecordKinds.plants).associateBy { it.key }.toMutableMap()
        for (write in writes) when (write) {
            is RecordWrite.New -> state[write.record.key] = write.record
            is RecordWrite.Edit -> state[write.key] = state.getValue(write.key).edit(write.edits)
        }
        return state.values.toList()
    }

    private fun JsonObject.historyLine(key: String) =
        getValue("lines").jsonArray.map { it.jsonObject }.single { it.text("key") == key }

    private fun argument(line: JsonObject, index: Int, kind: String) =
        line.getValue("args").jsonArray[index].jsonObject.getValue(kind)

    @Test
    fun splittingOffOneCopiesGrowingConditionsAndLinksBothHistories() {
        val on = LocalDate(2026, 12, 16)
        val stored = records(fern(""","count":2,"collectionNumber":"12a","genus":"Nephrolepis","species":"exaltata",
            "cultivar":"Bostoniensis","nameQualifier":"Cf","nameNote":"AB 100","placeId":"${id(20)}","light":"BrightIndirect",
            "likesLight":"Medium","likesWater":"EvenlyMoist","likesHumidity":"High","growingSeason":"Summer","restHow":"Cooler",
            "eatsIt":true,"lowestTemperature":5.5,"goodMonths":{"water":[5,6,7]},"medium":"Leca","soilMixId":"${id(21)}",
            "soilBatchId":"${id(22)}","wateringFeedId":"${id(23)}","wateringFeedEvery":2,"waterBy":"Bottom","waterType":"Rain",
            "tags":["Rare"],"needsAHand":["High up"],"traits":["Variegated"],"ownFields":{"${id(24)}":"Keep"},
            "origin":"Purchased","raisedAs":"TissueCulture","acquiredOn":"2020-01-02","source":"Nursery",
            "sellerId":"${id(25)}","pricePaid":150,"parentPlantId":"${id(26)}","parentIsGuess":true,
            "innerPotId":"${id(40)}","outerPotId":"${id(41)}","waterInOuterPot":true,"outerPotWatering":"Wick",
            "reservoirFillCm":4,"coverPhotoId":"${id(42)}","notes":"Parent note","quarantinedSince":"2026-12-01",
            "quarantineDays":14,"dormantSince":"2026-11-01","transitionSince":"2026-11-01","transitionTo":"Pon",
            "transitionCheckWeeks":8,"spare":"UpForSwap","favourite":true,"hiddenFromPublicPage":true,
            "attention":{"reason":"Repot","since":"2026-12-01"},"fromPropagationId":"${id(43)}""""),
            places = listOf("""{"id":"${id(20)}","name":"Kitchen"}"""))

        val rows = applied(PlantAction.SplitOff(1, 2, " Pup ", on), stored)
        val plants = rows.filter { it.key.kind == RecordKinds.plants.name }
        assertEquals(2, plants.size)
        val parent = plants.single { it.key.id == id(1) }.data
        val child = plants.single { it.key.id != id(1) }.data
        val childId = requireNotNull(child.text("id"))

        assertEquals(JsonNull, parent["count"])
        assertOnlyChanged(stored, parent, "count")
        assertEquals("Pup", child.text("nickname"))
        assertEquals(on.toString(), child.text("acquiredOn"))
        assertEquals("Propagated", child.text("origin"))
        assertEquals(id(1), child.text("parentPlantId"))
        assertEquals(JsonPrimitive(false), child["parentIsGuess"])
        assertEquals(JsonNull, child["count"])
        for (key in listOf("genus", "species", "cultivar", "nameQualifier", "nameNote", "placeId", "light", "likesLight",
            "likesWater", "likesHumidity", "growingSeason", "restHow", "eatsIt", "lowestTemperature", "goodMonths",
            "medium", "soilMixId", "soilBatchId", "wateringFeedId", "wateringFeedEvery", "waterBy", "waterType",
            "tags", "needsAHand", "traits", "ownFields"))
            assertEquals(parent[key] ?: PlantRow.defaults[key], child[key], key)
        for (key in listOf("collectionNumber", "raisedAs", "source", "sellerId", "pricePaid", "status", "pottedWithPlantId",
            "pottedWithSince", "livesElsewhere", "statusSince", "innerPotId", "outerPotId", "waterInOuterPot",
            "outerPotWatering", "reservoirFillCm", "potsTaken", "notes", "quarantinedSince", "quarantineDays",
            "dormantSince", "transitionSince", "transitionTo", "transitionCheckWeeks", "spare", "favourite",
            "hiddenFromPublicPage", "attention", "attentionLater", "coverPhotoId", "fromPropagationId"))
            assertEquals(PlantRow.defaults[key], child[key], key)
        assertNull(child["future"])

        val entries = rows.filter { it.key.kind == RecordKinds.timeline.name }.map { it.data }
        assertEquals(2, entries.size)
        val created = entries.single { it.text("subjectId") == childId }
        val change = entries.single { it.text("subjectId") == id(1) }
        assertEquals("Created", created.text("kind"))
        assertEquals("Plant", created.text("subjectType"))
        assertEquals("2026-12-16T12:00:00+00:00", created.text("occurredAt"))
        assertEquals("Plant", created.text("relatedType"))
        assertEquals(id(1), created.text("relatedId"))
        assertEquals("Split off from Fern", created.text("text"))
        assertEquals(1, created.getValue("lines").jsonArray.size)
        val from = created.historyLine("SplitOffFrom")
        assertEquals(1, from.getValue("args").jsonArray.size)
        assertEquals(JsonPrimitive("Fern"), argument(from, 0, "text"))

        assertEquals("Change", change.text("kind"))
        assertEquals("2026-12-16T12:00:00+00:00", change.text("occurredAt"))
        assertEquals("Plant", change.text("relatedType"))
        assertEquals(childId, change.text("relatedId"))
        assertEquals("Potted 1 up on their own: Pup", change.text("text"))
        assertEquals(1, change.getValue("lines").jsonArray.size)
        val potted = change.historyLine("PottedUpOnTheirOwn")
        assertEquals(2, potted.getValue("args").jsonArray.size)
        assertEquals(JsonPrimitive(1), argument(potted, 0, "number"))
        assertEquals(JsonPrimitive("Pup"), argument(potted, 1, "text"))
    }

    @Test
    fun splittingOffSeveralNumbersTheNamesAndLeavesTheSourceHistoryUnlinked() {
        val stored = records(fern(""","count":4,"genus":"Aloe""""))

        val rows = applied(PlantAction.SplitOff(2, 4, " Pup ", today), stored)
        val plants = rows.filter { it.key.kind == RecordKinds.plants.name }.map { it.data }
        val parent = plants.single { it.text("id") == id(1) }
        val children = plants.filter { it.text("id") != id(1) }
        assertEquals("2", parent.text("count"))
        assertEquals(listOf("Pup 1", "Pup 2"), children.mapNotNull { it.text("nickname") }.sorted())

        val entries = rows.filter { it.key.kind == RecordKinds.timeline.name }.map { it.data }
        assertEquals(3, entries.size)
        val created = entries.filter { it.text("kind") == "Created" }
        assertEquals(children.map { it.text("id") }.toSet(), created.map { it.text("subjectId") }.toSet())
        for (entry in created) {
            assertEquals(id(1), entry.text("relatedId"))
            assertEquals("Plant", entry.text("relatedType"))
            assertEquals("2026-12-17T09:00:00+00:00", entry.text("occurredAt"))
            assertEquals("Split off from Fern", entry.text("text"))
        }
        val change = entries.single { it.text("subjectId") == id(1) }
        assertEquals(JsonNull, change["relatedType"])
        assertEquals(JsonNull, change["relatedId"])
        assertEquals("2026-12-17T09:00:00+00:00", change.text("occurredAt"))
        assertEquals("Potted 2 up on their own: Pup 1, Pup 2", change.text("text"))
        val potted = change.historyLine("PottedUpOnTheirOwn")
        assertEquals(JsonPrimitive(2), argument(potted, 0, "number"))
        assertEquals(JsonPrimitive("Pup 1, Pup 2"), argument(potted, 1, "text"))
    }

    @Test
    fun splittingOffBlankNamesLeavesThemEmptyAndUsesTheBotanicalNameInHistory() {
        for (nickname in listOf(null, " \t ")) {
            val stored = records(fern(""","count":4,"genus":"Aloe""""))

            val rows = applied(PlantAction.SplitOff(2, 4, nickname, today), stored)
            val plants = rows.filter { it.key.kind == RecordKinds.plants.name }.map { it.data }
            val children = plants.filter { it.text("id") != id(1) }
            assertEquals(2, children.size)
            for (child in children) assertEquals(JsonNull, child["nickname"])
            assertEquals(JsonPrimitive(2), plants.single { it.text("id") == id(1) }["count"])

            val change = rows.filter { it.key.kind == RecordKinds.timeline.name }.map { it.data }
                .single { it.text("subjectId") == id(1) }
            assertEquals(JsonNull, change["relatedId"])
            assertEquals("Potted 2 up on their own: Aloe, Aloe", change.text("text"))
            val potted = change.historyLine("PottedUpOnTheirOwn")
            assertEquals(JsonPrimitive("Aloe, Aloe"), argument(potted, 1, "text"))
        }
    }

    @Test
    fun aSplitUsesTheLocalNameForAnUnknownPlantInBothHistories() {
        val stored = records("""{"id":"${id(1)}","nameQualifier":"Unknown","count":2}""")
        for ((danish, name) in listOf(false to "Name unknown", true to "Navn ukendt")) {
            val result = plan(PlantAction.SplitOff(1, 2, null, today), stored, danish = danish)
            val history = assertIs<PlantActionOutcome.Save>(result).writes.filterIsInstance<RecordWrite.New>()
                .filter { it.record.key.kind == RecordKinds.timeline.name }.map { it.record.data }
            val created = history.single { it.text("kind") == "Created" }
            val change = history.single { it.text("kind") == "Change" }
            assertEquals(JsonPrimitive(name), argument(created.historyLine("SplitOffFrom"), 0, "text"))
            assertEquals(JsonPrimitive(name), argument(change.historyLine("PottedUpOnTheirOwn"), 1, "text"))
        }
    }

    @Test
    fun splittingOffRefusesStaleCountsBadInputAndPlantsOutsideTheCollection() {
        val three = records(fern(""","count":3,"genus":"Aloe""""))
        val idsBefore = made
        assertEquals(PlantActionOutcome.Changed, plan(PlantAction.SplitOff(1, 2, null, today), three))
        assertEquals(PlantActionOutcome.Changed, plan(PlantAction.SplitOff(3, 3, null, today), three))
        assertEquals(PlantActionOutcome.Changed, plan(PlantAction.SplitOff(4, 3, null, today), three))
        for (count in listOf(0, -1))
            assertFailsWith<IllegalArgumentException> { plan(PlantAction.SplitOff(count, 3, null, today), three) }
        assertFailsWith<IllegalArgumentException> {
            plan(PlantAction.SplitOff(1, 3, null, LocalDate(2026, 12, 18)), three)
        }
        for (row in listOf(fern(""","count":2,"status":"Died""""), fern(""","count":2,"pottedWithPlantId":"${id(2)}""""),
            fern(""","count":2,"livesElsewhere":true""")))
            assertEquals(PlantActionOutcome.Changed, plan(PlantAction.SplitOff(1, 2, null, today), records(row)))
        assertEquals(PlantActionOutcome.Gone, plan(PlantAction.SplitOff(1, 2, null, today), records()))
        assertEquals(PlantActionOutcome.Gone, plan(PlantAction.SplitOff(1, 2, null, today),
            records(fern(""","deletedAt":"2026-12-16T09:00:00Z""""))))
        for (role in listOf(CollectionRole.Helper, CollectionRole.Viewer))
            assertFailsWith<IllegalArgumentException> { plan(PlantAction.SplitOff(1, 3, null, today), three, role) }
        assertEquals(idsBefore, made)

        // The source's nickname is not inherited, so a blank new name still needs a botanical one.
        assertFailsWith<IllegalArgumentException> {
            plan(PlantAction.SplitOff(1, 2, " ", today), records(fern(""","count":2""")))
        }
    }

    private fun fern(more: String = "") = """{"id":"${id(1)}","nickname":"Fern","future":{"kept":[1,null]}$more}"""
    private fun JsonObject.text(key: String) = (this[key] as? JsonPrimitive)?.contentOrNull
    private fun assertOnlyChanged(before: PlantFormRecords, after: JsonObject, vararg fields: String) {
        val was = before.raw(RecordKinds.plants).first().data
        val changed = (was.keys + after.keys).filter { was[it] != after[it] }.toSet()
        assertEquals(fields.toSet() + setOf("updatedAt", "createdAt"), changed + setOf("updatedAt", "createdAt"))
    }

    @Test
    fun aFuturePlantStatusDoesNotBlockAnotherPlant() {
        val plants = records(fern(), """{"id":"${id(2)}","Status":99}""")
        assertIs<PlantActionOutcome.Save>(plan(PlantAction.Delete, plants))
    }

    @Test
    fun aSoldPlantStoredByNumberDoesNotBlockDeletingAnotherPlant() {
        val plants = records(fern(), """{"id":"${id(2)}","Status":3,"Origin":1}""")
        assertIs<PlantActionOutcome.Save>(plan(PlantAction.Delete, plants))
    }

    @Test
    fun anActionChangesItsOwnFieldsAndKeepsTheRest() {
        val one = records(fern(""","notes":"Shade","count":3"""))
        assertOnlyChanged(one, after(PlantAction.Quarantine(today, 21), one), "quarantinedSince", "quarantineDays")
        assertOnlyChanged(one, after(PlantAction.Rest(today), one), "dormantSince")
        assertOnlyChanged(one, after(PlantAction.Favourite(true), one), "favourite")
        assertOnlyChanged(one, after(PlantAction.Hide(true), one), "hiddenFromPublicPage")
        assertOnlyChanged(one, after(PlantAction.Spare("UpForSwap"), one), "spare")
        assertOnlyChanged(one, after(PlantAction.SomeDied(1, 3, today), one), "count")
        assertOnlyChanged(one, after(PlantAction.NameNote("AB 100"), one), "nameNote")
        assertOnlyChanged(one, after(PlantAction.Flag(null, PlantFlag("Repot soon")), one), "attention")
        val moved = after(PlantAction.StartMove(today, "Pon", 8), one)
        assertEquals("Pon", moved.text("transitionTo"))
        assertEquals("8", moved.text("transitionCheckWeeks"))
        assertEquals("Shade", moved.text("notes"))
    }

    @Test
    fun theTypedLengthOfAQuarantineWinsOverOneThatWasLeft() {
        val one = records(fern(""","quarantineDays":30"""))
        val after = after(PlantAction.Quarantine(today, 21), one)
        assertEquals("21", after.text("quarantineDays"))
        assertEquals(today.toString(), after.text("quarantinedSince"))
    }

    @Test
    fun whatIsAlreadyUnderWayIsNotStartedOver() {
        val quarantined = records(fern(""","quarantinedSince":"2026-12-01","quarantineDays":14"""))
        assertEquals(PlantActionOutcome.Changed, plan(PlantAction.Quarantine(today, 21), quarantined))
        // Once the day from elsewhere was shown it can be replaced, and the length from there is kept
        val replaced = after(PlantAction.Quarantine(today, 21, LocalDate(2026, 12, 1)), quarantined)
        assertEquals(listOf("$today", "14"), listOf("quarantinedSince", "quarantineDays").map { replaced.text(it) })
        // The same day with another length isn't saved without a word
        assertEquals(PlantActionOutcome.Changed, plan(PlantAction.Quarantine(LocalDate(2026, 12, 1), 21), quarantined))
        assertEquals(PlantActionOutcome.Save(emptyList()), plan(PlantAction.Quarantine(LocalDate(2026, 12, 1), 14), quarantined))
        assertEquals(PlantActionOutcome.Changed, plan(PlantAction.Rest(today), records(fern(""","dormantSince":"2026-12-01""""))))
        // Once the day from elsewhere was shown it can be replaced, and the same day needs nothing
        val resting = records(fern(""","dormantSince":"2026-12-01""""))
        assertEquals("$today", after(PlantAction.Rest(today, LocalDate(2026, 12, 1)), resting).text("dormantSince"))
        assertEquals(PlantActionOutcome.Save(emptyList()), plan(PlantAction.Rest(LocalDate(2026, 12, 1)), resting))
        val moving = records(fern(""","transitionSince":"2026-12-01","transitionTo":"Leca","rootsWashedOn":"2026-12-02""""))
        assertEquals(PlantActionOutcome.Changed, plan(PlantAction.StartMove(today, "Pon", 6), moving))
        // A settled one is over, so the next can start
        val settled = records(fern(""","transitionSince":"2026-10-01","transitionTo":"Leca","firstWaterRootOn":"2026-11-02","firstNewLeafOn":"2026-11-03""""))
        assertEquals(null, after(PlantAction.StartMove(today, "Pon", 6), settled).text("firstWaterRootOn"))
        // Ending what has ended writes nothing
        assertEquals(PlantActionOutcome.Save(emptyList()), plan(PlantAction.EndQuarantine, records(fern())))
        assertEquals(PlantActionOutcome.Save(emptyList()), plan(PlantAction.WakeUp, records(fern())))
        assertEquals(PlantActionOutcome.Save(emptyList()), plan(PlantAction.ClearFlag(today, "Look closer"), records(fern())))
    }

    @Test
    fun theLengthOfAQuarantineThatWasShownCanBeReplacedOnTheSameDay() {
        val quarantined = records(fern(""","quarantinedSince":"$today","quarantineDays":30"""))
        assertOnlyChanged(quarantined, after(PlantAction.Quarantine(today, 45, today, 30), quarantined), "quarantineDays")
        assertEquals("45", after(PlantAction.Quarantine(today, 45, today, 30), quarantined).text("quarantineDays"))
        // Yet another device gave it another length since
        assertEquals(PlantActionOutcome.Changed, plan(PlantAction.Quarantine(today, 45, today, 21), quarantined))
        assertEquals(PlantActionOutcome.Save(emptyList()), plan(PlantAction.Quarantine(today, 30, today, 21), quarantined))
    }

    @Test
    fun aStepIsOnlySetOnTheMoveAndTheDayThatWereShown() {
        val since = LocalDate(2026, 12, 1)
        val moving = records(fern(""","transitionSince":"$since","transitionTo":"Leca","rootsWashedOn":"2026-12-02""""))
        assertEquals(today.toString(), after(PlantAction.SetStep(since, MoveStep.FirstWaterRoot, null, today), moving).text("firstWaterRootOn"))
        assertEquals(null, after(PlantAction.SetStep(since, MoveStep.RootsWashed, LocalDate(2026, 12, 2), null), moving).text("rootsWashedOn"))
        assertEquals(PlantActionOutcome.Changed, plan(PlantAction.SetStep(since, MoveStep.RootsWashed, null, today), moving))
        assertEquals(PlantActionOutcome.Changed, plan(PlantAction.SetStep(today, MoveStep.FirstWaterRoot, null, today), moving))
        assertEquals(PlantActionOutcome.Changed, plan(PlantAction.StopMove(today), moving))
        assertEquals(null, after(PlantAction.StopMove(since), moving).text("transitionSince"))
    }

    @Test
    fun aFlagKeepsWhatWasNotTouchedHereAndChangedElsewhere() {
        val stored = records(fern(""","attention":{"reason":"Look closer","since":"2026-12-10","more":7},"attentionLater":{"flagSince":"2026-12-10","from":"2027-02"}"""))
        val raised = LocalDate(2026, 12, 10)
        // It said "Repot soon" when the sheet was opened, and was reworded on another device
        val onlyWhen = after(PlantAction.Flag(PlantFlag("Repot soon", "2027-02"), PlantFlag("Repot soon", "2027-03"), raised), stored)
        assertEquals("Look closer", onlyWhen["attention"]!!.jsonObject.text("reason"))
        assertEquals("2027-03", onlyWhen["attentionLater"]!!.jsonObject.text("from"))
        assertEquals(JsonPrimitive(7), onlyWhen["attention"]!!.jsonObject["more"])
        // Both reworded it, so the other device's words are shown before they are replaced
        assertEquals(PlantActionOutcome.Changed, plan(PlantAction.Flag(PlantFlag("Repot soon", "2027-01"), PlantFlag("Needs a stake", "2027-01"), raised), stored))
        assertEquals("Look closer", after(PlantAction.Flag(PlantFlag("Repot soon"), PlantFlag("Look closer"), raised), stored)["attention"]!!.jsonObject.text("reason"))
        val onlyWhy = after(PlantAction.Flag(PlantFlag("Look closer", "2027-01"), PlantFlag("Needs a stake", "2027-01"), raised), stored)
        assertEquals("Needs a stake", onlyWhy["attention"]!!.jsonObject.text("reason"))
        assertEquals("2027-02", onlyWhy["attentionLater"]!!.jsonObject.text("from"))
        // Done was tapped on another flag
        assertEquals(PlantActionOutcome.Changed, plan(PlantAction.ClearFlag(LocalDate(2026, 12, 1), "Look closer"), stored))
        // Or on this one before another device reworded it
        assertEquals(PlantActionOutcome.Changed, plan(PlantAction.ClearFlag(raised, "Repot soon"), stored))
        assertEquals(JsonNull, after(PlantAction.ClearFlag(raised, " Look closer "), stored)["attention"])
        // It was marked done on another device while it was changed here
        assertEquals(PlantActionOutcome.Changed, plan(PlantAction.Flag(PlantFlag("Repot soon"), PlantFlag("Needs a stake")), records(fern())))
        // It had none when the sheet opened here, and was flagged for later on another device
        assertEquals(PlantActionOutcome.Changed, plan(PlantAction.Flag(null, PlantFlag("Needs a stake")), stored))
        // The flag the sheet opened on was done, and this is another one
        assertEquals(PlantActionOutcome.Changed, plan(PlantAction.Flag(PlantFlag("Repot soon"), PlantFlag("Repot soon", "2027-03"), LocalDate(2026, 12, 1)), stored))
    }

    @Test
    fun aDayAFlagWaitsForThatBothChangedIsShownBeforeItIsReplaced() {
        val raised = LocalDate(2026, 12, 10)
        fun waiting(from: String) =
            records(fern(""","attention":{"reason":"Repot soon","since":"$raised"},"attentionLater":{"flagSince":"$raised","from":"$from"}"""))
        fun flag(was: String?, now: String?) = PlantAction.Flag(PlantFlag("Repot soon", was), PlantFlag("Repot soon", now), raised)
        fun JsonObject.from() = (this["attentionLater"] as? JsonObject)?.text("from")

        assertEquals(PlantActionOutcome.Changed, plan(flag("2027-01", "2027-03"), waiting("2027-02")))
        assertEquals(PlantActionOutcome.Changed, plan(flag("2027-01", null), waiting("2027-02")))
        // Saving again is about what is there now, so it goes through
        assertEquals("2027-03", after(flag("2027-02", "2027-03"), waiting("2027-02")).from())
        assertEquals(null, after(flag("2027-02", null), waiting("2027-02")).from())

        // The sheet shows a flag whose day has come as one that doesn't wait
        val passed = waiting("2026-12-15")
        assertEquals("2027-03", after(flag(null, "2027-03"), passed).from())
        assertEquals("Needs a stake", after(PlantAction.Flag(PlantFlag("Repot soon"), PlantFlag("Needs a stake"), raised), passed)["attention"]!!.jsonObject.text("reason"))
        // The day came while the sheet was open
        assertEquals("2027-03", after(flag("2026-12-15", "2027-03"), passed).from())
        assertEquals(PlantActionOutcome.Changed, plan(flag("2027-01", "2027-03"), passed))
    }

    @Test
    fun aVerdictsAnswerReasonAndRatingAreFollowedOrReplacedTogether() {
        val stored = records(fern(""","verdict":"Keep","verdictReason":"Weak roots","verdictRating":2"""))
        val shown = PlantVerdict("Keep", "Weak roots", 2)
        val was = PlantVerdict("Keep", "Dark leaves", 4)
        fun verdict(row: JsonObject) = listOf("verdict", "verdictReason", "verdictRating").map { row.text(it) }

        // Nothing was changed here, so what is stored stays
        assertEquals(PlantActionOutcome.Save(emptyList()), plan(PlantAction.Verdict(was, was), stored))
        // Whichever was changed here, the other device's is shown first, and then all three are saved as the sheet has them
        for (now in listOf(was.copy(verdict = "Pass"), was.copy(reason = "Lovely leaves"), was.copy(rating = 5), PlantVerdict())) {
            assertEquals(PlantActionOutcome.Changed, plan(PlantAction.Verdict(was, now), stored), "$now")
            assertEquals(listOf(now.verdict, now.reason, now.rating?.toString()), verdict(after(PlantAction.Verdict(shown, now), stored)))
        }
        // Another device cleared it, or gave the opposite answer
        val edited = was.copy(reason = "Lovely leaves")
        assertEquals(PlantActionOutcome.Changed, plan(PlantAction.Verdict(was, edited), records(fern())))
        assertEquals(PlantActionOutcome.Changed, plan(PlantAction.Verdict(was, edited), records(fern(""","verdict":"Pass""""))))
        assertEquals(PlantActionOutcome.Save(emptyList()), plan(PlantAction.Verdict(was, shown), stored))
    }

    @Test
    fun aMoveKeepsWhatASyncChangedAndIsRefusedWhenTheRoomIsGone() {
        val rooms = listOf("""{"id":"${id(20)}","name":"Kitchen"}""", """{"id":"${id(21)}","name":"Hall"}""")
        val draft = records(fern(""","placeId":"${id(20)}","tags":["Rare"]"""), places = rooms).edit(id(1))!!
        val synced = records(fern(""","placeId":"${id(20)}","tags":["Rare","Gift"],"notes":"New note""""), places = rooms)
        val moved = after(PlantAction.Form(draft.pickPlace(id(21))), synced)
        assertOnlyChanged(synced, moved, "placeId")
        val tagged = after(PlantAction.Form(draft.list("tags", listOf("Pale"))), synced)
        assertEquals(listOf("Gift", "Pale"), tagged["tags"]!!.jsonArray.map { it.jsonPrimitive.content })
        assertOnlyChanged(synced, tagged, "tags")

        val gone = records(fern(""","placeId":"${id(20)}""""), places = rooms.take(1))
        assertEquals(PlantActionOutcome.Changed, plan(PlantAction.Form(draft.pickPlace(id(21))), gone))
        assertEquals(PlantActionOutcome.Save(emptyList()), plan(PlantAction.Form(draft), synced))
    }

    @Test
    fun theRoomPickedInMoveToIsSavedWhenAnotherDeviceMovedThePlantMeanwhile() {
        val rooms = listOf("Kitchen", "Hall", "Bedroom").mapIndexed { i, name -> """{"id":"${id(20 + i)}","name":"$name"}""" }
        val draft = records(fern(""","placeId":"${id(20)}""""), places = rooms).edit(id(1))!!
        val moved = records(fern(""","placeId":"${id(21)}","notes":"New note""""), places = rooms)
        val after = after(PlantAction.Form(draft.pickPlace(id(22))), moved)
        assertEquals(id(22), after.text("placeId"))
        assertOnlyChanged(moved, after, "placeId")
        // Also for a room that is made there, and when the other device took the plant out of its room
        assertIs<PlantActionOutcome.Save>(plan(PlantAction.Form(draft.typeRoom("Office")), moved))
        assertEquals(id(22), after(PlantAction.Form(draft.pickPlace(id(22))), records(fern(), places = rooms)).text("placeId"))
        // It is there already
        assertEquals(id(21), after(PlantAction.Form(draft.pickPlace(id(21))), moved).text("placeId"))
        // The picked room is gone, also when the plant was moved
        assertEquals(PlantActionOutcome.Changed, plan(PlantAction.Form(draft.pickPlace(id(22))),
            records(fern(""","placeId":"${id(21)}""""), places = rooms.take(2))))
    }

    @Test
    fun someCanOnlyLeaveWhileOneIsLeft() {
        val two = records(fern(""","count":2"""))
        assertEquals(JsonNull, after(PlantAction.GaveSome(1, 2, "A friend", today), two)["count"])
        assertEquals(PlantActionOutcome.Changed, plan(PlantAction.SomeDied(2, 2, today), two))
        assertEquals(PlantActionOutcome.Changed, plan(PlantAction.GaveSome(1, 1, null, today), records(fern())))
        assertFailsWith<IllegalArgumentException> { plan(PlantAction.SomeDied(0, 2, today), two) }
    }

    @Test
    fun aLossThatWasLoggedElsewhereIsNotCountedTwice() {
        // Five when the sheet opened, and two of them were logged as dead on another device
        val three = records(fern(""","count":3"""))
        assertEquals(PlantActionOutcome.Changed, plan(PlantAction.SomeDied(2, 5, today), three))
        assertEquals(PlantActionOutcome.Changed, plan(PlantAction.GaveSome(2, 5, null, today), three))
    }

    @Test
    fun potsAreOnlySharedWithPlantsThatAreStillHere() {
        val ivy = """{"id":"${id(2)}","nickname":"Ivy","count":2}"""
        val both = records(fern(), ivy)
        assertEquals(id(2), after(PlantAction.PotTogether(id(2), today), both).text("pottedWithPlantId"))
        assertEquals("3", after(PlantAction.PotTogether(id(2), today), both, plant = 2).text("count"))
        assertEquals(PlantActionOutcome.Changed, plan(PlantAction.PotTogether(id(2), today), records(fern(), """{"id":"${id(2)}","nickname":"Ivy","status":"Died"}""")))
        assertEquals(PlantActionOutcome.Changed, plan(PlantAction.PotTogether(id(3), today), both))

        val potted = records(fern(""","pottedWithPlantId":"${id(2)}""""), ivy)
        assertEquals(JsonNull, after(PlantAction.TakeOut(id(2), today, null), potted)["pottedWithPlantId"])
        assertEquals(PlantActionOutcome.Changed, plan(PlantAction.TakeOut(id(3), today, null), potted))
        // It isn't in the collection on its own, so the rest of the menu has nothing to do
        assertEquals(PlantActionOutcome.Changed, plan(PlantAction.Rest(today), potted))
    }

    @Test
    fun aPlantThatCannotBeReadIsAnErrorAndNotARefusal() {
        val odd = """{"id":"${id(2)}","nickname":"Ivy","medium":"FromTheFuture"}"""
        assertIs<PlantActionOutcome.Save>(plan(PlantAction.Delete, records(fern(), odd)))
        assertFailsWith<IllegalStateException> { plan(PlantAction.Rest(today), records(fern(""","medium":"FromTheFuture""""))) }
        // One that isn't part of it doesn't stop the others
        assertEquals(today.toString(), after(PlantAction.Rest(today), records(fern(), odd)).text("dormantSince"))
    }

    @Test
    fun onlySomeoneWhoCanChangePlantsMayUseThem() {
        for (role in listOf(CollectionRole.Helper, CollectionRole.Viewer)) for (action in listOf(PlantAction.Favourite(true), PlantAction.Delete, PlantAction.Rest(today)))
            assertFailsWith<IllegalArgumentException> { plan(action, records(fern()), role) }
        assertEquals(PlantActionOutcome.Gone, plan(PlantAction.Rest(today), records()))
        assertEquals(PlantActionOutcome.Gone, plan(PlantAction.Rest(today), records(fern(""","deletedAt":"2026-12-16T09:00:00Z""""))))
    }

    @Test
    fun theStandingSaysWhatThePageShows() {
        val rows = records(fern(""","origin":"GrownFromSeed","count":4,"quarantinedSince":"2026-12-10","transitionSince":"2026-11-01","transitionTo":"Leca",
            "firstWaterRootOn":"2026-12-02","firstNewLeafOn":"2026-12-11","attention":{"reason":"Repot soon","since":"2026-12-01"},
            "attentionLater":{"flagSince":"2026-11-01","from":"2027-02"}"""), """{"id":"${id(2)}","pottedWithPlantId":"${id(1)}"}""",
            """{"id":"${id(3)}","pottedWithPlantId":"${id(1)}","deletedAt":"2026-12-16T09:00:00Z"}""").raw(RecordKinds.plants)
        val standing = PlantStanding.read(rows.first(), rows, TimeZone.UTC)!!

        assertEquals(PlantStatus.Active, standing.status)
        assertEquals(4, standing.count)
        assertEquals(7, standing.quarantineDay(today))
        assertTrue(standing.asksVerdict)
        assertEquals(listOf(id(2)), standing.pottedHere.map { it.id })
        // The later was set for an earlier flag
        assertEquals(PlantFlag("Repot soon"), standing.flag)
        assertNull(standing.waitsFor(today))
        val move = standing.move!!
        assertEquals(LocalDate(2026, 12, 11), move.settledOn)
        assertEquals(5, move.weeksToSettle)
        assertFalse(standing.isMoving)
        assertTrue(move.showsCard(LocalDate(2026, 12, 18)))
        assertFalse(move.showsCard(LocalDate(2026, 12, 19)))
        assertNull(PlantStanding.read(records(fern(""","medium":"FromTheFuture"""")).raw(RecordKinds.plants).first(), emptyList(), TimeZone.UTC))
    }
}
