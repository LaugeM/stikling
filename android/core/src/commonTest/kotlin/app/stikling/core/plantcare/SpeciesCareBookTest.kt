package app.stikling.core.plantcare

import app.stikling.core.plantform.PlantFormDraft
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

class SpeciesCareBookTest {
    private val book = SpeciesCareBook.read("""{
        "sources":[{"host":"facts.example","name":"Garden tests"}],
        "plants":[{"name":"Ficta","cats":"Toxic","dogs":"NonToxic","people":"Toxic"},
          {"name":"Ficta × alba","light":"Low","water":"DryOut","humidity":"High","season":"Summer","rest":"Cooler"},
          {"name":"Ficta-alba","light":"DirectSun"}],
        "formerly":{"Olda":"Ficta","Former pallida":"Ficta alba","Other lost":"Ficta missing"}
    }""")
    private val care get() = book.find("Ficta", "alba")!!
    private val blank = JsonObject(emptyMap())
    private val draft get() = PlantFormDraft("synthetic", true, blank, blank).write("genus", "Ficta").write("species", "alba")

    @Test fun exactSpeciesIsNeverCombinedWithTheGenusEvenWhenAnAnimalIsMissing() {
        assertEquals("Low", book.find("  FICTA", "× ALBA ")?.light)
        assertEquals(PetsAnswer.Unknown, petsAnswer(care))
        assertEquals(PetsAnswer.CatsOnly, petsAnswer(book.find("Ficta", "unlisted")))
        assertNull(book.find("", "alba"))
        assertNull(book.find("NotInBook", null))
        assertTrue(SpeciesCareBook.Empty.isEmpty)
    }

    @Test fun oldNamesAndUncertainNamesFollowTheWebLookup() {
        assertEquals(care, book.find("Former", "pallida"))
        assertEquals("Ficta", book.find("Olda", "missing")?.name)
        assertEquals("Ficta", book.find("Other", "lost")?.name)
        for (qualifier in listOf("Sp", "Unknown")) assertEquals("Ficta", book.find("Ficta", "alba", qualifier)?.name)
        assertEquals(care, book.find("Ficta", "alba", "Cf"))
        assertEquals("Garden tests", book.sourceName("facts.example"))
        assertEquals("unlisted.example", book.sourceName("unlisted.example"))
    }

    @Test fun petAnswersCoverBothAnimalsWithoutGuessing() {
        val options = listOf("Toxic", "NonToxic", null)
        val answers = options.flatMap { c -> options.map { d -> petsAnswer(SpeciesCare("Example", cats = c, dogs = d)) } }
        assertEquals(listOf(PetsAnswer.Both, PetsAnswer.CatsOnly, PetsAnswer.Cats, PetsAnswer.DogsOnly,
            PetsAnswer.Neither, PetsAnswer.NotCats, PetsAnswer.Dogs, PetsAnswer.NotDogs, PetsAnswer.Unknown), answers)
        assertEquals(PetsAnswer.Unknown, petsAnswer(null))
        assertEquals(PetsAnswer.Unknown, petsAnswer(SpeciesCare("Example", cats = "Future", dogs = "Toxic")))
    }

    @Test fun useOnlyFillsMissingChoicesAndChangesNothingUntilSave() {
        val typed = draft.pick("light", "Medium").pick("likesWater", "EvenlyMoist").write("notes", "Keep this")
        val offer = care.fills(typed)
        assertEquals(listOf("likesLight", "likesHumidity", "growingSeason", "restHow"), offer.keys.toList())
        val result = book.use(typed, care, offer)
        assertNull(typed.choice("likesLight"))
        assertEquals("Medium", result.choice("light"))
        assertEquals("Low", result.choice("likesLight"))
        assertEquals("EvenlyMoist", result.choice("likesWater"))
        assertEquals("Keep this", result.text("notes"))
        assertEquals("Summer", result.choice("growingSeason"))
        assertEquals("Cooler", result.choice("restHow"))
        assertTrue(care.fills(result).isEmpty())
        assertSame(result, book.use(result, care, offer))
        assertEquals(result, Json.decodeFromString<PlantFormDraft>(Json.encodeToString(PlantFormDraft.serializer(), result)))
    }

    @Test fun restIsOfferedOnlyForTheRightSeasonWithoutChangingAnExistingRest() {
        for (season in listOf("Winter", "NoRest", "Future"))
            assertFalse("restHow" in care.fills(draft.pick("growingSeason", season)))
        val seasonInPlace = care.fills(draft.pick("growingSeason", "Summer"))
        assertFalse("growingSeason" in seasonInPlace)
        assertTrue("restHow" in seasonInPlace)
        assertFalse("restHow" in care.copy(season = null).fills(draft))
        assertFalse("restHow" in care.fills(draft.pick("restHow", "Drier")))
    }

    @Test fun aTapRechecksTheNameAndTheFieldsAgainstTheCurrentDraft() {
        val offered = care.fills(draft)
        val renamed = draft.write("species", "other")
        assertSame(renamed, book.use(renamed, care, offered))
        val now = draft.pick("likesLight", "DirectSun").pick("growingSeason", "Winter")
        val applied = book.use(now, care, offered)
        assertEquals("DirectSun", applied.choice("likesLight"))
        assertNull(applied.choice("restHow"))
        val onlyWaterWasShown = mapOf("likesWater" to "DryOut")
        assertNull(book.use(draft, care, onlyWaterWasShown).choice("likesHumidity"))
    }

    @Test fun unknownStoredChoicesAndUnrelatedFieldsSurvive() {
        val row = JsonObject(draft.values + mapOf("likesLight" to JsonPrimitive(91), "future" to JsonPrimitive("opaque")))
        val old = draft.copy(values = row)
        val applied = book.use(old, care, care.fills(old))
        assertEquals(JsonPrimitive(91), applied.values["likesLight"])
        assertEquals(JsonPrimitive("opaque"), applied.values["future"])
        assertFalse("likesWater" in care.copy(water = "Future").fills(draft))
    }
}
