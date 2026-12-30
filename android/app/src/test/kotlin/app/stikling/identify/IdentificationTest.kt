package app.stikling.identify

import app.stikling.account.Login
import app.stikling.core.plantform.PlantFormDraft
import app.stikling.photos.OriginalPhoto
import kotlin.time.Clock
import kotlin.time.Instant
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
        val file = java.io.File.createTempFile("photo", ".jpg")
        session.fresh.value = OriginalPhoto(file, null, Instant.fromEpochSeconds(1), taken = true)
        session.picked.value = Suggestion("Aloe", "vera", 0.9)
        session.answer.value = Answer(listOf(Suggestion("Aloe", "vera", 0.9)))
        session.keep.value = true
        session.discard()
        assertTrue(job.isCancelled)
        assertNull(session.fresh.value)
        assertNull(session.picked.value)
        assertFalse(file.exists())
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
        assertEquals(Problem.Failed, request(429, "{}").problem)
        assertEquals(Problem.Failed, request(429, "Too many requests").problem)
        assertEquals(Problem.Failed, request(403, "").problem)
        assertEquals(Problem.Unavailable, request(503, "").problem)
        assertEquals(Problem.Account, request(401, "").problem)
        assertEquals(Problem.Failed, request(200, "{}").problem)
        assertEquals(Answer(), request(200, """{"suggestions":[]}"""))
    }

    private fun renewing(accepted: String?): Triple<Answer, List<String?>, List<Pair<String, Boolean>>> = runBlocking {
        val sent = mutableListOf<String?>()
        val refused = mutableListOf<Pair<String, Boolean>>()
        val answer = HttpClient(MockEngine { request ->
            sent += request.headers[HttpHeaders.Authorization]
            if (request.headers[HttpHeaders.Authorization] == "Bearer $accepted") respond("""{"suggestions":[]}""")
            else respond("", HttpStatusCode.Unauthorized)
        }).use {
            identify(byteArrayOf(1), "en", it, { token, retried ->
                refused += token to retried
                if (retried) null else "new"
            }) { "old" }
        }
        Triple(answer, sent, refused)
    }

    @Test
    fun aRefusedTokenIsRenewedOnlyOnce() {
        assertEquals(Triple(Answer(), listOf("Bearer old", "Bearer new"), listOf("old" to false)), renewing("new"))
        assertEquals(Triple(Answer(problem = Problem.Account), listOf("Bearer old", "Bearer new"), listOf("old" to false, "new" to true)),
            renewing(null))
    }

    @Test
    fun aLimitHoldsForItsDayAndThePersonalOneOnlyForThatPerson() {
        var time = Instant.parse("2026-05-03T23:59:00Z")
        val limits = IdentificationLimits(object : Clock { override fun now() = time })
        val one = Login(null)
        val other = Login(null)
        limits.note(one, Answer(problem = Problem.Offline))
        assertNull(limits.reached(one))
        limits.note(one, Answer(problem = Problem.Person))
        assertEquals(Problem.Person, limits.reached(one))
        assertNull(limits.reached(other))
        limits.note(one, Answer(problem = Problem.Total))
        assertEquals(Problem.Total, limits.reached(other))
        time = Instant.parse("2026-05-04T00:00:00Z")
        assertNull(limits.reached(one))
    }

    @Test
    fun aPhotoThatIsntHereInFullIsFetchedFirst() = runBlocking {
        var here: ByteArray? = null
        var fetches = 0
        val full = byteArrayOf(1)
        assertNull(fullPhoto({ here }) { fetches++; false })
        assertSame(full, fullPhoto({ here }) { fetches++; here = full; true })
        assertSame(full, fullPhoto({ here }) { fetches++; true })
        assertEquals(2, fetches)
    }
}
