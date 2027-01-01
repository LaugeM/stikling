package app.stikling.core.speciesfacts

import app.stikling.core.names.PlantDictionary
import kotlin.test.*

class SpeciesFactsTest {
    private val book = PlantDictionary.read("""{"genera":[{"name":"Olda","now":"Newa","synonyms":{"oldii":"Moved alba"}}]}""")

    @Test fun resolvesNamesWithoutGuessingAndUsesTheCurrentGenusAndSpecies() {
        assertEquals("Moved alba", FactName.of(book, " Olda ", " oldii ")?.title)
        assertEquals("Newa other", FactName.of(book, "Olda", "other")?.title)
        assertEquals("Newa", FactName.of(book, "Olda", "oldii", "Sp")?.title)
        assertEquals("Newa", FactName.of(book, "Olda", "oldii", "Unknown")?.title)
        assertEquals("Moved alba", FactName.of(book, "Olda", "oldii", "Cf")?.title)
        assertEquals("Newa", FactName.of(book, "Olda", "alba var. rubra")?.title)
        assertEquals("Synthetic", FactName.of(book, "Synthetic", " ")?.title)
    }

    @Test fun matchesTheServersAllowedNamesAndUtf16LengthBoundary() {
        for (invalid in listOf(null, " ", "Test3", "x/y", "q?", "a".repeat(61)))
            assertNull(FactName.of(book, invalid, "alba"))
        assertEquals("Møn × ø-rubra", FactName.of(book, "Møn", "× ø-rubra")?.title)
        assertEquals("a".repeat(60), FactName.of(book, "a".repeat(60), null)?.title)
        assertNull(FactName.of(book, "Olda", "s".repeat(61))?.species)
    }

    @Test fun readsOnlyDisplayFactsKeepsBothCreditTypesAndNeverTreatsMarkupAsHtml() {
        val body = SpeciesFacts.read("""{"summary":{"title":"Trial","language":"en","text":"Literal <i>words</i>","pageUrl":"https://en.wikipedia.org/wiki/Trial"},
            "facts":{"maxHeightCm":95,"bloomMonths":[0,8,2,8,13],"growthHabit":"Vine","edible":true,
            "sources":[{"name":"Registry","url":"https://example.test/credits"},{"name":"Book"},{"name":"Book"}]},
            "futureField":42}""")
        assertEquals("Literal <i>words</i>", body.summary?.text)
        assertEquals(listOf(2, 8), body.facts?.bloomMonths)
        assertEquals(95, body.facts?.maxHeightCm)
        assertEquals("Vine", body.facts?.growthHabit)
        assertEquals(listOf(FactSource("Registry", "https://example.test/credits"), FactSource("Book")), body.facts?.sources)
    }

    @Test fun aPartialAnswerStandsAloneAndEmptyOrUnsupportedFactsGiveNoCreditRow() {
        val wiki = """{"text":"Plain","language":"da","pageUrl":"https://da.wikipedia.org/wiki/Trial"}"""
        assertNull(SpeciesFacts.read("""{"summary":$wiki,"facts":null}""").facts)
        assertNotNull(SpeciesFacts.read("""{"summary":null,"facts":{"growthHabit":"Subshrub"}}""").facts)
        assertEquals(SpeciesFacts(), SpeciesFacts.read("""{"summary":null,"facts":null}"""))
        assertNull(SpeciesFacts.read("""{"facts":{"growthHabit":"Future","bloomMonths":[13],"maxHeightCm":-1,"sources":[{"name":"A"}]}}""").facts)
        assertFails { SpeciesFacts.read("not json") }
    }
}
