package app.stikling.core.sync

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.MockRequestHandleScope
import io.ktor.client.engine.mock.respond
import io.ktor.client.engine.mock.toByteArray
import io.ktor.client.request.HttpRequestData
import io.ktor.client.request.HttpResponseData
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import io.ktor.utils.io.ByteChannel
import io.ktor.utils.io.close
import io.ktor.utils.io.writeByte
import kotlinx.coroutines.test.runTest
import kotlinx.io.IOException
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

class HttpMediaServerTest {
    private val base = "https://example.test/api"
    private val collection = "550e8400-e29b-41d4-a716-446655440000"
    private val first = "550e8400-e29b-41d4-a716-44665544000a"
    private val second = "550e8400-e29b-41d4-a716-44665544000b"

    private val jpeg = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 1)
    private val webp = "RIFF0000WEBP".encodeToByteArray()
    private val pdf = "%PDF-1.7".encodeToByteArray()
    private val other = byteArrayOf(1, 2, 3)

    private val pauses = mutableListOf<Long>()

    private suspend fun with(
        handler: suspend MockRequestHandleScope.(HttpRequestData) -> HttpResponseData,
        jitter: Long = 0,
        block: suspend (HttpSyncServer) -> Unit,
    ) {
        HttpClient(MockEngine { handler(it) }) { expectSuccess = true }.use { client ->
            block(HttpSyncServer(client, "$base/", { pauses += it }, { jitter }) { "token" })
        }
    }

    private fun HttpRequestData.check(verb: HttpMethod, path: String) {
        assertEquals(verb, method)
        assertEquals("$base/collections/$collection/$path", url.toString())
        assertEquals("Bearer token", headers[HttpHeaders.Authorization])
    }

    private suspend fun assertStatus(status: Int, block: suspend () -> Unit) {
        assertEquals(status, assertFailsWith<SyncHttpException> { block() }.status)
    }

    @Test
    fun storedListsPostTheIdsAndAnswerInLowerCase() = runTest {
        var calls = 0
        with({ request ->
            val files = ++calls == 2
            request.check(HttpMethod.Post, if (files) "files/stored" else "photos/stored")
            assertEquals("application/json", request.body.contentType.toString())
            assertEquals("""{"ids":["$first","$second"]}""", request.body.toByteArray().decodeToString())
            respond(
                if (files) """{"files":["${second.uppercase()}"]}"""
                else """{"photos":[{"id":"${first.uppercase()}","full":true,"thumbnail":false}]}""",
            )
        }) { api ->
            assertEquals(
                listOf(StoredPhoto(first, full = true, thumbnail = false)),
                api.storedPhotos(collection, listOf(first, second)),
            )
            assertEquals(listOf(second), api.storedFiles(collection, listOf(first, second)))
        }
    }

    @Test
    fun photosArePutWithTheTypeOfTheirBytes() = runTest {
        val sent = listOf(
            Triple(PhotoSize.Full, jpeg, "image/jpeg"),
            Triple(PhotoSize.Thumbnail, webp, "image/webp"),
            Triple(PhotoSize.Full, other, "image/jpeg"),
        )
        var calls = 0
        with({ request ->
            val (size, bytes, type) = sent[calls++]
            request.check(HttpMethod.Put, "photos/$first/${size.pathName()}")
            assertEquals(type, request.body.contentType.toString())
            assertContentEquals(bytes, request.body.toByteArray())
            respond("", HttpStatusCode.NoContent)
        }) { api ->
            for ((size, bytes, _) in sent) {
                assertEquals(UploadOutcome.Uploaded, api.uploadPhoto(collection, first, size, bytes))
            }
        }
    }

    @Test
    fun filesArePutWithTheTypeOfTheirBytes() = runTest {
        val sent = listOf(pdf to "application/pdf", webp to "image/webp", other to "application/octet-stream")
        var calls = 0
        with({ request ->
            val (bytes, type) = sent[calls++]
            request.check(HttpMethod.Put, "files/$first")
            assertEquals(type, request.body.contentType.toString())
            assertContentEquals(bytes, request.body.toByteArray())
            respond("")
        }) { api ->
            for ((bytes, _) in sent) assertEquals(UploadOutcome.Uploaded, api.uploadFile(collection, first, bytes))
        }
    }

    @Test
    fun everyUploadStatusHasItsOutcome() = runTest {
        val outcomes = mapOf(
            200 to UploadOutcome.Uploaded,
            201 to UploadOutcome.Uploaded,
            404 to UploadOutcome.NotYet,
            410 to UploadOutcome.Gone,
            403 to UploadOutcome.Forbidden,
            507 to UploadOutcome.Full,
            413 to UploadOutcome.Refused,
            415 to UploadOutcome.Refused,
        )
        for ((status, outcome) in outcomes) {
            with({ respond("", HttpStatusCode.fromValue(status)) }) { api ->
                assertEquals(outcome, api.uploadPhoto(collection, first, PhotoSize.Full, jpeg), "$status")
                assertEquals(outcome, api.uploadFile(collection, first, pdf), "$status")
            }
        }
        with({ respond("", HttpStatusCode.BadRequest) }) { api ->
            assertEquals(UploadOutcome.Refused, api.uploadFile(collection, first, pdf))
            assertStatus(400) { api.uploadPhoto(collection, first, PhotoSize.Full, jpeg) }
        }
        for (status in listOf(401, 409, 500)) {
            with({ respond("", HttpStatusCode.fromValue(status)) }) { api ->
                assertStatus(status) { api.uploadPhoto(collection, first, PhotoSize.Full, jpeg) }
                assertStatus(status) { api.uploadFile(collection, first, pdf) }
            }
        }
    }

    @Test
    fun downloadsGiveTheBytes() = runTest {
        val paths = listOf("photos/$first/full", "photos/$first/thumb", "files/$first")
        var calls = 0
        with({ request ->
            request.check(HttpMethod.Get, paths[calls++])
            respond(webp)
        }) { api ->
            assertContentEquals(webp, api.downloadPhoto(collection, first, PhotoSize.Full))
            assertContentEquals(webp, api.downloadPhoto(collection, first, PhotoSize.Thumbnail))
            assertContentEquals(webp, api.downloadFile(collection, first))
        }
    }

    @Test
    fun aMissingDownloadIsNullAndOtherAnswersThrow() = runTest {
        with({ respond("", HttpStatusCode.NotFound) }) { api ->
            assertNull(api.downloadPhoto(collection, first, PhotoSize.Full))
            assertNull(api.downloadFile(collection, first))
        }
        for (status in listOf(204, 401, 403, 410, 500)) {
            with({ respond("", HttpStatusCode.fromValue(status)) }) { api ->
                assertStatus(status) { api.downloadPhoto(collection, first, PhotoSize.Full) }
                assertStatus(status) { api.downloadFile(collection, first) }
            }
        }
    }

    @Test
    fun usageIsReadFromTheCollection() = runTest {
        with({ request ->
            request.check(HttpMethod.Get, "photos/usage")
            respond("""{"usedBytes":5000000000,"limitBytes":6000000000}""")
        }) { api ->
            assertEquals(PhotoUsage(5_000_000_000, 6_000_000_000), api.photoUsage(collection))
        }
    }

    @Test
    fun errorsFromTheListsAndUsageThrow() = runTest {
        with({ respond("", HttpStatusCode.Forbidden) }) { api ->
            assertStatus(403) { api.storedPhotos(collection, listOf(first)) }
            assertStatus(403) { api.storedFiles(collection, listOf(first)) }
            assertStatus(403) { api.photoUsage(collection) }
        }
    }

    @Test
    fun tooManyWaitsForRetryAfterAndSendsAgain() = runTest {
        var calls = 0
        with(
            {
                if (++calls == 1) {
                    respond("", HttpStatusCode.TooManyRequests, headersOf(HttpHeaders.RetryAfter, "7"))
                } else {
                    respond("")
                }
            },
            jitter = 3,
        ) { api ->
            assertEquals(UploadOutcome.Uploaded, api.uploadFile(collection, first, pdf))
        }
        assertEquals(2, calls)
        assertEquals(listOf(7_003L), pauses)
    }

    @Test
    fun aLongRetryAfterIsCapped() = runTest {
        var calls = 0
        with({
            if (++calls == 1) {
                respond("", HttpStatusCode.TooManyRequests, headersOf(HttpHeaders.RetryAfter, "9223372036854775807"))
            } else {
                respond("")
            }
        }) { api ->
            api.uploadFile(collection, first, pdf)
        }
        assertEquals(listOf(60_000L), pauses)
    }

    @Test
    fun withoutAUsableRetryAfterTheWaitDoublesUpToTheCapAndThenGivesUp() = runTest {
        for (header in listOf(null, "0", "-1", "soon")) {
            pauses.clear()
            var calls = 0
            with(
                {
                    calls++
                    val headers = header?.let { headersOf(HttpHeaders.RetryAfter, it) } ?: headersOf()
                    respond("", HttpStatusCode.TooManyRequests, headers)
                },
                jitter = 999,
            ) { api ->
                assertStatus(429) { api.uploadPhoto(collection, first, PhotoSize.Full, jpeg) }
            }
            assertEquals(7, calls)
            assertEquals(listOf(10_999L, 20_999L, 40_999L, 60_999L, 60_999L, 60_999L), pauses, "$header")
        }
    }

    @Test
    fun everyPhotoAndFileCallTriesAgainAfterTooMany() = runTest {
        var calls = 0
        with({ request ->
            if (++calls % 2 == 1) {
                respond("", HttpStatusCode.TooManyRequests)
            } else {
                val path = request.url.encodedPath
                respond(
                    when {
                        path.endsWith("photos/stored") -> """{"photos":[]}"""
                        path.endsWith("files/stored") -> """{"files":[]}"""
                        else -> """{"usedBytes":1,"limitBytes":2}"""
                    },
                )
            }
        }) { api ->
            api.storedPhotos(collection, listOf(first))
            api.storedFiles(collection, listOf(first))
            api.photoUsage(collection)
            api.downloadPhoto(collection, first, PhotoSize.Full)
            api.downloadFile(collection, first)
            api.uploadPhoto(collection, first, PhotoSize.Full, jpeg)
            api.uploadFile(collection, first, pdf)
        }
        assertEquals(14, calls)
        assertEquals(List(7) { 10_000L }, pauses)
    }

    @Test
    fun noTokenIsUnauthorizedWithoutSendingARequest() = runTest {
        HttpClient(MockEngine { error("Unexpected request") }).use { client ->
            val api = HttpSyncServer(client, base) { null }
            assertStatus(401) { api.downloadFile(collection, first) }
            assertStatus(401) { api.uploadFile(collection, first, pdf) }
        }
    }

    @Test
    fun aConnectionLostInTheMiddleOfAnAnswerCountsAsUnreachable() = runTest {
        suspend fun check(call: suspend (HttpSyncServer) -> Unit) = with({
            val body = ByteChannel(autoFlush = true)
            body.writeByte('{'.code.toByte())
            body.close(IOException("Connection reset"))
            respond(body)
        }) { api ->
            assertFailsWith<IOException> { call(api) }
            assertTrue(api.unreachable)
        }
        check { it.getMe() }
        check { it.pull(collection, 0) }
        check { it.storedPhotos(collection, listOf(first)) }
        check { it.downloadPhoto(collection, first, PhotoSize.Full) }
        check { it.downloadFile(collection, first) }
    }
}
