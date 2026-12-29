package app.stikling.core.tags

import app.stikling.core.goldenVectors
import app.stikling.core.storage.*
import app.stikling.core.storage.RecordOwner
import app.stikling.core.sync.CollectionRole
import app.stikling.core.sync.RecordStamp
import app.stikling.core.sync.SyncRules
import app.stikling.core.sync.wireJson
import app.stikling.core.today.*
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.*
import kotlin.test.*
import kotlin.time.Instant

class TagsPageTest {
    private val space = RecordSpace(RecordOwner.Collection, "synthetic")
    private val zone = TimeZone.UTC
    private val role = CollectionRole.Editor
    private fun id(n: Int) = "abcdef00-1234-4567-89ab-" + n.toString().padStart(12,'0')
    private fun row(n: Int, properties: String) = RawRecord.read(space,"plants","""{"id":"${id(n)}",${properties}}""")
    private fun ctx(): WriteContext {
        var next = 90
        return WriteContext(space, Instant.parse("2026-12-01T10:00:00Z"), zone, null) { id(next++) }
    }
    private fun JsonObject.text(name: String) = getValue(name).jsonPrimitive.content

    @Test fun aLegacyNullTagListDoesNotHideThePageOrBlockOtherPlants() {
        val noTags = row(1, """ "nickname":"Ivy","TaGs":null,"future":"untouched" """)
        val tagged = row(2, """ "nickname":"Fern","tags":[null,"Old"],"future":"kept" """)
        val rows = listOf(noTags, tagged)
        val page = TagsPageLoader.read(rows, zone, "en")
        assertEquals(listOf(UsedTag("Old", 1)), page.tags)
        assertEquals(setOf(id(1), id(2)), page.activePlants.map { it.id }.toSet())
        val renamed = TagActions.rename(rows, "Old", "New", "da", role, ctx())
        val edit = renamed.writes.filterIsInstance<RecordWrite.Edit>().single()
        assertEquals(tagged.key, edit.key)
        val after = tagged.editToSave(edit.edits)
        assertEquals(JsonArray(listOf(JsonPrimitive("New"))), after.data.webField("tags"))
        assertEquals("kept", after.data.text("future"))
        val added = TagActions.add(rows, setOf(id(1)), "New", "en", role, ctx())
        val change = added.writes.filterIsInstance<RecordWrite.Edit>().single()
        assertEquals(noTags.key, change.key)
        val firstTag = noTags.editToSave(change.edits)
        assertEquals(JsonArray(listOf(JsonPrimitive("New"))), firstTag.data.webField("tags"))
        assertEquals("untouched", firstTag.data.text("future"))
        assertEquals(1, added.writes.filterIsInstance<RecordWrite.New>().size)
        for (invalid in listOf("13", "[false]", "[{}]"))
            assertFailsWith<IllegalArgumentException> { TagsPageLoader.read(listOf(row(1, """"tags":$invalid""")), zone, "en") }
    }

    @Test fun countsChoicesAndSearchMatchTheWebInBothLanguages() = runTest {
        val cases = wireJson.parseToJsonElement(goldenVectors("tags-screen")).jsonObject.getValue("cases").jsonArray
        assertEquals(2,cases.size)
        for (c in cases.map { it.jsonObject }) {
            val input = c.getValue("input").jsonObject
            val expected = c.getValue("expected").jsonObject
            val language = input.text("language")
            val store = TodayStore(buildJsonObject { put("plants",input.getValue("plants")) })
            val page = TagsPageLoader(store,store.space,zone).load(role,language)
            assertEquals(setOf("plants"),store.reads)
            assertTrue(page.showSearch)
            assertEquals(expected.getValue("tags").jsonArray.map { it.jsonObject.let { t ->
                UsedTag(t.text("name"),t.getValue("plants").jsonPrimitive.int) } },page.tags,language)
            assertEquals(expected.getValue("active").jsonArray.map { it.jsonObject.let { t ->
                TagPlant(t.text("id"),t.text("name")) } },page.activePlants,language)
            input.getValue("searches").jsonArray.zip(expected.getValue("hits").jsonArray).forEach { (text,hits) ->
                val query = text.jsonPrimitive.content
                assertEquals(hits.jsonArray.map { it.jsonPrimitive.content },page.matchingPlants(query).map { it.id },"$language: $query")
            }
        }
    }

    @Test fun viewerAndHelperAreRefusedBeforeTheStoreIsRead() = runTest {
        for (r in listOf(CollectionRole.Helper,CollectionRole.Viewer)) {
            val store = TodayStore(JsonObject(emptyMap()))
            assertFailsWith<IllegalArgumentException> { TagsPageLoader(store,store.space,zone).load(r,"en") }
            assertTrue(store.reads.isEmpty())
            assertFailsWith<IllegalArgumentException> { TagActions.rename(emptyList(),"Old","New","en",r,ctx()) }
            assertFailsWith<IllegalArgumentException> { TagActions.add(emptyList(),setOf(id(1)),"tag","en",r,ctx()) }
        }
    }

    @Test fun aliasesFollowTheLastMemberAndFutureNumericStatusesStayOutOfThePicker() {
        val rows = listOf(row(1,""" "Nickname":"First","TAGS":["old"],"tAgS":[" new ","NEW"],"status":" 0 " """),
            row(2,""" "status":101,"tags":["old"],"nickname":"Gone" """),
            row(3,""" "deletedAt":null,"DELETEDAT":"2026-09-11T00:00:00Z","tags":["never"] """))
        val page = TagsPageLoader.read(rows,zone,"en")
        assertEquals(listOf(UsedTag("new",1),UsedTag("old",1)),page.tags)
        assertEquals(listOf(TagPlant(id(1),"First")),page.activePlants)
        assertFalse(page.showSearch)
        assertFailsWith<IllegalArgumentException> { TagsPageLoader.read(listOf(row(1,""" "tags":[5] """)),zone,"en") }
        assertFailsWith<IllegalArgumentException> { TagsPageLoader.read(listOf(row(1,""" "status":"bad" """)),zone,"en") }
    }

    @Test fun renamedAndAddedTagsAdvanceTheExactSyncStampOnOlderMixedSpellingRows() {
        for (rename in listOf(false, true)) {
            val source = row(1, """ "nickname":"Plant A","tags":["Old"],"Tags":["Old"],"updatedAt":"2026-12-01T10:02:00Z","UpdatedAt":"2025-01-01T00:00:00Z","unknown":"keep" """)
            val result = if (rename) TagActions.rename(listOf(source), "Old", "New", "en", role, ctx())
                else TagActions.add(listOf(source), setOf(id(1)), "New", "en", role, ctx())
            val stored = source.edit(result.writes.filterIsInstance<RecordWrite.Edit>().single().edits)
            val stamp = assertNotNull(app.stikling.core.sync.RecordStamp.read(stored.json, zone))
            assertTrue(stamp.updatedAt > Instant.parse("2026-12-01T10:02:00Z"), "sync would keep the older record")
            assertEquals(stored.data["UpdatedAt"], stored.data["updatedAt"])
            assertEquals(stored.data["Tags"], stored.data["tags"])
            assertEquals("keep", stored.data.text("unknown"))
        }
    }

    @Test fun aTimestampYearsAheadIsResetUsingTheNormalFiveMinuteClockRule() {
        val source = row(1, """ "nickname":"Plant A","updatedAt":"2029-01-03T00:00:00Z","UpdatedAt":"2025-01-01T00:00:00Z" """)
        val wrote = TagActions.add(listOf(source), setOf(id(1)), "New", "en", role, ctx())
        val after = source.edit(wrote.writes.filterIsInstance<RecordWrite.Edit>().single().edits)
        val stamp = assertNotNull(app.stikling.core.sync.RecordStamp.read(after.json, zone))
        assertEquals(ctx().now, stamp.updatedAt)
        assertEquals(after.data["updatedAt"], after.data["UpdatedAt"])
    }

    private fun pairWithAlias(alias: String) = listOf(
        row(1, """ "Id":"$alias","nickname":"One","tags":["Old"],"updatedAt":"2026-12-01T10:00:00Z" """),
        row(2, """ "nickname":"Two","tags":["Keep"],"updatedAt":"2026-12-01T10:00:00Z" """),
    )

    @Test fun conflictingIdentityRefusesRenameBeforeBuildingWrites() {
        val rows = pairWithAlias(id(2))
        assertFailsWith<IllegalArgumentException> {
            TagActions.rename(rows, "Old", "New", "da", role, ctx())
        }
    }

    @Test fun conflictingIdentityRefusesAllSelectedPlantsAndTheirHistory() {
        val rows = pairWithAlias(id(2))
        assertFailsWith<IllegalArgumentException> {
            TagActions.add(rows, setOf(id(1), id(2)), "New", "da", role, ctx())
        }
    }

    @Test fun equivalentGuidSpellingsKeepBothActualRecordKeysAndHistorySubjects() {
        val rows = pairWithAlias(id(1).uppercase())
        val original = rows.associateBy { it.key }
        val renamed = TagActions.rename(rows, "Old", "New", "da", role, ctx())
        assertEquals(TagMessage.Renamed, renamed.message)
        assertEquals(1, renamed.count)
        val renameEdits = renamed.writes.filterIsInstance<RecordWrite.Edit>()
        assertEquals(listOf(rows[0].key), renameEdits.map { it.key })
        val renamedRecords = original + renameEdits.associate { it.key to original.getValue(it.key).edit(it.edits) }
        assertEquals(JsonArray(listOf(JsonPrimitive("New"))), renamedRecords.getValue(rows[0].key).data["tags"])
        assertEquals(rows[1], renamedRecords.getValue(rows[1].key))
        val added = TagActions.add(rows, setOf(id(1), id(2)), "New", "en", role, ctx())
        assertEquals(TagMessage.Added, added.message)
        assertEquals(2, added.count)
        val addEdits = added.writes.filterIsInstance<RecordWrite.Edit>()
        assertEquals(rows.map { it.key }.toSet(), addEdits.map { it.key }.toSet())
        assertEquals(2, addEdits.size)
        val addedRecords = addEdits.associate { it.key to original.getValue(it.key).edit(it.edits) }
        assertEquals(JsonArray(listOf(JsonPrimitive("Old"),JsonPrimitive("New"))), addedRecords.getValue(rows[0].key).data["tags"])
        assertEquals(JsonArray(listOf(JsonPrimitive("Keep"),JsonPrimitive("New"))), addedRecords.getValue(rows[1].key).data["tags"])
        val history = added.writes.filterIsInstance<RecordWrite.New>()
        assertEquals(2, history.size)
        assertEquals(setOf(id(1),id(2)), history.map { it.record.data.text("subjectId") }.toSet())
        assertEquals(id(1).uppercase(), addedRecords.getValue(rows[0].key).data.text("Id"))
    }

    private fun verifyMixedClockChange(rename: Boolean) {
        val c = ctx()
        // The last alias may still be a valid web timestamp but our clock may legitimately need to correct it.
        val source = row(1, """ "nickname":"Plant A","tags":["Old"],"updatedAt":"2026-12-01T10:02:00Z","UpdatedAt":"2026-12-03T10:06:00Z","unknown":"keep" """)
        assertNull(SyncRules.problem(source.json, c.now, zone))
        val result = if (rename) TagActions.rename(listOf(source), "Old", "New", "da", role, c)
            else TagActions.add(listOf(source), setOf(id(1)), "New", "da", role, c)
        assertEquals(if (rename) TagMessage.Renamed else TagMessage.Added, result.message)
        val edit = result.writes.filterIsInstance<RecordWrite.Edit>().single()
        assertEquals(source.key, edit.key)
        val after = source.edit(edit.edits)
        val stamp = assertNotNull(RecordStamp.read(after.json, zone))
        assertEquals(Instant.parse("2026-12-01T10:02:00.0000001Z"), stamp.updatedAt)
        assertTrue(SyncRules.replaces(after.json, source.json, zone))
        assertFalse(SyncRules.shouldApplyPull(source.json, after.json, zone))
        assertEquals(after.data["UpdatedAt"], after.data["updatedAt"])
        assertEquals("keep", after.data.text("unknown"))
        assertEquals(if (rename) listOf("New") else listOf("Old","New"),
            after.data.getValue("tags").jsonArray.map { it.jsonPrimitive.content })
    }

    @Test fun renameKeepsSyncPriorityWhenTheAliasIsTooFarAhead() = verifyMixedClockChange(true)
    @Test fun addKeepsSyncPriorityWhenTheAliasIsTooFarAhead() = verifyMixedClockChange(false)

    @Test fun genuinelyBrokenClocksMayStillBeResetOnBothOperations() {
        for (rename in listOf(false, true)) {
            val c = ctx()
            val source = row(1, """ "nickname":"Plant A","tags":["Old"],"updatedAt":"2026-12-03T10:06:00Z","UpdatedAt":"2026-12-03T10:07:00Z" """)
            val result = if (rename) TagActions.rename(listOf(source), "Old", "New", "da", role, c)
                else TagActions.add(listOf(source), setOf(id(1)), "New", "da", role, c)
            val after = source.edit(result.writes.filterIsInstance<RecordWrite.Edit>().single().edits)
            assertEquals(c.now, assertNotNull(RecordStamp.read(after.json, zone)).updatedAt)
            assertEquals(after.data["updatedAt"], after.data["UpdatedAt"])
        }
    }

    @Test fun addingAPlantTagCallsTheExistingPlantAndHistoryWrites() {
        val source = row(1,""" "Nickname":"Green","tAgS":["Tag"],"hiddenFuture":4,"status":"0" """)
        val gone = row(2,""" "nickname":"Away","status":101,"tags":[] """)
        val ids = setOf(id(1).uppercase(),id(2))
        val added = TagActions.add(listOf(source,gone),ids,"  On   shelf ","da",role,ctx())
        assertEquals(TagMessage.Added,added.message)
        assertEquals(1,added.count)
        assertEquals(2,added.writes.size)
        val edit = added.writes.first() as RecordWrite.Edit
        val updated = source.edit(edit.edits).data
        assertEquals(listOf("Tag","On shelf"),updated.getValue("tAgS").jsonArray.map { it.jsonPrimitive.content })
        assertNull(updated["tags"])
        assertEquals(source.data["status"],updated["status"])
        assertEquals(source.data["hiddenFuture"],updated["hiddenFuture"])
        assertIs<RecordWrite.New>(added.writes.last())
        val already = TagActions.add(listOf(source,gone),ids," TAG ","en",role,ctx())
        assertTrue(already.writes.isEmpty())
        assertEquals(TagMessage.Already,already.message)
        assertEquals(1,already.count)
    }

    @Test fun aRenameTouchesGonePlantsAndEmitsOnlyTheNeededPageNotification() {
        val rows = listOf(row(1,""" "nickname":"One","Tags":["Old","New"] """),
            row(2,""" "nickname":"Two","status":"Died","tags":["OLD"] """))
        val merged = TagActions.rename(rows," Old "," New ","en",role,ctx())
        assertEquals(TagMessage.Merged,merged.message)
        assertEquals(2,merged.count)
        assertEquals(PageTagRename("Old","New"),merged.publicRename)
        val changed = TagActions.rename(rows,"old","OLD","en",role,ctx())
        assertEquals(TagMessage.Renamed,changed.message)
        assertEquals(1,changed.count)
        assertEquals(PageTagRename("old","OLD"),changed.publicRename)
        assertEquals(TagMessage.Unchanged,TagActions.rename(rows,"nope","New","en",role,ctx()).message)
        assertNull(TagActions.rename(rows,"Old","\u0085","en",role,ctx()).publicRename)
        assertTrue(TagPageRules.showPageWarning("For  Swap",listOf("for swap")))
        assertFalse(TagPageRules.showPageWarning("Å",listOf("aa")))
    }

    @Test fun buttonsAndTheSearchThresholdMatchThePage() {
        val plants = (1..11).map { row(it,""" "nickname":"Plant $it" """) }
        assertFalse(TagsPageLoader.read(plants.dropLast(1),zone,"en").showSearch)
        assertTrue(TagsPageLoader.read(plants,zone,"en").showSearch)
        assertNull(TagPageRules.clean("\u0085"))
        assertTrue(TagPageRules.canAdd(false," \u001c ",setOf(id(1))))
        assertFalse(TagPageRules.canAdd(false,"Tag",emptySet()))
        assertFalse(TagPageRules.canAdd(true,"Tag",setOf(id(1))))
        assertFalse(TagPageRules.canRename(false," \u0085 "))
        assertTrue(TagPageRules.canRename(false,"Name"))
    }

    @Test fun existingNumericFieldsMatchTheWebBeforeAddingOrRenamingTags() {
        val cases = wireJson.parseToJsonElement(goldenVectors("tags-screen-review")).jsonObject.getValue("cases").jsonArray
        assertEquals(22, cases.size)
        for (c in cases.map { it.jsonObject }) {
            val name = c.text("name")
            val input = c.getValue("input").jsonObject
            val raw = input.getValue("row").jsonObject
            val source = RawRecord.read(space, "plants", raw.toString())
            val rows = listOf(source)
            val expected = c.getValue("expected").jsonObject
            val selected = setOf(source.key.id)
            val add = { TagActions.add(rows, selected, "New", "en", role, ctx()) }
            val rename = { TagActions.rename(rows, "Old", "New", "en", role, ctx()) }
            if (!expected.getValue("accepted").jsonPrimitive.boolean) {
                if (input.getValue("checkPicker").jsonPrimitive.boolean)
                    assertFailsWith<IllegalArgumentException>(name) { TagsPageLoader.read(rows, zone, "en") }
                assertFailsWith<IllegalArgumentException>(name) { add() }
                assertFailsWith<IllegalArgumentException>(name) { rename() }
                continue
            }
            assertEquals(expected.getValue("active").jsonPrimitive.boolean,
                TagsPageLoader.read(rows, zone, "en").activePlants.isNotEmpty(), name)
            for ((action, result) in listOf("add" to add(), "rename" to rename())) {
                val answer = expected.getValue(action).jsonObject
                val edits = result.writes.filterIsInstance<RecordWrite.Edit>()
                assertEquals(answer.getValue("changed").jsonPrimitive.int, edits.size, "$name: $action")
                assertEquals(answer.getValue("history").jsonPrimitive.int,
                    result.writes.count { it is RecordWrite.New }, "$name: $action history")
                val updated = edits.singleOrNull()?.let { source.edit(it.edits).data } ?: source.data
                assertEquals(answer.getValue("tags"), updated.getValue("Tags"), "$name: $action tags")
                // The decimal or status sent from the web is not rewritten just to rename a tag.
                for ((field, value) in raw) if (field != "Tags")
                    assertEquals(value, updated[field], "$name: $action keeps $field")
                assertNull(updated["tags"], "$name: $action keeps the tag field's spelling")
            }
        }
    }
}
