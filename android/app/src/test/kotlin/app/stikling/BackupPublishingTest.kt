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
        var readFails = false
        var emptyRead = false
        var corruptRead = false
        var size: Long? = null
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
        override fun name(document: String) = BackupDocumentName(document, renameable, size)
        override fun rename(document: String, name: String): String {
            if (ignoreRename) return document
            val actual = renameAnswer?.invoke(name) ?: name
            check(renameable && actual !in files)
            files[actual] = files.remove(document)!!
            return actual
        }
        override fun read(document: String): InputStream {
            if (readFails) throw IOException("synthetic read failure")
            val bytes = files.getValue(document)
            if (emptyRead) return byteArrayOf().inputStream()
            if (corruptRead && bytes.isNotEmpty()) {
                return bytes.copyOf().also { it[0] = (it[0] + 1).toByte() }.inputStream()
            }
            return bytes.inputStream()
        }
        override fun remove(document: String) { if (removeWorks) files.remove(document) }
        override fun open(document: String): OutputStream {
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

    @Test fun diskFullNeverLeavesAValidLookingCsvEvenIfDeletionFails() = withExport { file ->
        val docs = Documents().apply { create(file.name); fullDisk = true; removeWorks = false }
        check(runCatching { publishBackupParts(docs, file.name, listOf(file)) {} }.isFailure)
        assertFalse("partial CSV still has its public filename", file.name in docs.files)
        assertTrue(docs.files.keys.all { it.endsWith(".partial") })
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
        assertEquals(listOf("plants (2).csv", "second.csv"), docs.creations.drop(1))
        assertTrue(docs.files.keys.none { it.endsWith(".partial") })
    }

    @Test fun aProviderThatReportsSuccessButOnlyKeepsAPrefixMustNotPublish() = withExport { file ->
        val docs = Documents().apply { shortWrite = true }
        val export = runCatching { publishBackupParts(docs, null, listOf(file)) {} }
        assertTrue(export.isFailure)
        assertFalse(file.name in docs.files)
    }

    @Test fun aPickedFileWhoseRenameIsIgnoredIsWrittenAsItIs() = withExport { file ->
        val docs = Documents().apply { create(file.name); ignoreRename = true }
        publishBackupParts(docs, file.name, listOf(file)) {}
        assertArrayEquals(file.readBytes(), docs.files[file.name])
        assertEquals(listOf(file.name), docs.writes)
    }

    @Test fun aPickedFileGetsItsOwnNameBackWhenTheProviderAddsAnEnding() = withExport { file ->
        val docs = Documents().apply { create(file.name); renameAnswer = { if (it.endsWith(".partial")) "$it.csv" else it } }
        publishBackupParts(docs, file.name, listOf(file)) {}
        assertEquals(setOf(file.name), docs.files.keys)
        assertArrayEquals(file.readBytes(), docs.files[file.name])
    }

    @Test fun aPickedFileThatCannotRenameIsWritten() = withExport { file ->
        val docs = Documents().apply { renameable = false; create(file.name) }
        publishBackupParts(docs, file.name, listOf(file)) {}
        assertArrayEquals(file.readBytes(), docs.files[file.name])
        assertEquals(listOf(file.name), docs.writes)
    }

    @Test fun aTreeStartsWithAProvisionalNameBeforeTheFirstByte() = withExport { file ->
        val docs = Documents()
        docs.opened = { assertTrue(docs.creations.all { name -> name.endsWith(".partial") }) }
        publishBackupParts(docs, null, listOf(file)) {}
        assertArrayEquals(file.readBytes(), docs.files[file.name])
    }

    @Test fun aFolderThatCannotFinishRenamingDoesNotReportSuccess() = withExport { file ->
        val docs = Documents().apply { ignoreRename = true }
        assertTrue(runCatching { publishBackupParts(docs, null, listOf(file)) {} }.isFailure)
        assertFalse(file.name in docs.files)
    }

    @Test fun aDocumentThatCannotBeReadBackIsKept() = withExport { file ->
        val docs = Documents().apply { readFails = true }
        publishBackupParts(docs, null, listOf(file)) {}
        assertArrayEquals(file.readBytes(), docs.files[file.name])
    }

    @Test fun aDocumentThatReadsBackEmptyIsKept() = withExport { file ->
        val docs = Documents().apply { emptyRead = true }
        publishBackupParts(docs, null, listOf(file)) {}
        assertArrayEquals(file.readBytes(), docs.files[file.name])
    }

    @Test fun aDocumentThatReadsBackWithAWrongByteIsRemovedAndReported() = withExport { file ->
        val docs = Documents().apply { corruptRead = true }
        val export = runCatching { publishBackupParts(docs, null, listOf(file)) {} }
        assertTrue(export.exceptionOrNull() is IOException)
        assertTrue(docs.files.isEmpty())
    }

    @Test fun aProviderThatAnswersTheFinalRenameWithAnotherNameSucceeds() = withExport { file ->
        val docs = Documents().apply { renameAnswer = { name -> name.replace(".csv", " (1).csv") } }
        publishBackupParts(docs, null, listOf(file)) {}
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

    @Test fun aPickedFileThatCannotBeReadWithNoKnownSizeIsWritten() = withExport { file ->
        val docs = Documents().apply { create(file.name); readFails = true }
        publishBackupParts(docs, file.name, listOf(file)) {}
        assertArrayEquals(file.readBytes(), docs.files[file.name])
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
