package app.stikling.core.sync

import app.stikling.core.goldenVectors
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Instant

/** Run the shared Stikling.Core fixtures in tests/golden-vectors. */
class SyncGoldenVectorsTest {
    private val zone = TimeZone.UTC
    private fun JsonObject.text(name: String): String = requireNotNull(getValue(name).string)

    private fun cases(file: String, check: (String, JsonObject, JsonElement) -> Unit) {
        val root = wireJson.parseToJsonElement(goldenVectors(file)).jsonObject
        val rows = root.getValue("cases").jsonArray
        assertTrue(rows.isNotEmpty(), file)
        for (row in rows) {
            val case = row.jsonObject
            check(case.text("name"), case.getValue("input").jsonObject, case.getValue("expected"))
        }
    }

    @Test
    fun mainCollectionChoice() = cases("main-collection") { name, input, result ->
        val mine = input.getValue("collections").jsonArray.map {
            val member = it.jsonObject
            Membership(member.text("id"), "", CollectionRole.Editor, isOwner = member.getValue("isOwner").jsonPrimitive.boolean)
        }
        assertEquals(result.string, mainCollection(mine, input["storedMain"].string)?.id, name)
    }

    @Test
    fun collectionNames() = cases("collection-names") { name, input, result ->
        val collection = input.text("name")
        val isOwner = input.getValue("isOwner").jsonPrimitive.boolean
        val expected = result.jsonObject
        fun check(label: CollectionLabel, of: String) {
            val written = expected.getValue(of).jsonObject
            assertEquals(written.text("kind"), label.kind.name, "$name, $of")
            assertEquals(written.text("text"), label.text, "$name, $of")
            val owners = label.text.takeIf { label.kind == CollectionLabelKind.Owners }
            assertEquals(written["possessive"].string, owners?.let { possessive(it, input.text("language")) }, "$name, $of")
        }
        check(collectionLabel(collection, isOwner, input["ownerName"].string), "listed")
        check(copyLabel(collection, input.getValue("yours").jsonPrimitive.boolean, isOwner,
            input["ownerName"].string, input["personName"].string), "copy")
    }

    @Test
    fun limitsAndNames() = cases("sync-rules") { name, _, result ->
        val expected = result.jsonObject
        assertEquals(expected.getValue("maxAheadSeconds").jsonPrimitive.long, SyncRules.maxAhead.inWholeSeconds, name)
        assertEquals(expected.getValue("maxRecordLength").jsonPrimitive.int, SyncRules.MAX_RECORD_LENGTH, name)
        assertEquals(expected.getValue("keptWhenDeleted").jsonArray.map { it.string }, SyncRules.keptWhenDeleted, name)
        assertEquals(expected.getValue("mergeableKinds").jsonArray.map { it.string }, SyncRules.mergeableKinds, name)
        assertEquals(expected.getValue("namedWhenDeletedKinds").jsonArray.map { it.string }, SyncRules.namedWhenDeletedKinds, name)
        assertEquals(expected.getValue("maxKeptNameLength").jsonPrimitive.int, SyncRules.MAX_KEPT_NAME_LENGTH, name)
    }

    @Test
    fun replaces() = cases("replaces") { name, input, result ->
        val win = SyncRules.replaces(input.text("incoming"), input.text("current"), zone)
        assertEquals(result.jsonPrimitive.boolean, win, name)
    }

    @Test
    fun problem() = cases("problem") { name, input, result ->
        val reason = SyncRules.problem(input.text("data"), Instant.parse(input.text("now")), zone)
        assertEquals(result.string, reason, name)
    }

    @Test
    fun asStored() = cases("as-stored") { name, input, result ->
        val raw = SyncRules.asStored(input.text("kind"), input.getValue("data").toString(), zone)
        assertEquals(result, wireJson.parseToJsonElement(raw), name)
    }

    @Test
    fun returningDeletion() = cases("returning-deletion") { name, input, result ->
        val incoming = input.getValue("incoming")
        val current = input.getValue("current")
        val apply = SyncRules.shouldApplyPull(incoming.toString(), current.toString(), zone)
        val expected = result.jsonObject
        assertEquals(expected.getValue("received").jsonPrimitive.int, if (apply) 1 else 0, name)
        assertEquals(expected.getValue("kept"), if (apply) incoming else current, name)
    }

    @Test
    fun maySend() = cases("may-send") { name, input, result ->
        val raw = input.getValue("data").toString()
        for (role in CollectionRole.entries) {
            val allowed = HelperSync.maySend(input.text("kind"), raw, input.text("personId"), role)
            assertEquals(result.jsonObject.getValue(role.name).jsonPrimitive.boolean, allowed, "$name ($role)")
        }
    }

    @Test
    fun mergeTargets() = cases("merge-targets") { name, input, result ->
        val records = input.getValue("records").jsonArray.map {
            val row = it.jsonObject
            MergeLink(
                row.text("id"),
                Instant.parse(row.text("createdAt")),
                row.hasValue("deletedAt"),
                row["mergedIntoId"].string,
            )
        }
        val target = MergeTargets(records).find(input.text("id"))
        for (kind in SyncRules.mergeableKinds) {
            assertEquals(result.jsonObject.getValue(kind).string, target, "$name ($kind)")
        }
    }
}
