package app.stikling.core.plantform

import app.stikling.core.model.Photo
import app.stikling.core.model.Plant
import app.stikling.core.model.RecordReader
import app.stikling.core.photos.PhotoWrites
import app.stikling.core.photos.StoredPhoto
import app.stikling.core.photos.covers
import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.RecordKey
import app.stikling.core.storage.RecordStore
import app.stikling.core.storage.*
import app.stikling.core.sync.CollectionRole
import app.stikling.core.sync.RecordKinds
import app.stikling.core.today.*
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.*
import kotlin.test.*
import kotlin.time.Instant
import kotlinx.coroutines.test.runTest

/** A field stored in more than one spelling: the last one decides, as on the web, and a save keeps one value. */
class PlantSpellingTest {
    private val space = RecordSpace(RecordOwner.Collection, "sample")
    private val now = Instant.parse("2026-12-17T09:00:00Z")
    private fun id(n: Int) = "00000000-0000-4000-8000-${n.toString().padStart(12, '0')}"
    private var made = 0
    private val context = WriteContext(space, now, TimeZone.UTC, null) { id(900 + ++made) }
    private val gone = "2026-12-01T10:00:00Z"

    private fun plant(fields: String) = RawRecord.read(space, "plants",
        """{"id":"${id(1)}","genus":"Hoya","createdAt":"2026-01-01T00:00:00Z",$fields}""")

    private fun records(plant: RawRecord, pots: String? = null): PlantFormRecords {
        val kinds = with(RecordKinds) { listOf(plants, propagations, places, this.pots, soilMixes, soilBatches, batchMixings, feeds, sellers, ownFields, growLights) }
        return PlantFormRecords(space, TimeZone.UTC, kinds.associate { kind ->
            kind.name to when (kind) {
                RecordKinds.plants -> listOf(plant)
                RecordKinds.pots -> listOfNotNull(pots?.let { RawRecord.read(space, "pots", it) })
                else -> emptyList()
            }
        }, null)
    }

    /** The plant as it is stored after the action, saved as the app saves it. */
    private fun after(action: PlantAction, stored: RawRecord): JsonObject {
        val outcome = PlantActionPlan.plan(action, id(1), records(stored), CollectionRole.Editor, context, danish = false) { "a pot" }
        return assertIs<PlantActionOutcome.Save>(outcome).writes.filterIsInstance<RecordWrite.Edit>()
            .filter { it.key == stored.key }.fold(stored) { row, write -> row.editToSave(write.edits) }.data
    }

    private fun JsonObject.spellings(name: String) = filterKeys { it.equals(name, ignoreCase = true) }


    @Test
    fun aFutureStatusIsKeptAndDoesNotMeanActive() {
        val stored = plant(""""Status":99""")
        val standing = assertNotNull(PlantStanding.read(stored, emptyList(), TimeZone.UTC))
        assertFalse(standing.inCollection)
        assertTrue(standing.isGone)
        assertEquals(JsonPrimitive(99), after(PlantAction.Favourite(true), stored)["Status"])
    }

    @Test
    fun aCompanionWithAnUnknownStatusDoesNotFollow() {
        val host = plant(""""status":"Active"""")
        fun companion(n: Int, status: String) = RawRecord.read(space, "plants",
            """{"id":"${id(n)}","genus":"Hoya","pottedWithPlantId":"${id(1)}","Status":$status}""")
        val writes = FullPlantFormWrites.setStatus(host, buildJsonObject { put("status", "Died") },
            listOf(host, companion(2, "99"), companion(3, "0")), CollectionRole.Editor, context)
        assertEquals(setOf(id(1), id(3)), writes.filterIsInstance<RecordWrite.Edit>().map { it.key.id }.toSet())
    }

    @Test
    fun aDirectActionCannotEditADeletedPlant() {
        val stored = plant(""""deletedAt":null,"DeletedAt":"$gone"""")
        assertFailsWith<IllegalArgumentException> {
            PlantActionWrites.setFavourite(stored, true, CollectionRole.Editor, context)
        }
    }

    @Test
    fun anotherEditAlsoShrinksADoubledNote() {
        val note = "a".repeat(60000)
        val saved = after(PlantAction.Favourite(true), plant(""""notes":"$note","Notes":"$note","future":42"""))
        assertEquals(1, saved.spellings("notes").size)
        assertEquals(JsonPrimitive(note), saved.webField("notes"))
        assertEquals(JsonPrimitive(42), saved["future"])
    }

    @Test
    fun aSoldPlantCanBeEditedWithoutChangingItsStoredStatus() {
        for (status in listOf("3", "\"sOlD\"", "\"3\"")) {
            val stored = plant(""""Status":$status""")
            assertNotNull(records(stored).edit(id(1)))
            assertEquals(app.stikling.core.model.PlantStatus.Sold, PlantStanding.read(stored, emptyList(), TimeZone.UTC)?.status)
            assertEquals(stored.data["Status"], after(PlantAction.Favourite(true), stored)["Status"])
        }
    }

    @Test
    fun aLongNoteIsOnlySavedOnce() {
        val stored = plant(""""notes":"Old","Notes":"New"""")
        val note = "a".repeat(60000)
        val saved = stored.editToSave(listOf(JsonEdit.Set(listOf(JsonStep.Field("notes")), JsonPrimitive(note))))
        assertEquals(1, saved.data.spellings("notes").size)
        assertEquals(JsonPrimitive(note), saved.data.webField("notes"))
    }

    @Test
    fun rewordingAFlagKeepsItsDayAndUnknownFields() {
        val stored = plant(""""attention":{"reason":"Old","Reason":"New","Since":"2026-12-01","future":42}""")
        val standing = assertNotNull(PlantStanding.read(stored, emptyList(), TimeZone.UTC))
        assertEquals(PlantFlag("New"), standing.flag)
        assertEquals(LocalDate(2026, 12, 1), standing.flagSince)
        val write = PlantActionWrites.setAttention(stored, "Water", null, CollectionRole.Editor, context).single()
        val saved = stored.editToSave(assertIs<RecordWrite.Edit>(write).edits).data
        val flag = saved.webField("attention")!!.jsonObject
        assertEquals(JsonPrimitive("Water"), flag.webField("reason"))
        assertEquals(JsonPrimitive("2026-12-01"), flag.webField("since"))
        assertEquals(JsonPrimitive(42), flag["future"])
    }

    @Test
    fun aStarSetInAnotherSpellingCanBeTakenAway() {
        val saved = after(PlantAction.Favourite(false), plant(""""favourite":false,"FAVOURITE":true"""))
        assertEquals(mapOf("favourite" to JsonPrimitive(false)), saved.spellings("favourite"))
    }

    @Test
    fun aFlagStoredInCapitalsCanBeCleared() {
        val stored = plant(""""ATTENTION":{"reason":"Repot","since":"2026-12-01"}""")
        val saved = after(PlantAction.ClearFlag(LocalDate(2026, 12, 1), "Repot"), stored)
        assertEquals(1, saved.spellings("attention").size)
        assertTrue(saved.spellings("attention").values.all { it == JsonNull })
    }

    @Test
    fun theEditFormOpensWithTheLastSpellingAndSavesOneSpelling() {
        val stored = plant(""""nickname":"Old","Nickname":"New"""")
        val now = records(stored)
        val draft = assertNotNull(now.edit(id(1)))
        assertEquals("New", draft.text("nickname"))

        val outcome = PlantFormSave.plan(draft.write("nickname", "Newer"), now, emptyList(), CollectionRole.Editor, context, false) { "" }
        val saved = assertIs<PlantFormOutcome.Save>(outcome).records.single { it.key == stored.key }.data

        assertEquals(mapOf("nickname" to JsonPrimitive("Newer")), saved.spellings("nickname"))
    }

    @Test
    fun aPlantTheLastSpellingSaysIsNotDeletedTakesActions() {
        val stored = plant(""""deletedAt":"$gone","DeletedAt":null""")
        assertNotNull(records(stored).edit(id(1)))
        assertNotNull(PlantStanding.read(stored, emptyList(), TimeZone.UTC))

        val saved = after(PlantAction.Favourite(true), stored)

        assertEquals(JsonPrimitive(true), saved["favourite"])
        assertEquals(mapOf("deletedAt" to JsonNull, "DeletedAt" to JsonNull), saved.spellings("deletedAt"))
    }

    @Test
    fun aPlantTheLastSpellingSaysIsDeletedTakesNone() {
        val stored = plant(""""deletedAt":null,"DeletedAt":"$gone"""")
        assertNull(records(stored).edit(id(1)))
        assertNull(PlantStanding.read(stored, emptyList(), TimeZone.UTC))
        assertEquals(PlantActionOutcome.Gone, PlantActionPlan.plan(PlantAction.Favourite(true), id(1), records(stored),
            CollectionRole.Editor, context, danish = false) { "a pot" })
    }

    @Test
    fun theNewTimeOfAPlantPassesEachStoredClockByItself() {
        val ahead = "2026-12-17T09:01:00Z"
        val far = "2099-01-01T00:00:00Z"
        for (fields in listOf(""""updatedAt":"$ahead","UpdatedAt":"$far"""", """"updatedAt":"$far","UpdatedAt":"$ahead"""")) {
            val saved = after(PlantAction.Favourite(true), plant(fields))
            assertEquals(saved.getValue("updatedAt"), saved.getValue("UpdatedAt"), fields)
            val stamp = Instant.parse(saved.getValue("updatedAt").jsonPrimitive.content)
            assertTrue(stamp > Instant.parse(ahead) && stamp < Instant.parse(far), fields)
        }
    }

    @Test
    fun aTypedReadTakesTheLastSpellingOfEveryField() {
        val reader = RecordReader(TimeZone.UTC)
        val back = plant(""""nickname":"Old","Nickname":"New","deletedAt":"$gone","DeletedAt":null""")
        assertEquals("New", assertNotNull(reader.decode<Plant>(back.data)).nickname)
        assertNull(reader.decode<Plant>(plant(""""deletedAt":null,"DeletedAt":"$gone"""").data))
        val photo = Json.parseToJsonElement(
            """{"id":"${id(2)}","subjectId":"${id(3)}","SubjectID":"${id(1)}","takenAt":"$gone"}""") as JsonObject
        assertEquals(id(1), assertNotNull(reader.decode<Photo>(photo)).subjectId)
    }

    @Test
    fun aPlantThatIsNotDeletedCanLeaveAndGetAPhoto() {
        val stored = plant(""""deletedAt":"$gone","DeletedAt":null""")
        val left = FullPlantFormWrites.setStatus(stored, buildJsonObject { put("status", "Sold") }, listOf(stored),
            CollectionRole.Editor, context)
        assertTrue(left.isNotEmpty())
        val photo = StoredPhoto(id(7), 10, 10, null, null, context.now)
        assertTrue(PhotoWrites(context, CollectionRole.Editor).add(stored, listOf(photo)).isNotEmpty())
    }

    @Test
    fun aCardShowsAPhotoThatTheLastSpellingSaysIsNotDeleted() = runTest {
        val store = TodayStore(Json.parseToJsonElement("""{"plants":[{"id":"${id(1)}","nickname":"A"}],"photos":[
            {"id":"${id(2)}","subjectId":"${id(1)}","takenAt":"$gone","deletedAt":"$gone","DeletedAt":null}]}""") as JsonObject)
        val plant = assertNotNull(RecordReader(TimeZone.UTC).decode<Plant>(plant(""""nickname":"A"""").data))
        // No cover is chosen, so the newest photo is shown
        val records = object : RecordStore by store {
            override suspend fun find(key: RecordKey): RawRecord? = null
        }
        assertEquals(mapOf(id(1) to id(2)), records.covers(store.space, listOf(plant), TimeZone.UTC) { throw it })
    }

    @Test
    fun thePickersReadABatchWithImportedNames() {
        val kinds = with(RecordKinds) { listOf(plants, propagations, places, pots, soilMixes, soilBatches, batchMixings, feeds, sellers, ownFields, growLights) }
        val rows = mapOf(
            "places" to """{"id":"${id(2)}","name":"Kitchen"}""",
            "propagations" to """{"id":"${id(3)}","Nickname":"Cutting","PlaceId":"${id(2)}","Traits":["Fast"],"CollectionNumber":"AB-1"}""",
        )
        val records = PlantFormRecords(space, TimeZone.UTC, kinds.associate { kind ->
            kind.name to listOfNotNull(rows[kind.name]?.let { RawRecord.read(space, kind.name, it) })
        }, null)

        val choices = records.choices("en")

        assertEquals(1, choices.rooms.single().propagations)
        assertEquals(listOf("Fast"), choices.traits)
        assertNotNull(choices.batches.single().number)
    }

    @Test
    fun aPickerReadsTheLastSpellingOfAPot() {
        val pot = """{"id":"${id(5)}","name":"Old","Name":"New","deletedAt":"$gone","DeletedAt":null}"""
        val choices = records(plant(""""nickname":"A""""), pot).choices("en")
        assertEquals(listOf("New"), choices.pots.map { it.name })
    }
}
