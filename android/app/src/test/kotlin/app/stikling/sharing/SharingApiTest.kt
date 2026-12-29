package app.stikling.sharing

import app.stikling.ActiveRecords
import app.stikling.core.tags.PageTagRename
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.engine.mock.toByteArray
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import kotlin.time.Instant
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class SharingApiTest {
    @get:Rule val folder = TemporaryFolder()
    private val id = "551c99fd-c13e-49af-9409-5885fdcceab2"
    private val url = "https://share.stikling.app/example"
    private val share = """{"id":"$id","url":"$url","subjectId":"$id","subjectType":"Propagation","name":null,
        "line":null,"showNotes":false,"leftOutPhotoIds":["$id"],"createdAt":"2026-01-01"}"""
    private val page = PublicPage(id, url, null, null, null, null, "Shelves", "Newest", true, false,
        false, false, false, "da", "2026-01-01", false, null, null)

    private fun api(engine: MockEngine, current: () -> Boolean = { true }) =
        SharingApi(HttpClient(engine), id, current, { "access" })

    @Test fun onlyTheWholePageGetCanMeanOffOn404() = runBlocking {
        val client = api(MockEngine { request ->
            if (request.url.encodedPath.endsWith("/public-page")) respond("", HttpStatusCode.NotFound)
            else respond("[]")
        })
        assertTrue(client.pages().isEmpty())
        for (code in listOf(401, 403, 404, 429, 500)) {
            val failure = api(MockEngine { respond("", HttpStatusCode.fromValue(code)) })
            assertTrue(runCatching { failure.pages() }.exceptionOrNull() is SharingFailure)
            assertTrue(runCatching { failure.link(id, false) }.exceptionOrNull() is SharingFailure)
        }
    }

    @Test fun wrongSubjectOrIncompleteReplyNeverBecomesALink() = runBlocking {
        val client = api(MockEngine { respond("[$share]") })
        assertNull(client.link(id, false))
        assertEquals(listOf(id), client.link(id, true)?.leftOutPhotoIds)
        val incomplete = api(MockEngine { respond("[{}]") })
        assertTrue(runCatching { incomplete.link(id, false) }.isFailure)
        val failed = api(MockEngine { respond("", HttpStatusCode.NotFound) })
        assertTrue(runCatching { failed.removeLink(client.link(id, true)!!) }.isFailure)
    }

    @Test fun creationSendsOnlyTheChoiceAndSubject() = runBlocking {
        val client = api(MockEngine { request ->
            assertEquals(HttpMethod.Post, request.method)
            assertEquals("/collections/$id/shares", request.url.encodedPath)
            assertEquals("Bearer access", request.headers["Authorization"])
            assertNotNull(request.headers["X-Stikling-Android"])
            val sent = Json.parseToJsonElement(request.body.toByteArray().decodeToString()).jsonObject
            assertEquals(setOf("subjectType", "subjectId", "timeZone", "showNotes"), sent.keys)
            assertEquals(JsonPrimitive("Propagation"), sent["subjectType"])
            assertEquals(JsonPrimitive(false), sent["showNotes"])
            respond(share, HttpStatusCode.Created)
        })
        assertFalse(client.createLink(id, true, false).showNotes)
    }

    @Test fun aChangedPageNeedsANewDecision() = runBlocking {
        val client = api(MockEngine { request ->
            assertEquals(HttpMethod.Get, request.method)
            respond(if (request.url.encodedPath.endsWith("filtered")) "[]" else Json.encodeToString(page.copy(searchable = true)))
        })
        assertTrue(runCatching { client.save(page, page.copy(title = "New")) }.isFailure)
        assertTrue(runCatching { client.remove(page) }.isFailure)
    }

    @Test fun unknownDeleteAndLateReplyAreFailures() = runBlocking {
        var current = true
        val client = api(MockEngine { request ->
            when {
                request.method == HttpMethod.Delete -> respond("", HttpStatusCode.Accepted)
                request.url.encodedPath.endsWith("filtered") -> respond("[]")
                else -> respond(Json.encodeToString(page))
            }
        })
        assertTrue(runCatching { client.remove(page) }.exceptionOrNull() is SharingFailure)
        val late = api(MockEngine { current = false; respond("[]") }) { current }
        assertTrue(runCatching { late.link(id, false) }.isFailure)
    }

    @Test fun renamesSurviveRestartAndStayOrderedAndScoped() = runBlocking {
        val home = ActiveRecords(personId = "sam", collectionId = "home").space
        val work = ActiveRecords(personId = "sam", collectionId = "work").space
        val queue = PageRenames(folder.root)
        val time = Instant.parse("2026-01-01T10:00:00Z")
        queue.add(home, PageTagRename("a", "b"), time)
        queue.add(home, PageTagRename("b", "c"), time)
        queue.add(work, PageTagRename("a", "d"), time)
        var calls = 0
        assertTrue(runCatching { queue.send(home) { calls++; throw SharingFailure(503) } }.isFailure)
        assertEquals(1, calls)
        val posted = mutableListOf<String>()
        PageRenames(folder.root).send(home) {
            assertEquals(JsonPrimitive(time.toString()), it["at"])
            posted += it.getValue("to").jsonPrimitive.content
        }
        assertEquals(listOf("b", "c"), posted)
        queue.forget(work)
        queue.send(home) { fail() }
        queue.send(work) { fail() }
    }
}
