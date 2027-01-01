package app.stikling.wishes

import app.stikling.core.edits.AskFirst
import app.stikling.core.edits.EditAnswers
import app.stikling.core.edits.EditChoice
import app.stikling.core.edits.EditQuestion
import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.RecordOwner
import app.stikling.core.storage.RecordSpace
import app.stikling.core.wishes.WishForm
import app.stikling.core.wishes.WishScreenActions
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.assertThrows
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
    fun aWishPriceNeverGuessesThousandsInEitherLanguage() {
        for (da in listOf(false, true)) {
            val base = draft(WishForm(genus = "Hoya"), danish = da)
            for (typed in listOf("1,500", "1.500", "12.000.000")) {
                val edit = base.copy(priceText = typed)
                assertTrue(edit.groupedPrice)
                assertTrue(edit.priceWrong)
                assertNull(edit.toForm().mostToPay)
            }
            assertEquals(1.5, (base.copy(priceText = "1.5").toForm().mostToPay as? JsonPrimitive)?.doubleOrNull)
            assertEquals(1.5, (base.copy(priceText = "1,5").toForm().mostToPay as? JsonPrimitive)?.doubleOrNull)
        }
    }

    private val wishId = "abcdef00-1234-4567-89ab-000000000201"
    private val space = RecordSpace(RecordOwner.Collection, "synthetic")

    private fun resumedWish(danish: Boolean, price: String): Pair<WishFormDraft, RawRecord> {
        val sent = WishFormDraft.fromForm(wishId, true, WishForm(genus = "Hoya"), danish)
            .copy(priceText = if (danish) (price + "00").replace('.', ',') else price + "00")
        assertFalse(sent.priceWrong)
        val now = RawRecord.read(space, "wishes", """{"id":"$wishId","genus":"Hoya","mostToPay":$price,
            "foundAt":"A shop","createdAt":"2026-01-01T00:00:00Z","updatedAt":"2026-01-02T00:00:00Z"}""")
        val stored = WishFormDraft.fromForm(wishId, false, WishScreenActions.opened(now.data), danish, now.data)
        val restored = Json.decodeFromString<WishFormDraft>(Json.encodeToString(sent))
        val continued = restored.continued(stored, restored)
        val cleared = RawRecord.read(space, "wishes", """{"id":"$wishId","genus":"Hoya","mostToPay":null,
            "foundAt":"A shop","createdAt":"2026-01-01T00:00:00Z","updatedAt":"2026-01-03T00:00:00Z"}""")
        return Json.decodeFromString<WishFormDraft>(Json.encodeToString(continued)) to cleared
    }

    private fun onlyTheNotesChangeAfterAnInterruptedSave(danish: Boolean, price: String) {
        val (continued, cleared) = resumedWish(danish, price)
        val edit = continued.copy(notes = "My note")
        assertFalse(edit.priceWrong)
        val merged = WishScreenActions.merged(cleared, edit.startedAs(), edit.typedAs())
        assertNull("A newer clearing must not be overwritten by an unrelated note", merged.mostToPay)
        assertEquals("My note", merged.notes)
        assertEquals("A shop", merged.foundAt)
        assertEquals(Json.parseToJsonElement(price), edit.startedAs()!!.mostToPay)
    }

    @Test
    fun aResumedDanishWishKeepsTheNewerClearingOfAThreeDecimalPrice() =
        onlyTheNotesChangeAfterAnInterruptedSave(danish = true, price = "1.235")

    @Test
    fun aResumedEnglishWishKeepsTheNewerClearingOfAThreeDecimalPrice() =
        onlyTheNotesChangeAfterAnInterruptedSave(danish = false, price = "1.235")

    @Test
    fun anOrdinaryPriceStillKeepsTheNewerClearingInBothLanguages() {
        for (danish in listOf(false, true)) onlyTheNotesChangeAfterAnInterruptedSave(danish, "1.25")
    }

    @Test
    fun changingTheThreeDecimalPriceAfterAResumedSaveAsksBeforeOverwritingAClearing() {
        for (danish in listOf(false, true)) {
            val (continued, cleared) = resumedWish(danish, "1.235")
            val edit = continued.copy(priceText = if (danish) "1,2360" else "1.2360")
            assertFalse(edit.priceWrong)
            val asked = assertThrows(AskFirst::class.java) {
                WishScreenActions.merged(cleared, edit.startedAs(), edit.typedAs())
            }
            val conflict = (asked.question as EditQuestion.Newer).conflicts.single()
            assertEquals("mostToPay", conflict.unit.name)
            val mine = EditAnswers().pick(conflict, EditChoice.Mine)
            val newer = EditAnswers().pick(conflict, EditChoice.Newer)
            assertEquals(Json.parseToJsonElement("1.236"),
                WishScreenActions.merged(cleared, edit.startedAs(), edit.typedAs(), mine).mostToPay)
            assertNull(WishScreenActions.merged(cleared, edit.startedAs(), edit.typedAs(), newer).mostToPay)
        }
    }

    @Test
    fun itIsTheSameAfterItWasSavedWithTheScreen() {
        val typed = draft(WishForm(genus = "Hoya")).copy(name = "Mine", removedPhotoIds = listOf("photo"))
        assertEquals(typed, Json.decodeFromString<WishFormDraft>(Json.encodeToString(typed)))
    }
}
