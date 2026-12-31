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
    private fun record(kind: String, n: Int, fields: String, updated: String = version) = RawRecord.read(space, kind,
        """{"id":"${id(n)}","updatedAt":"$updated","future":42,$fields}""")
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

    @Test fun aHelperDeletesTheirOwnPictureFromSomeoneElsesEntryWithoutChangingTheEntry() = runTest {
        val others = record("timeline", 5,
            """"subjectId":"${id(1)}","kind":"Note","createdBy":"${id(7)}","photoIds":["${id(2)}"]""")
        val store = Store(plant, photo(2), others, entry)
        val album = store.album(CollectionRole.Helper)
        assertTrue(album.details(id(2)).canRemove)
        album.change(PhotoAction.Delete)
        assertTrue(store.find(photo(2).key)!!.isDeleted())
        assertEquals(others, store.find(others.key))
        assertEquals(plant, store.find(plant.key))
        // Cleaning the helper's own now-empty line is allowed, in the same commit.
        assertTrue(store.find(entry.key)!!.isDeleted())
        assertEquals(1, store.commits)
    }

    @Test fun protectsNewerEditsAndReceivedPhotos() = runTest {
        val store = Store(plant, photo(2, ""","receivedHistoryId":"${id(6)}","frame":{"future":true}"""))
        val album = store.album()
        assertFalse(album.details(id(2)).canRemove)
        assertFailsWith<IllegalArgumentException> { album.change(PhotoAction.Move(true)) }
        assertFailsWith<IllegalArgumentException> { album.change(PhotoAction.Delete) }
        album.change(PhotoAction.Frame(Crop(.25, .75, 2.0)), album.details(id(2)).frame.toString())
        val received = store.find(photo(2).key)!!
        store.records[received.key] = received.edit(received.data.setEdits("description", JsonPrimitive("From another device")))
        assertFailsWith<PhotoChanged> { album.change(PhotoAction.Describe("fresh"), "") }
        album.change(PhotoAction.Describe("  fresh  "), album.details(id(2)).description.orEmpty())
        assertEquals("fresh", album.details(id(2)).description)
        assertEquals(JsonPrimitive(true), store.find(photo(2).key)!!.data.obj("frame")["future"])
    }

    @Test fun savedArrowPointsAtTheFirstHandleInEitherDirection() = runTest {
        val store = Store(plant, photo(2))
        val album = store.album()
        album.change(PhotoAction.Draw(HistoryMarkupShape.Arrow, MarkPoints(.25, .75, .75, .75), "Root", id(10)))
        val mark = album.details(id(2)).marks.single()
        // The actual drawing uses this geometry on the fitted image, not the surrounding square.
        val head = mark.points.arrowHead(200.0, 100.0, 12.0)
        assertEquals(ImagePoint(50.0, 75.0), head.tip)
        assertEquals(ImagePoint(62.0, 69.0), head.wingA)
        assertEquals(ImagePoint(62.0, 81.0), head.wingB)
        album.change(PhotoAction.Adjust(mark.id, MarkPoints(.25, .75, .25, .25), "Root"), mark.version)
        val turned = album.details(id(2)).marks.single().points.arrowHead(200.0, 100.0, 12.0)
        assertEquals(ImagePoint(50.0, 75.0), turned.tip)
        assertEquals(setOf(ImagePoint(44.0, 63.0), ImagePoint(56.0, 63.0)), setOf(turned.wingA, turned.wingB))
    }

    @Test fun annotationsAreSeparateFromTheImage() = runTest {
        val store = Store(plant, photo(2))
        val album = store.album()
        val points = MarkPoints(.1, .2, .5, .6)
        album.change(PhotoAction.Draw(HistoryMarkupShape.Circle, points, null, id(10)))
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

    @Test fun savingAnUntouchedCaptionAfterASyncKeepsTheNewTextWithoutAsking() = runTest {
        val store = Store(plant, photo(2, ""","description":"Before""""))
        val album = store.album()
        val shown = album.details(id(2)).description!!
        val synced = photo(2, ""","description":"From another device"""")
        store.records[synced.key] = synced
        album.change(PhotoAction.Describe(shown), shown)
        assertEquals(synced, store.find(synced.key))
        assertEquals(0, store.commits)
    }

    @Test fun confirmingAnAlreadyChosenCoverDoesNotPromptOrWriteAgain() = runTest {
        val store = Store(plant, photo(2))
        // The confirmation was opened before another device chose the same photo.
        store.album().change(PhotoAction.Cover, id(6))
        assertEquals(plant, store.find(plant.key))
        assertEquals(0, store.commits)
    }

    @Test fun retryingTheSameDrawingAfterAnInterruptedSaveDoesNotDuplicateIt() = runTest {
        val store = Store(plant, photo(2))
        val album = store.album()
        var next = 30
        val live = context.copy(newId = { id(++next) })
        val draw = PhotoAction.Draw(HistoryMarkupShape.Circle, MarkPoints(.25, .6, .35, .6), "Root", id(20))
        album.save(id(2), draw, "", live, false) { true }
        val original = store.list(space, "photoMarkups").single()
        // The first transaction committed before the viewer acknowledged it. Next entry into Save must be a no-op.
        store.album().save(id(2), draw, "", live, false) { true }
        assertEquals(listOf(original), store.list(space, "photoMarkups"))
        assertEquals(1, store.commits)
        // Another device deleted that exact mark. A replay neither revives it nor adds a lookalike.
        val removed = original.edit(original.data.setEdits("deletedAt", JsonPrimitive(version)))
        store.records[removed.key] = removed
        store.album().save(id(2), draw, "", live, false) { true }
        assertEquals(listOf(removed), store.list(space, "photoMarkups"))
        assertEquals(1, store.commits)
    }

    @Test fun aDrawingChangedAfterAnInterruptedSaveKeepsTheChanges() = runTest {
        val store = Store(plant, photo(2))
        var next = 30
        val live = context.copy(newId = { id(++next) })
        val draw = PhotoAction.Draw(HistoryMarkupShape.Circle, MarkPoints(.25, .6, .35, .6), "Root", id(20))
        store.album().save(id(2), draw, "", live, false) { true }
        store.album().save(id(2), draw.copy(label = "New root", points = MarkPoints(.3, .6, .4, .6)), "", live, false) { true }
        val mark = store.album().details(id(2)).marks.single()
        assertEquals("New root", mark.label)
        assertEquals(MarkPoints(.3, .6, .4, .6), mark.points)
        // Another device changed it since, so the person is asked before it is replaced
        val saved = store.list(space, "photoMarkups").single()
        store.records[saved.key] = saved.edit(saved.data.setEdits("label", JsonPrimitive("Theirs")) +
            saved.data.setEdits("updatedAt", JsonPrimitive("2031-01-01T00:00:00Z")))
        val again = draw.copy(label = "Mine")
        val changed = assertFailsWith<PhotoChanged> { store.album().save(id(2), again, "", live, false) { true } }
        assertEquals("Theirs", store.album().details(id(2)).marks.single().label)
        store.album().save(id(2), again, changed.version, live, false) { true }
        assertEquals("Mine", store.album().details(id(2)).marks.single().label)
    }

    @Test fun anotherShapeAfterAnInterruptedSaveChangesTheSameMark() = runTest {
        val store = Store(plant, photo(2))
        val draw = PhotoAction.Draw(HistoryMarkupShape.Circle, MarkPoints(.25, .6, .35, .6), "Root", id(20))
        store.album().save(id(2), draw, "", context, false) { true }
        store.album().save(id(2), draw.copy(shape = HistoryMarkupShape.Arrow), "", context, false) { true }
        val mark = store.album().details(id(2)).marks.single()
        assertEquals(HistoryMarkupShape.Arrow, mark.shape)
        assertEquals("Root", mark.label)
        assertEquals(id(20), mark.id)
    }

    @Test fun aChangedDrawingAsksBeforeItBringsBackAMarkThatWasDeletedSince() = runTest {
        val store = Store(plant, photo(2))
        val draw = PhotoAction.Draw(HistoryMarkupShape.Circle, MarkPoints(.25, .6, .35, .6), "Root", id(20))
        store.album().save(id(2), draw, "", context, false) { true }
        // Sync keeps only the dates of a deleted mark
        val removed = record("photoMarkups", 20,
            """"createdAt":"2026-03-03T07:15:00Z","deletedAt":"2026-01-03T00:05:00Z"""", "2026-01-03T00:05:00Z")
        store.records[removed.key] = removed
        val changed = draw.copy(label = "Mine")
        val asked = assertFailsWith<PhotoChanged> { store.album().save(id(2), changed, "", context, false) { true } }
        assertEquals(removed, store.find(removed.key))
        store.album().save(id(2), changed, asked.version, context, false) { true }
        val mark = store.album().details(id(2)).marks.single()
        assertEquals("Mine", mark.label)
        assertEquals(HistoryMarkupShape.Circle, mark.shape)
        assertEquals(MarkPoints(.25, .6, .35, .6), mark.points)
        assertTrue(Instant.parse(mark.version) > Instant.parse("2026-01-03T00:05:00Z"))
    }

    @Test fun comparisonKeepsTheViewedPhotoActiveOnEitherSide() {
        val older = PlantPicture(id(2), Instant.parse("2025-01-01T10:00:00Z"), null)
        val newer = PlantPicture(id(3), now, null)
        val ordered = comparison(listOf(newer, older))
        assertEquals(PhotoPair(older.id, newer.id, true), firstPair(ordered, older.id))
        assertEquals(PhotoPair(older.id, newer.id, false), firstPair(ordered, newer.id))
    }

    @Test fun theMarkPickerAndPaintLayerKeepCreationOrderInsteadOfRandomIds() = runTest {
        fun drawing(n: Int, label: String, createdAt: String) = record("photoMarkups", n,
            """"photoId":"${id(2)}","shape":"Circle","label":"$label","createdAt":"$createdAt"""")
        val later = drawing(10, "Later", "2026-03-03T07:15:00Z")
        val earlier = drawing(11, "Earlier", "2026-03-03T08:30:00+02:00")
        val store = Store(plant, photo(2), later, earlier) // RecordStore lists by id, not date.
        assertEquals(listOf("Earlier", "Later"), store.album().details(id(2)).marks.map { it.label })
        assertEquals(0, store.commits)
    }

    @Test fun draggingUsesTheUprightPhotoAndStopsAtItsEdges() = runTest {
        val album = Store(plant, photo(2, ""","width":400,"height":800""")).album()
        val aspect = album.details(id(2)).aspect
        assertEquals(.5, aspect)
        // The portrait fills the 300 by 200 preview at 300 by 600.
        val opened = Crop(x = 0.0).moved(300, 200, aspect)
        assertEquals(Crop(), opened)
        assertEquals(.5, opened.copy(zoom = 2.0).moved(300, 200, aspect).x)
        val loading = Crop(y = .2, zoom = 2.0)
        assertEquals(loading, loading.moved(300, 200, null).moved(300, 200, aspect))
        val bottom = Crop().moved(300, 200, aspect, dx = 100.0, dy = -900.0)
        assertEquals(.5, bottom.x)
        assertEquals(5.0 / 6, bottom.y, 1e-9)
        assertEquals(.8, bottom.moved(300, 200, aspect, dy = 20.0).y, 1e-9)
        val wide = Crop(zoom = 2.0).moved(300, 200, 3.0, dx = 120.0, dy = 400.0)
        assertEquals(Crop(.4, .25, 2.0), wide)
        assertEquals(Crop(.4, .5), wide.copy(zoom = 1.0).moved(300, 200, 3.0))
    }

    @Test fun aViewerCannotSaveAFrame() = runTest {
        val store = Store(plant, photo(2))
        val album = store.album(CollectionRole.Viewer)
        val details = album.details(id(2))
        assertFalse(details.canChange)
        assertFailsWith<IllegalArgumentException> {
            album.change(PhotoAction.Frame(Crop(zoom = 2.0)), details.frame.toString())
        }
        assertEquals(0, store.commits)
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
