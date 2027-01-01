package app.stikling.speciesfacts

import app.stikling.core.names.PlantDictionary
import app.stikling.core.speciesfacts.FactName
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.*
import io.ktor.http.*
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class SpeciesFactsRequestTest {
    private fun name(species: String?) = requireNotNull(FactName.of(PlantDictionary.Empty, "Synthetica", species))

    @Test fun sendsOnlyTheScientificNameAndLanguageToThePublicGet() = runBlocking {
        HttpClient(MockEngine { req ->
            assertEquals(HttpMethod.Get, req.method)
            assertEquals("api.stikling.app", req.url.host)
            assertEquals("/plant-facts", req.url.encodedPath)
            assertEquals(setOf("genus", "species", "language"), req.url.parameters.names())
            assertEquals("Synthetica", req.url.parameters["genus"])
            assertEquals("× æ-rubra", req.url.parameters["species"])
            assertEquals("da", req.url.parameters["language"])
            assertNull(req.headers[HttpHeaders.Authorization])
            respond("""{"summary":{"text":"A synthetic plant.","language":"en","title":"Test","pageUrl":"https://en.wikipedia.org/wiki/Synthetic"}}""")
        }).use {
            val result = fetchSpeciesFacts(name("× æ-rubra"), "da", it) as FactsAnswer.Found
            assertEquals("en", result.body.summary?.language)
        }
    }

    @Test fun aGenusHasNoSpeciesParameterAndEmptyIsAValidResponse() = runBlocking {
        HttpClient(MockEngine { req ->
            assertEquals(setOf("genus", "language"), req.url.parameters.names())
            assertEquals("en", req.url.parameters["language"])
            respond("""{"summary":null,"facts":null}""")
        }).use {
            val result = fetchSpeciesFacts(name(null), "en", it) as FactsAnswer.Found
            assertNull(result.body.summary)
            assertNull(result.body.facts)
        }
    }

    @Test fun offlineTransportIsDifferentFromRefusalAndInvalidJson() = runBlocking {
        for (status in listOf(0, 400, 429, 502, 200)) {
            HttpClient(MockEngine {
                if (status == 0) throw IOException("offline fixture")
                respond("not JSON", HttpStatusCode.fromValue(status))
            }).use { http ->
                assertEquals(if (status == 0) FactsAnswer.Offline else FactsAnswer.Failed, fetchSpeciesFacts(name(null), "en", http))
            }
        }
    }

    @Test fun closingTheSheetDoesNotTurnCancellationIntoAnOfflineMessage() = runBlocking {
        HttpClient(MockEngine { throw CancellationException("closed") }).use { http ->
            try {
                fetchSpeciesFacts(name(null), "en", http)
                fail("expected cancellation")
            } catch (_: CancellationException) { }
        }
    }

    @Test fun creditsNeverOpenAnIntentOrAnImpersonatedWikipediaAndPlainSourcesStillRead() {
        assertEquals("https://da.wikipedia.org/wiki/Trial", creditAddress("https://da.wikipedia.org/wiki/Trial", true))
        assertEquals("http://example.test/data", creditAddress("http://example.test/data", false))
        for (bad in listOf(null, "", "/data", "intent://open", "file:///data", "https://name@example.test/"))
            assertNull(creditAddress(bad, false))
        assertNull(creditAddress("https://en.wikipedia.org.example.test/Trial", true))
        assertNull(creditAddress("http://da.wikipedia.org/Trial", true))
    }
}
