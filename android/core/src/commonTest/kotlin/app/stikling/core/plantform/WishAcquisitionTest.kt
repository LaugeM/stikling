package app.stikling.core.plantform

import app.stikling.core.storage.*
import app.stikling.core.sync.CollectionRole
import app.stikling.core.today.RecordWrite
import app.stikling.core.today.WriteContext
import app.stikling.core.wishes.WishWrites
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.*
import kotlin.test.*
import kotlin.time.Instant

class WishAcquisitionTest {
    private val space = RecordSpace(RecordOwner.Collection, "invented")
    private fun id(n: Int) = "af000000-0000-4000-8000-" + n.toString().padStart(12, '0')
    private val ctx = WriteContext(space, Instant.parse("2026-03-01T10:00:00Z"), TimeZone.UTC, null) { error("No new ids") }
    private fun row(kind: String, n: Int, more: String) = RawRecord.read(space, kind, """{"id":"${id(n)}",$more}""")
    private val wish = row("wishes", 1, """"name":"Paperleaf","FoundAt":"Invented stall","later":"unchanged"""")
    private fun picture(n: Int, type: String) =
        row("photos", n, """"subjectId":"${id(1)}","subjectType":"$type","takenAt":"2026-02-01T12:00:00Z","later":17""")
    private val empty = JsonObject(emptyMap())
    private val new = PlantFormDraft(id(9), true, empty, empty)
    private fun data(wishes: List<RawRecord> = listOf(wish), stored: List<RawRecord> = emptyList()) =
        PlantFormRecords(space, TimeZone.UTC, mapOf("wishes" to wishes, "plants" to stored,
            "photos" to listOf(picture(2, "Wish"), picture(3, "Plant"))), null)
    private val saved = PlantFormOutcome.Save(listOf(row("plants", 9, """"nickname":"Paperleaf"""")))

    @Test fun chosenWishStartsTheFormAndOnlyItsOwnPhotoMovesOnSave() {
        val records = data()
        val draft = records.startFromWish(new, id(1))
        assertEquals("Paperleaf", draft.text("nickname"))
        assertEquals("Invented stall", draft.seller)
        assertEquals(id(1), records.wishFor(draft.write("nickname", "My changed name")) { g, s -> g to s }?.key?.id)
        val made = assertIs<PlantFormOutcome.Save>(records.withGotWish(saved, draft, id(1), CollectionRole.Editor, ctx))
        assertEquals(listOf("plants", "wishes", "photos"), made.records.map { it.key.kind })
        assertEquals(JsonPrimitive("unchanged"), made.records[1].data["later"])
        assertEquals(JsonPrimitive(id(9)), made.records[1].data["plantId"])
        assertEquals(id(2), made.records[2].key.id)
        assertEquals(JsonPrimitive(true), made.records[2].data["isReference"])
        assertEquals(JsonPrimitive(17), made.records[2].data["later"])
        // Cancel or an unchecked box does not fulfill the wish or move a photo; a repeated save cannot take it twice.
        assertEquals(saved, records.withGotWish(saved, draft.copy(markWishGot = false), id(1), CollectionRole.Editor, ctx))
        assertEquals(saved, data(stored = saved.records).withGotWish(saved, draft, id(1), CollectionRole.Editor, ctx))
    }

    @Test fun anotherOpenWishDoesNotReplaceTheExplicitWishThatWentOrWasGotElsewhere() {
        val draft = data().startFromWish(new, id(1))
        val namesake = row("wishes", 4, """"name":"Paperleaf"""")
        for (latest in listOf(listOf(namesake), listOf(namesake, row("wishes", 1, """"name":"Paperleaf","gotOn":"2026-02-14"""")))) {
            val records = data(latest)
            assertNull(records.wishFor(draft) { g, s -> g to s })
            for (offered in listOf(id(1), null, id(4))) {
                val refused = assertIs<PlantFormOutcome.Refused>(records.withGotWish(saved, draft, offered, CollectionRole.Editor, ctx))
                assertEquals(listOf(PlantFormError(PlantFormProblem.WishNoLongerOpen)), refused.errors)
            }
            assertEquals(saved, records.withGotWish(saved, draft.copy(markWishGot = false), null, CollectionRole.Editor, ctx))
            assertEquals(id(4), records.wishFor(draft.copy(wishId = null)) { g, s -> g to s }?.key?.id)
        }
    }

    @Test fun deletingAWishDoesNotDeleteAPictureOfADifferentKindSharingItsSubjectId() {
        val own = picture(2, "Wish")
        val unrelated = picture(3, "Pot")
        val result = WishWrites.delete(wish, listOf(own, unrelated), ctx, CollectionRole.Editor)
        assertEquals(listOf(id(2)), result.photoIds)
        assertFalse(result.writes.filterIsInstance<RecordWrite.Edit>().any { it.key == unrelated.key })
    }
}
