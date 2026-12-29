package app.stikling.identify

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.*
import io.ktor.http.*
import java.io.IOException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class IdentificationTest {
    @Test
    fun sendsOnlyTheJpegAndLanguageToStiklingAndShowsAtMostFive() = runBlocking {
        val row = """{"genus":"Aloe","species":"vera","score":0.55,"commonNames":["Aloe"]}"""
        HttpClient(MockEngine { request ->
            assertEquals("https://api.stikling.app/identify", request.url.toString())
            assertEquals(HttpMethod.Post, request.method)
            assertEquals("Bearer fake", request.headers[HttpHeaders.Authorization])
            val body = request.body.toByteArray().decodeToString()
            for (part in listOf("name=lang", "da", "name=image", "image/jpeg", "photo.jpg", "pixels")) {
                assertTrue(body.replace("\"", "").contains(part))
            }
            respond("""{"suggestions":[${List(6) { row }.joinToString()}]}""")
        }).use { http ->
            val answer = identify("pixels".encodeToByteArray(), "da", http) { "fake" }
            assertEquals(5, answer.suggestions.size)
            val pick = answer.suggestions.first()
            assertEquals("Aloe", pick.commonNames.single())
            assertEquals("Gold", pick.cultivar(" Aloe", "VERA", "Gold"))
            assertEquals("", pick.cultivar("Aloe", "ferox", "Gold"))
        }
    }

    @Test
    fun signedOutOfflineAndLimitsAreDistinct() = runBlocking {
        suspend fun request(status: Int, body: String, token: String? = "fake") = HttpClient(MockEngine {
            assertNotNull(token)
            if (status == 0) throw IOException()
            respond(body, HttpStatusCode.fromValue(status))
        }).use { identify(byteArrayOf(1), "en", it) { token } }
        assertEquals(Problem.Account, request(200, "", null).problem)
        assertEquals(Problem.Offline, request(0, "").problem)
        assertEquals(Problem.Person, request(429, """{"reason":"person"}""").problem)
        assertEquals(Problem.Total, request(429, """{"reason":"total"}""").problem)
        assertEquals(Problem.Unavailable, request(503, "").problem)
        assertEquals(Problem.Account, request(401, "").problem)
        assertEquals(Problem.Failed, request(200, "{}").problem)
        assertEquals(Answer(), request(200, """{"suggestions":[]}"""))
    }
}
