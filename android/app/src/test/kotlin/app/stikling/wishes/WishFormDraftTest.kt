package app.stikling.wishes

import app.stikling.core.wishes.WishForm
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WishFormDraftTest {
    private fun draft(form: WishForm, isNew: Boolean = false, danish: Boolean = false) = WishFormDraft.fromForm("id", isNew, form, danish)

    @Test
    fun aStoredPriceHasACommaInDanishAndIsNotAChange() {
        val price = Json.parseToJsonElement("12.5")
        val danish = draft(WishForm(genus = "Hoya", mostToPay = price), danish = true)
        assertEquals("12,5", danish.priceText)
        assertEquals("12.5", draft(WishForm(mostToPay = price)).priceText)
        assertFalse(danish.changed)
        assertEquals(price, danish.toForm().mostToPay)
        assertTrue(danish.copy(priceText = "13,5").changed)
    }

    @Test
    fun aStoredPriceTheFormCannotReadStopsNothing() {
        val odd = draft(WishForm(genus = "Hoya", mostToPay = JsonPrimitive("1e2")))
        assertFalse(odd.priceWrong)
        assertTrue(odd.copy(priceText = "1e3").priceWrong)
    }

    @Test
    fun aNewWishThatWasSavedAsTheAppEndedGoesOnFromWhatIsStored() {
        val sent = draft(WishForm(), isNew = true).copy(genus = "Hoya", notes = "White leaves")
        val stored = draft(WishForm(genus = "Hoya", notes = "White leaves", foundAt = "Added elsewhere"))

        val next = sent.copy(notes = null, name = "The big one").continued(stored, sent)

        assertFalse(next.isNew)
        assertEquals(WishForm(genus = "Hoya", name = "The big one", foundAt = "Added elsewhere"), next.toForm())
        assertEquals(stored.toForm(), next.opened!!.toForm())
        assertFalse(sent.continued(stored, sent).changed)
    }

    @Test
    fun whatWasSavedAndThenChangedElsewhereIsKnownWhenTheFormGoesOn() {
        val row = Json.parseToJsonElement(
            """{"id":"id","genus":"Hoya","species":"kerrii","notes":"Theirs","createdAt":"2026-01-01T00:00:00Z","updatedAt":"2026-02-01T00:00:00Z"}""").jsonObject
        val stored = WishFormDraft.fromForm("id", false, WishForm(genus = "Hoya", species = "kerrii", notes = "Theirs"), danish = false, row = row)
        val sent = draft(WishForm(), isNew = true).copy(genus = "Hoya", species = "carnosa", notes = "Mine")

        val next = sent.copy(genus = "Monstera").continued(stored, sent)

        // The name is never half of each, and the notes weren't touched after the save
        assertEquals(WishForm(genus = "Monstera", species = "carnosa", notes = "Theirs"), next.toForm())
        assertEquals(WishForm(genus = "Hoya", species = "carnosa", notes = "Theirs"), next.startedAs())
    }

    @Test
    fun aPriceReadsThousandsInTheFormsOwnLanguage() {
        val danish = draft(WishForm(genus = "Hoya"), danish = true).copy(priceText = "1.500")
        assertEquals(1500.0, (danish.toForm().mostToPay as? JsonPrimitive)?.doubleOrNull)
        val english = draft(WishForm(genus = "Hoya")).copy(priceText = "1,500")
        assertEquals(1500.0, (english.toForm().mostToPay as? JsonPrimitive)?.doubleOrNull)
        assertEquals(1.5, (danish.copy(priceText = "1.5").toForm().mostToPay as? JsonPrimitive)?.doubleOrNull)
    }

    @Test
    fun itIsTheSameAfterItWasSavedWithTheScreen() {
        val typed = draft(WishForm(genus = "Hoya")).copy(name = "Mine", removedPhotoIds = listOf("photo"))
        assertEquals(typed, Json.decodeFromString<WishFormDraft>(Json.encodeToString(typed)))
    }
}
