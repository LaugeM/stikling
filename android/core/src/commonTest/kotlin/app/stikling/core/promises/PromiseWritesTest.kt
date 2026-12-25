package app.stikling.core.promises

import app.stikling.core.storage.webField
import app.stikling.core.goldenVectors
import app.stikling.core.model.PromiseState
import app.stikling.core.model.SETTINGS_ID
import app.stikling.core.settings.SettingsWrites
import app.stikling.core.storage.*
import app.stikling.core.sync.CollectionRole
import app.stikling.core.sync.settingDefaults
import app.stikling.core.sync.wireJson
import app.stikling.core.today.RecordWrite
import app.stikling.core.today.WriteContext
import kotlinx.datetime.TimeZone
import kotlinx.datetime.UtcOffset
import kotlinx.datetime.asTimeZone
import kotlinx.serialization.json.*
import kotlin.test.*
import kotlin.time.Instant
import app.stikling.core.doubled
import app.stikling.core.respelled
import app.stikling.core.readAs

open class PromiseWritesTest {
    /** Whether the stored records have their fields spelled another way. */
    protected open val respelled = false

    /** A stored record as the vector has it, or spelled as a subclass says. */
    protected open fun spelled(row: JsonElement): JsonElement = row

    /** A record after a write to it. */
    protected open fun applied(row: RawRecord, edits: List<JsonEdit>): RawRecord = row.edit(edits)

    private val space = RecordSpace(RecordOwner.Collection, "synthetic")
    private val person = "abcdef00-1234-4567-89ab-000000000007"
    private val target = "abcdef00-1234-4567-89ab-000000000021"
    private val promiseId = "abcdef00-1234-4567-89ab-000000000101"

    @Test
    fun theActionsWriteTheSameRecordsAsTheService() {
        val cases = wireJson.parseToJsonElement(goldenVectors("promise-writes")).jsonObject.getValue("cases").jsonArray
        assertTrue(cases.size >= 45)
        for (c in cases.map { it.jsonObject }) {
            val name = c.getValue("name").jsonPrimitive.content
            val input = c.getValue("input").jsonObject
            val expected = c.getValue("expected").jsonObject
            val given = requireNotNull(input.text("person"))
            val personal = RecordSpace(RecordOwner.Person, given)
            val stored = input.getValue("stored").jsonObject
            val draft = input.getValue("draft").jsonObject
            val action = input.text("action")
            val ids = buildList {
                if (action == "create") add(requireNotNull(draft.text("id")))
                addAll(input.getValue("ids").jsonArray.map { it.jsonPrimitive.content })
            }
            var serial = 0
            val ctx = WriteContext(space, Instant.parse(requireNotNull(input.text("now"))),
                UtcOffset.parse(requireNotNull(input.text("offset"))).asTimeZone(), given) { ids[serial++] }
            val role = enumValueOf<CollectionRole>(requireNotNull(input.text("role")))
            fun rows(kind: String) = stored.getValue(kind).jsonArray.map { RawRecord.read(space, kind, spelled(it).toString()) }
            val promises = rows("promises")
            val subjects = listOf("plants", "propagations", "seedLots", "pollen").flatMap(::rows)
            val pref = stored["settings"]?.takeIf { it != JsonNull }?.let { RawRecord.read(personal, "settings", spelled(it).toString()) }
            val actions = PromiseWrites(ctx, role, PromiseRecords(promises, subjects))
            fun run(): List<RecordWrite> = when (action) {
                "create" -> actions.create(JsonObject(draft.filterKeys { it !in setOf("id", "createdAt", "updatedAt", "deletedAt") }))
                "edit" -> actions.edit(draft)
                "setState" -> actions.setState(draft, enumValueOf<PromiseState>(requireNotNull(input.text("state"))))
                "handOver" -> actions.handOver(draft, input.getValue("sold").jsonPrimitive.boolean).let {
                    assertEquals(expected["partial"]?.jsonPrimitive?.boolean ?: false, it.subjectFailed, name)
                    it.writes
                }
                "delete" -> actions.delete(requireNotNull(draft.text("id")))
                else -> error(name)
            }
            if (expected.getValue("refused").jsonPrimitive.boolean) {
                assertFailsWith<IllegalArgumentException>(name) { run() }
                continue
            }
            val current = (promises + subjects + listOfNotNull(pref)).associateBy { it.key }.toMutableMap()
            // The person's choice is written through the settings, so where the web writes it, the same is asked for here.
            val writes = run() + if (expected.getValue("settings").jsonArray.isEmpty()) emptyList() else listOf(
                SettingsWrites(WriteContext(personal, ctx.now, ctx.zone, given) { error(name) }, pref)
                    .setPromisesOnToday(true))
            val captured = mutableMapOf<String, MutableList<JsonObject>>()
            for ((i, write) in writes.withIndex()) {
                val row = when (write) {
                    is RecordWrite.New -> write.record
                    is RecordWrite.Edit -> applied(current.getValue(write.key), write.edits)
                }
                if (i == 0) assertEquals("promises", row.key.kind, name)
                assertEquals(if (row.key.kind == "settings") personal else space, row.key.space, name)
                val entries = captured.getOrPut(row.key.kind) { mutableListOf() }
                val next = expected.getValue(row.key.kind).jsonArray[entries.size].jsonObject
                if (write is RecordWrite.New && row.key.kind == "settings") {
                    // The web saves every field, the app only the one it turns on.
                    if (!respelled) assertEquals(listOf("id", "promisesOnToday", "createdAt", "updatedAt"), row.data.keys.toList(), name)
                    assertEquals(next, JsonObject(settingDefaults + (row.data.readAs(respelled) as JsonObject) + ("deletedAt" to JsonNull)), name)
                } else assertEquals(next, row.data.readAs(respelled), "$name: " + row.key.kind)
                if (!respelled && write is RecordWrite.New && row.key.kind != "settings") assertEquals(next.keys.toList(), row.data.keys.toList(), "$name: field order")
                entries.add(row.data)
                current[row.key] = row
            }
            for (kind in listOf("promises", "settings", "plants", "propagations", "timeline"))
                assertEquals(expected.getValue(kind).jsonArray.size, captured[kind]?.size ?: 0, "$name: $kind")
            assertEquals(ids.size, serial, name)
        }
    }

    // Other apps and older versions can have spelled a field with another letter case, and the card reads any of them.

    private fun storedPromise(of: String, more: String) = record("promises",
        """{"id":"$promiseId","of":"$of","subjectId":"$target","to":"Anna","madeOn":"2026-12-01","createdAt":"2026-12-01T00:00:00.0000000+00:00","updatedAt":"2026-12-01T00:00:00.0000000+00:00",$more}""")

    private fun subject(kind: String, more: String) = record(kind,
        """{"id":"$target","createdAt":"2026-12-01T00:00:00.0000000+00:00","updatedAt":"2026-12-01T00:00:00.0000000+00:00","deletedAt":null,$more}""")

    private fun writer(promises: List<RawRecord>, subjects: List<RawRecord>) =
        PromiseWrites(context(), CollectionRole.Editor, PromiseRecords(promises, subjects))

    private fun opened(promise: RawRecord) = promiseFieldNames(promise.data)

    private fun after(stored: RawRecord, writes: List<RecordWrite>) =
        writes.filterIsInstance<RecordWrite.Edit>().filter { it.key == stored.key }
            .fold(stored) { row, write -> row.edit(write.edits) }.data

    private fun create(subjects: List<RawRecord>, of: String, count: Int) =
        writer(emptyList(), subjects).create(buildJsonObject {
            put("of", of); put("subjectId", target); put("to", "Anna"); put("count", count)
            put("state", "Reserved"); put("madeOn", "2026-12-01")
        })

    @Test
    fun aHandOverReadsThePlantAndWhatSharesItsPotAsTheWebDoes() {
        val promise = storedPromise("Plant", """"state":"Reserved","deletedAt":null""")
        // The exact name holds what can't be read, and the spelling the pages read holds a value
        val plant = subject("plants", """"nickname":"Fern","status":"Active","potsTaken":{},"PotsTaken":"None","LeftTo":"Anna"""")
        val follower = record("plants", """{"id":"abcdef00-1234-4567-89ab-000000000022","Nickname":"Moss",
            "CreatedAt":"2026-12-01T00:00:00.0000000+00:00","updatedAt":"2026-12-01T00:00:00.0000000+00:00",
            "PottedWithPlantId":"$target","Status":"Active"}""")

        val result = writer(listOf(promise), listOf(plant, follower)).handOver(opened(promise), sold = false)

        val saved = after(follower, result.writes)
        assertEquals(JsonPrimitive("GivenAway"), saved.webField("status"))
        assertEquals(JsonPrimitive("Anna"), saved.webField("leftTo"))
    }

    @Test
    fun whatSharesThePotLeavesWithAPlantWhoseStatusIsStoredTwice() {
        val promise = storedPromise("Plant", """"state":"Reserved","deletedAt":null""")
        val follower = record("plants", """{"id":"abcdef00-1234-4567-89ab-000000000022","nickname":"Moss",
            "createdAt":"2026-12-01T00:00:00.0000000+00:00","updatedAt":"2026-12-01T00:00:00.0000000+00:00",
            "pottedWithPlantId":"$target","status":"Active"}""")

        for (status in listOf(""""status":"Active","Status":"Active"""", """"Status":"Active","status":"Active"""")) {
            val plant = subject("plants", """"nickname":"Fern",$status""")
            for (sold in listOf(false, true)) {
                val result = writer(listOf(promise), listOf(plant, follower)).handOver(opened(promise), sold)

                assertEquals(JsonPrimitive(if (sold) "Sold" else "GivenAway"),
                    after(follower, result.writes).webField("status"), "$status, sold $sold")
            }
        }
    }

    @Test
    fun aSaleKeepsThePriceStoredInAnotherLetterCase() {
        val promise = storedPromise("Plant", """"state":"Reserved","Price":150,"deletedAt":null""")
        val plant = subject("plants", """"nickname":"Fern","status":"Active"""")

        val result = writer(listOf(promise), listOf(plant)).handOver(opened(promise), sold = true)

        assertEquals("150", after(plant, result.writes).getValue("soldPrice").jsonPrimitive.content)
    }

    @Test
    fun aNoteStoredInAnotherLetterCaseCanBeCleared() {
        val promise = storedPromise("Plant", """"state":"Reserved","Note":"Old","deletedAt":null""")
        val plant = subject("plants", """"nickname":"Fern","status":"Active"""")

        val writes = writer(listOf(promise), listOf(plant))
            .edit(JsonObject(opened(promise) + ("note" to JsonNull)))

        val saved = after(promise, writes)
        assertEquals(JsonNull, saved["Note"])
        assertEquals(JsonNull, saved["note"])
    }

    @Test
    fun aStateStoredInAnotherLetterCaseIsReadAndChangedInBoth() {
        val promise = storedPromise("Plant", """"State":"Asked","deletedAt":null""")
        val plant = subject("plants", """"nickname":"Fern","status":"Active"""")

        val writes = writer(listOf(promise), listOf(plant)).setState(opened(promise), PromiseState.Dropped)

        val saved = after(promise, writes)
        assertEquals("Dropped", saved.getValue("State").jsonPrimitive.content)
        assertEquals("Dropped", saved.getValue("state").jsonPrimitive.content)
    }

    @Test
    fun deletingChangesEverySpellingOfTheDay() {
        val promise = storedPromise("Plant", """"state":"Reserved","DeletedAt":null""")

        val saved = after(promise, writer(listOf(promise), emptyList()).delete(promiseId))

        assertNotEquals(JsonNull, saved.getValue("DeletedAt"))
        assertEquals(saved["DeletedAt"], saved["deletedAt"])
    }

    @Test
    fun aBatchFieldStoredInAnotherLetterCaseIsChangedToo() {
        val promise = storedPromise("Propagation", """"state":"Reserved","count":2,"deletedAt":null""")
        val batch = subject("propagations",
            """"nickname":"Cuttings","stage":"Rooted","initialCount":5,"pottedUpCount":0,"failedCount":0,"givenAwayCount":0,"remainingCount":5,"startedOn":"2026-12-01","SpareCount":4""")

        val result = writer(listOf(promise), listOf(batch)).handOver(opened(promise), sold = false)

        assertEquals("2", after(batch, result.writes).getValue("SpareCount").jsonPrimitive.content)
    }

    @Test
    fun aUsedUpDayStoredInAnotherLetterCaseCounts() {
        val lot = subject("seedLots", """"UsedUpOn":"2026-12-10"""")
        assertFailsWith<PromiseRefused.UsedUp> { create(listOf(lot), "SeedLot", 1) }
    }

    @Test
    fun anAmountStoredInAnotherLetterCaseLimitsAReservation() {
        val lot = subject("seedLots", """"Amount":2,"AmountUnit":"Seeds"""")
        assertFailsWith<PromiseRefused.TooMany> { create(listOf(lot), "SeedLot", 3) }
    }

    @Test
    fun aPlantStatusStoredInAnotherLetterCaseCounts() {
        val plant = subject("plants", """"nickname":"Fern","Status":"Sold"""")

        assertFailsWith<PromiseRefused.UsedUp> { create(listOf(plant), "Plant", 1) }
    }

    @Test
    fun handOverReadsAndChangesThePlantsInThePotWhateverTheLetterCase() {
        val promise = storedPromise("Plant", """"state":"Reserved","deletedAt":null""")
        val host = subject("plants", """"nickname":"Fern","Status":"Active"""")
        fun potted(n: Int, status: String) = record("plants",
            """{"id":"abcdef00-1234-4567-89ab-00000000003$n","nickname":"Moss","pottedWithPlantId":"$target","Status":"$status","createdAt":"2026-12-01T00:00:00.0000000+00:00","updatedAt":"2026-12-01T00:00:00.0000000+00:00","deletedAt":null}""")
        val there = potted(1, "Active")
        val dead = potted(2, "Died")

        val result = writer(listOf(promise), listOf(host, there, dead)).handOver(opened(promise), sold = false)

        for (plant in listOf(host, there)) {
            val saved = after(plant, result.writes)
            assertEquals("GivenAway", saved.getValue("Status").jsonPrimitive.content)
            assertEquals("GivenAway", saved.getValue("status").jsonPrimitive.content)
        }
        assertEquals(dead.data, after(dead, result.writes))
    }

    @Test
    fun handOverLeavesAPlantInThePotWithAnUnknownStatus() {
        val promise = storedPromise("Plant", """"state":"Reserved","deletedAt":null""")
        val host = subject("plants", """"nickname":"Fern","status":"Active"""")
        val potted = record("plants",
            """{"id":"abcdef00-1234-4567-89ab-000000000031","nickname":"Moss","pottedWithPlantId":"$target","status":99,"createdAt":"2026-12-01T00:00:00.0000000+00:00","updatedAt":"2026-12-01T00:00:00.0000000+00:00","deletedAt":null}""")

        val result = writer(listOf(promise), listOf(host, potted)).handOver(opened(promise), sold = false)

        assertEquals("GivenAway", after(host, result.writes).getValue("status").jsonPrimitive.content)
        assertEquals(potted.data, after(potted, result.writes))
    }

    @Test
    fun aNewPromiseWritesNothingButThePromise() {
        val plant = subject("plants", """"nickname":"Fern","status":"Active"""")

        assertEquals(listOf("promises"), create(listOf(plant), "Plant", 1).map { (it as RecordWrite.New).record.key.kind })
    }

    @Test
    fun countsStoredInAnotherLetterCaseAreReadBeforeTheyAreWritten() {
        val batch = subject("propagations",
            """"nickname":"Cuttings","stage":"Rooted","InitialCount":9,"PottedUpCount":1,"GivenAwayCount":4,"SpareCount":3,"startedOn":"2026-12-01"""")
        val promise = storedPromise("Propagation", """"state":"Reserved","count":2""")

        val result = writer(listOf(promise), listOf(batch)).handOver(opened(promise), sold = false)

        assertEquals(false, result.subjectFailed)
        val after = after(batch, result.writes)
        assertEquals("6", after.getValue("GivenAwayCount").jsonPrimitive.content)
        assertEquals("6", after.getValue("givenAwayCount").jsonPrimitive.content)
        assertEquals("1", after.getValue("SpareCount").jsonPrimitive.content)
    }

    @Test
    fun whatIsLeftOfABatchCountsFieldsInAnotherLetterCase() {
        val batch = subject("propagations",
            """"stage":"Rooted","InitialCount":5,"GivenAwayCount":4,"startedOn":"2026-12-01"""")

        assertEquals(1, assertFailsWith<PromiseRefused.TooMany> { create(listOf(batch), "Propagation", 2) }.left)
    }

    @Test
    fun aDayAfterTodayIsRefusedAsOne() {
        val plant = subject("plants", """"nickname":"Fern","status":"Active"""")

        assertFailsWith<PromiseRefused.Future> {
            writer(emptyList(), listOf(plant)).create(buildJsonObject {
                put("of", "Plant"); put("subjectId", target); put("to", "Anna")
                put("state", "Reserved"); put("madeOn", "2026-12-19")
            })
        }
    }

    private fun record(kind: String, data: String, scope: RecordSpace = space) = RawRecord.read(scope, kind, data)
    private fun context() = WriteContext(space, Instant.parse("2026-12-18T07:15:42Z"), TimeZone.UTC, person) { promiseId }
    private fun form() = buildJsonObject {
        put("of", "SeedLot"); put("subjectId", target); put("to", "Rae"); put("madeOn", "2026-12-18")
        put("state", "Reserved"); put("count", 3)
    }

    @Test
    fun editingACompletelyAbsentPromiseCannotCreateIt() {
        val lot = record("seedLots", """{"id":"$target","amount":8}""")
        val actions = PromiseWrites(context(), CollectionRole.Editor, PromiseRecords(emptyList(), listOf(lot)))
        val draft = JsonObject(form() + ("id" to JsonPrimitive(promiseId)))
        assertFailsWith<IllegalArgumentException> { actions.edit(draft) }
    }

    @Test
    fun aRestoredPromiseIsStampedPastADeletionFromAClockThatIsAhead() {
        val gone = "2026-12-18T07:18:00Z"
        val lot = record("seedLots", """{"id":"$target","amount":8}""")
        val old = record("promises", """{"id":"$promiseId","updatedAt":"$gone","deletedAt":"$gone"}""")
        val draft = JsonObject(form() + mapOf("id" to JsonPrimitive(promiseId), "updatedAt" to JsonPrimitive("2026-12-17T07:00:00Z")))
        val write = PromiseWrites(context(), CollectionRole.Editor, PromiseRecords(listOf(old), listOf(lot))).edit(draft).first()
        val row = old.edit((write as RecordWrite.Edit).edits).data
        assertEquals(JsonNull, row["deletedAt"])
        assertTrue(Instant.parse(row.getValue("updatedAt").jsonPrimitive.content) > Instant.parse(gone))
    }

    @Test
    fun roundingRetainsDecimalDigitsOnBothSidesOfHalfASeed() {
        for ((amount, fits) in listOf("2.4999999999999999999999999" to false, "2.5" to false,
            "2.5000000000000000000000001" to true, "3.5" to true)) {
            val lot = record("seedLots", """{"id":"$target","amount":$amount}""")
            val action = PromiseWrites(context(), CollectionRole.Editor, PromiseRecords(emptyList(), listOf(lot)))
            if (fits) assertEquals(1, action.create(form()).size) else assertFailsWith<IllegalArgumentException> { action.create(form()) }
        }
    }

    @Test
    fun anUnreadableRecordCannotSilentlyChangeTheAvailableQuantity() {
        val lot = record("seedLots", """{"id":"$target","amount":3}""")
        val malformed = record("promises", """{"id":"abcdef00-1234-4567-89ab-000000000102","of":"SeedLot","subjectId":"$target","count":{}}""")
        val action = PromiseWrites(context(), CollectionRole.Editor, PromiseRecords(listOf(malformed), listOf(lot)))
        assertFailsWith<IllegalArgumentException> { action.create(form()) }
    }
    @Test
    fun droppingAPromiseKeepsAnUnquotedPriceThatRoundsToAWebDecimal() {
        val price = "2.50000000000000000000000000000001"
        val promise = storedPromise("Plant", """"state":"Reserved","price":$price""")
        val result = writer(listOf(promise), emptyList()).setState(opened(promise), PromiseState.Dropped)
        val row = after(promise, result)
        assertEquals(JsonPrimitive("Dropped"), row["state"])
        assertEquals(promise.data["price"], row["price"])
        assertEquals(price, row.getValue("price").jsonPrimitive.content)
        assertFalse(row.getValue("price").jsonPrimitive.isString)
    }

    @Test
    fun aStoredWebDecimalCannotKeepAPromiseFromBeingDropped() {
        for (price in listOf("+2.50", ".75", "2.50000000000000000000000000000001")) {
            val promise = storedPromise("Plant", """"state":"Reserved","price":"$price"""")
            val result = writer(listOf(promise), emptyList()).setState(opened(promise), PromiseState.Dropped)
            val row = after(promise, result)
            assertEquals(JsonPrimitive("Dropped"), row["state"])
            assertEquals(JsonPrimitive(price), row["price"])
        }
    }

}

class RespelledPromiseWritesTest : PromiseWritesTest() {
    override val respelled = true
    override fun spelled(row: JsonElement) = row.respelled()
}

/** The same vectors with every field under two spellings, as a record can be after an older client wrote to it. */
open class DoubledPromiseWritesTest : PromiseWritesTest() {
    override val respelled = true
    override fun spelled(row: JsonElement) = row.doubled(otherFirst = false)
    override fun applied(row: RawRecord, edits: List<JsonEdit>) = row.editToSave(edits)
}

class DoubledOtherFirstPromiseWritesTest : DoubledPromiseWritesTest() {
    override fun spelled(row: JsonElement) = row.doubled(otherFirst = true)
}
