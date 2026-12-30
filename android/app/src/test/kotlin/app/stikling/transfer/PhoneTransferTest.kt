package app.stikling.transfer

import android.app.backup.BackupAgent
import android.app.backup.FullBackupDataOutput
import android.content.Context
import app.stikling.LocalRemoval
import app.stikling.R
import app.stikling.StiklingApplication
import app.stikling.collectionSpace
import app.stikling.core.storage.MainSpaces
import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.RecordSpace
import app.stikling.core.storage.SignInStore
import app.stikling.core.sync.CollectionDirectory
import app.stikling.core.sync.CollectionRole
import app.stikling.core.sync.Membership
import app.stikling.core.sync.PhotoSize
import app.stikling.core.sync.SyncState
import app.stikling.storage.AndroidRecordStorage
import app.stikling.storage.FileMediaStore
import app.stikling.today.TodayRecords.id
import app.stikling.today.TodayRecords.record
import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import java.nio.file.AccessDeniedException
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers
import org.xmlpull.v1.XmlPullParser

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PhoneTransferTest {
    @get:Rule val folder = TemporaryFolder()
    private val context: Context = RuntimeEnvironment.getApplication()
    private val home = collectionSpace(id(1), id(3))
    private val main = MainSpaces.collection

    /** One phone, with its own folder and database. */
    private inner class Phone(val name: String) {
        val files: File = folder.newFolder(name)
        val database: File = context.getDatabasePath("$name.db")
        fun media() = FileMediaStore(File(files, "media").toPath(), Dispatchers.IO)
        fun transfer() = PhoneTransfer(files, database) { from, to -> onceFree { moveInOneStep(from, to) } }
        fun storage() = AndroidRecordStorage(context, "$name.db", prepare = { transfer().adopt() })

        suspend fun <T> records(use: suspend (SignInStore) -> T): T {
            val storage = storage()
            return try {
                use(storage.open())
            } finally {
                storage.close()
            }
        }

        suspend fun plants(space: RecordSpace = main) = records { it.list(space, "plants").map(RawRecord::json) }
    }

    private fun plant(n: Int, space: RecordSpace = main) =
        record("plants", """{"id":"${id(n)}","name":"Monstera $n","future":[1.50]}""", space)

    /** Records with no account, and a signed-in collection that waits to send a plant, a photo and a file. */
    private suspend fun Phone.fill() {
        records { store ->
            store.saveLocal((1..300).map { plant(it) })
            store.saveLocal(listOf(plant(5, home)))
            store.saveSyncState(home, SyncState(42, "plants"))
            store.saveDirectory(CollectionDirectory(id(1), listOf(Membership(id(3), "Home", CollectionRole.Editor)), "Sam"))
        }
        media().putPhoto(main, id(1), byteArrayOf(1), byteArrayOf(2))
        media().putPhoto(home, id(5), byteArrayOf(3), byteArrayOf(4))
        media().putFile(home, id(6), byteArrayOf(5))
        File(files, "media/tmp").mkdirs()
        File(files, "media/tmp/half").writeBytes(byteArrayOf(9))
        File(files, "debug-import").writeText("not sent")
        for (name in listOf("placing.json", "waiting/${id(8)}/full", "waiting/${id(8)}/photo.json", "waiting/${id(8)}/thumbnail", "tmp/half")) {
            File(files, "photo-inbox/$name").apply { parentFile!!.mkdirs() }.writeText(name)
        }
    }

    /** Sends as Android does it: once to measure and once more to send, all in one stream. */
    private suspend fun send(from: Phone, to: Phone, finish: Boolean = true, open: AndroidRecordStorage? = null, before: (String) -> Unit = {}): PhoneTransfer {
        val sent = mutableListOf<Pair<String, ByteArray>>()
        val keep = { file: File -> sent += file.relativeTo(from.files.canonicalFile).path to file.readBytes() }
        if (open == null) {
            from.transfer().send { }
            from.transfer().send(write = keep)
        } else {
            from.transfer().send(open::holdingWrites) { }
            from.transfer().send(open::holdingWrites, keep)
        }
        assertFalse(File(from.files, "transfer/out").exists())
        val stream = ByteArrayInputStream(sent.fold(byteArrayOf()) { all, file -> all + file.second })
        val receiving = to.transfer()
        for ((path, bytes) in sent) {
            before(path)
            receiving.receive(stream, bytes.size.toLong(), File(to.files, path))
        }
        assertEquals(0, stream.available())
        if (finish) receiving.received()
        return receiving
    }

    private suspend fun checkArrived(phone: Phone) {
        phone.records { store ->
            assertEquals((1..300).map { plant(it).json }.sorted(), store.list(main, "plants").map { it.json }.sorted())
            assertEquals(300, store.pending(main, setOf("plants"), 1000, null).size)
            assertEquals(listOf(plant(5, home).json), store.list(home, "plants").map { it.json })
            // What waited still waits, and the cursor belongs to the records it came with.
            assertEquals(1, store.pending(home, setOf("plants"), 10, null).size)
            assertEquals(SyncState(42, "plants"), store.syncState(home))
            assertEquals("Sam", LocalRemoval(store, phone.media(), {}).people().single().name)
        }
        assertArrayEquals(byteArrayOf(1), phone.media().photo(main, id(1), PhotoSize.Full))
        assertArrayEquals(byteArrayOf(2), phone.media().photo(main, id(1), PhotoSize.Thumbnail))
        assertArrayEquals(byteArrayOf(5), phone.media().file(home, id(6)))
        assertEquals(listOf(id(5)), phone.media().photoUploads(home, null, 10).map { it.id })
        assertEquals(listOf(id(6)), phone.media().fileUploads(home, null, 10).map { it.id })
        // The photos that wait to be given to a plant.
        assertEquals(
            setOf("placing.json", "waiting/${id(8)}/full", "waiting/${id(8)}/photo.json", "waiting/${id(8)}/thumbnail"),
            phone.files("photo-inbox").map { it.removePrefix("photo-inbox/") }.toSet(),
        )
        assertEquals("waiting/${id(8)}/full", File(phone.files, "photo-inbox/waiting/${id(8)}/full").readText())
        assertFalse(File(phone.files, "transfer/in").exists())
        assertFalse(File(phone.files, "debug-import").exists())
        assertFalse(File(phone.files, "media/tmp/half").exists())
    }

    @Test
    fun everythingArrivesWholeOnANewPhoneAndStaysOnTheOldOne() = runBlocking {
        val old = Phone("old").also { it.fill() }
        val new = Phone("new")
        send(old, new)
        checkArrived(new)
        assertEquals(300, old.plants().size)
        assertTrue(old.media().hasPhoto(home, id(5), PhotoSize.Full))
    }

    @Test
    fun aPhoneOpenedBeforeTheTransferCameButStillEmptyTakesIt() = runBlocking {
        val old = Phone("old2").also { it.fill() }
        val new = Phone("new2")
        assertTrue(new.plants().isEmpty())
        send(old, new)
        checkArrived(new)
    }

    @Test
    fun aPhoneThatAlreadyHasRecordsKeepsThem() = runBlocking {
        val old = Phone("old3").also { it.fill() }
        val before = Phone("before")
        before.records { it.saveLocal(listOf(plant(900))) }
        send(old, before)
        assertEquals(listOf(plant(900).json), before.plants())
        assertFalse(File(before.files, "transfer/in").exists())

        // Saved after the files came and before they were put in place.
        val between = Phone("between")
        val receiving = send(old, between, finish = false)
        AndroidRecordStorage(context, "between.db").also { it.open().saveLocal(listOf(plant(900))) }.close()
        receiving.received()
        assertEquals(listOf(plant(900).json), between.plants())
        assertTrue(File(between.files, "transfer/in/records.db").exists())
    }

    @Test
    fun aTransferThatNeverFinishedIsNotUsed() = runBlocking {
        val old = Phone("old4").also { it.fill() }
        val new = Phone("new4")
        send(old, new, finish = false)
        assertTrue(new.plants().isEmpty())
        assertTrue(new.media().spaces().isEmpty())
        // The next try starts over.
        send(old, new)
        checkArrived(new)
    }

    /** What an earlier phone sends: one plant with a photo, both unlike those of [fill]. */
    private suspend fun Phone.fillLess() {
        records { it.saveLocal(listOf(plant(900))) }
        media().putPhoto(main, id(900), byteArrayOf(7), byteArrayOf(8))
    }

    @Test
    fun aSecondTransferThatStopsLeavesTheFirstOne() = runBlocking {
        val old = Phone("old-first").also { it.fill() }
        val new = Phone("new-first")
        send(old, new)
        // The app hasn't been opened on the new phone, and the second transfer never ends.
        send(Phone("old-second").also { it.fillLess() }, new, finish = false)
        checkArrived(new)
        assertFalse(new.media().hasPhoto(main, id(900), PhotoSize.Full))
    }

    @Test
    fun aSecondTransferWithSomethingMissingLeavesTheFirstOne() = runBlocking {
        val old = Phone("old-room").also { it.fill() }
        val second = Phone("old-more").also {
            it.fill()
            it.records { store -> store.saveLocal(listOf(plant(900))) }
        }
        for (missing in listOf("full", "records.db")) {
            val new = Phone("new-room-$missing")
            send(old, new)
            // A folder in the way makes the writing fail, as a full disk does.
            send(second, new) { path ->
                val place = if (path.endsWith("records.db")) "records.db" else path
                if (place.startsWith("media") && missing == "full" || place == missing) File(new.files, "transfer/next/$place").mkdirs()
            }
            assertFalse(File(new.files, "transfer/next").exists())
            checkArrived(new)
        }
    }

    @Test
    fun aFileThatWasLostIsRememberedWhenAndroidStartsTheAgentAgain() = runBlocking {
        val old = Phone("old-again").also { it.fill() }
        val second = Phone("old-again-more").also {
            it.fill()
            it.records { store -> store.saveLocal(listOf(plant(900))) }
        }
        val new = Phone("new-again")
        send(old, new)
        send(second, new, finish = false) { path ->
            if (path.startsWith("media")) File(new.files, "transfer/next/$path").mkdirs()
        }
        new.transfer().received()
        checkArrived(new)
    }

    @Test
    fun photosThatWaitForAPlantAreSomethingToKeep() = runBlocking {
        val photos = Phone("only-photos").also { phone ->
            assertTrue(phone.plants().isEmpty())
            for (name in listOf("placing.json", "waiting/${id(8)}/full", "waiting/${id(8)}/photo.json")) {
                File(phone.files, "photo-inbox/$name").apply { parentFile!!.mkdirs() }.writeText(name)
            }
        }
        val new = Phone("new-photos")
        send(photos, new)
        send(Phone("no-photos").also { assertTrue(it.plants().isEmpty()) }, new)
        assertTrue(new.plants().isEmpty())
        assertEquals(3, new.files("photo-inbox").size)
    }

    @Test
    fun aSecondTransferThatCannotBeUsedLeavesTheFirstOne() = runBlocking {
        val old = Phone("old-usable").also { it.fill() }
        val empty = Phone("old-empty").also { assertTrue(it.plants().isEmpty()) }
        val newer = Phone("old-newer").also { phone ->
            phone.fillLess()
            android.database.sqlite.SQLiteDatabase.openDatabase(phone.database.path, null, 0).use { it.version = 99 }
        }
        for (second in listOf(empty, newer)) {
            val new = Phone("new-${second.name}")
            send(old, new)
            send(second, new)
            checkArrived(new)
        }
    }

    @Test
    fun aWholeTransferThatHasNotTakenOverIsKeptWhenAThirdOneBegins() = runBlocking {
        val old = Phone("old-third").also { it.fill() }
        val new = Phone("new-third")
        send(old, new)
        move(File(new.files, "transfer/in"), File(new.files, "transfer/next"))
        send(Phone("old-stops").also { it.fillLess() }, new, finish = false)
        checkArrived(new)
    }

    @Test
    fun theFirstTransferIsUsedWhenTheSecondCannotTakeOver() = runBlocking {
        val first = Phone("staged-first").also { send(Phone("old-kept").also { old -> old.fill() }, it) }
        val second = Phone("staged-second").also { send(Phone("old-lost").also { old -> old.fillLess() }, it) }
        val (new, transfer) = arrivedAt("kept", first) { from, to ->
            if (from.name == "next") throw IOException("It can't be moved.")
            move(from, to)
        }
        File(second.files, "transfer/in").copyRecursively(File(new.files, "transfer/next"))
        transfer.adopt()
        checkArrived(new)
        assertTrue(new.files("transfer").isEmpty())
    }

    @Test
    fun aFirstTransferFromANewerVersionWaitsUnlessTheSecondCanBeUsed() = runBlocking {
        val newer = Phone("first-newer").also { phone ->
            phone.fillLess()
            android.database.sqlite.SQLiteDatabase.openDatabase(phone.database.path, null, 0).use { it.version = 99 }
        }
        val empty = Phone("second-empty").also { assertTrue(it.plants().isEmpty()) }
        val new = Phone("new-newer")
        send(newer, new)
        send(empty, new)
        assertTrue(new.plants().isEmpty())
        assertTrue(new.files("transfer/in").any { it.contains(id(900)) })
        // A later one from the same version waits in its place.
        newer.media().putPhoto(main, id(901), byteArrayOf(7), byteArrayOf(8))
        send(newer, new)
        assertTrue(new.files("transfer/in").any { it.contains(id(901)) })
        send(Phone("third-usable").also { it.fill() }, new)
        checkArrived(new)
    }

    @Test
    fun aStartGoesOnWhereverTheTakeoverStopped() = runBlocking {
        val first = Phone("stop-first").also { send(Phone("stop-less").also { old -> old.fillLess() }, it) }
        val second = Phone("stop-second").also { send(Phone("stop-old").also { old -> old.fill() }, it) }
        // The first one is moved aside, and the second one hasn't or has just been moved.
        for (place in listOf("next", "in")) {
            val new = Phone("stop-$place")
            File(first.files, "transfer/in").copyRecursively(File(new.files, "transfer/earlier"))
            File(second.files, "transfer/in").copyRecursively(File(new.files, "transfer/$place"))
            checkArrived(new)
            assertTrue(new.files("transfer").isEmpty())
            assertFalse(new.media().hasPhoto(main, id(900), PhotoSize.Full))
        }
    }

    @Test
    fun aSecondTransferThatCannotTakeOverIsKeptWhenTheFirstHeldNothing() = runBlocking {
        val empty = Phone("nothing-old").also { assertTrue(it.plants().isEmpty()) }
        val first = Phone("nothing-first").also { send(empty, it) }
        val second = Phone("nothing-second").also { send(Phone("nothing-more").also { old -> old.fill() }, it) }
        val (new, transfer) = arrivedAt("nothing", first) { from, to ->
            if (from.name == "next") throw IOException("It can't be moved.")
            move(from, to)
        }
        File(second.files, "transfer/in").copyRecursively(File(new.files, "transfer/next"))
        transfer.adopt()
        checkArrived(new)
    }

    @Test
    fun theAppOpensWhenNeitherTransferCanBeMovedAndTakesTheSecondLater() = runBlocking {
        val first = Phone("fixed-first").also { send(Phone("fixed-less").also { old -> old.fillLess() }, it) }
        val second = Phone("fixed-second").also { send(Phone("fixed-old").also { old -> old.fill() }, it) }
        val (new, transfer) = arrivedAt("fixed", first) { from, to ->
            if (from.name != "in") throw IOException("It can't be moved.")
            move(from, to)
        }
        File(second.files, "transfer/in").copyRecursively(File(new.files, "transfer/next"))
        transfer.adopt()
        assertFalse(new.database.exists())
        assertTrue(new.files("media").isEmpty())
        checkArrived(new)
    }

    @Test
    fun aSecondTransferThatIsWholeTakesThePlaceOfTheFirst() = runBlocking {
        val old = Phone("old-whole").also { it.fill() }
        val new = Phone("new-whole")
        send(Phone("old-less").also { it.fillLess() }, new)
        send(old, new)
        checkArrived(new)
        assertFalse(new.media().hasPhoto(main, id(900), PhotoSize.Full))
        assertFalse(File(new.files, "transfer/next").exists())
    }

    @Test
    fun aSecondTransferTakesTheFirstOnesPlaceAlsoWhenItWasHalfwayInPlace() = runBlocking {
        val staged = Phone("staged-less").also { send(Phone("old-half").also { old -> old.fillLess() }, it) }
        var moves = 0
        // The list and one image are moved, and then neither forwards nor back.
        val (new, transfer) = arrivedAt("half", staged) { from, to ->
            if (++moves > 2) throw IOException("The disk is gone.")
            move(from, to)
        }
        assertTrue(runCatching { transfer.adopt() }.isFailure)
        assertEquals(1, new.files("media").size)
        send(Phone("old-full").also { it.fill() }, new)
        checkArrived(new)
        assertFalse(new.media().hasPhoto(main, id(900), PhotoSize.Full))
        assertFalse(new.media().hasPhoto(main, id(900), PhotoSize.Thumbnail))
    }

    @Test
    fun aPhoneThatStopsBeforeTheSecondTransferHasTakenOverDoesItAtTheNextStart() = runBlocking {
        val old = Phone("old-stop").also { it.fill() }
        val new = Phone("new-stop")
        send(old, new)
        // As it is between the last byte and the takeover, with the first one half deleted.
        move(File(new.files, "transfer/in"), File(new.files, "transfer/next"))
        File(new.files, "transfer/in").mkdirs()
        File(new.files, "transfer/in/complete").writeText("")
        checkArrived(new)
    }

    @Test
    fun aStartThatStopsHalfwayThroughPuttingItInPlaceGoesOn() = runBlocking {
        val old = Phone("old5").also { it.fill() }
        val staged = Phone("staged").also { send(old, it) }
        val names = listOf("media", "photo-inbox").flatMap { File(staged.files, "transfer/in/$it").walkTopDown() }
            .filter { it.isFile }.map { it.relativeTo(File(staged.files, "transfer/in")).path }
        assertEquals(12, names.size)
        for (moved in 0..names.size + 1) {
            val new = Phone("new5-$moved")
            assertTrue(new.plants().isEmpty())
            staged.files.copyRecursively(new.files, overwrite = true)
            // What the stopped start had already moved. The database goes after every image.
            for (name in names.take(moved)) {
                val target = File(new.files, name)
                target.parentFile!!.mkdirs()
                move(File(new.files, "transfer/in/$name"), target)
            }
            if (moved > names.size) {
                new.database.delete()
                move(File(new.files, "transfer/in/records.db"), new.database)
            }
            checkArrived(new)
        }
    }

    @Test
    fun aDatabaseFromANewerVersionOrADamagedOneIsLeftAside() = runBlocking {
        for (case in listOf("newer", "damaged")) {
            val old = Phone("old-$case").also { it.fill() }
            val new = Phone("new-$case")
            send(old, new)
            val arrived = File(new.files, "transfer/in/records.db")
            if (case == "damaged") arrived.writeBytes(ByteArray(8192) { 7 })
            else android.database.sqlite.SQLiteDatabase.openDatabase(arrived.path, null, 0).use { it.version = 99 }
            assertTrue(new.plants().isEmpty())
            assertTrue(arrived.exists())
            assertFalse(new.media().hasPhoto(main, id(1), PhotoSize.Full))
        }
    }

    @Test
    fun theDatabaseIsWholeWhenItIsCopiedWhileRecordsAreSaved() = runBlocking {
        val old = Phone("busy")
        val storage = old.storage()
        val store = storage.open()
        val stop = AtomicBoolean()
        // Two records in one transaction, so a torn copy would have one of a pair or none at all.
        val writer = thread {
            var n = 1
            while (!stop.get()) runBlocking { store.saveLocal(listOf(plant(n), plant(n + 100_000))) }.also { n++ }
        }
        try {
            while (store.list(main, "plants").size < 40) Thread.sleep(5)
            repeat(10) { round ->
                val new = Phone("copy-$round")
                send(old, new, open = storage)
                val here = new.records { copy -> copy.list(main, "plants").map { it.key.id }.toSet() }
                assertTrue(here.size >= 40)
                val numbers = here.map { it.takeLast(12).toInt() }.toSet()
                assertTrue(numbers.all { it > 100_000 || it + 100_000 in numbers })
                assertEquals(0, numbers.size % 2)
            }
        } finally {
            stop.set(true)
            writer.join()
            storage.close()
        }
    }

    @Test
    fun aSaveThatTakesSecondsOnlyMakesTheCopyWait() = runBlocking {
        val old = Phone("slow").also { it.fill() }
        val storage = old.storage()
        val saving = CompletableDeferred<Unit>()
        val slow = launch(Dispatchers.IO) {
            storage.holdingWrites {
                saving.complete(Unit)
                // Longer than Android itself waits for a locked database.
                Thread.sleep(3_000)
            }
        }
        saving.await()
        val new = Phone("slow-new")
        send(old, new, open = storage)
        slow.join()
        storage.close()
        checkArrived(new)
    }

    @Test
    fun nothingIsSentBeforeTheFirstOpeningIsDoneWithTheImages() = runBlocking {
        val old = Phone("opening").also { it.fill() }
        val reached = CompletableDeferred<Unit>()
        val goOn = CompletableDeferred<Unit>()
        val storage = AndroidRecordStorage(context, "opening.db", recover = {
            reached.complete(Unit)
            goOn.await()
        })
        val opening = launch { storage.open() }
        reached.await()
        val sent = CopyOnWriteArrayList<File>()
        val sending = launch(Dispatchers.IO) { old.transfer().send(storage::holdingWrites) { sent += it } }
        delay(200)
        assertTrue(sent.isEmpty())
        goOn.complete(Unit)
        joinAll(opening, sending)
        assertEquals(13, sent.size)
        storage.close()
    }

    @Test
    fun aFileThatIsFreedWhileTheOthersAreSentIsLeftOut() = runBlocking {
        val old = Phone("freed").also { it.fill() }
        val sent = mutableListOf<String>()
        old.transfer().send {
            assertTrue(it.isFile)
            if (sent.isEmpty()) runBlocking { old.media().clear(home) } else assertFalse(it.path.contains(home.id))
            sent += it.name
        }
        assertEquals("records.db", sent.last())
    }

    /** A phone where the transfer has arrived and [moveAtOnce] does the moving. */
    private fun arrivedAt(name: String, staged: Phone, moveAtOnce: (File, File) -> Unit): Pair<Phone, PhoneTransfer> {
        val phone = Phone(name)
        staged.files.copyRecursively(phone.files, overwrite = true)
        return phone to PhoneTransfer(phone.files, phone.database, moveAtOnce)
    }

    private fun move(from: File, to: File) = onceFree { Files.move(from.toPath(), to.toPath(), REPLACE_EXISTING) }

    /**
     * Windows refuses to move a file that another program, such as a virus scanner, has open for a moment. The app
     * then rightly waits for its next start, so here the move is tried again. Android never refuses for that reason.
     */
    private fun onceFree(move: () -> Unit) {
        repeat(40) {
            try {
                return move()
            } catch (_: AccessDeniedException) {
                Thread.sleep(50)
            }
        }
        move()
    }

    @Test
    fun aMoveThatWindowsRefusesForAMomentIsTriedAgain() {
        var tries = 0
        onceFree { if (++tries < 3) throw AccessDeniedException("still open") }
        assertEquals(3, tries)
        // Any other failure is one the test is about.
        assertTrue(runCatching { onceFree { throw IOException("The disk is full.") } }.exceptionOrNull() is IOException)
    }

    private fun Phone.files(folder: String) =
        File(files, folder).walkTopDown().filter { it.isFile }.map { it.relativeTo(files).invariantSeparatorsPath }.toSet()

    @Test
    fun aPhoneThatCannotMoveFilesAtOnceCopiesThem() = runBlocking {
        val staged = Phone("staged-copy").also { send(Phone("old-copy").also { old -> old.fill() }, it) }
        val (new, transfer) = arrivedAt("copied", staged) { from, to ->
            if (from.parentFile != to.parentFile) throw AtomicMoveNotSupportedException(from.path, to.path, "another disk")
            move(from, to)
        }
        transfer.adopt()
        assertTrue(new.files.walkTopDown().none { it.extension == "part" })
        checkArrived(new)
    }

    @Test
    fun aMoveThatFailsPutsEverythingBackAndTheNextStartTriesAgain() = runBlocking {
        val staged = Phone("staged-fail").also { send(Phone("old-fail").also { old -> old.fill() }, it) }
        val arrived = staged.files("transfer/in")
        // The list, eight images and files, the four files of the photo that waits and then the database.
        for (works in 0..13) {
            var moves = 0
            var failed = false
            val (new, transfer) = arrivedAt("failing-$works", staged) { from, to ->
                if (moves++ == works) {
                    failed = true
                    throw IOException("The disk is full.")
                }
                move(from, to)
            }
            transfer.adopt()
            assertTrue(failed)
            assertEquals(arrived, new.files("transfer/in") - "transfer/in/list")
            assertTrue((new.files("media") + new.files("photo-inbox")).isEmpty())
            assertFalse(new.database.exists())
            // The app opens empty, and takes the transfer at the next start if it is still empty.
            AndroidRecordStorage(context, "${new.name}.db").also { assertTrue(it.open().list(main, "plants").isEmpty()) }.close()
            checkArrived(new)
        }
    }

    @Test
    fun theAppStaysClosedWhenTheImagesCanNeitherGoOnNorBackAndOpensOnceTheyCan() = runBlocking {
        val staged = Phone("staged-stuck").also { send(Phone("old-stuck").also { old -> old.fill() }, it) }
        var moves = 0
        val (new, transfer) = arrivedAt("stuck", staged) { from, to ->
            if (++moves > 4) throw IOException("The disk is gone.")
            move(from, to)
        }
        assertTrue(runCatching { transfer.adopt() }.exceptionOrNull() is IOException)
        assertFalse(new.database.exists())
        assertEquals(3, new.files("media").size)
        checkArrived(new)
    }

    @Test
    fun aRemovalStoppedHalfwayOnTheOldPhoneIsFinishedOnTheNewOne() = runBlocking {
        val old = Phone("old6").also { it.fill() }
        old.records { store ->
            store.markSent(store.pending(home, setOf("plants"), 10, null))
            assertTrue(store.removePerson(id(1), setOf(home)))
        }
        old.media().run {
            unlistPhotoUploads(home, photoUploads(home, null, 10))
            unlistFileUploads(home, fileUploads(home, null, 10))
        }
        val new = Phone("new6")
        send(old, new)
        new.records { LocalRemoval(it, new.media(), {}).finish() }
        assertEquals(setOf(main), new.media().spaces())
        assertEquals(300, new.plants().size)
    }

    @Test
    fun filesFromAnywhereElseAreReadPastAndNotKept() {
        val new = Phone("careful")
        val receiving = new.transfer()
        val paths = listOf("../escaped", "media/tmp/x", "media/a/photos/../../../../escaped", "account", "media/a/b", "transfer/in/complete", "photo-inbox/tmp/x", "photo-inbox/waiting/a/other")
        for (path in paths) receiving.receive(ByteArrayInputStream(byteArrayOf(1, 2)), 2, File(new.files, path))
        receiving.received()
        assertTrue(new.files.walkTopDown().none { it.isFile })
        assertFalse(File(new.files.parentFile, "escaped").exists())
        // A stream that ends too soon is an error, not a short file.
        val short = File(new.files, "media/$home/photos/x.full".replace(home.toString(), home.id))
        assertTrue(runCatching { receiving.receive(ByteArrayInputStream(byteArrayOf(1)), 2, short) }.exceptionOrNull() is IOException)
        // Only that something was lost is remembered.
        assertEquals(setOf("transfer/next/lacking"), new.files(""))
    }

    @Test
    fun aPhoneWithNothingSendsNothing() = runBlocking {
        var sent = 0
        Phone("empty").transfer().send { sent++ }
        assertEquals(0, sent)
    }

    @Test
    fun theAgentAnswersOnlyADirectTransfer() = runBlocking {
        val app = RuntimeEnvironment.getApplication() as StiklingApplication
        app.records.open().saveLocal(listOf(plant(1)))
        app.records.close()
        val agent = Robolectric.buildBackupAgent(TransferAgent::class.java).create().get()
        // Neither a backup to the cloud, encrypted or not, nor one over a cable from a computer.
        for (flags in listOf(0, BackupAgent.FLAG_CLIENT_SIDE_ENCRYPTION_ENABLED)) {
            // Sending through this output fails, so not failing means nothing was sent.
            agent.onFullBackup(output(flags))
        }
        assertFalse(File(app.filesDir, "transfer").exists())
        assertTrue(runCatching { agent.onFullBackup(output(BackupAgent.FLAG_DEVICE_TO_DEVICE_TRANSFER)) }.isFailure)
        // The agent started the app's sync, which looks at the daily notification once the records are open.
        // It has to be done with that before Android is taken down for the next test.
        withTimeout(20_000) { app.sync.state.first { it.localLoaded } }
        delay(200)
    }

    private fun output(flags: Int): FullBackupDataOutput = ReflectionHelpers.callConstructor(
        FullBackupDataOutput::class.java,
        ReflectionHelpers.ClassParameter.from(Long::class.javaPrimitiveType, Long.MAX_VALUE),
        ReflectionHelpers.ClassParameter.from(Int::class.javaPrimitiveType, flags),
    )

    @Test
    fun theManifestKeepsTheCloudOutAndTheRulesNameWhatIsSent() {
        val app = context.applicationInfo
        assertEquals(TransferAgent::class.java.name, app.backupAgentName)
        val rules = mutableMapOf<String, MutableList<String>>()
        var section = ""
        context.resources.getXml(R.xml.data_extraction_rules).use { xml ->
            while (xml.next() != XmlPullParser.END_DOCUMENT) {
                if (xml.eventType != XmlPullParser.START_TAG || xml.name == "data-extraction-rules") continue
                if (xml.depth == 2) section = xml.name
                else rules.getOrPut(section) { mutableListOf() } +=
                    "${xml.name} ${xml.getAttributeValue(null, "domain")} ${xml.getAttributeValue(null, "path")}"
            }
        }
        val everything = listOf(
            "root", "file", "database", "sharedpref", "external",
            "device_root", "device_file", "device_database", "device_sharedpref",
        ).map { "exclude $it ." }
        assertEquals(everything, rules["cloud-backup"])
        assertEquals(everything, rules["cross-platform-transfer"])
        assertEquals(
            listOf(
                "include file media", "include file transfer/out", "include file photo-inbox",
                "exclude file media/tmp", "exclude file photo-inbox/tmp",
            ),
            rules["device-transfer"],
        )
    }
}
