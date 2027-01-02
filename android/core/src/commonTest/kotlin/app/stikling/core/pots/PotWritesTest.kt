package app.stikling.core.pots

import app.stikling.core.goldenVectors
import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.RecordOwner
import app.stikling.core.storage.RecordSpace
import app.stikling.core.sync.CollectionRole
import app.stikling.core.sync.wireJson
import app.stikling.core.today.RecordWrite
import app.stikling.core.today.WriteContext
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.*
import kotlin.test.*
import kotlin.time.Instant

class PotWritesTest {
    private val space = RecordSpace(RecordOwner.Collection, "sample")
    private val potId = "abcdef00-1234-4567-89ab-000000000101"
    private val now = Instant.parse("2026-11-01T12:00:00Z")
    private val context = WriteContext(space, now, TimeZone.UTC, null) { error("No id was expected.") }
    private fun row(kind: String, body: String, where: RecordSpace = space) =
        RawRecord.read(where, kind, """{"id":"$potId",$body}""")
    private fun JsonObject.text(name: String) = this[name]?.jsonPrimitive?.contentOrNull
    private fun value(s: String?) = s?.let(::JsonPrimitive) ?: JsonNull

    @Test
    fun theActionsWriteTheSameRecordsAsCore() {
        val cases = wireJson.parseToJsonElement(goldenVectors("pot-writes")).jsonObject.getValue("cases").jsonArray
        assertTrue(cases.size >= 31)
        for (c in cases.map { it.jsonObject }) {
            val name = c.text("name")!!
            val input = c.getValue("input").jsonObject
            val expected = c.getValue("expected").jsonObject
            fun rows(key: String) = input.getValue(key).jsonArray.map { RawRecord.read(space, key, it.toString()) }
            val pots = rows("pots")
            val photos = rows("photos")
            val propagations = rows("propagations")
            val role = enumValueOf<CollectionRole>(input.text("role")!!)
            var allocations = 0
            val ctx = WriteContext(space, Instant.parse(input.text("now")!!), TimeZone.UTC, input.text("personId")) {
                allocations++
                requireNotNull(input.text("fresh")) { "$name: unexpected new id" }
            }
            val id = input.text("potId")!!
            fun act(): Pair<List<RecordWrite>, JsonElement> = when (input.text("action")) {
                "choose" -> PotWrites.chooseContainer(input.text("text"), input.text("current"), pots, ctx, role).let {
                    it.writes to buildJsonObject { put("potId", value(it.potId)); put("name", value(it.name)) }
                }
                "adopt" -> PotWrites.adoptContainers(propagations, pots, ctx, role).let {
                    assertTrue(PotWrites.adoptContainers(propagations, pots + it.map { w -> w.record }, ctx, role).isEmpty(), name)
                    it to JsonPrimitive(it.size)
                }
                "cover" -> listOf(PotWrites.setCover(pots.single(), photos.first(), ctx, role)) to JsonNull
                "delete" -> PotWrites.delete(id, pots.find { it.key.id == id }, photos, ctx, role).let {
                    it.writes to JsonArray(it.photoIds.map(::JsonPrimitive))
                }
                else -> error("Unknown action.")
            }
            if (expected.getValue("refused").jsonPrimitive.boolean) {
                assertFailsWith<IllegalArgumentException>(name) { act() }
                assertEquals(0, allocations, name)
                continue
            }
            val (writes, result) = act()
            assertEquals(expected["result"], result, name)
            assertEquals(if (input.text("fresh") == null) 0 else 1, allocations, name)
            val stored = (pots + photos + propagations).associateBy { it.key }
            val expectedWrites = expected.getValue("writes").jsonArray
            assertEquals(expectedWrites.size, writes.size, name)
            writes.forEachIndexed { index, write ->
                val expectedRow = expectedWrites[index].jsonObject
                val record = when (write) {
                    is RecordWrite.New -> write.record
                    is RecordWrite.Edit -> stored.getValue(write.key).edit(write.edits)
                }
                val wire = expectedRow.getValue("record").jsonObject
                assertEquals(expectedRow.text("kind"), record.key.kind, name)
                assertEquals(space, record.key.space, name)
                assertEquals(wire, record.data, name)
                if (write is RecordWrite.New) assertEquals(wire.keys.toList(), record.data.keys.toList(), name)
            }
        }
    }

    @Test
    fun removingAPotKeepsOtherSubjectsPhotosAndTheirBytesWhenTheIdsCoincide() {
        val pot = row("pots", """"name":"Synthetic pot"""")
        fun photo(n: Int, type: String?) = RawRecord.read(space, "photos",
            """{"id":"aa000000-0000-4000-8000-${n.toString().padStart(12, '0')}","subjectId":"$potId"${type?.let { ""","subjectType":"$it"""" }.orEmpty()}}""")
        val own = photo(1, "Pot")
        val unrelated = listOf(photo(2, "Wish"), photo(3, "Plant"), photo(4, null))
        val deletion = PotWrites.delete(potId, pot, listOf(own) + unrelated, context, CollectionRole.Editor)
        assertEquals(listOf(own.key.id), deletion.photoIds)
        assertEquals(listOf(own.key, pot.key), deletion.writes.filterIsInstance<RecordWrite.Edit>().map { it.key })
    }

    @Test
    fun foreignCollectionsAndUnreadableRecordsCannotAffectTheWrites() {
        val other = RecordSpace(RecordOwner.Collection, "other")
        val photo = row("photos", """"subjectId":"$potId"""", other)
        val pot = row("pots", """"name":"Jar"""")
        val editor = CollectionRole.Editor
        assertFailsWith<IllegalArgumentException> { PotWrites.setCover(pot, photo, context, editor) }
        assertFailsWith<IllegalArgumentException> { PotWrites.delete(potId, pot, listOf(photo), context, editor) }
        fun delete(body: String) = PotWrites.delete(potId, pot, listOf(row("photos", body)), context, editor)
        assertFailsWith<IllegalArgumentException> { delete(""""subjectType":"Pot","subjectId":{}""") }
        assertFailsWith<IllegalArgumentException> { delete(""""subjectType":"Pot","subjectId":"$potId","takenAt":"bad"""") }
        assertFailsWith<IllegalArgumentException> {
            PotWrites.chooseContainer("Box", null, listOf(row("pots", """"forPropagation":"maybe"""")), context, editor)
        }
    }

    @Test
    fun anUnreadablePropagationStageDoesNotBlockAdoptionFromOtherPropagations() {
        fun propagation(id: Int, stage: String) = RawRecord.read(space, "propagations",
            """{"id":"00000000-0000-4000-8000-${id.toString().padStart(12, '0')}","container":"Box","stage":$stage}""")
        val writes = PotWrites.adoptContainers(
            listOf(propagation(1, "\"Future\""), propagation(2, "[]"), propagation(3, "\"Started\""), propagation(4, "\"Rooted\"")),
            emptyList(), context, CollectionRole.Editor,
        )

        assertEquals(2, writes.single().record.data["owned"]?.jsonPrimitive?.int)
    }

    @Test
    fun aPersonsContainerWinsOverAnInferredOneWithTheSameName() {
        val personId = "abcdef00-1234-4567-89ab-000000000102"
        val inferred = row("pots", """"name":"Jar","forPropagation":true,"createdAt":"1970-01-01T00:00:00Z","updatedAt":"2026-11-01T12:00:00Z"""")
        val person = RawRecord.read(space, "pots",
            """{"id":"$personId","name":"Jar","forPropagation":true,"createdAt":"1970-01-02T00:00:00Z","updatedAt":"1970-01-01T00:00:00.0000001Z"}""")

        val choice = PotWrites.chooseContainer("Jar", null, listOf(inferred, person), context, CollectionRole.Editor)

        assertEquals(personId, choice.potId)
    }
}
