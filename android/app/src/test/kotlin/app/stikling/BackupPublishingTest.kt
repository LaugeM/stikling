package app.stikling

import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.file.Files
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class BackupPublishingTest {
    private class Documents : BackupDocuments<String> {
        val files = linkedMapOf<String, ByteArray>()
        val writes = mutableListOf<String>()
        val creations = mutableListOf<String>()
        var renameable = true
        var removeWorks = true
        var fullDisk = false
        var shortWrite = false
        var ignoreRename = false
        var renameLosesAccess = false
        private val lost = mutableSetOf<String>()
        var readFails = false
        var emptyRead = false
        var corruptRead = false
        var stopsReading = false
        var closeFails = false
        var endFails = false
        var shortReads = 0
        var failsAfterShort = false
        private var shortened = false
        var nameFailsWhenFinished = false
        var size: Long? = null
        var afterQuery: () -> Unit = {}
        var renameAnswer: ((String) -> String)? = null
        var opened: (String) -> Unit = {}

        override fun create(name: String): String {
            creations += name
            val actual = if (name in files) "second-$name" else name
            check(actual !in files)
            files[actual] = byteArrayOf()
            return actual
        }
        override fun names(): Set<String> = files.keys.toSet()
        override fun name(document: String): BackupDocumentName {
            checkAccess(document)
            if (nameFailsWhenFinished && files.getValue(document).isNotEmpty()) throw IOException("synthetic query failure")
            return BackupDocumentName(document, renameable, size).also { afterQuery() }
        }
        override fun rename(document: String, name: String): String {
            if (ignoreRename) return document
            val actual = renameAnswer?.invoke(name) ?: name
            check(renameable && actual !in files)
            files[actual] = files.remove(document)!!
            if (renameLosesAccess) lost += actual
            return actual
        }
        private fun checkAccess(document: String) {
            if (document in lost) throw SecurityException("synthetic permission denial")
        }
        override fun read(document: String): InputStream {
            checkAccess(document)
            if (readFails || failsAfterShort && shortened) throw IOException("synthetic read failure")
            val bytes = files.getValue(document).copyOf()
            if (corruptRead && bytes.isNotEmpty()) bytes[0] = (bytes[0] + 1).toByte()
            if (emptyRead) return byteArrayOf().inputStream()
            val short = bytes.isNotEmpty() && shortReads-- > 0
            if (short) shortened = true
            val stream = (if (short) bytes.copyOf(bytes.size - 2) else bytes).inputStream()
            return object : InputStream() {
                override fun read(): Int = stream.read().also { if (it < 0 && endFails) throw IOException("synthetic connection lost") }
                override fun read(b: ByteArray, off: Int, len: Int): Int {
                    if (!stopsReading) return stream.read(b, off, len)
                    val n = stream.read(b, off, minOf(3, len))
                    if (n < 0 || stream.available() < bytes.size - 3) throw IOException("synthetic connection lost")
                    return n
                }
                override fun close() { if (closeFails) throw IOException("synthetic close failure") }
            }
        }
        override fun remove(document: String) { checkAccess(document); check(removeWorks); files.remove(document) }
        override fun open(document: String): OutputStream {
            checkAccess(document)
            writes += document
            opened(document)
            return object : ByteArrayOutputStream() {
                override fun write(b: ByteArray, off: Int, len: Int) {
                    if (fullDisk) {
                        super.write(b, off, minOf(3, len))
                        files[document] = toByteArray()
                        throw IOException("synthetic disk full")
                    }
                    super.write(b, off, if (shortWrite) minOf(len, 2) else len)
                }
                override fun close() { super.close(); files[document] = toByteArray() }
            }
        }
    }

    private fun withExport(test: suspend (File) -> Unit) = runBlocking {
        val dir = Files.createTempDirectory("synthetic-export").toFile()
        try {
            val file = File(dir, "plants.csv")
            file.writeText("Name,Nickname\r\nFern,Sample\r\n")
            test(file)
        } finally { dir.deleteRecursively() }
    }

    @Test fun aSecondSizeThatIsPositiveOrUnknownProtectsThePickedFile() = withExport { file ->
        val original = "old export".encodeToByteArray()
        for (later in listOf(original.size.toLong(), null)) {
            val docs = Documents().apply {
                files[file.name] = original
                readFails = true
                size = 0
                afterQuery = { size = later }
            }
            val result = runCatching { publishBackupParts(docs, file.name, listOf(file)) {} }
            assertTrue(result.exceptionOrNull() is UnsafeBackupDestination)
            assertTrue(docs.writes.isEmpty())
            assertArrayEquals(original, docs.files[file.name])
        }
    }

    @Test fun aNewPickedFileInAPlaceThatNeverTellsASizeIsWritten() = withExport { file ->
        val docs = Documents().apply { create(file.name); size = null }
        assertTrue(publishBackupParts(docs, file.name, listOf(file)) {})
        assertArrayEquals(file.readBytes(), docs.files[file.name])
    }

    @Test fun onlyAnInterruptedCopyLeavesANoticeAndAcknowledgingItNeverTouchesTheFile() = withExport { file ->
        val dir = file.parentFile!!
        val copies = PickedCopies(dir)
        val original = file.readBytes()
        copies.saving {
            assertFalse(copies.interrupted)
            val restart = PickedCopies(dir)
            assertTrue(restart.interrupted)
            restart.acknowledge()
            assertFalse(PickedCopies(dir).interrupted)
            assertArrayEquals(original, file.readBytes())
        }
        copies.saving { }
        assertFalse(PickedCopies(dir).interrupted)
    }

    @Test fun aSeekableCsvWarnsUntilTheLastRowIsWritten() = withExport { file ->
        val target = File(file.parentFile, "picked.csv").apply { createNewFile() }
        val docs = object : BackupDocuments<String> by Documents() {
            override val csvWarning = "INCOMPLETE"
            override fun open(document: String) = target.outputStream()
            override fun read(document: String) = target.inputStream()
        }
        var warned = false
        assertTrue(publishBackupParts(docs, target.name, listOf(file)) {
            if (target.readText().startsWith(docs.csvWarning)) warned = true
        })
        assertTrue(warned)
        assertArrayEquals(file.readBytes(), target.readBytes())
    }

    @Test fun diskFullNeverLeavesAValidLookingCsvEvenIfDeletionFails() = withExport { file ->
        val docs = Documents().apply { fullDisk = true; removeWorks = false }
        check(runCatching { publishBackupParts(docs, null, listOf(file)) {} }.isFailure)
        assertFalse("partial CSV still has its public filename", file.name in docs.files)
        assertTrue(docs.files.keys.all { it.endsWith(".partial") })
        val picked = Documents().apply { create(file.name); fullDisk = true; removeWorks = false }
        check(runCatching { publishBackupParts(picked, file.name, listOf(file)) {} }.isFailure)
        assertEquals("half a CSV is left in the picked file", 0, picked.files.getValue(file.name).size)
    }

    @Test fun aNonEmptyPickerDocumentSurvivesEvenIfWritingWouldFail() = withExport { file ->
        val original = "previous export".encodeToByteArray()
        val docs = Documents().apply { files[file.name] = original; fullDisk = true }
        check(runCatching { publishBackupParts(docs, file.name, listOf(file)) {} }.isFailure)
        assertArrayEquals(original, docs.files[file.name])
        assertTrue(docs.writes.isEmpty())
    }

    @Test fun aFolderThatCannotRenameGetsEveryPartUnderItsRealName() = withExport { file ->
        val docs = Documents().apply { renameable = false; files[file.name] = "earlier".encodeToByteArray() }
        val other = File(file.parentFile, "second.csv").apply { writeText("second") }
        publishBackupParts(docs, null, listOf(file, other)) {}
        assertEquals("earlier", docs.files[file.name]?.decodeToString())
        assertArrayEquals(file.readBytes(), docs.files["plants (2).csv"])
        assertArrayEquals(other.readBytes(), docs.files[other.name])
        // Nothing else was made on the way, since a leftover could not always be removed
        assertEquals(listOf("plants (2).csv", "second.csv"), docs.creations)
        assertTrue(docs.files.keys.none { it.endsWith(".partial") })
    }

    @Test fun aProviderThatReportsSuccessButOnlyKeepsAPrefixMustNotPublish() = withExport { file ->
        val docs = Documents().apply { shortWrite = true }
        val export = runCatching { publishBackupParts(docs, null, listOf(file)) {} }
        assertTrue(export.isFailure)
        assertFalse(file.name in docs.files)
    }

    @Test fun aPickedFileIsNeverRenamedSinceAccessCanBeLostWithTheName() = withExport { file ->
        val docs = Documents().apply { create(file.name); renameLosesAccess = true }
        assertTrue(publishBackupParts(docs, file.name, listOf(file)) {})
        assertEquals(setOf(file.name), docs.files.keys)
        assertArrayEquals(file.readBytes(), docs.files[file.name])
        assertEquals(listOf(file.name), docs.writes)
    }

    @Test fun aPickedFileThatCannotRenameIsWritten() = withExport { file ->
        val docs = Documents().apply { renameable = false; create(file.name) }
        publishBackupParts(docs, file.name, listOf(file)) {}
        assertArrayEquals(file.readBytes(), docs.files[file.name])
        assertEquals(listOf(file.name), docs.writes)
    }

    @Test fun aTreeStartsWithAProvisionalNameBeforeTheFirstByte() = withExport { file ->
        val docs = Documents()
        docs.opened = { assertTrue(docs.files.keys.all { name -> name.endsWith(".partial") }) }
        publishBackupParts(docs, null, listOf(file)) {}
        assertArrayEquals(file.readBytes(), docs.files[file.name])
    }

    @Test fun aFolderThatCannotFinishRenamingDoesNotReportSuccess() = withExport { file ->
        val docs = Documents()
        docs.opened = { docs.ignoreRename = true }
        assertTrue(runCatching { publishBackupParts(docs, null, listOf(file)) {} }.isFailure)
        assertFalse(file.name in docs.files)
    }

    @Test fun aDocumentThatCannotBeReadBackIsKept() = withExport { file ->
        val docs = Documents().apply { readFails = true }
        assertFalse("nobody has seen that it is whole", publishBackupParts(docs, null, listOf(file)) {})
        assertArrayEquals(file.readBytes(), docs.files[file.name])
    }

    @Test fun aDocumentThatReadsBackEmptyIsKept() = withExport { file ->
        val docs = Documents().apply { emptyRead = true }
        assertFalse("nobody has seen that it is whole", publishBackupParts(docs, null, listOf(file)) {})
        assertArrayEquals(file.readBytes(), docs.files[file.name])
    }

    @Test fun aDocumentThatReadsBackWithAWrongByteIsRemovedAndReported() = withExport { file ->
        val docs = Documents().apply { corruptRead = true }
        val export = runCatching { publishBackupParts(docs, null, listOf(file)) {} }
        assertTrue(export.exceptionOrNull() is IOException)
        assertTrue(docs.files.isEmpty())
    }

    @Test fun aTruncatedFinalDocumentIsNotVerifiedByItsTemporaryBytes() = withExport { file ->
        val docs = Documents()
        docs.renameAnswer = { name ->
            if (name == file.name) docs.files[docs.files.keys.single()] = byteArrayOf(file.readBytes().first())
            name
        }
        val result = runCatching { publishBackupParts(docs, null, listOf(file)) {} }
        assertTrue(result.exceptionOrNull() is IOException)
    }

    @Test fun aPartThatDisappearsWhileTheNextIsWrittenCannotCountAsVerified() = withExport { file ->
        val docs = Documents().apply { renameable = false }
        val other = File(file.parentFile, "second.csv").apply { writeText("second") }
        docs.opened = { if (it == other.name) docs.files.remove(file.name) }
        assertFalse(publishBackupParts(docs, null, listOf(file, other)) {})
    }

    @Test fun temporaryNamesKeepThePartNumber() = withExport { file ->
        val docs = Documents()
        val part = File(file.parentFile, "stikling-before-restore-2027-01-01-part-1-of-2.zip").apply { writeText("first") }
        docs.opened = { name ->
            assertTrue(name.contains("-part-1-of-2"))
            assertTrue(name.endsWith(".partial"))
        }
        publishBackupParts(docs, null, listOf(part)) {}
    }

    @Test fun aProviderCanGiveAWholeZipTheNameOfAnIncompleteBackup() = withExport { file ->
        val part = File(file.parentFile, "collection.zip").apply { writeText("whole") }
        val docs = Documents().apply {
            renameAnswer = { name -> if (name.endsWith(".zip")) "collection-part-1-of-2.zip" else name }
        }
        assertFalse(publishBackupParts(docs, null, listOf(part)) {})
        assertArrayEquals(part.readBytes(), docs.files["collection-part-1-of-2.zip"])
    }

    @Test fun aZipOfPhotosCanHaveANameThatLooksLikeAPart() = withExport { file ->
        val photos = File(file.parentFile, "photos.zip").apply { writeText("photos") }
        val docs = Documents().apply {
            renameAnswer = { name -> if (name.endsWith(".zip")) "photos-part-1-of-2.zip" else name }
        }
        assertTrue(publishBackupParts(docs, null, listOf(photos), restorable = false) {})
        assertArrayEquals(photos.readBytes(), docs.files["photos-part-1-of-2.zip"])
    }

    @Test fun aProviderThatAnswersTheFinalRenameWithAnotherNameSucceeds() = withExport { file ->
        val docs = Documents().apply { renameAnswer = { name -> name.replace(".csv", " (1).csv") } }
        assertTrue(publishBackupParts(docs, null, listOf(file)) {})
        assertArrayEquals(file.readBytes(), docs.files["plants (1).csv"])
        assertTrue(docs.files.keys.none { it.endsWith(".partial") })
    }

    @Test fun changingCollectionsDuringTheCopyNeverPublishesIt() = withExport { file ->
        val docs = Documents()
        var openCollection = true
        docs.opened = { openCollection = false }
        assertTrue(runCatching { publishBackupParts(docs, null, listOf(file)) { check(openCollection) } }.isFailure)
        assertTrue(docs.files.isEmpty())
    }

    @Test fun aFailedCancelCheckHalfwayRemovesWhatWasMade() = withExport { file ->
        val docs = Documents().apply { files[file.name] = "earlier".encodeToByteArray() }
        val other = File(file.parentFile, "second.csv").apply { writeText("second") }
        var openCollection = true
        docs.opened = { if (docs.writes.size == 2) openCollection = false }
        val export = runCatching { publishBackupParts(docs, null, listOf(file, other)) { check(openCollection) } }
        assertTrue(export.isFailure)
        assertEquals("earlier", docs.files[file.name]?.decodeToString())
        assertEquals(setOf(file.name), docs.files.keys)
    }

    @Test fun aPickedFileThatCannotBeReadIsRefusedWhenItsSizeSaysItHasContent() = withExport { file ->
        val original = "previous export".encodeToByteArray()
        val docs = Documents().apply { files[file.name] = original; readFails = true; size = original.size.toLong() }
        val export = runCatching { publishBackupParts(docs, file.name, listOf(file)) {} }
        assertTrue(export.exceptionOrNull() is UnsafeBackupDestination)
        assertArrayEquals(original, docs.files[file.name])
        assertTrue(docs.writes.isEmpty())
    }

    @Test fun aPickedFileThatReadsAsEmptyIsRefusedWhenItsSizeSaysItHasContent() = withExport { file ->
        val original = "previous export".encodeToByteArray()
        val docs = Documents().apply { files[file.name] = original; emptyRead = true; size = original.size.toLong() }
        val export = runCatching { publishBackupParts(docs, file.name, listOf(file)) {} }
        assertTrue(export.exceptionOrNull() is UnsafeBackupDestination)
        assertArrayEquals(original, docs.files[file.name])
    }

    @Test fun aPickedFileThatCannotBeReadIsOnlyWrittenWhenItsSizeIsZero() = withExport { file ->
        val original = "previous export".encodeToByteArray()
        val unknown = Documents().apply { files[file.name] = original; readFails = true }
        assertTrue(runCatching { publishBackupParts(unknown, file.name, listOf(file)) {} }.exceptionOrNull() is UnsafeBackupDestination)
        assertArrayEquals(original, unknown.files[file.name])
        val empty = Documents().apply { create(file.name); readFails = true; size = 0 }
        assertFalse(publishBackupParts(empty, file.name, listOf(file)) {})
        assertArrayEquals(file.readBytes(), empty.files[file.name])
    }

    @Test fun halfACopyIsEmptiedInAPlaceThatCanNeitherRenameNorRemove() = withExport { file ->
        val docs = Documents().apply { renameable = false; removeWorks = false; fullDisk = true }
        assertTrue(runCatching { publishBackupParts(docs, null, listOf(file)) {} }.isFailure)
        assertEquals(0, docs.files.getValue(file.name).size)
    }

    @Test fun wrongBytesAreFoundAlsoWhenReadingStopsAfterThem() = withExport { file ->
        val docs = Documents().apply { corruptRead = true; stopsReading = true }
        assertTrue(runCatching { publishBackupParts(docs, null, listOf(file)) {} }.exceptionOrNull() is IOException)
        assertTrue(docs.files.isEmpty())
        val right = Documents().apply { stopsReading = true }
        assertFalse(publishBackupParts(right, null, listOf(file)) {})
        assertArrayEquals(file.readBytes(), right.files[file.name])
    }

    @Test fun aCopyThatIsNotAllThereYetIsLookedAtAgain() = withExport { file ->
        val docs = Documents().apply { shortReads = 1 }
        assertTrue(publishBackupParts(docs, null, listOf(file)) {})
        assertArrayEquals(file.readBytes(), docs.files[file.name])
    }

    @Test fun aCopyThatWasTooShortIsNotKeptWhenItCannotBeReadAgain() = withExport { file ->
        val docs = Documents().apply { shortReads = 1; failsAfterShort = true }
        assertTrue(runCatching { publishBackupParts(docs, null, listOf(file)) {} }.exceptionOrNull() is IOException)
        assertTrue(docs.files.isEmpty())
    }

    @Test fun aCopyWhoseEndCannotBeReadIsNotCheckedButKept() = withExport { file ->
        val docs = Documents().apply { endFails = true }
        assertFalse(publishBackupParts(docs, null, listOf(file)) {})
        assertArrayEquals(file.readBytes(), docs.files[file.name])
    }

    @Test fun aGoodCopyIsNotRemovedWhenClosingOrAskingForItsNameFails() = withExport { file ->
        val close = Documents().apply { closeFails = true }
        assertTrue(publishBackupParts(close, null, listOf(file)) {})
        assertArrayEquals(file.readBytes(), close.files[file.name])
        val name = Documents().apply { nameFailsWhenFinished = true }
        publishBackupParts(name, null, listOf(file)) {}
        assertArrayEquals(file.readBytes(), name.files[file.name])
    }

    @Test fun aGoodSavePublishesEachVerifiedPartWithoutReplacingAnOlderCopy() = withExport { file ->
        val docs = Documents().apply { files[file.name] = "earlier".encodeToByteArray() }
        val other = File(file.parentFile, "second.csv").apply { writeText("second") }
        var bothStagedWhenWritingLast = false
        docs.opened = { if (docs.writes.size == 2) bothStagedWhenWritingLast =
            docs.files.keys.count { it.endsWith(".partial") } == 2 }
        publishBackupParts(docs, null, listOf(file, other)) {}
        assertTrue(bothStagedWhenWritingLast)
        assertEquals("earlier", docs.files[file.name]?.decodeToString())
        assertArrayEquals(file.readBytes(), docs.files.values.single { it.contentEquals(file.readBytes()) })
        assertArrayEquals(other.readBytes(), docs.files[other.name])
    }
}
