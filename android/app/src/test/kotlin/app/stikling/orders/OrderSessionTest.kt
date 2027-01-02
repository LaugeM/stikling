package app.stikling.orders

import app.stikling.ActiveRecords
import app.stikling.account.Login
import app.stikling.core.edits.AskFirst
import app.stikling.core.edits.EditAnswers
import app.stikling.core.edits.EditQuestion
import app.stikling.core.orders.OrderPageRules
import app.stikling.core.orders.ParcelChoice
import app.stikling.core.storage.MainSpaces
import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.RecordStore
import app.stikling.core.sync.CollectionRole
import app.stikling.storage.contract.MemoryRecordStore
import app.stikling.today.TodayRecords
import app.stikling.today.TodayRecords.id
import app.stikling.today.TodayRecords.put
import java.io.ByteArrayOutputStream
import kotlin.time.Clock
import kotlin.time.Instant
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OrderSessionTest {
    private val media = app.stikling.storage.contract.MemoryMediaStore { TodayRecords.now }
    private val space = MainSpaces.collection
    private val pdf = "%PDF-1.7".encodeToByteArray()
    private fun files(active: ActiveRecords = ActiveRecords()) =
        OrderFiles(store, media, active, { current }, { sent++ })

    @Test
    fun startingFromAWishQueuesTheLinkAndLeavesTheWishOpenUntilUnpacking() = runBlocking<Unit> {
        store.put("wishes", """{"id":"${id(4)}","genus":"Hoya","species":"carnosa","future":42}""")
        val session = session()
        var next = 10
        val form = OrderPageRules.form(session.load(), TodayRecords.today, null, { id(next++) }, wish = id(4))!!
        session.save(form.copy(draft = form.draft.copy(seller = "Leaf")))
        val line = rows("orderItems").single()
        assertTrue(memory.isPending(line.key))
        assertTrue(memory.isPending(rows("orders").single().key))
        assertEquals(id(4), line.data.getValue("wishId").jsonPrimitive.content)
        assertEquals("carnosa", line.data.getValue("species").jsonPrimitive.content)
        assertTrue(!rows("wishes").single().data.containsKey("gotOn"))
        val order = session.load().parcel(form.draft.id)!!
        session.unpack(order.id, OrderPageRules.startingChoices(order), TodayRecords.today, null)
        val got = rows("wishes").single()
        assertEquals("42", got.data.getValue("future").jsonPrimitive.content)
        assertEquals(TodayRecords.today.toString(), got.data.getValue("gotOn").jsonPrimitive.content)
        assertTrue(memory.isPending(got.key))
    }

    @Test
    fun aReceiptIsQueuedAndItsMetadataSurvivesBackupAndDeletion() = runBlocking<Unit> {
        parcel()
        val files = files()
        files.add(id(1), "Receipt.pdf", pdf)
        val receipt = files.list(id(1)).single()
        assertTrue(files.read(id(1), receipt.id) { error("Already here") }!!.contentEquals(pdf))
        assertEquals(receipt.id, media.fileUploads(space, null, 10).single().id)
        val record = rows("files").single()
        val backup = app.stikling.core.backup.BackupFile(exportedAt = TodayRecords.now, lists = mapOf("files" to listOf(record.data)))
        assertEquals(record.data, app.stikling.core.backup.BackupFile.read(backup.json(), TimeZone.UTC).records("files").single())
        store.put("files", record.json.dropLast(1) + ""","future":{"field":12}}""")
        fails = true
        assertTrue(runCatching { files.delete(id(1), receipt.id) }.isFailure)
        assertTrue(media.hasFile(space, receipt.id))
        fails = false
        files.delete(id(1), receipt.id)
        assertTrue(files.list(id(1)).isEmpty())
        assertTrue(!media.hasFile(space, receipt.id))
        assertTrue(media.fileUploads(space, null, 10).isEmpty())
        val deleted = rows("files").single()
        assertTrue(deleted.data.containsKey("future"))
        assertTrue(app.stikling.core.sync.RecordStamp.read(deleted.json, TimeZone.UTC)?.deletedAt != null)
        assertEquals(2, sent)
    }

    @Test
    fun viewersCanFetchButCannotRemoveReceipts() = runBlocking<Unit> {
        parcel()
        files().add(id(1), "Receipt.pdf", pdf)
        val reader = files(ActiveRecords(login = Login("synthetic"), role = CollectionRole.Viewer))
        val receipt = reader.list(id(1)).single()
        media.removeFile(space, receipt.id)
        val fetched = reader.read(id(1), receipt.id) {
            media.putFetchedFile(space, receipt.id, pdf)
            true
        }
        assertTrue(fetched!!.contentEquals(pdf))
        assertTrue(media.fileUploads(space, null, 10).isEmpty())
        assertTrue(runCatching { reader.delete(id(1), receipt.id) }.isFailure)
        assertTrue(media.hasFile(space, receipt.id))
        assertEquals(receipt, reader.list(id(1)).single())
    }

    @Test
    fun editorRenamesOnlyMetadataAndEveryRoleCanSaveTheSameOfflineCopy() = runBlocking<Unit> {
        parcel()
        val local = files()
        local.add(id(1), "Invoice", pdf)
        val file = local.list(id(1)).single()
        val editor = files(ActiveRecords(login = Login("sample"), role = CollectionRole.Editor))
        editor.rename(id(1), file.id, "Invoice", "  Receipt  ", EditAnswers())
        editor.rename(id(1), file.id, "Invoice", "Receipt", EditAnswers())
        assertEquals(2, sent) // Add and one rename.
        val before = rows("files").single()
        for (role in CollectionRole.entries) {
            val reader = files(ActiveRecords(login = Login("sample"), role = role))
            val copy = checkNotNull(reader.prepareCopy(id(1), file.id) { error("Offline copy must not fetch") })
            assertEquals("Receipt.pdf", copy.title)
            assertEquals("application/pdf", copy.mime)
            val out = ByteArrayOutputStream()
            reader.writeCopy(id(1), file.id, copy.fingerprint) { out }
            assertTrue(pdf.contentEquals(out.toByteArray()))
            if (role != CollectionRole.Editor) {
                assertTrue(runCatching { reader.rename(id(1), file.id, "Receipt", "Other", EditAnswers()) }.isFailure)
            }
        }
        assertEquals(before, rows("files").single())
        assertEquals(2, sent)
    }

    @Test
    fun repeatedDeliveryWritesOnceButAnInterruptedCopyCanBeRetried() = runBlocking<Unit> {
        val copies = OrderFileCopies()
        var writes = 0
        assertTrue(runCatching { copies.once("request A") { throw java.io.IOException() } }.isFailure)
        List(2) { async { copies.once("request A") { kotlinx.coroutines.yield(); writes++ } } }.awaitAll()
        assertEquals(1, writes)
        copies.once("request B") { writes++ }
        assertEquals(2, writes)
    }

    @Test
    fun aReturnedPickerCannotWriteAnotherFileOrCollectionOrAnUnavailableAttachment() = runBlocking<Unit> {
        parcel()
        val files = files()
        files.add(id(1), "Invoice", pdf)
        val file = files.list(id(1)).single()
        val expected = checkNotNull(files.prepareCopy(id(1), file.id) { false }).fingerprint
        val out = ByteArrayOutputStream()
        var opens = 0
        suspend fun refused() {
            assertTrue(runCatching { files.writeCopy(id(1), file.id, expected) { opens++; out } }.isFailure)
            assertEquals(0, opens)
        }
        current = false
        refused()
        current = true
        media.removeFile(space, file.id)
        assertEquals(null, files.prepareCopy(id(1), file.id) { false })
        refused()
        var downloads = 0
        val replacement = checkNotNull(files.prepareCopy(id(1), file.id) {
            downloads++
            media.putFetchedFile(space, file.id, "%PDF-new".encodeToByteArray())
            true
        })
        assertEquals(1, downloads)
        assertTrue(replacement.fingerprint != expected)
        refused()
        media.putFetchedFile(space, file.id, pdf)
        files.delete(id(1), file.id)
        refused()
        assertTrue(runCatching { files.rename(id(1), file.id, "Invoice", "New", EditAnswers(bringBack = true)) }
            .exceptionOrNull() is OrderGoneException)
        assertTrue(!media.hasFile(space, file.id))
    }

    @Test
    fun aFailedOrUnauthorizedAttachmentLeavesNoUpload() = runBlocking<Unit> {
        parcel()
        val reader = ActiveRecords(login = Login("synthetic"), role = CollectionRole.Viewer)
        assertTrue(runCatching { files(reader).add(id(1), null, pdf) }.isFailure)
        assertTrue(runCatching { files().add(id(1), null, byteArrayOf(1)) }.isFailure)
        current = false
        assertTrue(runCatching { files().add(id(1), null, pdf) }.isFailure)
        current = true
        fails = true
        assertTrue(runCatching { files().add(id(1), null, pdf) }.isFailure)
        assertTrue(rows("files").isEmpty())
        assertTrue(media.fileUploads(space, null, 10).isEmpty())
        assertEquals(0, sent)
    }

    private val memory = MemoryRecordStore()
    private var fails = false
    private var current = true
    private val store = object : RecordStore by memory {
        override suspend fun saveLocal(records: List<RawRecord>) = if (fails) error("The database failed") else memory.saveLocal(records)
    }
    private val clock = object : Clock { override fun now(): Instant = TodayRecords.now }
    private var sent = 0

    private fun session(role: CollectionRole? = null, zone: () -> TimeZone = { TimeZone.UTC }) =
        OrderSession(store, ActiveRecords(login = role?.let { Login("synthetic") }, role = role),
            clock, zone, "en", { current }, { sent++ })

    private suspend fun rows(kind: String) = memory.list(MainSpaces.collection, kind)

    private suspend fun parcel() {
        store.put("orders", """{"id":"${id(1)}","sellerName":"Leaf","orderedOn":"2026-12-01","createdAt":"2026-12-01T00:00:00Z"}""")
        store.put("orderItems", """{"id":"${id(2)}","orderId":"${id(1)}","name":"Fern","createdAt":"2026-12-01T00:00:00Z"}""",
            """{"id":"${id(3)}","orderId":"${id(1)}","genus":"Hoya","price":20,"createdAt":"2026-12-02T00:00:00Z"}""")
    }

    private suspend fun choices() = OrderPageRules.startingChoices(session().load().parcel(id(1))!!)

    @Test
    fun savedUnpackMatchesEachChosenOutcomeIncludingRoomDateAndDidNotCome() = runBlocking<Unit> {
        parcel()
        val starting = choices()
        val first = starting.first { it.itemId == id(2) }.copy(note = "  Arrival note  ", rating = "Ok",
            problems = listOf("Damaged"), genus = "Begonia", species = "rex")
        val missing = starting.first { it.itemId == id(3) }.copy(ticked = false, missing = true)
        val day = TodayRecords.today
        val requests = listOf(first, missing)
        assertEquals(0, session().unpack(id(1), requests, day, "Kitchen / Shelf"))
        val loaded = session().load()
        val order = checkNotNull(loaded.parcel(id(1)))
        fun matches(probe: List<ParcelChoice> = requests, room: String? = "Kitchen / Shelf",
                    arrived: LocalDate = day) = OrderPageRules.matchesUnpackReceipt(order, loaded.places, probe, arrived, room)
        assertTrue(matches())
        assertTrue(matches(listOf(missing))) // no arrival fields are written for a missing item
        assertFalse(matches(room = "Other room"))
        assertFalse(matches(arrived = LocalDate.parse("2001-01-02")))
        assertFalse(matches(listOf(first.copy(note = "Different note"), missing)))
        assertFalse(matches(listOf(first.copy(rating = "Poor"), missing)))
        assertFalse(matches(listOf(first.copy(problems = emptyList()), missing)))
        assertFalse(matches(listOf(first.copy(species = "other"), missing)))
        assertFalse(matches(listOf(first.copy(cutting = true), missing)))
        assertFalse(matches(listOf(first, missing.copy(ticked = true, missing = false))))
    }

    @Test
    fun aBoxUnpackedTwiceMakesEachPlantOnce() = runBlocking<Unit> {
        parcel()
        val choices = choices()
        val skipped = List(2) { async { session().unpack(id(1), choices, TodayRecords.today, "Kitchen") } }.awaitAll()
        assertEquals(listOf(0, 2), skipped.sorted())
        assertEquals(2, rows("plants").size)
        assertEquals(1, rows("places").size)
        assertEquals(1, sent)
    }

    @Test
    fun anUnpackingThatFailsLeavesNothingBehind() = runBlocking<Unit> {
        parcel()
        val choices = choices()
        fails = true
        assertTrue(runCatching { session().unpack(id(1), choices, TodayRecords.today, "Kitchen") }.isFailure)
        fails = false
        current = false
        assertTrue(runCatching { session().unpack(id(1), choices, TodayRecords.today, "Kitchen") }.isFailure)
        assertTrue(rows("plants").isEmpty() && rows("places").isEmpty())
        assertEquals(0, sent)
        assertEquals(2, choices().size)
    }

    @Test
    fun aDeletedOrderCannotBeUnpackedAndItsPlantsStay() = runBlocking<Unit> {
        parcel()
        val choices = choices()
        session().unpack(id(1), choices.take(1), TodayRecords.today, null)
        session().delete(id(1))
        assertTrue(runCatching { session().unpack(id(1), choices.drop(1), TodayRecords.today, null) }.exceptionOrNull() is OrderGoneException)
        assertEquals(null, session().load().parcel(id(1)))
        assertEquals(1, session().load().plantChoices.size)
    }

    @Test
    fun aHelperAndAViewerCannotChangeAnOrder() = runBlocking<Unit> {
        parcel()
        val choices = choices()
        for (role in listOf(CollectionRole.Helper, CollectionRole.Viewer)) {
            assertTrue(!session(role).load().canEdit)
            assertTrue(runCatching { session(role).delete(id(1)) }.isFailure)
            assertTrue(runCatching { session(role).unpack(id(1), choices, TodayRecords.today, null) }.isFailure)
        }
        assertEquals(0, sent)
    }

    @Test
    fun aZoneChangeIsReadByTheNextWrite() = runBlocking<Unit> {
        parcel()
        var zone: TimeZone = TimeZone.UTC
        val changing = session(zone = { zone })
        val choices = choices().map { it.copy(cutting = true) }
        changing.unpack(id(1), choices.take(1), TodayRecords.today, null)
        zone = TimeZone.of("+14:00")
        changing.unpack(id(1), choices.drop(1), TodayRecords.today, null)

        val occurred = rows("timeline").map { it.data.getValue("occurredAt").jsonPrimitive.content }
        assertTrue(occurred.any { it.endsWith("+00:00") })
        assertTrue(occurred.any { it.endsWith("+14:00") })
    }

    @Test
    fun anOrderDeletedWhileItsFormWasOpenStaysDeleted() = runBlocking<Unit> {
        parcel()
        val draft = OrderPageRules.form(session().load(), TodayRecords.today, id(1), { id(9) })!!
        store.put("orders", """{"id":"${id(1)}","updatedAt":"2026-12-10T00:00:00Z","deletedAt":"2026-12-10T00:00:00Z"}""")

        val typed = draft.copy(draft = draft.draft.copy(notes = "Typed"))
        assertEquals(EditQuestion.Deleted, (runCatching { session().save(typed) }.exceptionOrNull() as AskFirst).question)

        assertTrue(rows("orders").single().data["deletedAt"]!!.jsonPrimitive.isString)
        assertEquals(0, sent)

        session().save(typed, EditAnswers(bringBack = true))
        val back = session().load().parcel(id(1))!!
        assertEquals("Typed", back.notes)
        assertEquals("Leaf", back.sellerName)
        assertEquals(2, back.lines.size)
    }
}
