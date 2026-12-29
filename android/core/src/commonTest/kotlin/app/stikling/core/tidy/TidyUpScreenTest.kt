package app.stikling.core.tidy

import app.stikling.core.respelled
import app.stikling.core.goldenVectors
import app.stikling.core.storage.*
import app.stikling.core.sync.CollectionRole
import app.stikling.core.sync.wireJson
import app.stikling.core.today.TodayStore
import app.stikling.core.today.WriteContext
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.*
import kotlin.test.*
import kotlin.time.Instant

open class TidyUpScreenTest {
    protected open fun spell(rows: JsonObject) = rows

    private val zone = TimeZone.UTC
    private val space = RecordSpace(RecordOwner.Collection, "synthetic")
    private fun item(i: TidyItem) = buildJsonObject { put("id", i.id); put("name", i.name) }
    private fun items(list: List<TidyItem>) = JsonArray(list.map(::item))

    private fun cases() = wireJson.parseToJsonElement(goldenVectors("tidy-up-screen")).jsonObject.getValue("cases")
        .jsonArray.map { it.jsonObject }

    private fun rowsFor(input: JsonObject) = input.getValue("rows").jsonArray.map { it.jsonObject }.groupBy(
        { it.getValue("kind").jsonPrimitive.content },
        { RawRecord.read(space, it.getValue("kind").jsonPrimitive.content, spell(it.getValue("row").jsonObject).toString()) },
    )

    private fun JsonObject.isRejected() = getValue("expected").jsonObject["rejected"]?.jsonPrimitive?.boolean == true

    @Test
    fun rejectsDosesTheWebCannotRead() {
        val rejected = cases().filter { it.isRejected() }
        assertEquals(12, rejected.size)
        for (c in rejected) {
            val input = c.getValue("input").jsonObject
            assertFailsWith<IllegalArgumentException>(c.getValue("name").toString()) {
                TidyUpLoader.report(rowsFor(input), input.getValue("language").jsonPrimitive.content, zone)
            }
        }
    }

    @Test
    fun allEightSectionsMatchTheRealServiceInBothLanguages() {
        val accepted = cases().filterNot { it.isRejected() }
        assertEquals(18, accepted.size)
        for (c in accepted) {
            val input = c.getValue("input").jsonObject
            val r = TidyUpLoader.report(rowsFor(input), input.getValue("language").jsonPrimitive.content, zone)
            val actual = buildJsonObject {
                put("noGenus", items(r.noGenus)); put("noPhoto", items(r.noPhoto)); put("noRoom", items(r.noRoom))
                put("parentMissing", items(r.parentMissing))
                put("maybeSame", JsonArray(r.maybeSame.map { pair ->
                    buildJsonObject { put("first", item(pair.first)); put("second", item(pair.second)); put("room", pair.room) }
                }))
                put("unusedTags", JsonArray(r.unusedTags.map(::JsonPrimitive)))
                put("unusedProducts", items(r.unusedProducts)); put("unusedMixes", items(r.unusedMixes)); put("isEmpty", r.isEmpty)
            }
            assertEquals(c.getValue("expected"), actual, c.getValue("name").toString())
        }
    }

    @Test
    fun onlyEditorsCanReadAndEachStoreIsReadOnce() = runTest {
        val memory = TodayStore(buildJsonObject {})
        val visits = mutableListOf<String>()
        val store = object : RecordStore by memory {
            override suspend fun list(space: RecordSpace, kind: String): List<RawRecord> {
                visits.add(kind)
                return emptyList()
            }
        }
        val loader = TidyUpLoader(store, memory.space, zone)
        for (role in listOf(CollectionRole.Helper, CollectionRole.Viewer)) {
            assertFailsWith<IllegalArgumentException> { loader.load(role, "en") }
        }
        assertTrue(visits.isEmpty())
        assertTrue(loader.load(CollectionRole.Editor, "da").isEmpty)
        assertEquals(TidyUpLoader.kinds, visits)
    }

    @Test
    fun emptySectionsStayHiddenAndTheTwentyFirstRowCanBeExpanded() {
        val rows = List(21) { TidyItem(it.toString(), it.toString()) }
        val r = TidyReport(rows, emptyList(), rows.take(20), emptyList(), emptyList(), listOf("old"), emptyList(), emptyList())
        val s = TidyUpRules.sections(r)
        assertEquals(listOf(TidySection.NoGenus, TidySection.NoRoom, TidySection.UnusedTags), s.map { it.section })
        assertEquals(20, s[0].visible(false)); assertEquals(21, s[0].visible(true)); assertTrue(s[0].canToggle)
        assertFalse(s[1].canToggle); assertFalse(s[2].canToggle)
    }

    @Test
    fun removingAnItemNeedsTheSameConfirmationAndFreshReferences() = runTest {
        val memory = TodayStore(buildJsonObject {})
        val product = "abcdef00-1234-4567-89ab-000000000001"
        val id = "abcdef00-1234-4567-89ab-000000000002"
        val rows = mapOf(
            "products" to listOf(RawRecord.read(memory.space, "products", """{"id":"$product","name":"Mix"}""")),
            "supplies" to listOf(RawRecord.read(memory.space, "supplies", """{"id":"$id","productId":"$product"}""")),
        )
        val reads = mutableListOf<String>()
        val store = object : RecordStore by memory {
            override suspend fun list(space: RecordSpace, kind: String): List<RawRecord> {
                reads.add(kind); return rows[kind].orEmpty()
            }
        }
        val c = WriteContext(memory.space, Instant.parse("2026-03-01T10:00:00Z"), zone, null) { error("No new id is needed.") }
        val choice = TidyRemoval(TidyRemovalKind.Product, product)
        val a = TidyUpActions(store)
        assertFalse(TidyUpRules.mayConfirm(CollectionRole.Editor, false, null, choice))
        assertFalse(TidyUpRules.mayConfirm(CollectionRole.Editor, false, TidyRemoval(TidyRemovalKind.Mix, product), choice))
        assertFalse(TidyUpRules.mayConfirm(CollectionRole.Editor, true, choice, choice))
        assertFailsWith<IllegalArgumentException> { a.remove(c, CollectionRole.Helper, false, choice, choice) }
        assertTrue(reads.isEmpty())
        val result = a.remove(c, CollectionRole.Editor, false, choice, choice)
        assertFalse(result.removed); assertTrue(result.writes.isEmpty())
        assertEquals(listOf("products", "careLogs", "propagationCareLogs", "feeds", "supplies", "feedMixings"), reads)
    }
}

/** The same vectors with every field name spelled another way, so a read by an exact name shows. */
class RespelledTidyUpScreenTest : TidyUpScreenTest() {
    override fun spell(rows: JsonObject) = rows.respelled() as JsonObject
}
