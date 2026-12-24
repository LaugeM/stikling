package app.stikling.core.feeds

import app.stikling.core.goldenVectors
import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.RecordOwner
import app.stikling.core.storage.RecordSpace
import app.stikling.core.sync.CollectionRole
import app.stikling.core.sync.RecordStamp
import app.stikling.core.sync.wireJson
import app.stikling.core.today.RecordWrite
import app.stikling.core.today.WriteContext
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.*
import kotlin.test.*
import kotlin.time.Instant

class FeedWritesTest {
    private val space = RecordSpace(RecordOwner.Collection,"feed-test")
    private val id = "abcdef00-1234-4567-89ab-000000000001"
    private val ctx = WriteContext(space,Instant.parse("2026-11-01T12:00:00.1234567Z"),TimeZone.UTC,null) { id }
    private val service = FeedWrites(ctx,CollectionRole.Editor)
    private fun JsonObject.s(k: String) = getValue(k).jsonPrimitive.content
    private fun record(kind: String, data: JsonElement) = RawRecord.read(space,kind,data.toString())

    @Test
    fun catalogueAndMixingWritesMatchTheRecordsSavedByCore() {
        val cases = wireJson.parseToJsonElement(goldenVectors("feed-catalogue-writes")).jsonObject.getValue("cases").jsonArray
        assertTrue(cases.size >= 43)
        for (c in cases.map { it.jsonObject }) {
            val name = c.s("name")
            val input = c.getValue("input").jsonObject
            val expected = c.getValue("expected").jsonObject
            val op = input.s("op")
            val actions = FeedWrites(ctx.copy(now = Instant.parse(input.s("now")),newId = { input.s("id") }), CollectionRole.Editor)
            val products = input.getValue("products").jsonArray.map { record("products",it) }
            val sources = mutableListOf<RawRecord>()
            fun row(kind: String, field: String) = input[field]?.takeUnless { it == JsonNull }?.let { record(kind,it).also(sources::add) }
            val writes = try {
                when (op) {
                    "save","delete" -> {
                        val cat = FeedCatalogue.entries.single { it.kind == input.s("kind") }
                        val old = row(cat.kind,"stored")
                        if (op == "delete") actions.delete(cat,old) else listOf(actions.save(cat,input.getValue("form").jsonObject,old,products))
                    }
                    "can","bottle" -> {
                        val amount = input.getValue("amount").jsonPrimitive
                        val day = LocalDate.parse(input.s("day"))
                        listOf(if (op == "can") actions.mix(row("feeds","feed")!!,amount,day,products) else actions.mixBottle(row("treatmentRecipes","recipe")!!,amount,day))
                    }
                    "undo","undoMissing" -> {
                        val entries = input.getValue("entries").jsonArray.map { record("supplyEntries",it).also(sources::add) }
                        actions.undoMixing(input.s("id"),row("feedMixings","mixing"),entries)
                    }
                    else -> error(op)
                }
            } catch (e: IllegalArgumentException) {
                assertTrue(expected.getValue("refused").jsonPrimitive.boolean,"$name: ${e.message}")
                continue
            }
            assertFalse(expected.getValue("refused").jsonPrimitive.boolean,name)
            val rows = expected.getValue("rows").jsonArray
            assertEquals(rows.size,writes.size,name)
            for ((target,w) in rows.zip(writes)) {
                val r = when (w) {
                    is RecordWrite.New -> w.record
                    is RecordWrite.Edit -> sources.single { it.key == w.key }.edit(w.edits)
                }
                val data = target.jsonObject.getValue("record").jsonObject
                assertEquals(target.jsonObject.s("kind"),r.key.kind,name)
                assertEquals(data,r.data,name)
                if (w is RecordWrite.New) assertEquals(data.keys.toList(),r.data.keys.toList(),name)
            }
        }
    }

    @Test
    fun deniedCollectionRolesCannotChangeAnyCatalogueOrMixing() {
        for (role in listOf(CollectionRole.Viewer,CollectionRole.Helper)) {
            val a = FeedWrites(ctx,role)
            for (c in FeedCatalogue.entries) {
                assertFailsWith<IllegalArgumentException> { a.save(c,buildJsonObject { put("name","Test") }) }
                assertFailsWith<IllegalArgumentException> { a.delete(c,null) }
            }
            assertFailsWith<IllegalArgumentException> { a.undoMixing(id,null,emptyList()) }
            assertFailsWith<IllegalArgumentException> { a.mixBottle(record("treatmentRecipes",buildJsonObject { put("id",id) }),JsonPrimitive(1),LocalDate(2026,1,1)) }
            assertFailsWith<IllegalArgumentException> { a.mix(record("feeds",buildJsonObject { put("id",id) }),JsonPrimitive(1),LocalDate(2026,1,1),emptyList()) }
        }
    }

    @Test
    fun editsPreserveAliasedKnownFieldsUnknownDataAndAbsentDefaults() {
        val old = record("products",wireJson.parseToJsonElement("""{"id":"$id","Name":"Before","per":"+1.000","future":{"huge":9007199254740993},"createdAt":"2026-01-01T00:00:00Z"}"""))
        val write = service.save(FeedCatalogue.Product,buildJsonObject { put("name"," After ") },old) as RecordWrite.Edit
        val next = old.edit(write.edits).data
        assertEquals(JsonPrimitive("After"),next["Name"]); assertFalse("name" in next)
        assertEquals(old.data["per"],next["per"]); assertEquals(old.data["future"],next["future"])
        assertFalse("defaultDose" in next); assertFalse("nutrients" in next)
    }

    @Test
    fun savedAliasesQuotedDecimalsAndGuidCaseProduceTheSameCanAsCore() {
        val cases = wireJson.parseToJsonElement(goldenVectors("feed-catalogue-writes")).jsonObject.getValue("cases").jsonArray
        val c = cases.single { it.jsonObject.s("name") == "can 2.125" }.jsonObject
        val input = c.getValue("input").jsonObject
        val feed = input.getValue("feed").jsonObject
        val lines = feed.getValue("products").jsonArray.mapIndexed { i,r ->
            if (i != 0) r else JsonObject(r.jsonObject.filterKeys { it !in setOf("productId","amount","name") } + mapOf(
                "ProductId" to JsonPrimitive(r.jsonObject.s("productId").uppercase()),
                "AMOUNT" to JsonPrimitive("+.125"), "NAME" to JsonPrimitive("Wrong"), "Name" to JsonPrimitive("Old name")
            ))
        }
        val source = record("feeds",JsonObject(feed.filterKeys { it !in setOf("products","name") } + mapOf(
            "PrOdUcTs" to JsonArray(lines), "NaMe" to JsonPrimitive("\u0085Ordered\u0085"))))
        val products = input.getValue("products").jsonArray.map { record("products",it) }
        val a = FeedWrites(ctx.copy(newId = { input.s("id") }),CollectionRole.Editor)
        val out = a.mix(source,JsonPrimitive("+2.125"),LocalDate.parse(input.s("day")),products).record
        assertEquals(c.getValue("expected").jsonObject.getValue("rows").jsonArray.single().jsonObject["record"],out.data)
    }

    @Test
    fun stockReturnsRetainOriginalSpellingsAndAreReadableBySync() {
        val row = record("supplyEntries",buildJsonObject {
            put("id",id); put("UsedForId",id.uppercase()); put("UPDATEDAT","2026-01-01T00:00:00Z"); put("DeletedAt",JsonNull)
            put("future",123)
        })
        val write = service.undoMixing(id.uppercase(),null,listOf(row)).single() as RecordWrite.Edit
        val saved = row.edit(write.edits)
        val result = saved.data
        val stamp = assertNotNull(RecordStamp.read(saved.json, TimeZone.UTC))
        assertEquals(ctx.now, stamp.updatedAt)
        assertEquals(ctx.now, stamp.deletedAt)
        assertEquals(JsonPrimitive(123),result["future"])
        assertEquals(result.getValue("updatedAt"),result.getValue("UPDATEDAT"))
        assertEquals(result.getValue("deletedAt"),result.getValue("DeletedAt"))
    }

    @Test
    fun editingTheNotesDoesNotReformatAStoredCombinedEnum() {
        val old = record("products",buildJsonObject {
            put("id",id); put("name","Test"); put("KIND","Stimulant, Silica"); put("future","untouched")
        })
        val write = service.save(FeedCatalogue.Product,buildJsonObject { put("notes","  New note  ") },old) as RecordWrite.Edit
        val next = old.edit(write.edits).data
        assertEquals(JsonPrimitive("Stimulant, Silica"),next["KIND"]); assertFalse("kind" in next)
        assertEquals(JsonPrimitive("New note"),next["notes"]); assertEquals(old.data["future"],next["future"])
    }

    @Test
    fun malformedOrCrossCollectionInputsAreNotSilentlySkipped() {
        val old = record("products",wireJson.parseToJsonElement("""{"id":"$id","name":"Valid","per":{} }"""))
        assertFailsWith<IllegalArgumentException> { service.save(FeedCatalogue.Product,buildJsonObject { put("name","Changed") },old) }
        val foreign = RawRecord.read(RecordSpace(RecordOwner.Collection,"other"),"feeds","""{"id":"$id"}""")
        assertFailsWith<IllegalArgumentException> { service.delete(FeedCatalogue.Feed,foreign) }
        val unrelated = record("products",buildJsonObject { put("id",id) })
        assertFailsWith<IllegalArgumentException> { service.undoMixing(id,null,listOf(unrelated)) }
    }
}
