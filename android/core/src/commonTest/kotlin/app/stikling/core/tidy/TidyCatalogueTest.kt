package app.stikling.core.tidy

import app.stikling.core.storage.RawRecord
import app.stikling.core.sync.CollectionRole
import app.stikling.core.today.RecordWrite
import app.stikling.core.today.TodayStore
import app.stikling.core.today.WriteContext
import kotlin.test.*
import kotlin.time.Instant
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.*

class TidyCatalogueTest {
    private val id = "abcdef00-1234-4567-89ab-000000000033"
    private val editor = CollectionRole.Editor
    private fun store(kind: String, fields: String): TodayStore = TodayStore(buildJsonObject {
        put(kind, JsonArray(listOf(Json.parseToJsonElement("""{"id":"$id","name":"Synthetic",$fields}"""))))
    })
    private suspend fun choices(s: TodayStore) = TidyUpLoader(s, s.space, TimeZone.UTC).load(editor, "da")
    private suspend fun remove(kind: TidyRemovalKind, s: TodayStore) =
        TidyUpActions(s).remove(WriteContext(s.space,Instant.parse("2026-12-01T10:00:00Z"),TimeZone.UTC,null) { error("No new record") },
            editor, false, TidyRemoval(kind,id), TidyRemoval(kind,id))

    @Test fun aPlantWithConflictingStorageAndWebIdsCannotBecomeACleanupSuggestion() = runTest {
        val fields = """ "Id":"abcdef00-1234-4567-89ab-000000000044", "livesElsewhere":true,"tags":["test"] """
        assertFailsWith<IllegalArgumentException> { choices(store("plants", fields)) }
        val matching = """ "Id":"${id.uppercase()}", "livesElsewhere":true,"tags":["test"] """
        assertEquals(listOf("test"), choices(store("plants", matching)).unusedTags)
    }

    @Test fun anUnreadablePerIsNotListed() = runTest {
        assertFailsWith<IllegalArgumentException> { choices(store("products",""" "per":null """)) }
    }

    @Test fun anUnreadablePerDoesNotProduceADeletion() = runTest {
        assertFailsWith<IllegalArgumentException> { remove(TidyRemovalKind.Product,store("products",""" "per":null """)) }
    }

    @Test fun anUnreadableIngredientListIsNotListed() = runTest {
        assertFailsWith<IllegalArgumentException> { choices(store("soilMixes",""" "ingredients":"unreadable" """)) }
    }

    @Test fun anUnreadableIngredientListDoesNotProduceADeletion() = runTest {
        assertFailsWith<IllegalArgumentException> { remove(TidyRemovalKind.Mix,store("soilMixes",""" "ingredients":"unreadable" """)) }
    }

    @Test fun aProductWithNewFieldsAndReadableOldValuesCanStillBeRemoved() = runTest {
        val fields = """ "kind":99, "defaultDose":"+.50", "per":"2.00", "unit":"Grams, Drops", "nutrients":[null,{"nutrient":48,"percent":"-2.50","next":1}], "newField":{"x":null} """
        assertEquals(id, choices(store("products",fields)).unusedProducts.single().id)
        assertTrue(remove(TidyRemovalKind.Product,store("products",fields)).removed)
        val mix = """ "unit":88, "ingredients":[null,{"name":null,"amount":"1.0","supplyId":null,"new":1}], "newField":{"x":null} """
        assertEquals(id, choices(store("soilMixes",mix)).unusedMixes.single().id)
        assertTrue(remove(TidyRemovalKind.Mix,store("soilMixes",mix)).removed)
    }

    @Test fun invalidEarlierKnownSpellingsAreNotHiddenByLaterOnes() = runTest {
        for (fields in listOf(""" "pEr":null,"per":1 """, """ "nutrients":[{"percent":null,"PERCENT":1}] """,
            """ "defaultDose":"bad" """, """ "kind":"unknown-name" """, """ "kind":"١" """, """ "updatedAt":false """)) {
            assertFailsWith<IllegalArgumentException>(fields) { choices(store("products",fields)) }
        }
        for (fields in listOf(""" "ingredients":[{"Amount":{},"amount":"1.0"}] """,
            """ "ingredients":[{"supplyId":"bad"}] """, """ "unit":"١" """, """ "retiredOn":"bad" """)) {
            assertFailsWith<IllegalArgumentException>(fields) { choices(store("soilMixes",fields)) }
        }
    }

    private fun withDeletedNeighbour(kind: String, bad: String?): TodayStore = TodayStore(buildJsonObject {
        put(kind, buildJsonArray {
            addJsonObject { put("id",id); put("name","Healthy") }
            add(Json.parseToJsonElement("""{"id":"abcdef00-1234-4567-89ab-000000000034","deletedAt":"2026-11-30T12:00:00Z"${bad?.let { ",$it" }.orEmpty()}}"""))
        })
    })

    @Test fun anUnreadableDeletedProductStopsTheReportBeforeFiltering() = runTest {
        assertFailsWith<IllegalArgumentException> { choices(withDeletedNeighbour("products",""""per":null""")) }
    }

    @Test fun anUnreadableDeletedProductStopsRemovalOfItsHealthyNeighbour() = runTest {
        assertFailsWith<IllegalArgumentException> {
            remove(TidyRemovalKind.Product,withDeletedNeighbour("products",""""per":null"""))
        }
    }

    @Test fun anUnreadableDeletedMixStopsTheReportBeforeFiltering() = runTest {
        assertFailsWith<IllegalArgumentException> { choices(withDeletedNeighbour("soilMixes",""""ingredients":"bad" """)) }
    }

    @Test fun anUnreadableDeletedMixStopsRemovalOfItsHealthyNeighbour() = runTest {
        assertFailsWith<IllegalArgumentException> {
            remove(TidyRemovalKind.Mix,withDeletedNeighbour("soilMixes",""""ingredients":"bad" """))
        }
    }

    @Test fun readableStrippedTombstonesDoNotBlockHealthyCandidates() = runTest {
        assertEquals(id,choices(withDeletedNeighbour("products",null)).unusedProducts.single().id)
        assertTrue(remove(TidyRemovalKind.Product,withDeletedNeighbour("products",null)).removed)
        assertEquals(id,choices(withDeletedNeighbour("soilMixes",null)).unusedMixes.single().id)
        assertTrue(remove(TidyRemovalKind.Mix,withDeletedNeighbour("soilMixes",null)).removed)
    }

    private fun withRef(target: String, kind: String, fields: String) = TodayStore(buildJsonObject {
        put(target, buildJsonArray { addJsonObject { put("id",id); put("name","Synthetic") } })
        put(kind, buildJsonArray { add(Json.parseToJsonElement("""{"id":"abcdef00-1234-4567-89ab-000000000034",$fields}""")) })
    })

    @Test fun anInvalidEarlierReferenceCannotBeHiddenAtReportOrDirectRemoval() = runTest {
        val badProduct = """"productId":"invalid","ProductId":null"""
        val badMix = """"soilMixId":"invalid","SoilMixId":null"""
        for ((target,kind,fields) in listOf(
            Triple("products","supplies",badProduct),
            Triple("products","supplies", """$badProduct,"deletedAt":"2026-03-01T10:00:00Z" """),
            Triple("products","careLogs", """ "products":[{$badProduct}] """),
            Triple("products","propagationCareLogs", """ "products":[{$badProduct}],"Products":[] """),
            Triple("products","feeds", """ "products":[{$badProduct}] """),
            Triple("soilMixes","plants",badMix),
            Triple("soilMixes","propagations",badMix),
        )) {
            // This synthetic store asserts one read of each kind per load/action. Each operation
            // gets identical records in its own fixture, just like the adjacent catalogue tests.
            fun fixture() = withRef(target,kind,fields)
            val action = if (target == "products") TidyRemovalKind.Product else TidyRemovalKind.Mix
            assertFailsWith<IllegalArgumentException>(kind) { choices(fixture()) }
            assertFailsWith<IllegalArgumentException>(kind) { remove(action,fixture()) }
        }
    }

    @Test fun aStoredNullDoseListOrDoseReadsAsNoneAndIsLeftAsItIs() = runTest {
        for (kind in listOf("careLogs", "propagationCareLogs", "feeds")) {
            for (fields in listOf(""" "products":null """, """ "products":[null] """)) {
                fun unused() = withRef("products", kind, fields)
                assertEquals(id, choices(unused()).unusedProducts.single().id, "$kind $fields")
                val result = remove(TidyRemovalKind.Product, unused())
                assertTrue(result.removed, "$kind $fields")
                // Only the product is written, so the log or feed keeps its stored null.
                assertEquals(listOf("products"), result.writes.map { (it as RecordWrite.Edit).key.kind })
            }
            fun used() = withRef("products", kind, """ "products":[null,{"productId":"$id"}] """)
            assertTrue(choices(used()).unusedProducts.isEmpty(), kind)
            assertFalse(remove(TidyRemovalKind.Product, used()).removed, kind)
        }
    }

    @Test fun validEarlierReferenceValuesMayBeReplacedAndUnknownFieldsAreIgnored() = runTest {
        fun used() = withRef("products","supplies", """ "productId":null,"ProductId":"$id","productIdentifier":"bad" """)
        assertTrue(choices(used()).unusedProducts.isEmpty())
        assertFalse(remove(TidyRemovalKind.Product,used()).removed)
        fun unused() = withRef("products","supplies", """ "productId":"$id","ProductId":null,"productIdentifier":"bad" """)
        assertEquals(id,choices(unused()).unusedProducts.single().id)
        assertTrue(remove(TidyRemovalKind.Product,unused()).removed)
        val emptyTags = store("plants", """ "tags":["Old"],"Tags":null,"livesElsewhere":true """)
        assertTrue(choices(emptyTags).unusedTags.isEmpty())
        for (fields in listOf(""" "tags":{},"Tags":null """, """ "tags":[1],"Tags":[] """)) {
            assertFailsWith<IllegalArgumentException>(fields) { choices(store("plants",fields)) }
        }
    }

}
