package app.stikling.core.rooms

import app.stikling.core.edits.AskFirst
import app.stikling.core.edits.EditAnswers
import app.stikling.core.edits.EditChoice
import app.stikling.core.edits.EditQuestion
import app.stikling.core.storage.webField
import app.stikling.core.sync.SyncRules
import app.stikling.core.goldenVectors
import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.RecordOwner
import app.stikling.core.storage.RecordSpace
import app.stikling.core.sync.CollectionRole
import app.stikling.core.sync.wireJson
import app.stikling.core.today.WriteContext
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Instant
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

class PlaceWritesTest {
    private val space = RecordSpace(RecordOwner.Collection, "synthetic")
    private val now = Instant.parse("2026-11-01T12:00:00.1234567+00:00")

    private fun context(newId: String = id(81)) = WriteContext(space, now, TimeZone.UTC, null) { newId }

    private fun id(n: Int) = "abcdef00-1234-4567-89ab-${n.toString().padStart(12, '0')}"

    private fun record(kind: String, json: String) = RawRecord.read(space, kind, json)

    private fun place(n: Int, name: String, extra: String = "") =
        record("places", """{"id":"${id(n)}","name":"$name"$extra,"updatedAt":"2026-10-01T12:00:00+00:00"}""")

    private fun writes(places: List<RawRecord>, role: CollectionRole = CollectionRole.Editor) =
        PlaceWrites(places, role, context())

    @Test
    fun renamingAnOldRoomReadsNullNameAndRoundOrderEntriesWithoutRewritingTheRest() {
        val legacy = record("places", """{"id":"${id(1)}","Name":null,"roundOrder":[null,"${id(8)}"],"future":{"flag":7}}""")
        val second = place(2,"Other")
        val writer = writes(listOf(legacy,second))
        assertEquals("", writer.nameOver(legacy,"",EditAnswers()))
        val saved = writer.rename(id(1),writer.nameOver(legacy,"Fern room",EditAnswers())).single()
        assertEquals(legacy.key,saved.key)
        assertEquals(JsonPrimitive("Fern room"),saved.data.webField("name"))
        for (key in listOf("roundOrder","future")) assertEquals(legacy.data[key],saved.data[key])
    }

    @Test
    fun thePlantLightSheetDoesNotFollowAStaleIdWhenSavingAfterAPull() {
        val kitchen = place(1, "Kitchen")
        val hall = place(2, "Hall", ""","future":"keep" """)
        val opened = lightCheckFields(kitchen.data)
        val typed = PlaceDetails(sunHours = SunHours.OverFour, fromWindow = WindowDistance.AtWindow, inTheWay = Shade.Nothing)
        fun save(current: List<RawRecord>) = writes(current).setLightCheck(kitchen.key.id, opened, typed, EditAnswers(), opened.keys)

        val kept = save(listOf(kitchen, hall)).single()
        assertEquals(kitchen.key, kept.key)
        assertEquals(typed, PlaceDetails.of(kept.data))

        val gone = place(1, "Kitchen", ""","deletedAt":"2026-10-25T10:00:00Z" """)
        val merged = place(1, "Kitchen", ""","deletedAt":"2026-10-25T10:00:00Z","mergedIntoId":"${id(2)}" """)
        for (unavailable in listOf(gone, merged)) {
            val refusal = assertFailsWith<PlaceRefused> { save(listOf(unavailable, hall)) }
            assertEquals(PlaceRefusal.Gone, refusal.reason)
        }
    }

    @Test
    fun clearingATypedAnswerAfterAPullAsksBeforeReplacingTheNewerValue() {
        val opened = lightCheckFields(place(1, "Kitchen").data)
        val current = place(1, "Kitchen", ""","SunHours":"UnderTwo","fromWindow":"AtWindow","inTheWay":"FutureShade","notes":"Windy","future":{"b":2} """)
        // The person chose OverFour on the initially empty sheet, then explicitly cleared that visible answer.
        val typed = PlaceDetails()
        // An untouched empty answer still follows the newer room; only Clear is an edit here.
        assertTrue(writes(listOf(current)).setLightCheck(id(1), opened, typed, EditAnswers(), emptySet()).isEmpty())
        fun save(answers: EditAnswers) = writes(listOf(current)).setLightCheck(id(1), opened, typed, answers, edited = setOf("sunHours"))
        val asks = assertFailsWith<AskFirst> { save(EditAnswers()) }.question as EditQuestion.Newer
        val sun = asks.conflicts.single()
        assertEquals("sunHours", sun.unit.name)
        assertEquals(JsonNull, sun.mine.getValue("sunHours"))
        assertEquals(JsonPrimitive("UnderTwo"), sun.newer.getValue("sunHours"))
        assertTrue(sun.wasTyped)
        assertTrue(save(EditAnswers().pick(sun, EditChoice.Newer)).isEmpty())
        val saved = save(EditAnswers().pick(sun, EditChoice.Mine)).single().data
        assertEquals(JsonNull, saved.webField("sunHours"))
        for (f in listOf("fromWindow", "inTheWay", "notes", "future")) assertEquals(current.data[f], saved[f], f)
    }

    @Test
    fun aChipPickedAfterClearAndAQuestionIsStillAnEditWhenItMatchesTheOpeningAnswer() {
        val opened = lightCheckFields(place(1, "Kitchen", ""","sunHours":"None" """).data)
        val newer = place(1, "Kitchen", ""","sunHours":"UnderTwo","fromWindow":"AtWindow","inTheWay":"FutureShade","notes":"Windy","other":{"n":3} """)
        fun save(row: RawRecord, wanted: SunHours?, fields: Set<String>, picks: EditAnswers) =
            writes(listOf(row)).setLightCheck(id(1), opened, PlaceDetails(sunHours = wanted), picks, fields)
        val sun = setOf("sunHours")
        val cleared = (assertFailsWith<AskFirst> { save(newer, null, sun, EditAnswers()) }.question as EditQuestion.Newer).conflicts.single()
        assertEquals(JsonNull, cleared.mine["sunHours"])
        // These are the fields sent after the person changed the empty answer back to the None chip.
        val reselected = setOf("sunHours")
        val again = (assertFailsWith<AskFirst> { save(newer, SunHours.None, reselected, EditAnswers()) }.question as EditQuestion.Newer).conflicts.single()
        assertTrue(again.wasTyped)
        assertEquals(JsonPrimitive("None"), again.mine["sunHours"])
        assertEquals(JsonPrimitive("UnderTwo"), again.newer["sunHours"])
        assertTrue(save(newer, SunHours.None, reselected, EditAnswers().pick(again, EditChoice.Newer)).isEmpty())
        val oldChoice = EditAnswers().pick(again, EditChoice.Mine)
        val latest = place(1, "Kitchen", ""","sunHours":"TwoToFour","fromWindow":"AtWindow","inTheWay":"FutureShade","notes":"Windy","other":{"n":3} """)
        val last = (assertFailsWith<AskFirst> { save(latest, SunHours.None, reselected, oldChoice) }.question as EditQuestion.Newer).conflicts.single()
        assertEquals(JsonPrimitive("TwoToFour"), last.newer["sunHours"])
        val kept = save(latest, SunHours.None, reselected, oldChoice.pick(last, EditChoice.Mine)).single().data
        assertEquals(JsonPrimitive("None"), kept["sunHours"])
        for (f in listOf("fromWindow", "inTheWay", "notes", "other")) assertEquals(latest.data[f], kept[f], f)
    }

    @Test
    fun thePlantLightSheetAsksAboutItsConflictingAnswerAndPreservesTheOtherNewerFields() {
        val opened = lightCheckFields(place(1, "Kitchen", ""","InTheWay":"FutureShade" """).data)
        val current = place(1, "Kitchen", ""","SunHours":"UnderTwo","fromWindow":"OverTwoMetres","inTheWay":"FutureShade","future":{"b":2} """)
        val typed = PlaceDetails(sunHours = SunHours.OverFour)
        fun save(answers: EditAnswers) = writes(listOf(current)).setLightCheck(id(1), opened, typed, answers, setOf("sunHours"))
        val ask = assertFailsWith<AskFirst> { save(EditAnswers()) }.question as EditQuestion.Newer
        val conflict = ask.conflicts.single()
        assertEquals("sunHours", conflict.unit.name)
        assertTrue(save(EditAnswers().pick(conflict, EditChoice.Newer)).isEmpty())
        val kept = save(EditAnswers().pick(conflict, EditChoice.Mine)).single().data
        assertEquals(JsonPrimitive("OverFour"), kept.webField("sunHours"))
        for (field in listOf("fromWindow", "inTheWay", "future")) assertEquals(current.data[field], kept[field], field)
        for (role in listOf(CollectionRole.Helper, CollectionRole.Viewer)) {
            assertEquals(PlaceRefusal.Role, assertFailsWith<PlaceRefused> {
                writes(listOf(current), role).setLightCheck(id(1), opened, typed, EditAnswers(), setOf("sunHours"))
            }.reason)
        }
    }

    @Test
    fun aRoomCannotBeRemovedWhenAnImportedPlantPointsToItsSpot() {
        val places = listOf(place(1, "Office"), place(2, "Sill", ""","roomId":"${id(1)}" """))
        val plant = record("plants", """{"id":"${id(11)}","placeId":"${id(3)}","PlaceId":"${id(2).uppercase()}"}""")

        val refusal = assertFailsWith<PlaceRefused> { writes(places).remove(id(1), listOf(plant), emptyList()) }

        assertEquals(PlaceRefusal.NotEmpty, refusal.reason)
    }

    @Test
    fun aPlaceWithAnImportedLinkToARoomStillHoldsIt() {
        val spot = place(2, "Sill", ""","RoomId":"${id(1).uppercase()}" """)
        val merged = place(3, "Study", ""","MergedIntoId":"${id(1)}","deletedAt":"2026-10-01T12:00:00+00:00" """)
        for (linked in listOf(spot, merged)) {
            val plant = record("plants", """{"id":"${id(11)}","placeId":"${linked.key.id}"}""")

            val refusal = assertFailsWith<PlaceRefused> {
                writes(listOf(place(1, "Office"), linked)).remove(id(1), listOf(plant), emptyList())
            }

            assertEquals(PlaceRefusal.NotEmpty, refusal.reason)
        }
    }

    @Test
    fun aMergedRoomDeletedInAnotherLetterCaseStillCountsForItsRoom() {
        val merged = place(3, "Study", ""","mergedIntoId":"${id(1)}","DeletedAt":"2026-10-01T12:00:00+00:00" """)
        val plant = record("plants", """{"id":"${id(11)}","placeId":"${id(3)}"}""")

        val refusal = assertFailsWith<PlaceRefused> {
            writes(listOf(place(1, "Office"), merged)).remove(id(1), listOf(plant), emptyList())
        }

        assertEquals(PlaceRefusal.NotEmpty, refusal.reason)
    }

    @Test
    fun aRemovalConfirmedForARoomCannotDeleteTheRoomItWasMergedIntoOnAnotherDevice() {
        val source = place(1, "Study", ""","mergedIntoId":"${id(2)}","deletedAt":"2026-10-25T10:00:00Z" """)
        val kept = place(2, "Office")
        val sill = place(3, "Sill", ""","roomId":"${id(2)}" """)
        val afterThePull = writes(listOf(source, kept, sill))

        val refusal = assertFailsWith<PlaceRefused> { afterThePull.remove(id(1), emptyList(), emptyList()) }

        assertEquals(PlaceRefusal.Gone, refusal.reason)
        // The kept room is not permanently protected: a genuinely new confirmation for it still works.
        assertEquals(setOf(id(2), id(3)), afterThePull.remove(id(2), emptyList(), emptyList()).map { it.key.id }.toSet())
    }

    @Test
    fun pressingOneDirectionCannotLoseAnotherDevicesWindowChange() {
        // The room page still shows North. A pull has removed North and added West before the tap on East saves.
        val current = place(1, "Office", ""","windows":["West","Skylight"] """)
        val edited = writes(listOf(current)).setWindow(id(1), WindowDirection.East, true).single()
        val windows = edited.data.webField("windows")!!.jsonArray.map { it.jsonPrimitive.content }.toSet()
        assertEquals(setOf("West", "East", "Skylight"), windows)

        // The same old page's request to take North off is already satisfied. It should not queue any write.
        assertTrue(writes(listOf(current)).setWindow(id(1), WindowDirection.North, false).isEmpty())
    }

    @Test
    fun aRemovalIsWrittenInEverySpelling() {
        val office = place(1, "Office", ""","deletedAt":null,"DeletedAt":null""")

        val removed = writes(listOf(office)).remove(id(1), emptyList(), emptyList()).single().data

        assertTrue(removed.getValue("deletedAt") != JsonNull)
        assertEquals(removed.getValue("deletedAt"), removed.getValue("DeletedAt"))
    }

    @Test
    fun theDetailsOfAPlaceAreReadInAnyLetterCase() {
        val details = PlaceDetails.of(place(1, "Office", ""","Notes":"Cold floor","Windows":["South"]""").data)

        assertEquals("Cold floor", details.notes)
        assertEquals(listOf(WindowDirection.South), details.windows)
    }

    @Test
    fun aMergeLinkIsWrittenWhereItIsRead() {
        val places = listOf(place(1, "Office"), place(2, "Study", ""","mergedIntoId":null,"MergedIntoId":null"""))

        val merged = writes(places).rename(id(2), "Office").single { it.key.id == id(2) }

        assertEquals(JsonPrimitive(id(1)), merged.data["mergedIntoId"])
        assertEquals(JsonPrimitive(id(1)), merged.data.webField("mergedIntoId"))
        assertEquals(merged.json, SyncRules.asStored("places", merged.json, TimeZone.UTC))
    }

    @Test
    fun aDeletedPropagationWithAnImportedDeletionDateDoesNotHoldItsRoom() {
        val cutting = record("propagations", """{"id":"${id(12)}","placeId":"${id(1)}","DeletedAt":"2026-10-12T12:00:00Z"}""")
        val removed = writes(listOf(place(1, "Office"))).remove(id(1), emptyList(), listOf(cutting))

        assertEquals(listOf(id(1)), removed.map { it.key.id })
        assertTrue(removed.single().data.getValue("deletedAt") != JsonNull)
    }

    @Test
    fun eachChangeAndRemovalMatchesTheRecordsCoreWrites() {
        val cases = wireJson.parseToJsonElement(goldenVectors("place-writes")).jsonObject.getValue("cases").jsonArray
        assertTrue(cases.size >= 70)
        for (case in cases.map { it.jsonObject }) {
            val label = case.getValue("name").jsonPrimitive.content
            val input = case.getValue("input").jsonObject
            val expected = case.getValue("expected").jsonObject
            val action = input.getValue("action").jsonObject
            fun JsonObject.text(name: String) = this[name]?.jsonPrimitive?.contentOrNull
            fun records(name: String) =
                input.getValue(name).jsonArray.map { record(name, it.jsonObject.toString()) }

            val places = writes(records("places"))
            val target = action.text("id")!!
            val twin = if (action.text("kind") == "rename") places.mergesWith(target, action.text("name"))?.id else null
            assertEquals(expected.text("twin"), twin, label)

            fun perform(): List<RawRecord> = when (action.text("kind")) {
                "rename" -> places.rename(target, action.text("name"))
                "outdoors" -> places.setOutdoors(target, action.getValue("on").jsonPrimitive.booleanOrNull!!)
                "frostFree" -> places.setFrostFree(target, action.getValue("on").jsonPrimitive.booleanOrNull!!)
                "notes" -> places.setNotes(target, action.text("text"))
                "windows" -> places.setWindows(
                    target,
                    action.getValue("windows").jsonArray.map { WindowDirection.valueOf(it.jsonPrimitive.content) },
                )
                "lightCheck" -> places.setLightCheck(
                    target,
                    action.text("sun")?.let(SunHours::valueOf),
                    action.text("distance")?.let(WindowDistance::valueOf),
                    action.text("shade")?.let(Shade::valueOf),
                )
                "order" -> places.setRoundOrder(
                    target,
                    (action["order"] as? JsonArray)?.map { it.jsonPrimitive.content },
                )
                "remove" -> places.remove(target, records("plants"), records("propagations"))
                else -> error("Unknown action")
            }

            val refused = expected.text("refused")
            if (refused != null) {
                val reason = assertFailsWith<PlaceRefused>(label) { perform() }.reason
                val name = when (reason) {
                    PlaceRefusal.NeedsName, PlaceRefusal.Slash -> "name"
                    PlaceRefusal.Gone -> "gone"
                    PlaceRefusal.NotEmpty -> "notEmpty"
                    else -> reason.name
                }
                assertEquals(refused, name, label)
                continue
            }
            assertEquals(
                expected.getValue("writes").jsonArray.map { it.jsonObject },
                perform().map { it.data },
                label,
            )
        }
    }

    @Test
    fun fieldsThisVersionDoesNotKnowStayThroughAMergeAndAnEdit() {
        val from = place(1, "Den", ""","future":{"deep":[1,2]},"notes":"Mine"""")
        val into = place(2, "Office", ""","later":"kept","windows":["North","Skylight"]""")

        val merged = writes(listOf(from, into)).rename(id(1), "Office")

        assertEquals("""{"deep":[1,2]}""", merged.single { it.key.id == id(1) }.data["future"].toString())
        val kept = merged.single { it.key.id == id(2) }.data
        assertEquals("kept", kept.getValue("later").jsonPrimitive.content)
        // A window a newer version added stays as long as the windows themselves are not changed
        assertEquals("""["North","Skylight"]""", kept["windows"].toString())
        assertEquals("Mine", kept.getValue("notes").jsonPrimitive.content)
    }

    @Test
    fun onlyAnEditorMayChangeARoom() {
        val places = listOf(place(1, "Office"))
        for (role in listOf(CollectionRole.Helper, CollectionRole.Viewer)) {
            val actions = listOf<PlaceWrites.() -> Unit>(
                { add("Study", null) },
                { rename(id(1), "Study") },
                { setOutdoors(id(1), true) },
                { setFrostFree(id(1), true) },
                { setNotes(id(1), "Here") },
                { setWindows(id(1), listOf(WindowDirection.South)) },
                { setLightCheck(id(1), SunHours.None, null, null) },
                { setRoundOrder(id(1), listOf(id(11))) },
                { remove(id(1), emptyList(), emptyList()) },
            )
            for (action in actions) {
                assertEquals(PlaceRefusal.Role, assertFailsWith<PlaceRefused> { writes(places, role).action() }.reason)
            }
        }
    }

    @Test
    fun aRoomThatCannotBeReadStopsWhatIsFoundByNameOrCounted() {
        val places = listOf(place(1, "Office"), record("places", """{"id":"${id(2)}","name":{"no":"text"}}"""))
        val actions = listOf<PlaceWrites.() -> Unit>(
            { add("Study", null) },
            { rename(id(1), "Study") },
            { remove(id(1), emptyList(), emptyList()) },
        )
        for (action in actions) {
            assertEquals(PlaceRefusal.Unreadable, assertFailsWith<PlaceRefused> { writes(places).action() }.reason)
        }
        // A switch on a room that can be read computes nothing from the others
        assertEquals(1, writes(places).setOutdoors(id(1), true).size)
    }

    @Test
    fun aPlantThatCannotBeReadStillKeepsItsRoom() {
        val plant = record("plants", """{"id":"${id(11)}","placeId":"${id(1).uppercase()}","status":{"no":"text"}}""")

        val refused = assertFailsWith<PlaceRefused> {
            writes(listOf(place(1, "Office"))).remove(id(1), listOf(plant), emptyList())
        }

        assertEquals(PlaceRefusal.NotEmpty, refused.reason)
        assertEquals("Office", refused.name)
    }

    @Test
    fun aRoomIsAddedOnceAndANameInUseIsSaidSo() {
        val added = writes(emptyList()).add("  Study ", null)
        assertEquals(id(81), added.id)
        assertTrue(!added.existed)
        assertEquals("Study", added.writes.single().data.getValue("name").jsonPrimitive.content)
        assertEquals(JsonNull, added.writes.single().data["roomId"])

        val again = writes(added.writes).add("study", null)
        assertTrue(again.existed)
        assertEquals(id(81), again.id)
        assertEquals("Study", again.name)
        assertTrue(again.writes.isEmpty())

        val spot = writes(added.writes).add("Sill", id(81))
        assertEquals(id(81), spot.writes.single().data.getValue("roomId").jsonPrimitive.content)
    }

    @Test
    fun aSpotThatIsThereAlreadyIsNamedWithItsRoom() {
        val places = listOf(place(1, "Office"), place(2, "Sill", ""","roomId":"${id(1)}""""))

        val again = writes(places).add("sill", id(1))

        assertTrue(again.existed)
        assertEquals("Office / Sill", again.name)
    }

    @Test
    fun aNameThatCannotBeUsedSaysWhy() {
        val places = listOf(place(1, "Office"))
        fun refused(name: String, roomId: String?) =
            assertFailsWith<PlaceRefused> { writes(places).add(name, roomId) }

        assertEquals(PlaceRefusal.NeedsName, refused("  ", null).reason)
        assertTrue(!refused(" / ", null).isSpot)
        assertTrue(refused("", id(1)).isSpot)
        assertEquals(PlaceRefusal.Slash, refused("One / two", null).reason)
        assertEquals(PlaceRefusal.Gone, refused("Sill", id(9)).reason)
    }

    @Test
    fun theLightGuessIsTheOneTheWebMakes() {
        assertEquals(LightGuess.DirectSun, LightChecks.guess(SunHours.OverFour, WindowDistance.AtWindow, Shade.Nothing))
        assertEquals(LightGuess.Low, LightChecks.guess(SunHours.None, WindowDistance.OverTwoMetres, Shade.Lots))
        assertEquals(
            LightGuess.Medium,
            LightChecks.guess(SunHours.UnderTwo, WindowDistance.UnderOneMetre, Shade.Some),
        )
        assertNull(LightChecks.guess(SunHours.UnderTwo, null, Shade.Some))

        val room = PlaceDetails(sunHours = SunHours.None, fromWindow = WindowDistance.AtWindow, inTheWay = Shade.Nothing)
        assertEquals(LightGuess.Medium to true, LightChecks.of(PlaceDetails(), room))
        assertNull(LightChecks.of(PlaceDetails(), null))
    }

    @Test
    fun oneAnswerOfTheLightCheckLeavesTheOthersAsTheyAreStored() {
        val places = listOf(place(1, "Office", ""","sunHours":"Forever","fromWindow":"AtWindow""""))
        val saved = writes(places).setLightCheck(id(1)) { it.copy(inTheWay = Shade.Some) }.single().data
        // One from a newer version stays too
        assertEquals(listOf("Forever", "AtWindow", "Some"), listOf("sunHours", "fromWindow", "inTheWay").map { saved.getValue(it).jsonPrimitive.content })
        assertTrue(writes(places).setLightCheck(id(1)) { it }.isEmpty())
    }

    @Test
    fun namesThisVersionDoesNotKnowReadAsNotSet() {
        val details = PlaceDetails.of(
            wireJson.parseToJsonElement(
                """{"windows":["South","Cellar","South",4],"sunHours":"Forever","fromWindow":"1","notes":null}""",
            ).jsonObject,
        )

        assertEquals(listOf(WindowDirection.South), details.windows)
        assertNull(details.sunHours)
        assertEquals(WindowDistance.UnderOneMetre, details.fromWindow)
        assertNull(details.notes)
    }

    @Test
    fun theOrderForARoomPutsWhatIsNewAfterItsNeighbour() {
        val items = listOf("a" to "shelf", "b" to "shelf", "c" to "sill", "d" to "shelf")

        val ordered = RoundOrders.apply(items, listOf("c", "b", "a", "gone"), { it.first }, { it.second })

        assertEquals(listOf("c", "b", "a", "d"), ordered.map { it.first })
    }
}
