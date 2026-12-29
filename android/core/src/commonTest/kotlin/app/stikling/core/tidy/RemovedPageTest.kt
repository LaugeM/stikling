package app.stikling.core.tidy

import app.stikling.core.media.*
import app.stikling.core.sync.PhotoSize
import app.stikling.core.today.TodayStore
import app.stikling.core.care.SubjectType
import app.stikling.core.goldenVectors
import app.stikling.core.storage.*
import app.stikling.core.sync.CollectionRole
import app.stikling.core.sync.wireJson
import app.stikling.core.today.RecordWrite
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.*
import kotlin.test.*
import kotlin.time.Instant

class RemovedPageTest {
    private val now = Instant.parse("2026-01-03T22:30:00Z")
    private val zone = TimeZone.of("+02:00")
    private val labels = RemovedPageLabels("Name unknown", "Unknown cutting", "Note with photos") { "Photo of " + it }
    private val space = RecordSpace(RecordOwner.Collection, "synthetic")
    private val at = "2026-01-03T21:59:00Z"
    private fun id(n: Int) = "abcdef00-1234-4567-89ab-" + n.toString().padStart(12, '0')
    private fun raw(kind: String, n: Int, fields: String) =
        RawRecord.read(space, kind, """{"id":"${id(n)}",$fields}""")

    @Test fun validNotesWithNullPhotoListsOrNullElementsCanBeShownAndRestored() = runTest {
        val owner = raw("plants", 1, """"nickname":"Ivy"""")
        val fields = """"kind":"Note","subjectId":"${id(1)}","deletedAt":"$at""""
        val plain = raw("timeline", 2, """$fields,"text":"First note","photoIds":null""")
        val illustrated = raw("timeline", 3, """$fields,"text":"Second note","PhotoIds":[null,"${id(4)}",null]""")
        val rows = listOf(owner, plain, illustrated)
        val loader = RemovedPageLoader(space, { k -> rows.filter { it.key.kind == k } }, { false })
        val notes = loader.load(CollectionRole.Editor, now, zone, labels).sections.single().rows.associateBy { it.item.id }
        assertEquals(setOf(id(2), id(3)), notes.keys)
        assertEquals("First note", notes.getValue(id(2)).title)
        assertNull(notes.getValue(id(2)).item.photoId)
        assertEquals(id(4), notes.getValue(id(3)).item.photoId)
        for (entry in listOf(plain, illustrated)) {
            val result = loader.preparePutBack(notes.getValue(entry.key.id).item, CollectionRole.Editor, null, now, zone)
            assertTrue(result.putBack)
            val edit = result.writes.single() as RecordWrite.Edit
            assertEquals(entry.key, edit.key)
            val restored = entry.editToSave(edit.edits)
            assertEquals(JsonNull, restored.data.webField("deletedAt"))
            assertEquals(entry.data.webField("photoIds"), restored.data.webField("photoIds"))
            assertTrue(result.queueUpload.isEmpty())
        }
        // Only null is ignored; the web refuses malformed non-null IDs.
        val bad = raw("timeline", 5, """$fields,"photoIds":[null,"not-a-guid"]""")
        assertFailsWith<IllegalArgumentException> {
            RemovedPageLoader(space, { k -> listOf(owner, bad).filter { it.key.kind == k } }, { false })
                .load(CollectionRole.Editor, now, zone, labels)
        }
    }

    @Test fun restoringAPhotoSkipsNullReferencesAndLeavesUnrelatedDeletionsAlone() = runTest {
        val owner = raw("plants", 1, """"nickname":"Fern"""")
        val deleted = """"subjectId":"${id(1)}","deletedAt":"$at""""
        val photo = raw("photos", 2, deleted)
        val unrelated = raw("timeline", 3, """$deleted,"kind":"Photo","photoIds":null""")
        val linked = raw("timeline", 4, """$deleted,"kind":"Photo","photoIds":[null,"${id(2)}"]""")
        val rows = listOf(owner, photo, unrelated, linked)
        val loader = RemovedPageLoader(space, { k -> rows.filter { it.key.kind == k } }, { true })
        val selected = loader.load(CollectionRole.Editor, now, zone, labels).sections.single().rows.single().item
        val result = loader.preparePutBack(selected, CollectionRole.Editor, null, now, zone)
        assertTrue(result.putBack)
        assertEquals(listOf(photo.key, linked.key), result.writes.map { (it as RecordWrite.Edit).key })
        assertEquals(listOf(id(2)), result.queueUpload)
    }

    @Test
    fun onlyEditorsCanOpenTheGroupsAndItemsStayInWebOrder() {
        val cases = wireJson.parseToJsonElement(goldenVectors("recently-removed-page")).jsonObject.getValue("cases").jsonArray
        assertEquals(3, cases.size)
        for (c in cases.map { it.jsonObject }) {
            val i = c.getValue("input").jsonObject
            val expected = c.getValue("expected").jsonObject
            val role = CollectionRole.valueOf(i.getValue("role").jsonPrimitive.content)
            assertEquals(expected.getValue("canEdit").jsonPrimitive.boolean, RemovedPageRules.mayOpen(role))
            val items = i.getValue("kinds").jsonArray.mapIndexed { index, kind ->
                RemovedItem(RemovedKind.valueOf(kind.jsonPrimitive.content), id(index + 1), now, "Sample", "Note",
                    null, RemovedOwner(id(6), SubjectType.Plant, "Ivy", false))
            }
            val report = RemovedReport(items, 2)
            if (!RemovedPageRules.mayOpen(role)) {
                assertFailsWith<IllegalArgumentException> { RemovedPageRules.show(report, role, now, zone, labels) }
            } else {
                val page = RemovedPageRules.show(report, role, now, zone, labels)
                val groups = expected.getValue("groups").jsonArray
                assertEquals(groups.map { it.jsonObject.getValue("kind").jsonPrimitive.content }, page.sections.map { it.kind.name })
                assertEquals(groups.map { it.jsonObject.getValue("ids").jsonArray.map { it.jsonPrimitive.content } },
                    page.sections.map { g -> g.rows.map { it.item.id } })
                assertEquals(2, page.stripped)
            }
        }
    }

    @Test
    fun childrenUseTheTypeAndIdOfTheirOwnerForTheNameRemovalAndLink() = runTest {
        val plant = raw("plants", 1, """"nickname":"Fern","deletedAt":"$at"""")
        val cutting = raw("propagations", 1, """"nickname":"Cutting","deletedAt":null""")
        val kinds = listOf(SubjectType.Plant, SubjectType.Propagation, SubjectType.Pot, SubjectType.Wish, SubjectType.Place)
        val children = kinds.flatMapIndexed { i, type ->
            val owner = """"subjectId":"${id(1)}","subjectType":"${type.name}","deletedAt":"$at""""
            listOf(raw("photos", 2 + i * 2, owner), raw("timeline", 3 + i * 2, """$owner,"kind":"Note""""))
        }
        val records = listOf(plant, cutting) + children
        val loader = RemovedPageLoader(space, { kind -> records.filter { it.key.kind == kind } }, { true })
        val groups = loader.load(CollectionRole.Editor, now, zone, labels).sections
        val photos = groups.single { it.kind == RemovedKind.Photo }.rows
        val notes = groups.single { it.kind == RemovedKind.Note }.rows
        assertEquals(listOf(id(2), id(4)), photos.map { it.item.id })
        assertEquals(listOf(id(3), id(5)), notes.map { it.item.id })
        for (pair in listOf(photos, notes)) {
            assertEquals(listOf("Fern", "Cutting"), pair.map { it.ownerName })
            assertEquals(listOf(Instant.parse(at), null), pair.map { it.item.owner?.removedAt })
            assertEquals(listOf("Fern", null), pair.map { it.alsoPutsBack })
            assertEquals(listOf("plants/" + id(1), "propagations/" + id(1)), pair.map { it.openLink })
        }
    }

    @Test
    fun onlyARecoverableOwnerGetsTheHiddenSyncRemoval() = runTest {
        val stamps = """"deletedAt":"$at","DeletedAt":null"""
        val hidden = raw("plants", 1, """"nickname":"Fern",$stamps""")
        val missingName = raw("propagations", 2, stamps)
        val invalidStamp = raw("plants", 3, """"nickname":"Ivy","deletedAt":false,"DeletedAt":null""")
        val old = raw("plants", 4, """"nickname":"Palm","deletedAt":"2025-01-02T10:00:00Z","DeletedAt":null""")
        // Restoring this plant must not resurrect apparently live children without a separate action.
        val seenAsLive = raw("photos", 5, """"subjectId":"${id(1)}",$stamps""")
        val note = raw("timeline", 6, """"subjectId":"${id(1)}","kind":"Note",$stamps""")
        val all = listOf(hidden, missingName, invalidStamp, old, seenAsLive, note)
        val loader = RemovedPageLoader(space, { k -> all.filter { it.key.kind == k } }, { true })
        val page = loader.load(CollectionRole.Editor, now, zone, labels)
        val row = page.sections.single().rows.single()
        assertEquals(hidden.key.id, row.item.id)
        assertEquals(RemovalSpellings(null, Instant.parse(at)), row.removalSpellings)
        assertEquals(1, page.stripped)
        val edits = loader.preparePutBack(row.item, CollectionRole.Editor, null, now, zone)
        assertEquals(listOf(hidden.key), edits.writes.map { (it as RecordWrite.Edit).key })
        assertTrue(edits.queueUpload.isEmpty())
    }

    @Test
    fun anUntypedPhotoCanCountAsMissingWithoutOfferingTheWrongOwner() = runTest {
        val cutting = raw("propagations", 1, """"nickname":"Cutting","deletedAt":null""")
        val photo = raw("photos", 2, """"subjectId":"${id(1)}","deletedAt":"$at"""")
        val records = listOf(cutting, photo)
        for (hasImage in listOf(false, true)) {
            val loader = RemovedPageLoader(space, { kind -> records.filter { it.key.kind == kind } }, { hasImage })
            val page = loader.load(CollectionRole.Editor, now, zone, labels)
            assertTrue(page.sections.isEmpty(), "An absent type does not identify this cutting")
            assertEquals(if (hasImage) 0 else 1, page.stripped)
        }
    }

    @Test
    fun puttingBackAPhotoLeavesAnotherSubjectsEmptyEntryRemoved() = runTest {
        val plant = raw("plants", 1, """"nickname":"Fern","deletedAt":"$at"""")
        val cutting = raw("propagations", 1, """"nickname":"Cutting","deletedAt":"$at"""")
        val plantChild = """"subjectId":"${id(1)}","subjectType":"Plant","deletedAt":"$at""""
        val cuttingChild = """"subjectId":"${id(1)}","subjectType":"Propagation","deletedAt":"$at""""
        val photo = raw("photos", 2, plantChild)
        val fields = """"kind":"Photo","photoIds":["${id(2)}"]"""
        val linked = raw("timeline", 3, """$plantChild,$fields""")
        val other = raw("timeline", 4, """$cuttingChild,$fields""")
        val records = listOf(plant, cutting, photo, linked, other)
        val loader = RemovedPageLoader(space, { kind -> records.filter { it.key.kind == kind } }, { true })
        val shown = loader.load(CollectionRole.Editor, now, zone, labels).sections.single { it.kind == RemovedKind.Photo }.rows.single()
        val result = loader.preparePutBack(shown.item, CollectionRole.Editor, null, now, zone)
        assertEquals(listOf(plant.key, photo.key, linked.key), result.writes.map { (it as RecordWrite.Edit).key })
        assertEquals(listOf(id(2)), result.queueUpload)
    }

    @Test
    fun loadingChecksTheRoleBeforeReadingAnything() = runTest {
        var reads = 0
        val loader = RemovedPageLoader(space, { reads++; emptyList() }, { reads++; false })
        for (role in listOf(CollectionRole.Helper, CollectionRole.Viewer)) {
            assertFailsWith<IllegalArgumentException> { loader.load(role, now, zone, labels) }
            assertFailsWith<IllegalArgumentException> {
                loader.preparePutBack(RemovedItem(RemovedKind.Photo, id(4), now, null, null, id(4), null), role, id(9), now, zone)
            }
        }
        assertEquals(0, reads)
    }

    @Test
    fun oneReadPerKindGivesTheFourSectionsAndTheReasonAPhotoIsMissing() = runTest {
        val plant = raw("plants", 1, """"NameQualifier":"3","deletedAt":"$at"""")
        val cutting = raw("propagations", 2, """"nickname":"Ivy","deletedAt":"$at"""")
        val photo = raw("photos", 3, """"SubjectId":"${id(2).uppercase()}","subjectType":1,"deletedAt":"$at"""")
        val gone = raw("photos", 4, """"subjectId":"${id(2)}","deletedAt":"$at"""")
        val old = raw("photos", 5, """"subjectId":"${id(2)}","deletedAt":"2025-11-01T10:00:00Z"""")
        val note = raw("timeline", 6, """"subjectId":"${id(1)}","kind":1,"DeletedAt":"$at","text":null""")
        val rows = listOf(plant, cutting, photo, gone, old, note).groupBy { it.key.kind }
        val kinds = mutableListOf<String>()
        val lookups = mutableListOf<String>()
        val loader = RemovedPageLoader(space, { kinds.add(it); rows[it].orEmpty() }, { lookups.add(it); it == id(3) })
        val page = loader.load(CollectionRole.Editor, now, zone, labels)
        assertEquals(listOf("plants", "propagations", "photos", "timeline"), kinds)
        assertEquals(listOf(id(3), id(4)), lookups)
        assertEquals(1, page.stripped)
        assertEquals(listOf("Name unknown", "Ivy", "Photo of Ivy", "Note with photos"), page.sections.map { it.rows.single().title })
        val image = page.sections[2].rows.single()
        assertEquals("Ivy", image.alsoPutsBack)
        assertEquals("propagations/" + id(2), image.openLink)
        assertEquals(1, image.daysAgo)
        assertNull(image.noteOn)
        assertEquals("Name unknown", page.sections.last().rows.single().noteOn)
    }

    @Test
    fun aChangedPhotoIsRecheckedAndEditsKeepTheSpellingAndUnknownFields() = runTest {
        val owner = raw("plants", 1, """"genus":"Aloe","deletedAt":"$at","future":"keep"""")
        val photo = raw("photos", 2, """"subjectId":"${id(1)}","deletedAt":null,"DELETEDAT":"$at","updatedAT":"$at","future":123""")
        val bundled = raw("timeline", 3, """"subjectId":"${id(1)}","kind":"Photo","photoIds":["${id(2)}"],"deletedAt":"$at"""")
        var bytes = true
        val loader = RemovedPageLoader(space, { k -> listOf(owner, photo, bundled).filter { it.key.kind == k } }, { bytes })
        val clicked = loader.load(CollectionRole.Editor, now, zone, labels).sections.last().rows.single().item
        val result = loader.preparePutBack(clicked, CollectionRole.Editor, null, now, zone)
        assertTrue(result.putBack)
        assertEquals(listOf(id(2)), result.queueUpload)
        val edits = result.writes.map { it as RecordWrite.Edit }
        assertEquals(listOf(owner.key, photo.key, bundled.key), edits.map { it.key })
        val after = photo.edit(edits[1].edits).data
        assertEquals(JsonNull, after["deletedAt"])
        assertEquals(after["updatedAT"], after["updatedAt"])
        assertEquals(JsonNull, after["DELETEDAT"])
        assertNotEquals(photo.data["updatedAT"], after["updatedAT"])
        assertEquals(JsonPrimitive(123), after["future"])
        bytes = false
        assertEquals(PutBackResult(false, emptyList(), emptyList()), loader.preparePutBack(clicked, CollectionRole.Editor, null, now, zone))
    }

    @Test
    fun onlyAQualifierReadByTheWebMakesADeletedSubjectRecoverable() = runTest {
        val cases = wireJson.parseToJsonElement(goldenVectors("recently-removed-qualifiers")).jsonObject.getValue("cases").jsonArray
        for (c in cases.map { it.jsonObject }) {
            val qualifier = c.getValue("input").jsonObject.getValue("qualifier")
            val expected = c.getValue("expected").jsonObject
            val state = listOf("plants", "propagations").mapIndexed { i, k ->
                raw(k, i + 1, """"NameQualifier":$qualifier,"deletedAt":"$at"""")
            }
            val loader = RemovedPageLoader(space, { k -> state.filter { it.key.kind == k } }, { false })
            val page = loader.load(CollectionRole.Editor, now, zone, labels)
            assertEquals(expected.getValue("stripped").jsonPrimitive.int, page.stripped, "Qualifier: $qualifier")
            for ((i, k) in listOf(RemovedKind.Plant, RemovedKind.Propagation).withIndex()) {
                val full = expected.getValue(if (i == 0) "plant" else "cutting").jsonPrimitive.boolean
                assertEquals(full, page.sections.any { it.kind == k })
                // A stale click must be checked against the new snapshot, even if the row is no longer listed.
                val stale = RemovedItem(k, id(i + 1), now, "Old name", null, null, null)
                val result = loader.preparePutBack(stale, CollectionRole.Editor, null, now, zone)
                assertEquals(full, result.putBack, "$k, $qualifier")
                assertEquals(if (full) listOf(state[i].key) else emptyList(), result.writes.map { (it as RecordWrite.Edit).key })
                assertTrue(result.queueUpload.isEmpty())
            }
        }
    }

    @Test
    fun theOriginalPhotoMustStillBeHereWhenItIsPutBack() = runTest {
        val plant = raw("plants", 1, """"genus":"Aloe","deletedAt":"$at"""")
        val photo = raw("photos", 2, """"subjectId":"${id(1)}","deletedAt":"$at"""")
        val emptied = raw("timeline", 3, """"subjectId":"${id(1)}","kind":"Photo","photoIds":["${id(2)}"],"deletedAt":"$at"""")
        val store = TodayStore(buildJsonObject {
            for (record in listOf(plant, photo, emptied)) put(record.key.kind, JsonArray(listOf(record.data)))
        })
        val media = PagePhotoSizes(store.space, photo.key.id)
        val loader = RemovedPageLoader(store, media, store.space)
        val kind = RemovedKind.Photo
        val clicked = RemovedItem(kind, photo.key.id, now, null, null, photo.key.id, null)
        for (sizes in listOf(emptySet(), setOf(PhotoSize.Full), setOf(PhotoSize.Thumbnail), PhotoSize.entries.toSet())) {
            media.sizes = sizes
            store.reads.clear()
            val page = loader.load(CollectionRole.Editor, now, zone, labels)
            val full = PhotoSize.Full in sizes
            assertEquals(if (full) 0 else 1, page.stripped, "Listed sizes: $sizes")
            assertEquals(full, page.sections.any { it.kind == kind })
            store.reads.clear()
            val result = loader.preparePutBack(clicked, CollectionRole.Editor, null, now, zone)
            assertEquals(full, result.putBack)
            assertEquals(if (full) listOf(plant.key.id, photo.key.id, emptied.key.id) else emptyList(),
                result.writes.map { (it as RecordWrite.Edit).key.id })
            assertEquals(if (full) listOf(photo.key.id) else emptyList(), result.queueUpload)
        }
        store.reads.clear()
        val realClick = loader.load(CollectionRole.Editor, now, zone, labels).sections.last().rows.single().item
        media.sizes = setOf(PhotoSize.Thumbnail)
        store.reads.clear()
        assertEquals(PutBackResult(false, emptyList(), emptyList()),
            loader.preparePutBack(realClick, CollectionRole.Editor, null, now, zone))
    }
}

/** All calls except a size lookup would be unexpected while preparing a list or a put-back. */
private class PagePhotoSizes(val expectedSpace: RecordSpace, val expectedPhoto: String) : MediaStore {
    var sizes: Set<PhotoSize> = emptySet()
    override suspend fun hasPhoto(space: RecordSpace, id: String, size: PhotoSize): Boolean {
        assertEquals(expectedSpace, space)
        assertEquals(expectedPhoto, id)
        return size in sizes
    }
    override suspend fun <T> duringRestore(space: RecordSpace, block: suspend (RestoreBatch?) -> T): T = error("Unexpected duringRestore")
    override suspend fun photo(space: RecordSpace, id: String, size: PhotoSize): ByteArray? = error("Unexpected photo")
    override suspend fun putPhoto(space: RecordSpace, id: String, full: ByteArray, thumbnail: ByteArray?, queue: Boolean): Nothing = error("Unexpected putPhoto")
    override suspend fun putFetchedPhoto(space: RecordSpace, id: String, size: PhotoSize, bytes: ByteArray): Nothing = error("Unexpected putFetchedPhoto")
    override suspend fun removePhoto(space: RecordSpace, id: String): Nothing = error("Unexpected removePhoto")
    override suspend fun queuePhotoUpload(space: RecordSpace, id: String): Nothing = error("Unexpected queuePhotoUpload")
    override suspend fun photoUploads(space: RecordSpace, after: String?, max: Int): List<MediaUpload> = error("Unexpected photoUploads")
    override suspend fun unlistPhotoUploads(space: RecordSpace, uploads: Collection<MediaUpload>): Nothing = error("Unexpected unlistPhotoUploads")
    override suspend fun photosWithThumbnail(space: RecordSpace): Set<String> = error("Unexpected photosWithThumbnail")
    override suspend fun file(space: RecordSpace, id: String): ByteArray? = error("Unexpected file")
    override suspend fun hasFile(space: RecordSpace, id: String): Boolean = error("Unexpected hasFile")
    override suspend fun putFile(space: RecordSpace, id: String, bytes: ByteArray): Nothing = error("Unexpected putFile")
    override suspend fun queueFileUpload(space: RecordSpace, id: String): Nothing = error("Unexpected queueFileUpload")
    override suspend fun putFetchedFile(space: RecordSpace, id: String, bytes: ByteArray): Nothing = error("Unexpected putFetchedFile")
    override suspend fun removeFile(space: RecordSpace, id: String): Nothing = error("Unexpected removeFile")
    override suspend fun fileUploads(space: RecordSpace, after: String?, max: Int): List<MediaUpload> = error("Unexpected fileUploads")
    override suspend fun unlistFileUploads(space: RecordSpace, uploads: Collection<MediaUpload>): Nothing = error("Unexpected unlistFileUploads")
    override suspend fun queueAll(space: RecordSpace): Nothing = error("Unexpected queueAll")
    override suspend fun clear(space: RecordSpace): Nothing = error("Unexpected clear")
    override suspend fun spaces(): Set<RecordSpace> = error("Unexpected spaces")
    override suspend fun clearSent(space: RecordSpace, accepted: Set<WaitingItem>, inUse: suspend (RecordKey) -> Boolean): Nothing = error("Unexpected clearSent")
    override suspend fun <T> withSpaceLock(space: RecordSpace, block: suspend () -> T): T = error("Unexpected withSpaceLock")
}
