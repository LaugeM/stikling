package app.stikling.core.sellers

import app.stikling.core.goldenVectors
import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.RecordOwner
import app.stikling.core.storage.RecordSpace
import app.stikling.core.sync.CollectionRole
import app.stikling.core.sync.MergeLink
import app.stikling.core.sync.MergeTargets
import app.stikling.core.sync.wireJson
import app.stikling.core.today.RecordWrite
import app.stikling.core.today.WriteContext
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.*
import kotlin.test.*
import kotlin.time.Instant

class SellerWritesTest {
    private val space = RecordSpace(RecordOwner.Collection, "synthetic")
    private val context = WriteContext(space, Instant.parse("2026-12-18T07:15:42Z"), TimeZone.UTC, null) { error("Unexpected id.") }
    private val id = "aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa"
    private val other = "bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbbb"
    private fun JsonObject.text(name: String) = this[name]?.jsonPrimitive?.contentOrNull
    private fun row(kind: String, data: String, inSpace: RecordSpace = space) = RawRecord.read(inSpace, kind, data)

    @Test
    fun eachActionMatchesTheRecordsWrittenByTheWebService() {
        val vectors = wireJson.parseToJsonElement(goldenVectors("seller-writes")).jsonObject.getValue("cases").jsonArray
        assertTrue(vectors.size >= 34)
        for (vector in vectors) {
            val name = vector.jsonObject.text("name")!!
            val input = vector.jsonObject.getValue("input").jsonObject
            val expected = vector.jsonObject.getValue("expected").jsonObject
            val stored = input.getValue("stored").jsonObject
            fun rows(kind: String) = stored.getValue(kind).jsonArray.map { row(kind, it.toString()) }
            val sellers = rows("sellers")
            val plants = rows("plants")
            val batches = rows("propagations")
            val copies = (sellers + plants + batches).associateBy { it.key }.toMutableMap()
            val id = input.text("id")
            val text = input.text("text")
            val kind = SellerKind.valueOf(input.text("kind")!!)
            var allocations = 0
            val ctx = WriteContext(space, Instant.parse(input.text("now")!!), TimeZone.UTC, input.text("personId")) {
                allocations++
                requireNotNull(input.text("newId"))
            }
            fun execute(): Pair<List<RecordWrite>, JsonElement> {
                val service = SellerWrites(sellers, ctx, CollectionRole.valueOf(input.text("role")!!))
                return when (input.text("action")) {
                    "choose" -> service.choose(text, kind, id).let { answer ->
                        answer.writes to buildJsonObject { put("sellerId", JsonPrimitive(answer.sellerId)); put("source", JsonPrimitive(answer.source)) }
                    }
                    "update" -> service.update(id!!, text, kind, input.text("notes"), plants, batches) to JsonNull
                    "merge" -> service.merge(id!!, input.text("intoId")!!, plants, batches) to JsonNull
                    "delete" -> service.delete(id!!, plants, batches) to JsonNull
                    "adopt" -> service.adoptSources(plants, batches).let { it.writes to JsonPrimitive(it.count) }
                    else -> error("Unknown seller action.")
                }
            }
            if (expected.getValue("refused").jsonPrimitive.boolean) {
                assertFailsWith<IllegalArgumentException>(name) { execute() }
                assertEquals(0, allocations, name)
                continue
            }
            val (writes, result) = execute()
            assertEquals(expected["result"], result, name)
            assertEquals(if (input.text("newId") == null) 0 else 1, allocations, name)
            val want = expected.getValue("writes").jsonArray
            assertEquals(want.size, writes.size, name)
            writes.forEachIndexed { index, write ->
                val after = when (write) {
                    is RecordWrite.New -> write.record.also { assertFalse(it.key in copies, name) }
                    is RecordWrite.Edit -> copies.getValue(write.key).edit(write.edits)
                }
                val record = want[index].jsonObject.getValue("record").jsonObject
                assertEquals(space, after.key.space, name)
                assertEquals(want[index].jsonObject.text("kind"), after.key.kind, name)
                assertEquals(record, after.data, "$name: write $index")
                if (write is RecordWrite.New) assertEquals(record.keys.toList(), after.data.keys.toList(), name)
                copies[after.key] = after
            }
        }
    }

    @Test
    fun anUnreadableLinkOrTimestampRefusesTheActionRatherThanDroppingAPlant() {
        val seller = row("sellers", """{"id":"$id","name":"Oak"}""")
        val service = SellerWrites(listOf(seller), context, CollectionRole.Editor)
        for (plant in listOf(
            """{"id":"$other","nickname":"P","sellerId":false}""",
            """{"id":"$other","nickname":"P","sellerId":"$id","updatedAt":"broken"}""",
            """{"id":"$other","nickname":"P","sellerId":"$id","pricePaid":{}}""",
            """{"id":"$other","nickname":"P","sellerId":"$id","origin":"NotAPlantOrigin"}""",
            """{"id":"$other","nickname":"P","sellerId":"$id","lowestTemperature":1e300}""",
        )) assertFailsWith<IllegalArgumentException> { service.delete(id, listOf(row("plants", plant)), emptyList()) }
    }

    @Test
    fun aRecordThatCannotBeReadDoesNotKeepTheOthersFromTheirSellers() {
        fun plant(n: Int, fields: String) = row("plants", """{"id":"00000000-0000-4000-8000-00000000000$n",$fields}""")
        val adopted = SellerWrites(emptyList(), context, CollectionRole.Editor).adoptSources(
            listOf(
                plant(1, """"source":5"""),
                plant(2, """"source":"Behind a broken link","sellerId":"nowhere""""),
                plant(3, """"source":"Behind a broken date","deletedAt":"soon""""),
                plant(4, """"source":"Behind a broken origin","origin":"NotAPlantOrigin""""),
                plant(5, """"source":"Oak","origin":"Gift""""),
            ),
            listOf(row("propagations", """{"id":"$other","source":"Elm"}""")),
        )
        assertEquals(2, adopted.count)
        assertEquals(
            listOf("Oak" to "Person", "Elm" to "Other"),
            adopted.writes.map { (it as RecordWrite.New).record.data.let { d -> d.text("name") to d.text("kind") } },
        )
    }

    @Test
    fun aSellerThatCannotBeReadWholeStillHasItsName() {
        val seller = row("sellers", """{"id":"$id","name":"Oak","deletedAt":"soon"}""")
        val nameless = row("sellers", """{"id":"$other","name":7}""")
        val adopted = SellerWrites(listOf(seller, nameless), context, CollectionRole.Editor).adoptSources(
            listOf(row("plants", """{"id":"$other","source":"oak"}""")), emptyList(),
        )
        assertEquals(0, adopted.count)
    }

    @Test
    fun aNameInAnotherLetterCaseIsStillAName() {
        val seller = row("sellers", """{"id":"$id","name":"Oak"}""")
        val service = SellerWrites(listOf(seller), context, CollectionRole.Editor)
        val plant = row("plants", """{"id":"$other","Nickname":"P","sellerId":"$id"}""")
        val batch = row("propagations", """{"id":"$other","Nickname":"B","sellerId":"$id","initialCount":1}""")
        val written = service.delete(id, listOf(plant), listOf(batch)).filterIsInstance<RecordWrite.Edit>().map { it.key.kind }
        assertTrue("plants" in written)
        assertTrue("propagations" in written)
    }

    @Test
    fun selectingFromAnotherCollectionOrWritingInPersonalSpaceIsRefused() {
        val otherSpace = RecordSpace(RecordOwner.Collection, "elsewhere")
        val seller = row("sellers", """{"id":"$id","name":"Oak"}""", otherSpace)
        assertFailsWith<IllegalArgumentException> { SellerWrites(listOf(seller), context, CollectionRole.Editor) }
        val personal = context.copy(space = RecordSpace(RecordOwner.Person, "owner"))
        assertFailsWith<IllegalArgumentException> { SellerWrites(emptyList(), personal, CollectionRole.Editor) }
    }

    @Test
    fun aPersonsSellerWinsOverAnInferredSellerWithTheSameName() {
        val inferred = row("sellers", """{"id":"$id","name":"Oak","kind":"Shop","createdAt":"1970-01-01T00:00:00Z","updatedAt":"2026-12-18T07:15:42Z"}""")
        val person = row("sellers", """{"id":"$other","name":"Oak","kind":"Shop","createdAt":"1970-01-02T00:00:00Z","updatedAt":"1970-01-01T00:00:00.0000001Z"}""")
        val plant = row("plants", """{"id":"cccccccc-cccc-4ccc-8ccc-cccccccccccc","source":"Oak"}""")

        val page = SellerPageLoader.read(
            mapOf("sellers" to listOf(inferred.data, person.data), "plants" to listOf(plant.data)),
            TimeZone.UTC, "en", CollectionRole.Editor,
        )

        assertEquals(1, page.list.single { it.seller.id == other }.plantCount)
        assertEquals(0, page.list.single { it.seller.id == id }.plantCount)
    }

    @Test
    fun aPersonSellerWinsAnOppositeMergeCycle() {
        val mergedAt = "2026-12-18T07:15:42Z"
        val inferred = row("sellers", """{"id":"$id","name":"Oak","mergedIntoId":"$other","createdAt":"1970-01-01T00:00:00Z","updatedAt":"$mergedAt","deletedAt":"$mergedAt"}""")
        val person = row("sellers", """{"id":"$other","name":"Oak","mergedIntoId":"$id","createdAt":"1970-01-02T00:00:00Z","updatedAt":"$mergedAt","deletedAt":"$mergedAt"}""")

        assertEquals(other, SellerWrites(listOf(inferred, person), context, CollectionRole.Editor).sellerId(id, null))
        assertEquals(other, SellerPageLoader.read(
            mapOf("sellers" to listOf(inferred.data, person.data)), TimeZone.UTC, "en", CollectionRole.Editor, id,
        ).redirect)
    }

    @Test
    fun oppositeMergesBetweenPersonSellersKeepTheOldest() {
        val targets = MergeTargets(listOf(
            MergeLink(id, Instant.parse("2026-01-01T00:00:00Z"), true, other),
            MergeLink(other, Instant.parse("2026-01-02T00:00:00Z"), true, id),
        ))

        assertEquals(id, targets.find(other))
    }

    @Test
    fun editingAnInferredSellerDoesNotMakeItWinLookupByName() {
        val inferred = row("sellers", """{"id":"$id","name":"Oak","kind":"Shop","notes":null,"createdAt":"1970-01-01T00:00:00Z","updatedAt":"1970-01-01T00:00:00Z"}""")
        val person = row("sellers", """{"id":"$other","name":"Oak","kind":"Shop","createdAt":"1970-01-02T00:00:00Z","updatedAt":"2026-12-18T07:15:42Z"}""")
        val edit = SellerWrites(listOf(inferred), context, CollectionRole.Editor)
            .update(id, "Oak", SellerKind.Shop, "Edited", emptyList(), emptyList())
            .filterIsInstance<RecordWrite.Edit>().single()
        val edited = inferred.edit(edit.edits)

        assertEquals(JsonPrimitive("1970-01-01T00:00:00Z"), edited.data["createdAt"])
        assertEquals(JsonPrimitive("2026-12-18T07:15:42+00:00"), edited.data["updatedAt"])
        assertEquals(other, SellerWrites(listOf(edited, person), context, CollectionRole.Editor).sellerId(null, "Oak"))
    }
    @Test
    fun theLastSpellingOfAPriceDecidesWhetherThePlantCanBeRenamed() {
        val seller = row("sellers", """{"id":"$id","name":"Oak"}""")
        val service = SellerWrites(listOf(seller), context, CollectionRole.Editor)
        for ((prices, valid) in listOf(
            """"pricePaid":"-2.50","PricePaid":"2.50"""" to true,
            """"PricePaid":"2.50","pricePaid":"-2.50"""" to false,
            """"pricePaid":"2.50","PricePaid":"-2.50"""" to false,
            """"PricePaid":"-2.50","pricePaid":"2.50"""" to true,
        )) {
            val plant = row("plants", """{"id":"$other","nickname":"P","sellerId":"$id","source":"Oak",$prices}""")
            val writes = service.update(id, "New Oak", SellerKind.Shop, null, listOf(plant), emptyList())
            assertEquals(if (valid) 2 else 1, writes.size, prices)
            val write = writes.filterIsInstance<RecordWrite.Edit>().singleOrNull { it.key == plant.key }
            val after = write?.let { plant.edit(it.edits) } ?: plant
            assertEquals(if (valid) "New Oak" else "Oak", after.data.text("source"), prices)
            assertEquals(plant.data["pricePaid"], after.data["pricePaid"])
            assertEquals(plant.data["PricePaid"], after.data["PricePaid"])
        }
    }

    @Test
    fun renamingASellerKeepsAPlantsQuotedPriceAndUpdatesItsSource() {
        val seller = row("sellers", """{"id":"$id","name":"Oak"}""")
        val plant = row("plants", """{"id":"$other","nickname":"P","sellerId":"$id","source":"Oak","pricePaid":"+2.50"}""")
        val writes = SellerWrites(listOf(seller), context, CollectionRole.Editor)
            .update(id, "New Oak", SellerKind.Shop, null, listOf(plant), emptyList())
        val after = plant.edit(writes.filterIsInstance<RecordWrite.Edit>().single { it.key == plant.key }.edits)
        assertEquals("New Oak", after.data.text("source"))
        assertEquals(JsonPrimitive("+2.50"), after.data["pricePaid"])
    }

}
