package app.stikling.core.feeds

import app.stikling.core.goldenVectors
import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.RecordOwner
import app.stikling.core.storage.RecordSpace
import app.stikling.core.sync.CollectionRole
import app.stikling.core.sync.wireJson
import app.stikling.core.today.RecordWrite
import app.stikling.core.today.WriteContext
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.*
import kotlin.test.*
import kotlin.time.Instant

class SoilBatchWritesTest {
    private val space = RecordSpace(RecordOwner.Collection, "soil-test")
    private val target = "abcdef00-1234-4567-89ab-000000000003"
    private val day = LocalDate(2026, 11, 1)
    private val context = WriteContext(space, Instant.parse("2026-11-01T22:30:00Z"), TimeZone.UTC, null) { target }
    private fun JsonObject.s(k: String) = getValue(k).jsonPrimitive.content
    private fun row(kind: String, data: JsonElement) = RawRecord.read(space, kind, data.toString())
    private fun sample(kind: String, vararg fields: Pair<String, JsonElement>) =
        row(kind, JsonObject(mapOf("id" to JsonPrimitive(target), *fields)))

    @Test
    fun eachActionMatchesTheOrderedWritesOfTheSoilBatchService() {
        val cases = wireJson.parseToJsonElement(goldenVectors("soil-batch-writes")).jsonObject.getValue("cases").jsonArray
        assertEquals(24, cases.size)
        for (c in cases.map { it.jsonObject }) {
            val label = c.s("name")
            val input = c.getValue("input").jsonObject
            val expected = c.getValue("expected").jsonObject
            val op = input.s("op")
            val ids = input.getValue("ids").jsonArray.map { it.jsonPrimitive.content }
            val fresh = (if (op == "top") ids.drop(1) else ids).iterator()
            val actions = SoilBatchWrites(context.copy(now = Instant.parse(input.s("now")), newId = { fresh.next() }), CollectionRole.Editor)
            fun list(kind: String, field: String) = input.getValue(field).jsonArray.map { row(kind, it) }
            val batches = list("soilBatches", "batches")
            val mixings = list("batchMixings", "mixings")
            val entries = list("supplyEntries", "entries")
            val batchId = input.s("batchId")
            val mixingId = input.s("mixingId")
            val batch = batches.singleOrNull { it.key.id == batchId }
            val mixing = mixings.singleOrNull { it.key.id == mixingId }
            val source = (batches + mixings + entries).associateBy { it.key }
            val amount = input.getValue("amount").jsonPrimitive
            val on = LocalDate.parse(input.s("day"))
            val writes = try {
                when (op) {
                    "mix" -> actions.mix(row("soilMixes", input.getValue("mix")), amount, on)
                    "top" -> actions.topUp(batchId, amount, on, batch)
                    "set" -> listOfNotNull(actions.setUsedUp(requireNotNull(batch), input.getValue("usedUp").jsonPrimitive.boolean))
                    "removeMixing" -> actions.deleteMixing(mixingId, mixing, entries)
                    "removeBatch" -> actions.deleteBatch(batchId, batch, mixings, entries)
                    else -> error(op)
                }
            } catch (e: IllegalArgumentException) {
                assertTrue(expected.getValue("refused").jsonPrimitive.boolean, "$label: ${e.message}")
                assertTrue(expected.getValue("rows").jsonArray.isEmpty(), label)
                continue
            }
            assertFalse(expected.getValue("refused").jsonPrimitive.boolean, label)
            val rows = expected.getValue("rows").jsonArray
            assertEquals(rows.size, writes.size, label)
            for ((w, r) in writes.zip(rows)) {
                val actual = when (w) {
                    is RecordWrite.New -> w.record
                    is RecordWrite.Edit -> source.getValue(w.key).edit(w.edits)
                }
                val record = r.jsonObject.getValue("record").jsonObject
                assertEquals(r.jsonObject.s("kind"), actual.key.kind, label)
                assertEquals(record, actual.data, label)
                if (w is RecordWrite.New) assertEquals(record.keys.toList(), actual.data.keys.toList(), label)
            }
        }
    }

    @Test
    fun editsKeepUnknownDataAndUseTheLocalDayAndStoredFieldNames() {
        val now = context.copy(zone = TimeZone.of("+03:00"))
        val actions = SoilBatchWrites(now, CollectionRole.Editor)
        val old = sample("soilBatches", "UsedUpOn" to JsonNull, "future" to JsonArray(listOf(JsonPrimitive("ø"))))
        val changed = old.edit(assertNotNull(actions.setUsedUp(old, true)).edits)
        assertEquals(JsonPrimitive("2026-11-02"), changed.data["UsedUpOn"])
        assertFalse("usedUpOn" in changed.data)
        val writes = actions.topUp(target.uppercase(), JsonPrimitive("+0.25"), day, changed)
        val reopened = changed.edit((writes.last() as RecordWrite.Edit).edits)
        assertEquals(JsonNull, reopened.data["UsedUpOn"])
        assertEquals(old.data["future"], reopened.data["future"])
    }

    @Test
    fun whatTheServerHasAsDeletedIsNotDeletedAgain() {
        val actions = SoilBatchWrites(context, CollectionRole.Editor)
        val gone = JsonPrimitive("2026-11-01T00:00:00Z")
        val batch = sample("soilBatches", "deletedAt" to gone, "DeletedAt" to JsonNull)
        val mixing = sample("batchMixings", "batchId" to JsonPrimitive(target), "deletedAt" to gone, "DeletedAt" to JsonNull)
        assertTrue(actions.deleteBatch(target, batch, listOf(mixing), emptyList()).isEmpty())
    }

    @Test
    fun aMissingBatchLinkHasTheDefaultGuidAndCanStillBeCleanedUp() {
        val actions = SoilBatchWrites(context, CollectionRole.Editor)
        val empty = "00000000-0000-0000-0000-000000000000"
        val mixing = sample("batchMixings")
        val created = actions.topUp(empty, JsonPrimitive(1), day, null).single() as RecordWrite.New
        assertEquals(JsonPrimitive(empty), created.record.data["batchId"])
        val deleted = actions.deleteBatch(empty, null, listOf(mixing), emptyList()).single() as RecordWrite.Edit
        assertEquals(mixing.key, deleted.key)
    }

    @Test
    fun badOrForeignInputsCannotProduceSilentPartialResults() {
        val actions = SoilBatchWrites(context, CollectionRole.Editor)
        assertFailsWith<IllegalArgumentException> { actions.topUp(target, JsonPrimitive(1), day,
            sample("soilBatches", "UsedUpOn" to JsonPrimitive("not a date"))) }
        assertFailsWith<IllegalArgumentException> { actions.deleteBatch(target, null,
            listOf(sample("batchMixings", "BatchId" to JsonNull)), emptyList()) }
        val foreign = RawRecord.read(RecordSpace(RecordOwner.Collection, "other"), "soilBatches", """{"id":"$target"}""")
        assertFailsWith<IllegalArgumentException> { actions.topUp(target, JsonPrimitive(1), day, foreign) }
    }

    @Test
    fun damagedStoredRowsCannotProduceWritesWhenTheWebCannotReadThem() {
        val actions = SoilBatchWrites(context, CollectionRole.Editor)
        val cases = wireJson.parseToJsonElement(goldenVectors("soil-batch-read-inputs")).jsonObject.getValue("cases").jsonArray
        val mismatches = mutableListOf<String>()
        for (c in cases.map { it.jsonObject }) {
            val input = c.getValue("input").jsonObject
            val kind = input.s("kind")
            val raw = input.getValue("raw").jsonObject
            val linked = when (kind) {
                "batchMixings" -> mapOf("batchId" to JsonPrimitive(target))
                "supplyEntries" -> mapOf("usedForId" to JsonPrimitive(target))
                else -> emptyMap()
            }
            val record = row(kind, JsonObject(raw + linked))
            val batch = sample("soilBatches")
            val mixing = sample("batchMixings", "batchId" to JsonPrimitive(target))
            val entry = sample("supplyEntries", "usedForId" to JsonPrimitive(target))
            fun probe(action: String, run: () -> Unit) {
                val readable = try { run(); true } catch (_: IllegalArgumentException) { false }
                if (readable != c.getValue("expected").jsonObject.getValue("readable").jsonPrimitive.boolean)
                    mismatches.add(c.s("name") + " / " + action)
            }
            when (kind) {
                "soilBatches" -> {
                    for (spent in listOf(false, true)) probe("set " + spent) { actions.setUsedUp(record, spent) }
                    probe("top up") { actions.topUp(target, JsonPrimitive(1), day, record) }
                    probe("delete") { actions.deleteBatch(target, record, listOf(mixing), listOf(entry)) }
                }
                "batchMixings" -> {
                    probe("delete mixing") { actions.deleteMixing(target, record, listOf(entry)) }
                    probe("delete batch") { actions.deleteBatch(target, batch, listOf(record), listOf(entry)) }
                }
                "supplyEntries" -> {
                    probe("delete mixing") { actions.deleteMixing(target, mixing, listOf(record)) }
                    probe("delete batch") { actions.deleteBatch(target, batch, listOf(mixing), listOf(record)) }
                }
                "soilMixes" -> probe("mix") { actions.mix(record, JsonPrimitive(1), day) }
                else -> error(kind)
            }
        }
        assertEquals(emptyList(), mismatches, "Actions must agree with the typed C# input boundary")
    }

    @Test
    fun deletingABatchReadsTheMixingListButOnlyReadsStockWhenNeeded() {
        val actions = SoilBatchWrites(context, CollectionRole.Editor)
        val unrelated = "abcdef00-1234-4567-89ab-000000000004"
        val invalidMixing = sample("batchMixings", "batchId" to JsonPrimitive(unrelated), "litres" to JsonNull)
        val invalidStock = sample("supplyEntries", "usedForId" to JsonPrimitive(unrelated), "amount" to JsonArray(emptyList()))
        val batch = sample("soilBatches")
        assertFailsWith<IllegalArgumentException> { actions.deleteBatch(target, batch, listOf(invalidMixing), emptyList()) }
        assertEquals(batch.key, (actions.deleteBatch(target, batch, emptyList(), listOf(invalidStock)).single() as RecordWrite.Edit).key)
        val validMixing = sample("batchMixings", "batchId" to JsonPrimitive(target))
        assertFailsWith<IllegalArgumentException> { actions.deleteBatch(target, batch, listOf(validMixing), listOf(invalidStock)) }
    }

    @Test
    fun neitherViewersNorHelpersCanChangeSoilBatches() {
        for (role in listOf(CollectionRole.Viewer, CollectionRole.Helper)) {
            val actions = SoilBatchWrites(context, role)
            assertFailsWith<IllegalArgumentException> { actions.mix(sample("soilMixes"), JsonPrimitive(1), day) }
            assertFailsWith<IllegalArgumentException> { actions.topUp(target, JsonPrimitive(1), day, null) }
            assertFailsWith<IllegalArgumentException> { actions.setUsedUp(sample("soilBatches"), true) }
            assertFailsWith<IllegalArgumentException> { actions.deleteMixing(target, null, emptyList()) }
            assertFailsWith<IllegalArgumentException> { actions.deleteBatch(target, null, emptyList(), emptyList()) }
        }
    }
}
