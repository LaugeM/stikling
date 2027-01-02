package app.stikling.account

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.OutputStream
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test

class AccountDataFolderTest {
    private val name = "stikling-data-2026-10-12.zip"

    private class Folder(val safe: Boolean = true, val removable: Boolean = true, val closeFails: Boolean = false) :
        AccountDataFolder<String> {
        val files = mutableMapOf<String, ByteArrayOutputStream>()
        var opened = 0
        var closed = false
        override fun createTemporary(name: String): String {
            check(name !in files)
            files[name] = ByteArrayOutputStream()
            return name
        }
        override fun canPublish(document: String, temporaryName: String) = safe && document == temporaryName
        override fun open(document: String): OutputStream {
            opened++
            return object : OutputStream() {
                override fun write(b: Int) = files.getValue(document).write(b)
                override fun close() { if (closeFails) throw IOException(); closed = true }
            }
        }
        override fun publish(document: String, name: String): AccountZipReceipt {
            check(closed && name !in files)
            files[name] = files.remove(document)!!
            return AccountZipReceipt.Confirmed(name)
        }
        override fun remove(document: String) { if (removable) files.remove(document) else throw IOException() }
    }

    @Test
    fun finalNameOnlyAfterTheLastByteAndClose(): Unit = runBlocking {
        val folder = Folder()
        val result = saveAccountZip(folder, name, { stream ->
            for (n in 0..5) {
                stream.write(n)
                assertFalse(name in folder.files)
                assertTrue(folder.files.keys.single().endsWith(".partial"))
            }
        }, { rename -> assertTrue(folder.closed); rename() })
        val saved = (result as AccountZipReceipt.Confirmed).name
        assertTrue(saved.startsWith(name.removeSuffix(".zip") + "-") && saved.endsWith(".zip"))
        assertArrayEquals(byteArrayOf(0, 1, 2, 3, 4, 5), folder.files.getValue(saved).toByteArray())
    }

    @Test
    fun failedWriteOrCloseCannotPublishEvenIfCleanupIsDenied(): Unit = runBlocking {
        for (failAtClose in listOf(false, true)) {
            val folder = Folder(removable = false, closeFails = failAtClose)
            val error = runCatching { saveAccountZip(folder, name, {
                it.write(7)
                if (!failAtClose) throw IOException("Synthetic interruption")
            }, { it() }) }.exceptionOrNull()
            assertTrue(error is IOException)
            assertFalse(name in folder.files)
            assertTrue(folder.files.keys.single().endsWith(".partial"))
        }
    }

    @Test
    fun aChangedAccountJustBeforePublicationDiscardsOnlyItsOwnPartial(): Unit = runBlocking {
        val folder = Folder()
        val old = "earlier.zip"
        folder.files[old] = ByteArrayOutputStream().apply { write(55) }
        val error = runCatching { saveAccountZip(folder, name, { it.write(2) }, { throw CancellationException() }) }.exceptionOrNull()
        assertTrue(error is CancellationException)
        assertEquals(setOf(old), folder.files.keys)
        assertArrayEquals(byteArrayOf(55), folder.files.getValue(old).toByteArray())
    }

    @Test
    fun aProviderThatCannotRenameIsNeverGivenAccountBytes(): Unit = runBlocking {
        val folder = Folder(safe = false)
        val error = runCatching { saveAccountZip(folder, name, { error("Must not make a request") }, { it() }) }.exceptionOrNull()
        assertTrue(error is CannotSaveAccountData)
        assertEquals(0, folder.opened)
        assertTrue(folder.files.isEmpty())
    }

    @Test
    fun signingOutStopsADownloadThatIsStillWaitingForTheServer(): Unit = runBlocking {
        val folder = Folder()
        val signedOut = CompletableDeferred<Unit>()
        val error = runCatching { withTimeout(10_000) { untilSignedOut({ signedOut.await() }) {
            saveAccountZip(folder, name, { it.write(1); signedOut.complete(Unit); awaitCancellation() }, { it() })
        } } }.exceptionOrNull()
        assertTrue(error is CancellationException && error !is kotlinx.coroutines.TimeoutCancellationException)
        assertTrue(folder.files.isEmpty())
    }

    @Test
    fun aDownloadThatEndsWhileSignedInIsNotHeldBack(): Unit = runBlocking {
        val folder = Folder()
        val saved = withTimeout(10_000) { untilSignedOut({ awaitCancellation() }) {
            saveAccountZip(folder, name, { it.write(1) }, { it() })
        } }
        assertTrue(saved is AccountZipReceipt.Confirmed)
        val failed = runCatching { withTimeout(10_000) { untilSignedOut({ awaitCancellation() }) { throw IOException() } } }.exceptionOrNull()
        assertTrue(failed is IOException)
    }
}
