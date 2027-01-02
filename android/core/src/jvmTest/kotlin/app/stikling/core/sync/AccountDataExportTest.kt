package app.stikling.core.sync

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.*
import io.ktor.http.*
import io.ktor.utils.io.*
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.random.Random
import kotlin.test.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.*
import kotlinx.serialization.json.*

class AccountDataExportTest {
    private val issuer = "https://identity.example.test"
    private val server = "https://plants.example.test"
    private val info = """{"sub":"synthetic-user","given_name":"Test","email":"test@example.invalid","email_verified":true,"private_metadata":"never forward"}"""
    private val zipHeader = headersOf(HttpHeaders.ContentType, "application/zip")
    private fun archive(): ByteArray = ByteArrayOutputStream().also { out ->
        ZipOutputStream(out).use { zip ->
            zip.putNextEntry(ZipEntry("README.txt"))
            zip.write(Random(17).nextBytes(320_000))
            zip.closeEntry()
        }
    }.toByteArray()

    @Test
    fun startsWritingBeforeTheServerHasFinishedAndExportsOnlyKnownProfileFields(): Unit = runBlocking {
        withTimeout(15_000) {
            val zip = archive()
            val wire = ByteChannel(autoFlush = true)
            val wrote = CompletableDeferred<Unit>()
            val split = 130_000
            val producer = launch(Dispatchers.Default) {
                try {
                    wire.writeFully(zip, endIndex = split)
                    wire.flush()
                    wrote.await() // Buffering the full response in the HTTP client would deadlock.
                    wire.writeFully(zip, startIndex = split)
                } finally { wire.close() }
            }
            val requests = mutableListOf<String>()
            val http = HttpClient(MockEngine { req ->
                requests += req.url.toString()
                assertEquals("Bearer synthetic", req.headers[HttpHeaders.Authorization])
                if (req.url.host == "identity.example.test") {
                    assertEquals(HttpMethod.Get, req.method)
                    respond(info)
                } else {
                    assertEquals(HttpMethod.Post, req.method)
                    assertEquals("42", req.headers["X-Stikling-Android"])
                    val body = Json.parseToJsonElement(req.body.toByteArray().decodeToString())
                    assertEquals(Json.parseToJsonElement("""{"account":{"id":"synthetic-user","firstName":"Test","primaryEmailAddress":"test@example.invalid","emailAddresses":[{"emailAddress":"test@example.invalid","verified":true}]}}"""), body)
                    respond(wire, headers = zipHeader)
                }
            })
            http.use {
                val out = ByteArrayOutputStream()
                AccountDataExport(it, server, issuer, 42, { "synthetic" }, { _, _ -> error("No retry") }).writeTo { b, n ->
                    assertTrue(b.size <= 64 * 1024)
                    out.write(b, 0, n)
                    wrote.complete(Unit)
                }
                assertContentEquals(zip, out.toByteArray())
                assertEquals(listOf("$issuer/oauth/userinfo", "$server/me/export"), requests)
            }
            producer.join()
        }
    }

    @Test
    fun aRefusedRequestAResponseOfTheWrongKindOrAnEarlyEndCannotBePublished(): Unit = runBlocking {
        val zip = archive()
        for ((status, type, body) in listOf(
            Triple(HttpStatusCode.TooManyRequests, "application/zip", zip),
            Triple(HttpStatusCode.PartialContent, "application/zip", zip),
            Triple(HttpStatusCode.OK, "text/html", "<html>offline</html>".encodeToByteArray()),
            Triple(HttpStatusCode.OK, "application/zip", zip.copyOf(zip.size - 1)),
            Triple(HttpStatusCode.OK, "application/zip", byteArrayOf()),
        )) {
            HttpClient(MockEngine { req ->
                if (req.url.host == "identity.example.test") respond(info)
                else respond(body, status, headersOf(HttpHeaders.ContentType, type))
            }).use { http ->
                assertFails { AccountDataExport(http, server, issuer, 1, { "synthetic" }, { _, _ -> error("No retry") }).writeTo { _, _ -> } }
            }
        }
    }

    @Test
    fun signingOutWhileTheProfileIsReadAsksForNoArchive(): Unit = runBlocking {
        var signedIn = true
        HttpClient(MockEngine { req ->
            check(req.url.host == "identity.example.test") { "Asked for the archive after signing out" }
            signedIn = false
            respond(info)
        }).use { http ->
            val stopped = assertFails {
                AccountDataExport(http, server, issuer, 1, { if (signedIn) "synthetic" else throw CancellationException() },
                    { _, _ -> error("No retry") }).writeTo { _, _ -> error("No bytes") }
            }
            assertTrue(stopped is CancellationException)
        }
    }

    @Test
    fun aServer401RetriesOnceAndNeverWritesItsErrorBody(): Unit = runBlocking {
        var requests = 0
        val out = ByteArrayOutputStream()
        val zip = archive()
        HttpClient(MockEngine { req ->
            when {
                req.url.host == "identity.example.test" -> respond(info)
                ++requests == 1 -> respond("Not a ZIP", HttpStatusCode.Unauthorized)
                else -> {
                    assertEquals("Bearer refreshed", req.headers[HttpHeaders.Authorization])
                    respond(zip, headers = zipHeader)
                }
            }
        }).use { http ->
            AccountDataExport(http, server, issuer, 1, { "first" }, { rejected, retried ->
                assertFalse(retried); assertEquals("first", rejected); "refreshed"
            }).writeTo { bytes, n -> out.write(bytes, 0, n) }
        }
        assertEquals(2, requests)
        assertContentEquals(zip, out.toByteArray())
    }

    @Test
    fun failedProfileAndSignedOutStateMakeNoExportRequest(): Unit = runBlocking {
        var calls = 0
        HttpClient(MockEngine { req ->
            calls++
            assertEquals("$issuer/oauth/userinfo", req.url.toString())
            respond("", HttpStatusCode.Forbidden)
        }).use { http ->
            for (token in listOf(null, "synthetic")) assertFails {
                AccountDataExport(http, server, issuer, 1, { token }, { _, _ -> error("Do not end a session") })
                    .writeTo { _, _ -> error("No bytes") }
            }
        }
        assertEquals(1, calls)
    }
    private suspend fun writeArchive(body: ByteArray): ByteArray = ByteArrayOutputStream().also { out ->
        HttpClient(MockEngine { req ->
            if (req.url.host == "identity.example.test") respond(info) else respond(body, headers = zipHeader)
        }).use { http ->
            AccountDataExport(http, server, issuer, 1, { "synthetic" }, { _, _ -> error("No retry") })
                .writeTo { b, n -> out.write(b, 0, n) }
        }
    }.toByteArray()

    @Test
    fun aCleanEofAtTheEndOfAnAttachedZipIsNotTheEndOfTheAccountZip(): Unit = runBlocking {
        val inner = archive() // A file the person attached can itself be a whole ZIP.
        val outer = ByteArrayOutputStream()
        val interrupted = ZipOutputStream(outer).use { zip ->
            zip.putNextEntry(ZipEntry("files/book.zip").apply {
                method = ZipEntry.STORED
                size = inner.size.toLong()
                compressedSize = size
                crc = CRC32().also { it.update(inner) }.value
            })
            zip.write(inner)
            outer.toByteArray() // Clean HTTP EOF here, no Content-Length, last 22 bytes look complete.
        }
        assertFailsWith<IllegalStateException> { writeArchive(interrupted) }
        assertContentEquals(outer.toByteArray(), writeArchive(outer.toByteArray()))
    }

    @Test
    fun acceptsTheServersSingleDiskZip64FooterButNotOnePointingIntoAnInnerZip(): Unit = runBlocking {
        val ordinary = archive()
        val end = ordinary.size - 22
        val fields = ByteBuffer.wrap(ordinary).order(ByteOrder.LITTLE_ENDIAN)
        val count = fields.getShort(end + 10).toLong() and 0xffff
        val directorySize = fields.getInt(end + 12).toLong() and 0xffffffffL
        val directoryOffset = fields.getInt(end + 16).toLong() and 0xffffffffL
        val extended = ByteBuffer.allocate(76).order(ByteOrder.LITTLE_ENDIAN)
            .putInt(0x06064b50).putLong(44).putShort(45).putShort(45).putInt(0).putInt(0)
            .putLong(count).putLong(count).putLong(directorySize).putLong(directoryOffset)
            .putInt(0x07064b50).putInt(0).putLong(end.toLong()).putInt(1).array()
        val legacy = ordinary.copyOfRange(end, ordinary.size)
        legacy.fill((-1).toByte(), fromIndex = 8, toIndex = 20)
        val whole = ordinary.copyOf(end) + extended + legacy
        assertContentEquals(whole, writeArchive(whole))
        // The locator is absolute from the beginning of the file, never from an attached ZIP.
        whole[end + 64] = (whole[end + 64].toInt() xor 1).toByte()
        assertFailsWith<IllegalStateException> { writeArchive(whole) }
    }

}
