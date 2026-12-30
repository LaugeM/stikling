package app.stikling.core.plants

import app.stikling.core.storage.MainSpaces
import app.stikling.core.storage.RawRecord
import app.stikling.core.sync.CollectionRole
import app.stikling.core.today.RecordWrite
import app.stikling.core.today.WriteContext
import kotlin.test.*
import kotlin.time.Instant
import kotlinx.datetime.TimeZone

class PlantViewsTest {
    private val id = "abcdef00-1234-4567-89ab-000000000001"
    private val context = WriteContext(MainSpaces.collection, Instant.parse("2026-12-30T12:00:00Z"),
        TimeZone.UTC, null) { id }
    private val editor = CollectionRole.Editor
    private fun view(tag: String) = RawRecord.read(context.space, "savedViews",
        """{"id":"$id","Name":"Kitchen","filters":"tag=$tag","future":42}""")

    @Test fun replacingKeepsUnknownFieldsAndChecksWhoCanEdit() {
        val old = view("red")
        val views = PlantViews(listOf(old), false)
        val query = PlantQuery(tags = listOf("purple"))
        val display = PlantDisplay(PlantLayout.Table, PlantSort.Genus, "Name,Room", "Room desc")
        val write = views.save(old, "Kitchen", query, display, context, editor).single() as RecordWrite.Edit
        val saved = SavedPlantView(old.editToSave(write.edits))
        assertEquals(query, saved.filters)
        assertEquals(display, saved.apply(PlantDisplay()))
        assertEquals("42", saved.record.data["future"].toString())
        for (role in listOf(CollectionRole.Helper, CollectionRole.Viewer)) {
            assertFails { views.save(old, "Kitchen", query, display, context, role) }
            assertFails { views.delete(old, context, role) }
        }
    }

    @Test fun aNewerViewCannotBeReplacedDeletedOrOverwrittenByUndo() {
        val old = view("red")
        val current = PlantViews(listOf(view("green")), false)
        for (opened in listOf(null, old)) assertFailsWith<ViewChanged> {
            current.save(opened, "kitchen", PlantQuery(), PlantDisplay(), context, editor)
        }
        assertFailsWith<ViewChanged> { current.delete(old, context, editor) }
        assertFailsWith<ViewChanged> { current.undo(old, old, context, editor) }
    }
}
