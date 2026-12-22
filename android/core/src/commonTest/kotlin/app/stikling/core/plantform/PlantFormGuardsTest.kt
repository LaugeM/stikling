package app.stikling.core.plantform

import app.stikling.core.storage.*
import app.stikling.core.sync.CollectionRole
import app.stikling.core.today.*
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.*
import kotlin.test.*
import kotlin.time.Instant

class PlantFormGuardsTest {
    private val id = "abababab-0000-0000-0000-000000000001"
    private val space = RecordSpace(RecordOwner.Collection, "sample")
    private val ctx = WriteContext(space, Instant.parse("2026-06-05T05:42:00Z"), TimeZone.UTC, null) { error("No id should be used.") }
    private fun row(s: String) = RawRecord.read(space, "plants", s)

    @Test
    fun aSimpleEditKeepsUnknownChildrenAndDoesNotFillInAbsentFields() {
        val raw = row("""{"id":"$id","nickname":"old","extra":[{"v":null,"deep":[8,7]}]}""")
        val change = BasicPlantFormWrites.editBasic(raw, "new", null, { null }, CollectionRole.Editor, ctx).single() as RecordWrite.Edit
        val saved = raw.edit(change.edits).data
        assertEquals(raw.data["extra"], saved["extra"])
        assertFalse("placeId" in saved)
        assertFalse("origin" in saved)
        assertEquals("new", saved.getValue("nickname").jsonPrimitive.content)
    }

    @Test
    fun changesThatNeedTheAdvancedFormAreNotPartlyApplied() {
        val raw = row("""{"id":"$id","nickname":"old","soldPrice":-5}""")
        assertEquals("advancedForm", assertFailsWith<IllegalArgumentException> {
            BasicPlantFormWrites.editBasic(raw, "new", null, { null }, CollectionRole.Editor, ctx)
        }.message)
        assertEquals(-5, raw.data.getValue("soldPrice").jsonPrimitive.int)
    }

    @Test
    fun inputExtensionsCannotReplaceFieldsOwnedByThePlantForm() {
        assertEquals("extension", assertFailsWith<IllegalArgumentException> {
            BasicPlantFormWrites.createFirst("Fern", null, buildJsonObject { put("updatedAt", "bad") }, CollectionRole.Editor, ctx)
        }.message)
    }
}
