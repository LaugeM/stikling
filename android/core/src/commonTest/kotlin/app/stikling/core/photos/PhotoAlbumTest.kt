package app.stikling.core.photos

import app.stikling.core.storage.*
import app.stikling.core.plants.PlantPicture
import app.stikling.core.sync.CollectionRole
import app.stikling.core.today.*
import app.stikling.core.timeline.*
import kotlin.test.*
import kotlin.time.Instant
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.*

class PhotoAlbumTest {
    private val space = MainSpaces.collection
    private fun id(n: Int) = "00000000-0000-0000-0000-" + n.toString().padStart(12, '0')
    private val now = Instant.parse("2026-01-03T00:00:00Z")
    private val version = "2026-01-01T00:00:00Z"
    private val context = WriteContext(space, now, TimeZone.UTC, id(8)) { id(9) }
    private fun record(kind: String, n: Int, fields: String) = RawRecord.read(space, kind,
        """{"id":"${id(n)}","updatedAt":"$version","future":42,$fields}""")
    private val plant = record("plants", 1, """"coverPhotoId":"${id(2)}" """)
    private fun photo(n: Int, extra: String = "") = record("photos", n,
        """"subjectId":"${id(1)}","createdBy":"${id(8)}","takenAt":"$version"$extra""")
    private val entry = record("timeline", 4,
        """"subjectId":"${id(1)}","kind":"Note","createdBy":"${id(8)}","photoIds":["${id(2)}"]""")

    private inner class Store(vararg input: RawRecord) : RecordStore by TodayStore(JsonObject(emptyMap())) {
        val records = input.associateBy { it.key }.toMutableMap()
        var locked = false
        var commits = 0
        override suspend fun list(space: RecordSpace, kind: String) = records.values.filter { it.key.kind == kind }
        override suspend fun find(key: RecordKey) = records[key]
        override suspend fun findMany(space: RecordSpace, kind: String, ids: Collection<String>) =
            ids.mapNotNull { find(RecordKey(space, kind, it)) }
        override suspend fun <T> withPullLock(block: suspend () -> T): T {
            check(!locked)
            locked = true
            return try { block() } finally { locked = false }
        }
        override suspend fun saveLocal(records: List<RawRecord>) {
            check(locked)
            commits++
            records.forEach { this.records[it.key] = it }
        }
        fun album(role: CollectionRole = CollectionRole.Editor) = PhotoAlbum(this, plant.key, role, context.createdBy)
    }

    private suspend fun PhotoAlbum.change(action: PhotoAction, stamp: String = version) =
        save(id(2), action, stamp, context, false) { true }

    @Test fun deleteKeepsBytesLinkedAndOnlyRemovesEmptyLines() = runTest {
        val text = record("timeline", 5, """"subjectId":"${id(1)}","text":"keep","photoIds":["${id(2)}"]""")
        val more = record("timeline", 6, """"subjectId":"${id(1)}","photoIds":["${id(2)}","${id(3)}"]""")
        val store = Store(plant, photo(2), photo(3), entry, text, more)
        store.album().change(PhotoAction.Delete)
        assertEquals(1, store.commits)
        assertTrue(store.find(photo(2).key)!!.isDeleted())
        assertTrue(store.find(entry.key)!!.isDeleted())
        assertEquals(text, store.find(text.key))
        assertEquals(more, store.find(more.key))
        assertEquals(JsonNull, store.find(plant.key)!!.data["coverPhotoId"])
        assertTrue(store.records.values.all { it.data["future"] == JsonPrimitive(42) })
    }

    @Test fun movingBackReusesTheEntryOrMakesOneWhenNeeded() = runTest {
        val store = Store(plant, photo(2), photo(3), entry)
        val album = store.album()
        album.change(PhotoAction.Move(true))
        assertEquals(id(3), album.details(id(2)).cover)
        // The confirmation on another device still means move to references, not toggle back.
        album.change(PhotoAction.Move(true))
        assertEquals(1, store.commits)
        assertTrue(album.details(id(2)).reference)
        album.change(PhotoAction.Move(false), album.details(id(2)).version)
        assertEquals(listOf(entry), store.list(space, "timeline"))
        val orphan = Store(plant, photo(2, ""","isReference":true"""))
        orphan.album().change(PhotoAction.Move(false))
        assertEquals(id(2), orphan.list(space, "timeline").single().data.getValue("photoIds").jsonArray.single().jsonPrimitive.content)
    }

    @Test fun helpersChangeOnlyTheirOwnPhotosAndNeverTheCover() = runTest {
        val store = Store(plant, photo(2), entry)
        val album = store.album(CollectionRole.Helper)
        assertFailsWith<IllegalArgumentException> { album.change(PhotoAction.Cover, id(2)) }
        assertFailsWith<IllegalArgumentException> { store.album(CollectionRole.Viewer).change(PhotoAction.Delete) }
        assertFailsWith<IllegalArgumentException> { PhotoAlbum(store, plant.key, CollectionRole.Helper, id(7))
            .save(id(2), PhotoAction.Delete, version, context.copy(createdBy = id(7)), false) { true } }
        album.change(PhotoAction.Delete)
        assertEquals(plant, store.find(plant.key))
        assertTrue(store.find(entry.key)!!.isDeleted())
    }

    @Test fun protectsNewerEditsAndReceivedPhotos() = runTest {
        val store = Store(plant, photo(2, ""","receivedHistoryId":"${id(6)}","frame":{"future":true}"""))
        val album = store.album()
        assertFalse(album.details(id(2)).canRemove)
        assertFailsWith<IllegalArgumentException> { album.change(PhotoAction.Move(true)) }
        assertFailsWith<IllegalArgumentException> { album.change(PhotoAction.Delete) }
        album.change(PhotoAction.Frame(Crop(.25, .75, 2.0)))
        assertFailsWith<PhotoChanged> { album.change(PhotoAction.Describe("fresh")) }
        album.change(PhotoAction.Describe("  fresh  "), album.details(id(2)).version)
        assertEquals("fresh", album.details(id(2)).description)
        assertEquals(JsonPrimitive(true), store.find(photo(2).key)!!.data.obj("frame")["future"])
    }

    @Test fun annotationsAreSeparateFromTheImage() = runTest {
        val store = Store(plant, photo(2))
        val album = store.album()
        val points = MarkPoints(.1, .2, .5, .6)
        album.change(PhotoAction.Draw(HistoryMarkupShape.Circle, points))
        val mark = album.details(id(2)).marks.single()
        album.change(PhotoAction.Adjust(mark.id, points.copy(x1 = .2), "New"), mark.version)
        val moved = album.details(id(2)).marks.single()
        assertEquals("New", moved.label)
        assertEquals(.2, moved.points.x1)
        album.change(PhotoAction.Adjust(mark.id, null, null), moved.version)
        assertTrue(album.details(id(2)).marks.isEmpty())
        assertEquals(photo(2), store.find(photo(2).key))
    }

    @Test fun aMeasurementKeepsItsHistoryLineWhenTheLastPhotoGoes() = runTest {
        val measurement = record("measurements", 5, """"entryId":"${id(4)}","kind":"Height","value":12""")
        val store = Store(plant, photo(2), entry, measurement)
        store.album().change(PhotoAction.Delete)
        assertEquals(measurement, store.find(measurement.key))
        val kept = store.find(entry.key)!!
        assertFalse(kept.isDeleted())
        assertEquals("Measured", kept.data.str("event"))
        assertTrue(kept.data.getValue("photoIds").jsonArray.isEmpty())
    }

    @Test fun aHelperReturningTheirOwnReferenceAddsASyncableNote() = runTest {
        val store = Store(plant, photo(2, ""","isReference":true"""))
        store.album(CollectionRole.Helper).change(PhotoAction.Move(false))
        val note = store.list(space, "timeline").single()
        assertEquals("Note", note.data.str("kind"))
        assertEquals(id(8), note.data.str("createdBy"))
        assertEquals(plant, store.find(plant.key))
    }

    @Test fun changingCollectionsBeforeCommitLeavesTheEntireBatchAlone() = runTest {
        val store = Store(plant, photo(2), entry)
        var checks = 0
        assertFailsWith<IllegalStateException> {
            store.album().save(id(2), PhotoAction.Delete, version, context, false) { ++checks == 1 }
        }
        assertEquals(0, store.commits)
        assertEquals(plant, store.find(plant.key))
        assertEquals(entry, store.find(entry.key))
        assertEquals(photo(2), store.find(photo(2).key))
    }

    @Test fun followsWebViewerExamples() = runTest {
        for (case in photoCases("photo-viewer")) {
            val input = case.obj("input")
            val expected = case.obj("expected")
            fun value(key: String) = input.getValue(key).jsonPrimitive.double
            fun ids(key: String) = expected.getValue(key).jsonArray.map { it.jsonPrimitive.content }
            val photos = input.getValue("photos").jsonArray.map { it.jsonObject }
                .filterNot { it.getValue("isReference").jsonPrimitive.boolean }
                .map { PlantPicture(it.str("id")!!, Instant.parse(it.str("takenAt")!!), null) }
            val ordered = comparison(photos + photos)
            assertEquals(ids("ordered"), ordered.map { it.id })
            val pair = firstPair(ordered, input.str("id")!!)
            assertEquals(expected.str("first"), pair?.first)
            assertEquals(expected.str("second"), pair?.second)
            assertEquals(expected.str("caption"), photoCaption(input.str("text")!!))
            val crop = Crop.from(value("x"), value("y"), value("zoom"))
            assertEquals(expected.photoCrop() ?: Crop(), crop)
            assertEquals(expected["frame"] == JsonNull, crop.stored(null) == JsonNull)
        }
    }
}
