package app.stikling.core.calendar

import app.stikling.core.sync.HttpSyncServer
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.*
import io.ktor.http.*
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.LocalDate
import kotlin.test.*

class CalendarApiTest {
    @Test fun existingRoutesVersionAuthenticationAndExactDaysEnvelope() = runTest {
        val id = "550e8400-e29b-41d4-a716-446655440000"
        val synthetic = "x".repeat(43)
        var puts = 0
        val calls = mutableListOf<String>()
        val client = HttpClient(MockEngine { req ->
            assertEquals("Bearer fake", req.headers[HttpHeaders.Authorization])
            assertEquals("7", req.headers["X-Stikling-Android"])
            val call = "${req.method.value} ${req.url.encodedPath}"
            calls += call
            when (call) {
                "GET /me/calendar" -> respond("""{"on":true}""")
                "POST /me/calendar" -> respond("""{"token":"$synthetic"}""")
                "DELETE /me/calendar" -> respond("", HttpStatusCode.NoContent)
                "PUT /collections/$id/calendar" -> {
                    assertEquals("""{"days":[{"day":"2026-04-20","title":"Stikling: Fern","description":"Example"}]}""",
                        req.body.toByteArray().decodeToString())
                    respond("", if (++puts == 1) HttpStatusCode.NoContent else HttpStatusCode.NotFound)
                }
                else -> error("Unexpected calendar route")
            }
        })
        try {
            val api = HttpSyncServer(client, "https://example.test", versionCode = 7) { "fake" }.calendar
            assertTrue(api.isOn())
            val link = api.newLink()
            assertEquals("https://example.test/calendar/$synthetic.ics", link.https)
            assertFalse(link.toString().contains(synthetic))
            val body = CalendarApi.body(listOf(CalendarDay(LocalDate(2026, 4, 20), "Stikling: Fern", "Example")))
            assertTrue(api.putDays(id, body))
            api.turnOff()
            assertFalse(api.putDays(id, body))
            assertTrue(calls.none { synthetic in it })
        } finally { client.close() }
    }

    @Test fun a401EndsItsAttemptBeforeRefreshAndTheNextPostHasItsOwnBoundary() = runTest {
        val events = mutableListOf<String>()
        val marker = "y".repeat(43)
        var calls = 0
        val client = HttpClient(MockEngine { req ->
            assertEquals(HttpMethod.Post, req.method)
            events += "POST"
            if (++calls == 1) respond("", HttpStatusCode.Unauthorized)
            else respond("""{"token":"$marker"}""")
        })
        try {
            val api = HttpSyncServer(client, "https://example.test", unauthorized = { _, retried ->
                assertFalse(retried)
                events += "refresh"
                "fresh"
            }) { events += "access"; "first" }.calendar
            val change = CalendarMutation({ events += "before" }, { events += "refused" })
            assertTrue(api.newLink(change).https.endsWith(".ics"))
            assertEquals(listOf("access", "before", "POST", "refused", "refresh", "before", "POST"), events)
        } finally { client.close() }
    }

    @Test fun unexpectedTokenIsNotTurnedIntoAnOutsideAddressOrEchoedInAnError() {
        val bad = "not-a-token/extra?private"
        val error = assertFailsWith<IllegalArgumentException> { CalendarAddress.fromToken("https://example.test", bad) }
        assertFalse(error.toString().contains(bad))
    }
}
