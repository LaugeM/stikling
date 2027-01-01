package app.stikling.orders

import app.stikling.ActiveRecords
import app.stikling.R
import app.stikling.photos.PhotoException
import app.stikling.photos.PhotoProblem
import app.stikling.account.Login
import app.stikling.core.edits.EditAnswers
import app.stikling.core.moving.FileSubject
import app.stikling.core.storage.*
import app.stikling.core.sync.CollectionRole
import app.stikling.storage.contract.MemoryMediaStore
import app.stikling.storage.contract.MemoryRecordStore
import app.stikling.today.TodayRecords
import app.stikling.today.TodayRecords.id
import app.stikling.today.TodayRecords.put
import java.io.ByteArrayOutputStream
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.*
import org.junit.Test

class ProfileFilesSessionTest {
    private val records = MemoryRecordStore()
    private val media = MemoryMediaStore { TodayRecords.now }
    private var current = true
    private var written = 0
    private val space = MainSpaces.collection
    private val pdf = "%PDF-sample".encodeToByteArray()
    private fun files(type: FileSubject, role: CollectionRole? = null) = OrderFiles(records, media,
        ActiveRecords(login = role?.let { Login("sample") }, role = role), { current }, { written++ }, type = type)
    private suspend fun parents() {
        for (kind in listOf("plants", "propagations", "orders")) records.put(kind, """{"id":"${id(1)}"}""")
    }

    @Test fun bothProfilesOpenRenameCopyAndRemoveOnlyTheirOwnLocalBytes() = runBlocking<Unit> {
        parents()
        val plant = files(FileSubject.Plant)
        val cutting = files(FileSubject.Propagation)
        for ((target, name) in listOf(plant to "Plant card", cutting to "Cutting card")) target.add(id(1), name, pdf)
        val p = plant.list(id(1)).single()
        val c = cutting.list(id(1)).single()
        assertTrue(p.id != c.id)
        assertTrue(runCatching { plant.delete(id(1), c.id) }.isFailure)
        assertTrue(runCatching { cutting.read(id(1), p.id) { error("Foreign file must not be fetched") } }.isFailure)
        plant.rename(id(1), p.id, p.name, "  Passport  ", EditAnswers())
        assertEquals("Cutting card", cutting.list(id(1)).single().name)
        val copy = checkNotNull(plant.prepareCopy(id(1), p.id) { error("already here") })
        assertEquals("Passport.pdf", copy.title)
        val target = ByteArrayOutputStream()
        plant.writeCopy(id(1), p.id, copy.fingerprint) { target }
        assertArrayEquals(pdf, target.toByteArray())
        plant.delete(id(1), p.id)
        assertTrue(plant.list(id(1)).isEmpty())
        assertFalse(media.hasFile(space, p.id))
        assertTrue(records.find(RecordKey(space, "files", p.id))!!.isDeleted())
        assertArrayEquals(pdf, cutting.read(id(1), c.id) { false })
        assertEquals(4, written)
    }

    @Test fun viewerAndHelperMayCopyButCannotMakeAnEditOrBringBackADeletedParent() = runBlocking<Unit> {
        parents()
        for ((type, kind) in listOf(FileSubject.Plant to "plants", FileSubject.Propagation to "propagations")) {
            val editor = files(type, CollectionRole.Editor)
            editor.add(id(1), "Care", pdf)
            val added = editor.list(id(1)).single()
            for (role in listOf(CollectionRole.Viewer, CollectionRole.Helper)) {
                val reader = files(type, role)
                assertEquals(added, reader.list(id(1)).single())
                assertNotNull(reader.prepareCopy(id(1), added.id) { false })
                assertTrue(runCatching { reader.add(id(1), "Denied", pdf) }.isFailure)
                assertTrue(runCatching { reader.rename(id(1), added.id, "Care", "Denied", EditAnswers()) }.isFailure)
                assertTrue(runCatching { reader.delete(id(1), added.id) }.isFailure)
            }
            val copy = checkNotNull(editor.prepareCopy(id(1), added.id) { false })
            records.put(kind, """{"id":"${id(1)}","deletedAt":"${TodayRecords.now}"}""")
            var opens = 0
            assertTrue(runCatching { editor.writeCopy(id(1), added.id, copy.fingerprint) { opens++; ByteArrayOutputStream() } }.isFailure)
            assertEquals(0, opens)
            assertTrue(media.hasFile(space, added.id))
            assertEquals(type.name, records.find(RecordKey(space, "files", added.id))!!.data.webField("subjectType")!!.jsonPrimitive.content)
        }
    }

    private suspend fun pick(
        type: FileSubject, available: Int, chosen: List<String>, fillOnFirst: Boolean = false,
    ): Triple<AddedFiles, List<String>, List<Int>> {
        parents()
        val files = files(type)
        for (i in 0 until 20 - available) files.add(id(1), "Existing ${i + 1}", pdf)
        val attempted = mutableListOf<String>()
        val errors = mutableListOf<Int>()
        var result: AddedFiles? = null
        addAttachmentSelection(type, chosen, { current },
            remaining = { 20 - files.list(id(1)).size },
            addIfRoom = { name ->
                if (fillOnFirst && attempted.isEmpty()) {
                    repeat(available) { files.add(id(1), "From another device ${it + 1}", pdf) }
                }
                if (files.list(id(1)).size >= 20) false else {
                    attempted += name
                    when (name) {
                        "text" -> throw PhotoException(PhotoProblem.Unsupported)
                        "empty.png" -> throw AttachmentUnreadableImage(PhotoException(PhotoProblem.Unreadable))
                        "large.pdf" -> throw AttachmentTooLarge()
                        "inaccessible" -> throw PhotoException(PhotoProblem.Gone)
                        "no disk" -> throw PhotoException(PhotoProblem.Full)
                        "copy refused" -> throw PhotoException(PhotoProblem.Unreadable)
                        else -> files.add(id(1), name, pdf)
                    }
                    true
                }
            },
            error = { errors += it }, report = { result = it },
        )
        return Triple(checkNotNull(result), attempted, errors)
    }

    private fun freshCase() = ProfileFilesSessionTest()

    @Test fun profilesReserveOriginalRoomEvenWhenTheFirstFileIsUnsupported() = runBlocking<Unit> {
        for (type in listOf(FileSubject.Plant, FileSubject.Propagation)) {
            assertEquals(Triple(AddedFiles(unsupported = 1, noRoom = 1), listOf("text"), emptyList<Int>()),
                freshCase().pick(type, 1, listOf("text", "good.pdf")))
            assertEquals(Triple(AddedFiles(added = 1, noRoom = 1), listOf("good.pdf"), emptyList<Int>()),
                freshCase().pick(type, 1, listOf("good.pdf", "text")))
            assertEquals(Triple(AddedFiles(noRoom = 2), emptyList<String>(), emptyList<Int>()),
                freshCase().pick(type, 0, listOf("text", "good.pdf")))
        }
    }

    @Test fun profilesKeepTheInitialSkippedCountAndRecheckForNewlyFilledSlots() = runBlocking<Unit> {
        for (type in listOf(FileSubject.Plant, FileSubject.Propagation)) {
            assertEquals(Triple(AddedFiles(noRoom = 3), emptyList<String>(), emptyList<Int>()),
                freshCase().pick(type, 2, listOf("good.pdf", "text", "second.pdf"), fillOnFirst = true))
        }
    }

    @Test fun invalidImageIsUnsupportedButCopyAndStorageFailuresRemainSeparate() = runBlocking<Unit> {
        for (type in listOf(FileSubject.Plant, FileSubject.Propagation)) {
            assertEquals(Triple(AddedFiles(added = 1, unsupported = 1, tooLarge = 1),
                listOf("empty.png", "large.pdf", "good.pdf"), emptyList<Int>()),
                freshCase().pick(type, 3, listOf("empty.png", "large.pdf", "good.pdf")))
            assertEquals(Triple(AddedFiles(added = 1),
                listOf("inaccessible", "no disk", "copy refused", "good.pdf"),
                List(3) { R.string.order_file_failed }),
                freshCase().pick(type, 4, listOf("inaccessible", "no disk", "copy refused", "good.pdf")))
        }
    }

    @Test fun previousOrderSelectionBehaviorRemainsUnchanged() = runBlocking<Unit> {
        assertEquals(Triple(AddedFiles(added = 1, unsupported = 1), listOf("text", "good.pdf"),
            listOf(R.string.order_file_failed)),
            freshCase().pick(FileSubject.Order, 1, listOf("text", "good.pdf")))
        assertEquals(Triple(AddedFiles(added = 1), listOf("empty.png", "good.pdf"),
            listOf(R.string.order_file_failed)),
            freshCase().pick(FileSubject.Order, 2, listOf("empty.png", "good.pdf")))
    }
}
