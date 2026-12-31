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

    @Test fun anAbsentChoiceIsNotAnExplicitEmptyOrPaddedChoice() {
        val display = PlantDisplay(PlantLayout.Grid, PlantSort.Room)
        val query = PlantQuery(tags = listOf("red"))
        fun saved(extra: String) = SavedPlantView(RawRecord.read(context.space, "savedViews",
            """{"id":"$id","filters":"tag=red"$extra}"""))
        assertTrue(saved("").matches(query, display))
        assertTrue(saved(""","sort":null,"layout":null""").matches(query, display))
        assertFalse(saved(""","layout":"" """).matches(query, display))
        assertFalse(saved(""","sort":" Room " """).matches(query, display))
        assertEquals(display, saved(""","layout":"" """).apply(display))
        val numbered = saved(""","layout":"2","sort":"3" """)
        assertEquals(PlantDisplay(PlantLayout.Table, PlantSort.Genus), numbered.apply(display))
        assertFalse(numbered.matches(query, numbered.apply(display))) // The web compares the chip text literally.
    }

    @Test fun onlySavedDisplayChoicesHaveToMatch() {
        val display = PlantDisplay(PlantLayout.Grid, PlantSort.Newest)
        val query = PlantQuery(tags = listOf("red"))
        fun saved(extra: String) = SavedPlantView(RawRecord.read(context.space, "savedViews",
            """{"id":"$id","filters":"tag=red"$extra}"""))
        assertTrue(saved("").matches(query, display))
        assertTrue(saved(""","sort":"Newest","layout":null""").matches(query, display))
        assertFalse(saved(""","layout":"Table"""").matches(query, display))
        assertFalse(saved(""","sort":"Name"""").matches(query, display))
        assertFalse(saved("").matches(PlantQuery(), display))
    }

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

    @Test fun undoUsesTheCurrentStrippedDeletionAndRejectsALaterOne() {
        val old = view("red")
        val deletion = PlantViews(listOf(old), false).delete(old, context, editor).single() as RecordWrite.Edit
        val removed = old.editToSave(deletion.edits)
        fun stripped(day: String) = RawRecord.read(context.space, "savedViews",
            """{"id":"$id","deletedAt":"$day","updatedAt":"2027-01-03T00:00:00Z"}""")
        val current = stripped(requireNotNull(removed.data.text("deletedAt")))
        val restored = PlantViews(listOf(current), false).undo(old, removed, context, editor).single() as RecordWrite.New
        assertEquals("42", restored.record.data["future"].toString())
        assertFalse(restored.record.data.isDeleted())
        assertFailsWith<ViewChanged> {
            PlantViews(listOf(stripped("2027-01-02T00:00:00Z")), false).undo(old, removed, context, editor)
        }
    }

    @Test fun twoViewsWithTheSameNameCannotBeOverwrittenByAccident() {
        val old = view("red")
        val second = RawRecord.read(context.space, "savedViews", old.json.replace(id, id.dropLast(1) + "2"))
        assertFailsWith<ViewChanged> {
            PlantViews(listOf(old, second), false).save(old, "Kitchen", PlantQuery(), PlantDisplay(), context, editor)
        }
    }
}
