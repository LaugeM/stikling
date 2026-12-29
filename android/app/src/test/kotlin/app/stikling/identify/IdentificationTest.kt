package app.stikling.identify

import app.stikling.core.plantform.PlantFormDraft
import kotlinx.serialization.json.JsonObject
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.*
import io.ktor.http.*
import java.io.IOException
import kotlinx.coroutines.Job
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class IdentificationTest {
    @Test
    fun leavingTheSheetCancelsTheRequestAndDropsThePhoto() {
        val session = IdentificationSession()
        val job = Job()
        session.request = job
        session.fresh.value = byteArrayOf(1)
        session.answer.value = Answer(listOf(Suggestion("Aloe", "vera", 0.9)))
        session.keep.value = true
        session.discard()
        assertTrue(job.isCancelled)
        assertNull(session.fresh.value)
        assertNull(session.answer.value)
        assertFalse(session.keep.value)
    }

    @Test
    fun pickingRevealsTheSpeciesAndKeepsOtherTypedValues() {
        val empty = JsonObject(emptyMap())
        val typed = PlantFormDraft("draft", true, empty, empty).write("nickname", "Gift").write("nameNote", "Market")
            .write("genus", "Ficus").write("cultivar", "Red").pick("nameQualifier", "Sp")
        val pick = Suggestion("Aloe", "vera", 0.9)
        val changed = pick.fill(typed)
        assertEquals("Aloe", changed.text("genus"))
        assertEquals("vera", changed.text("species"))
        assertEquals("", changed.text("cultivar"))
        assertEquals("Cf", changed.choice("nameQualifier"))
        assertEquals("Gift", changed.text("nickname"))
        assertEquals("Market", changed.text("nameNote"))
        val same = pick.fill(changed.write("cultivar", "Gold").pick("nameQualifier", "Aff"))
        assertEquals("Gold", same.text("cultivar"))
        assertEquals("Aff", same.choice("nameQualifier"))
    }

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
