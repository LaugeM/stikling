package app.stikling.core.storage

import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

class RawRecordTest {
    private val id = "550e8400-e29b-41d4-a716-446655440000"
    private val collection = RecordSpace(RecordOwner.Collection, "local")
    private val person = RecordSpace(RecordOwner.Person, "member-2")

    private val input = """
        {
          "id": "$id",
          "updatedAt": "2026-03-16T18:24:09Z",
          "name": "Fern",
          "explicitNull": null,
          "future": {"number": 123456789012345678901234567890.00001,"notice": {"colour": "green"}},
          "history":[{"note":"first","futureEnum":"unrecognised","metadata":{"origin":"example"}},null,{"after":true}]
        }
    """.trimIndent()

    private fun field(name: String) = JsonStep.Field(name)
    private fun at(index: Int) = JsonStep.Element(index)

    @Test
    fun oneSpellingIsTheOneTheAppWritesWhenTheRecordHasIt() {
        val both = RawRecord.read(collection, "plants", """{"id":"$id","status":"Active","Status":"Active"}""")
        assertEquals(setOf("id", "status"), both.editToSave(both.data.setInOneSpelling("status", JsonPrimitive("Died"))).data.keys)
        val imported = RawRecord.read(collection, "plants", """{"id":"$id","STATUS":"Active"}""")
        assertEquals(JsonPrimitive("Died"), imported.editToSave(imported.data.setInOneSpelling("status", JsonPrimitive("Died"))).data["STATUS"])
    }

    @Test
    fun editingACapitalisedLinkKeepsTheNameReadBySync() {
        for (name in listOf("subjectId", "parentPlantId", "fromPropagationId", "createdBy", "kind", "createdAt")) {
            val alias = name.replaceFirstChar { it.uppercaseChar() }
            val row = RawRecord.read(collection, "plants", """{"id":"$id","$name":null,"$alias":null}""")
            val saved = row.editToSave(listOf(set(alias, "new"))).data
            assertEquals(JsonPrimitive("new"), saved[name], name)
            assertEquals(saved[name], saved.webField(name))
        }
    }

    @Test
    fun acceptsEveryExistingKindAndOpaqueFutureKindsWithoutConvertingPayloads() {
        // Mirrors the order and names in Stikling.Core.Sync.RecordKinds, including person settings.
        val kinds = """
            plants propagations propagationCareLogs timeline photos careLogs pestCases pestTreatments pots
            soilMixes products feeds treatmentRecipes places putOffs growLights receivedHistories awayStretches
            sitterSheets floweringMarks problems problemUpdates wishes sellers ownCareKinds ownFields
            careIntervals treatmentPlans orders orderItems leaves photoMarks supplies supplyEntries
            shoppingItems measurements ownMeasureKinds photoMarkups placeReadings nameNotes files crosses
            seedLots pollen soilBatches batchMixings feedMixings savedViews stocktakeEntries germinationTests
            promises nameChecks settings
        """.trimIndent().split(Regex("\\s+"))
        assertEquals(53, kinds.toSet().size)
        for (kind in kinds + "futureNativeKind") {
            val space = if (kind == "settings") person else collection
            val record = RawRecord.read(space, kind, input)
            assertEquals(RecordKey(space, kind, id), record.key)
            assertEquals(input, record.json)
        }
    }

    @Test
    fun keepsIdsScopedAndNormalisesOnlyTheLookupKey() {
        val originalId = id.uppercase()
        val record = RawRecord.read(collection, "plants", """{"id":"$originalId","nickname":"Fern"}""")

        assertEquals(id, record.key.id)
        assertEquals(originalId, record.data.getValue("id").jsonPrimitive.content)
        assertNotEquals(record.key, RawRecord.read(person, "plants", record.json).key)
        assertNotEquals(record.key, RawRecord.read(collection, "futureKind", record.json).key)
    }

    @Test
    fun anEditPreservesUnknownTopLevelFieldsNestedFieldsAndOtherArrayEntries() {
        val before = RawRecord.read(collection, "futureKind", input)
        val edited = before.edit(
            listOf(
                JsonEdit.Set(listOf(field("name")), JsonPrimitive("New fern")),
                JsonEdit.Set(listOf(field("history"), at(0), field("note")), JsonPrimitive("changed")),
            ),
        )

        val beforeHistory = before.data.getValue("history").jsonArray
        val afterHistory = edited.data.getValue("history").jsonArray
        assertEquals(before.key, edited.key)
        assertEquals(input, before.json)
        assertEquals("Fern", before.data.getValue("name").jsonPrimitive.content)
        assertEquals("New fern", edited.data.getValue("name").jsonPrimitive.content)
        assertEquals("changed", afterHistory[0].jsonObject.getValue("note").jsonPrimitive.content)
        assertEquals(beforeHistory[0].jsonObject.getValue("futureEnum"), afterHistory[0].jsonObject.getValue("futureEnum"))
        assertEquals(beforeHistory[0].jsonObject.getValue("metadata"), afterHistory[0].jsonObject.getValue("metadata"))
        assertEquals(beforeHistory.drop(1), afterHistory.drop(1))
        assertEquals(before.data.getValue("future"), edited.data.getValue("future"))
        assertEquals(before.data.getValue("updatedAt"), edited.data.getValue("updatedAt"))
    }

    @Test
    fun missingExplicitNullAndAnEmptyValueAreDistinct() {
        val before = RawRecord.read(collection, "plants", input)
        assertFalse(before.data.containsKey("notYetSet"))
        assertEquals(JsonNull, before.data["explicitNull"])

        val changed = before.edit(
            listOf(
                JsonEdit.Set(listOf(field("notYetSet")), JsonNull),
                JsonEdit.Set(listOf(field("blank")), JsonPrimitive("")),
                JsonEdit.Remove(listOf(field("explicitNull"))),
            ),
        )
        assertTrue(changed.data.containsKey("notYetSet"))
        assertEquals(JsonNull, changed.data["notYetSet"])
        assertEquals("", changed.data.getValue("blank").jsonPrimitive.content)
        assertFalse(changed.data.containsKey("explicitNull"))
        assertTrue(before.data.containsKey("explicitNull"))
    }

    @Test
    fun typedPathsTreatMemberNamesLiterallyAndCanRemoveArrayElementsDeliberately() {
        val before = RawRecord.read(collection, "plants", """{"id":"$id","a.b":{"0":["first","middle","last"]},"":["keep"]}""")
        val edited = before.edit(listOf(JsonEdit.Remove(listOf(field("a.b"), field("0"), at(1)))))
        assertEquals(JsonArray(listOf(JsonPrimitive("first"), JsonPrimitive("last"))), edited.data.getValue("a.b").jsonObject["0"])
        assertEquals(before.data[""], edited.data[""])
    }

    @Test
    fun invalidPathsFailWithoutCreatingParentsCoercingObjectsOrLeavingHalfAnEdit() {
        val before = RawRecord.read(collection, "plants", input)
        val paths = listOf(
            emptyList(),
            listOf(field("id")),
            listOf(field("missing"), field("child")),
            listOf(field("explicitNull"), field("child")),
            listOf(field("name"), field("child")),
            listOf(field("history"), at(-1)),
            listOf(field("history"), at(3)),
            listOf(field("history"), field("0")),
        )

        for (path in paths) {
            assertFailsWith<IllegalArgumentException>(path.toString()) {
                before.edit(listOf(JsonEdit.Set(listOf(field("name")), JsonPrimitive("first edit")), JsonEdit.Set(path, JsonNull)))
            }
            assertEquals(input, before.json)
        }
    }

    @Test
    fun noOpEditsKeepTheOriginalJsonVerbatim() {
        val before = RawRecord.read(collection, "plants", input)
        val edited = before.edit(
            listOf(
                JsonEdit.Set(listOf(field("name")), JsonPrimitive("Fern")),
                JsonEdit.Remove(listOf(field("absent"))),
            ),
        )
        assertSame(before, edited)
        assertEquals(input, edited.json)
    }

    private fun dates(json: String, vararg edits: JsonEdit) =
        RawRecord.read(collection, "plants", """{"id":"$id",$json}""").editToSave(edits.toList()).data
            .filterKeys { it.lowercase() in setOf("updatedat", "deletedat") }
            .mapValues { (it.value as? JsonPrimitive)?.takeUnless { value -> value is JsonNull }?.content }

    private fun set(name: String, value: String?) = JsonEdit.Set(listOf(field(name)), JsonPrimitive(value))

    @Test
    fun aSaveGivesSyncTheSameDatesAsThePages() {
        // The pages read the last spelling, so this one is not deleted
        assertEquals(mapOf("deletedAt" to null, "DeletedAt" to null, "updatedAt" to "new"),
            dates(""""deletedAt":"old","DeletedAt":null""", set("name", "Fern"), set("updatedAt", "new")))
        assertEquals(mapOf("DeletedAt" to "new", "deletedAt" to "new"),
            dates(""""DeletedAt":null""", set("DeletedAt", "new")))
        assertEquals(mapOf("updatedAt" to "new", "UpdatedAt" to "new"),
            dates(""""updatedAt":"old","UpdatedAt":"older"""", set("updatedAt", "new")))
        assertEquals(mapOf("UpdatedAt" to "new", "updatedAt" to "new"), dates(""""updatedAt":"old","UpdatedAt":"older"""",
            JsonEdit.Remove(listOf(field("updatedAt"))), set("UpdatedAt", "new")))
    }

    @Test
    fun aSaveKeepsOneSpellingOfEachEditedField() {
        fun saved(json: String, vararg edits: JsonEdit) =
            RawRecord.read(collection, "plants", """{"id":"$id",$json}""").editToSave(edits.toList()).data - "id"
        fun names(vararg pairs: Pair<String, String>) = pairs.associate { (name, value) -> name to JsonPrimitive(value) }

        assertEquals(names("name" to "Ivy"), saved(""""name":"Fern","Name":"Hoya"""", set("name", "Ivy")))
        // The exact name says it already, and the pages read the other one
        assertEquals(names("name" to "Ivy"), saved(""""name":"Ivy","Name":"Hoya"""", set("name", "Ivy")))
        // A spelling the save takes away stays away
        assertEquals(names("Name" to "Ivy"), saved(""""name":"Fern","Name":"Hoya"""",
            JsonEdit.Remove(listOf(field("name"))), set("Name", "Ivy")))
    }

    @Test
    fun webFieldMatchesWithoutRegardToCaseAndLastSpellingWins() {
        val exact = RawRecord.read(collection, "plants", """{"id":"$id","name":"Fern"}""").data
        assertEquals(JsonPrimitive("Fern"), exact.webField("name"))
        assertEquals(JsonPrimitive("Fern"), exact.webField("NAME"))
        assertNull(exact.webField("missing"))

        val lowerThenUpper = RawRecord.read(collection, "plants", """{"id":"$id","name":"first","Name":"second"}""").data
        val upperThenLower = RawRecord.read(collection, "plants", """{"id":"$id","Name":"first","name":"second"}""").data
        assertEquals(JsonPrimitive("second"), lowerThenUpper.webField("name"))
        assertEquals(JsonPrimitive("second"), upperThenLower.webField("name"))

        val clearedByNull = RawRecord.read(collection, "plants", """{"id":"$id","deletedAt":"2026-03-16T18:24:09Z","DeletedAt":null}""").data
        val restoredOverNull = RawRecord.read(collection, "plants", """{"id":"$id","DeletedAt":null,"deletedAt":"2026-03-16T18:24:09Z"}""").data
        assertEquals(JsonNull, clearedByNull.webField("deletedAt"))
        assertEquals(JsonPrimitive("2026-03-16T18:24:09Z"), restoredOverNull.webField("deletedAt"))
    }

    @Test
    fun aSaveAddsNothingToARecordWithOnlyTheExactNames() {
        val record = RawRecord.read(collection, "plants", """{"id":"$id","Name":"Fern","updatedAt":"old"}""")
        val edits = listOf(set("Name", "Ivy"), set("updatedAt", "new"))
        assertEquals(record.edit(edits), record.editToSave(edits))
        assertEquals("""{"id":"$id","Name":"Ivy","updatedAt":"new"}""", record.editToSave(edits).json)

        val odd = RawRecord.read(collection, "plants", """{"id":"$id","UpdatedAt":"old"}""")
        assertSame(odd, odd.editToSave(emptyList()))
        assertSame(odd, odd.editToSave(listOf(set("UpdatedAt", "old"))))
    }

    @Test
    fun invalidRootsKeysAndIdSpellingsAreNotStoreable() {
        for (json in listOf("[]", "null", """{"id":null}""", """{"id":"0"}""", """{"id":"00000000-0000-0000-0000-000000000000"}""")) {
            assertFailsWith<IllegalArgumentException>(json) { RawRecord.read(collection, "plants", json) }
        }
        assertFailsWith<IllegalArgumentException> { RawRecord.read(collection, "", input) }
        assertFailsWith<SerializationException> { RawRecord.read(collection, "plants", "{") }
    }

    @Test
    fun constructsAnExplicitNewObjectWithoutDisclosingItsMutableInput() {
        val before = RawRecord.read(collection, "plants", input)
        val fields = mutableMapOf("new" to JsonPrimitive("known"))
        val edited = before.edit(listOf(JsonEdit.Set(listOf(field("field")), JsonObject(fields))))
        fields.clear()

        assertNull(before.data["field"])
        assertEquals("known", edited.data.getValue("field").jsonObject.getValue("new").jsonPrimitive.content)
    }

    @Test
    fun equalityUsesTheKeyAndExactJsonText() {
        val json = """{"id":"$id","name":"Fern"}"""
        val record = RawRecord.read(collection, "plants", json)
        val equal = RawRecord.read(collection, "plants", json)
        val differentJson = RawRecord.read(
            collection, "plants", """{"id":"$id", "name":"Fern"}""",
        )
        val differentKey = RawRecord.read(collection, "propagations", json)

        assertEquals(record, equal)
        assertEquals(record.hashCode(), equal.hashCode())
        assertEquals(record.data, differentJson.data)
        assertNotEquals(record, differentJson)
        assertNotEquals(record, differentKey)
        assertEquals("RawRecord(key=${record.key})", record.toString())
    }

    @Test
    fun aSpaceHashesTheSameInEveryProcess() {
        // Written out, so a hash that changes between two starts of the app is seen
        assertEquals(443162553, RecordSpace(RecordOwner.Collection, "person-1").hashCode())
        assertEquals(443162584, RecordSpace(RecordOwner.Person, "person-1").hashCode())
    }
}
