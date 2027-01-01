package app.stikling.core.care

import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.RecordOwner
import app.stikling.core.storage.RecordSpace
import app.stikling.core.storage.webField
import app.stikling.core.sync.CollectionRole
import app.stikling.core.today.RecordWrite
import app.stikling.core.today.WriteContext
import kotlin.test.*
import kotlin.time.Instant
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.jsonPrimitive

class CareSheetOwnKindTest {
    private val space = RecordSpace(RecordOwner.Collection, "synthetic")
    private val context = WriteContext(space, Instant.parse("2026-03-04T12:00:00Z"), TimeZone.UTC, null) { error("Unexpected id") }
    private val editor = OwnCareKindWrites(context, CollectionRole.Editor)
    private fun row(id: String, fields: String) = RawRecord.read(space, "ownCareKinds", """{"id":"$id",$fields}""")

    @Test
    fun aNewKindIsPickedWithoutLoggingCareAndASecondTapUsesTheSameRecord() {
        val (writes, picked) = editor.forCareSheet(emptyList(), "  Mist  ", CareKind.Watered, true)
        val created = assertIs<RecordWrite.New>(writes.single()).record
        assertEquals("ownCareKinds", created.key.kind)
        assertEquals(created.key.id, picked.id)
        assertEquals("Mist", picked.name)
        assertEquals(CareKind.Watered, picked.countsAs)
        assertEquals("true", created.data.webField("onHistory")!!.jsonPrimitive.content)
        val (again, same) = editor.forCareSheet(listOf(created), "mist", null, false)
        assertTrue(again.isEmpty())
        assertEquals(picked, same)
    }

    @Test
    fun usingAnExistingKindPicksItsRealIdNameAndCountingRuleWithoutChangingIt() {
        val existing = row("00000000-0000-4000-8000-000000000001",
            """"name":"Leaf mist","countsAs":null,"COUNTSAS":"Fertilised","onHistory":true,"futureField":42""")
        val (writes, picked) = editor.forCareSheet(listOf(existing), " LEAF MIST ", CareKind.Watered, false)
        assertTrue(writes.isEmpty())
        assertEquals(existing.key.id, picked.id)
        assertEquals("Leaf mist", picked.name)
        assertEquals(CareKind.Fertilised, picked.countsAs)
    }

    @Test
    fun theRegularAddPathCanBringBackTheNameAndTheSheetPicksItsNewUse() {
        val (_, original) = editor.forCareSheet(emptyList(), "Mist", CareKind.Fertilised, true)
        val removed = row(original.id,
            """"name":"Mist","countsAs":"Fertilised","onHistory":true,"deletedAt":"2026-03-01T10:00:00Z","futureField":42""")
        val (writes, picked) = editor.forCareSheet(listOf(removed), "mist", null, false)
        val restored = removed.editToSave(assertIs<RecordWrite.Edit>(writes.single()).edits)
        assertEquals("42", restored.data.webField("futureField")!!.jsonPrimitive.content)
        assertEquals(original.id, picked.id)
        assertEquals("mist", picked.name)
        assertNull(picked.countsAs)
        assertFalse(picked.isDeleted)
    }

    @Test
    fun helpersAndViewersCannotAddEvenByPassingTheNameOfAnExistingKind() {
        val (writes, _) = editor.forCareSheet(emptyList(), "Mist", null, false)
        val rows = listOf(assertIs<RecordWrite.New>(writes.single()).record)
        for (role in listOf(CollectionRole.Helper, CollectionRole.Viewer)) {
            val guest = OwnCareKindWrites(context, role)
            for (name in listOf("Mist", "Different")) {
                assertFailsWith<IllegalArgumentException> { guest.forCareSheet(rows, name, null, false) }
            }
        }
    }
}
