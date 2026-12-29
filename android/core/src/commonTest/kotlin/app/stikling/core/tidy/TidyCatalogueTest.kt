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


    @Test fun aMixStillUsedByASoilBatchDoesNotAppearAsUnused() = runTest {
        fun fixture(extra: String = "") = withRef("soilMixes", "soilBatches",
            """"SoilMixId":"${id.uppercase()}","mixedOn":"2026-12-01"$extra""")
        assertTrue(choices(fixture()).unusedMixes.isEmpty())
        assertEquals(id, choices(fixture(""","deletedAt":"2026-12-02T10:00:00Z"""")).unusedMixes.single().id)
    }

    @Test fun confirmingAnOldMixChoiceKeepsItIfABatchWasMadeMeanwhile() = runTest {
        val initial = store("soilMixes", """"notes":"Original recipe"""")
        assertEquals(id, choices(initial).unusedMixes.single().id)
        val after = withRef("soilMixes", "soilBatches", """"soilMixId":"$id","mixedOn":"2026-12-01"""")
        val kept = remove(TidyRemovalKind.Mix, after)
        assertFalse(kept.removed)
        assertTrue(kept.writes.isEmpty())
    }

    @Test fun aProductInAMixedCanDoesNotAppearAsUnused() = runTest {
        fun fixture(extra: String = "") = withRef("products", "feedMixings",
            """"Doses":[null,{"PRODUCTID":"${id.uppercase()}"}],"litres":2$extra""")
        assertTrue(choices(fixture()).unusedProducts.isEmpty())
        assertEquals(id, choices(fixture(""","deletedAt":"2026-12-02T10:00:00Z"""")).unusedProducts.single().id)
    }

    @Test fun confirmingAnOldProductChoiceKeepsItWhenACanNowPointsAtIt() = runTest {
        val initial = store("products", """"notes":"Original product"""")
        assertEquals(id, choices(initial).unusedProducts.single().id)
        val after = withRef("products", "feedMixings", """"doses":[{"productId":"$id"}],"litres":2""")
        val kept = remove(TidyRemovalKind.Product, after)
        assertFalse(kept.removed)
        assertTrue(kept.writes.isEmpty())
    }


    private val winterTag = "Frø + mørke"

    private fun tagged(kind: String, fields: String) = TodayStore(buildJsonObject {
        put("plants",buildJsonArray { addJsonObject {
            put("id",id); put("nickname","Fern"); put("status","GivenAway"); putJsonArray("tags") { add(winterTag) }
        } })
        put(kind,buildJsonArray { add(Json.parseToJsonElement("""{"id":"abcdef00-1234-4567-89ab-000000000034",$fields}""")) })
    })

    @Test fun tagsReferencedByASavedGoneViewOrACareIntervalAreNotUnused() = runTest {
        val filter = """ "filters":"status=Gone&tag=FR%C3%98%20%2B%20M%C3%98RKE" """
        val interval = """ "Scope":"Tag","Tag":"  FRØ +  MØRKE " """
        for ((kind, fields) in listOf("savedViews" to filter, "careIntervals" to interval)) {
            assertTrue(choices(tagged(kind,fields)).unusedTags.isEmpty(), kind)
            assertEquals(listOf(winterTag),choices(tagged(kind,fields + ""","deletedAt":"2026-03-01T10:00:00Z"""")).unusedTags)
        }
        assertEquals(listOf(winterTag),choices(tagged("savedViews",""" "filters":"q=tag%3DFr%C3%B8" """)).unusedTags)
    }

    @Test fun aNewSavedViewOrIntervalStopsAnAlreadyConfirmedTagRemoval() = runTest {
        for ((kind, fields) in listOf("savedViews" to """ "filters":"status=Gone&tag=Fr%C3%B8%20%2B%20m%C3%B8rke" """,
            "careIntervals" to """ "scope":"Tag","tag":"Frø + mørke" """)) {
            val store = tagged(kind,fields)
            val action = TidyRemoval(TidyRemovalKind.Tag,winterTag)
            val result = TidyUpActions(store).remove(WriteContext(store.space, Instant.parse("2026-12-29T12:00:00Z"),
                TimeZone.UTC,null) { error("Unexpected id") }, editor,false,action,action)
            assertFalse(result.removed,kind)
            assertTrue(result.writes.isEmpty(),kind)
        }
    }


    private fun syncDeletedPlant() = store("plants",
        """"nickname":"Fern","status":"GivenAway","tags":["Old"],"deletedAt":"2026-12-01T10:00:00Z","DeletedAt":null""")

    @Test fun tagsShieldingASyncDeletionAreNotOfferedForRemoval() = runTest {
        assertTrue(choices(syncDeletedPlant()).unusedTags.isEmpty())
    }

    @Test fun takingATagOffAnOldPlantNeverUndoesADeletionThatSyncCanSee() = runTest {
        val s = syncDeletedPlant()
        val old = TidyRemoval(TidyRemovalKind.Tag,"Old")
        val kept = TidyUpActions(s).remove(WriteContext(s.space,Instant.parse("2026-12-29T11:00:00Z"),TimeZone.UTC,null) {
            error("Must not write")
        },editor,false,old,old)
        assertFalse(kept.removed)
        assertTrue(kept.writes.isEmpty())
    }


    @Test fun anUndecodableSavedTagKeepsTagsButDoesNotStopTheRestOfTheReport() = runTest {
        val fields = """ "filters":"status=Gone&tag=%ZZ" """
        assertTrue(choices(tagged("savedViews",fields)).unusedTags.isEmpty())
        val s = tagged("savedViews",fields)
        val old = TidyRemoval(TidyRemovalKind.Tag,winterTag)
        val result = TidyUpActions(s).remove(WriteContext(s.space,Instant.parse("2026-12-29T11:00:00Z"),
            TimeZone.UTC,null) { error("Must not write") },editor,false,old,old)
        assertFalse(result.removed)
        assertTrue(result.writes.isEmpty())
    }


    private fun disputedReference(kind: TidyRemovalKind): TodayStore {
        val stamps = """"deletedAt":null,"DeletedAt":"2026-12-01T10:00:00Z""""
        return if (kind == TidyRemovalKind.Mix) withRef("soilMixes","plants","""$stamps,"soilMixId":"$id"""")
        else withRef("products","feeds","""$stamps,"products":[{"productId":"$id"}]""")
    }

    @Test fun anExplicitlyDisputedDeletionDoesNotMakeAReferencedRecipeLookUnused() = runTest {
        assertTrue(choices(disputedReference(TidyRemovalKind.Mix)).unusedMixes.isEmpty())
        assertTrue(choices(disputedReference(TidyRemovalKind.Product)).unusedProducts.isEmpty())
    }

    @Test fun aRecipeIsNotRemovedWhileItsReferenceIsStillLiveToSync() = runTest {
        for (kind in listOf(TidyRemovalKind.Mix,TidyRemovalKind.Product)) {
            val result = remove(kind,disputedReference(kind))
            assertFalse(result.removed,kind.name)
            assertTrue(result.writes.isEmpty())
        }
    }

    private fun historicalReference(kind: TidyRemovalKind, deletedToBoth: Boolean = false): TodayStore {
        val stamp = "2026-12-28T11:00:00Z"
        val deletion = if (deletedToBoth) """"deletedAt":"$stamp","DeletedAt":"$stamp"""" else """"DeletedAt":"$stamp""""
        val fields = """"updatedAt":"2026-12-29T10:00:00Z",$deletion"""
        return if (kind == TidyRemovalKind.Product)
            withRef("products","feedMixings","""$fields,"doses":[{"productId":"$id"}]""")
        else withRef("soilMixes","soilBatches","""$fields,"soilMixId":"$id"""")
    }

    private suspend fun unusedIds(kind: TidyRemovalKind, s: TodayStore): List<String> {
        val report = choices(s)
        return (if (kind == TidyRemovalKind.Product) report.unusedProducts else report.unusedMixes).map { it.id }
    }

    private suspend fun checkHistoricalReport(kind: TidyRemovalKind) {
        val s = historicalReference(kind)
        val reference = s.list(s.space,if (kind == TidyRemovalKind.Product) "feedMixings" else "soilBatches").single()
        assertNull(assertNotNull(app.stikling.core.sync.RecordStamp.read(reference.json,TimeZone.UTC)).deletedAt)
        assertTrue(unusedIds(kind,historicalReference(kind)).isEmpty(),"A sync-live reference still uses $kind.")
    }

    private suspend fun checkHistoricalChoice(kind: TidyRemovalKind) {
        val target = if (kind == TidyRemovalKind.Product) "products" else "soilMixes"
        assertEquals(listOf(id),unusedIds(kind,store(target,""""notes":"Before sync"""")))
        val result = remove(kind,historicalReference(kind))
        assertFalse(result.removed,"Do not remove $kind from a stale confirmation.")
        assertTrue(result.writes.isEmpty())
    }

    @Test fun aSyncLiveCanWithOnlyTheOldDeletionSpellingKeepsItsProductOutOfTheReport() = runTest {
        checkHistoricalReport(TidyRemovalKind.Product)
    }

    @Test fun aSyncLiveBatchWithOnlyTheOldDeletionSpellingKeepsItsMixOutOfTheReport() = runTest {
        checkHistoricalReport(TidyRemovalKind.Mix)
    }

    @Test fun aSyncLiveCanWithOnlyTheOldDeletionSpellingStopsAnOldProductConfirmation() = runTest {
        checkHistoricalChoice(TidyRemovalKind.Product)
    }

    @Test fun aSyncLiveBatchWithOnlyTheOldDeletionSpellingStopsAnOldMixConfirmation() = runTest {
        checkHistoricalChoice(TidyRemovalKind.Mix)
    }

    @Test fun whenWebAndSyncAgreeOnTheDeletionOnlyTheUnusedRecipeIsRemoved() = runTest {
        for (kind in listOf(TidyRemovalKind.Product,TidyRemovalKind.Mix)) {
            val s = historicalReference(kind,deletedToBoth = true)
            val reference = s.list(s.space,if (kind == TidyRemovalKind.Product) "feedMixings" else "soilBatches").single()
            assertNotNull(assertNotNull(app.stikling.core.sync.RecordStamp.read(reference.json,TimeZone.UTC)).deletedAt)
            assertEquals(listOf(id),unusedIds(kind,historicalReference(kind,deletedToBoth = true)))
            val result = remove(kind,historicalReference(kind,deletedToBoth = true))
            assertTrue(result.removed)
            val key = assertIs<RecordWrite.Edit>(result.writes.single()).key
            assertEquals(id,key.id)
            assertEquals(if (kind == TidyRemovalKind.Product) "products" else "soilMixes",key.kind)
        }
    }
}
