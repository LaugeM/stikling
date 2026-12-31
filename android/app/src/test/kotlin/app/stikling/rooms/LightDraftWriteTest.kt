package app.stikling.rooms

import app.stikling.ActiveRecords
import app.stikling.core.edits.AskFirst
import app.stikling.core.edits.EditAnswers
import app.stikling.core.edits.EditChoice
import app.stikling.core.edits.EditQuestion
import app.stikling.core.rooms.PlaceDetails
import app.stikling.core.rooms.Shade
import app.stikling.core.rooms.SunHours
import app.stikling.core.rooms.WindowDistance
import app.stikling.core.rooms.lightCheckFields
import app.stikling.core.storage.RawRecord
import app.stikling.storage.contract.MemoryRecordStore
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.ObjectInputStream
import java.io.ObjectOutputStream
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.*
import org.junit.Test

/** The same field actions and locked write both screens use, without a Compose or Android dependency. */
class LightDraftWriteTest {
    private data class Case(val field: String, val first: String, val newer: String, val last: String, val pick: LightEdit, val back: LightEdit)

    @Test fun fromThePlantForm() = allQuestions(liveRoom = false)
    @Test fun fromTheRoomPage() = allQuestions(liveRoom = true)

    private fun allQuestions(liveRoom: Boolean) = runBlocking {
        val cases = listOf(
            Case("sunHours", "None", "UnderTwo", "TwoToFour", LightEdit.sun(SunHours.OverFour), LightEdit.sun(SunHours.None)),
            Case("fromWindow", "AtWindow", "UnderOneMetre", "OneToTwoMetres", LightEdit.distance(WindowDistance.OverTwoMetres), LightEdit.distance(WindowDistance.AtWindow)),
            Case("inTheWay", "Nothing", "Some", "Lots", LightEdit.shade(Shade.Lots), LightEdit.shade(Shade.Nothing)),
        )
        for (c in cases) {
            val store = MemoryRecordStore()
            val active = ActiveRecords()
            var notifications = 0
            val session = PlaceSession(store, RoomsAccess(active, { true }, { notifications++ }))
            val id = "ac000000-0000-4000-8000-000000000001"
            val other = if (c.field == "sunHours") "fromWindow" else "sunHours"
            val unknown = listOf("sunHours", "fromWindow", "inTheWay").single { it != c.field && it != other }
            val unseen = if (other == "sunHours") "OverFour" else "AtWindow"
            fun row(value: String, extras: String = "") = RawRecord.read(active.space, "places",
                """{"id":"$id","name":"Kitchen","${c.field}":"$value"$extras}""")
            val opening = row(c.first)
            store.saveLocal(listOf(opening))
            val opened = lightCheckFields(opening.data)
            var draft = LightDraft().edit(c.pick, opened)
            val pull = row(c.newer, ""","notes":"Windy","$unknown":"FutureValue","other":{"n":3} """)
            store.saveLocal(listOf(pull))
            val latest = lightCheckFields(pull.data)
            val seen = if (liveRoom) latest else opened
            draft = draft.edit(LightEdit.clear(draft.over(PlaceDetails.of(seen).light)), seen, latest)
            val extras = ""","notes":"Windy","$unknown":"FutureValue","$other":"$unseen","other":{"n":3} """
            val current = row(c.newer, extras)
            store.saveLocal(listOf(current))
            suspend fun save(answers: EditAnswers) = session.change { draft.save(this, id, opened, answers) }
            suspend fun question(answers: EditAnswers = EditAnswers()): EditQuestion.Newer {
                try { save(answers); error("Saved without asking about ${c.field}") }
                catch (ask: AskFirst) { return ask.question as EditQuestion.Newer }
            }
            val clearQuestion = question()
            val clear = clearQuestion.conflicts.single()
            assertEquals(c.field, clear.unit.name)
            assertEquals(JsonNull, clear.mine[c.field])
            val oldNewer = EditAnswers().pick(clear, EditChoice.Newer)
            draft = draft.edit(c.back, seen, latest, clearQuestion)
            // Android can park the sheet here. The selected chip must outlive the version question.
            val bytes = ByteArrayOutputStream().also { out -> ObjectOutputStream(out).use { it.writeObject(draft) } }.toByteArray()
            draft = ObjectInputStream(ByteArrayInputStream(bytes)).use { it.readObject() as LightDraft }
            for (picks in listOf(EditAnswers(), oldNewer)) {
                val ask = question(picks).conflicts.single()
                assertEquals(c.field, ask.unit.name)
                assertTrue(ask.wasTyped)
                assertEquals(JsonPrimitive(c.first), ask.mine[c.field])
                assertEquals(JsonPrimitive(c.newer), ask.newer[c.field])
            }
            val oldMine = EditAnswers().pick(question().conflicts.single(), EditChoice.Mine)
            val last = row(c.last, extras)
            store.saveLocal(listOf(last))
            val changedAgain = question(oldMine).conflicts.single()
            assertEquals(JsonPrimitive(c.last), changedAgain.newer[c.field])
            assertEquals(PlaceOutcome.Saved, save(EditAnswers().pick(changedAgain, EditChoice.Newer)))
            assertEquals(0, notifications)
            assertEquals(last.data, store.find(last.key)!!.data)
            assertEquals(PlaceOutcome.Saved, save(EditAnswers().pick(changedAgain, EditChoice.Mine)))
            assertEquals(1, notifications)
            val kept = store.find(last.key)!!.data
            assertEquals(JsonPrimitive(c.first), kept[c.field])
            for (f in listOf("notes", "other", other, unknown)) assertEquals(f, last.data[f], kept[f])
        }
    }

    @Test fun undoBeforeAnyPullLetsAnUntouchedFieldFollowTheRoomAgain() {
        val space = ActiveRecords().space
        val initial = lightCheckFields(RawRecord.read(space, "places",
            """{"id":"ac000000-0000-4000-8000-000000000001","inTheWay":"Some"}""").data)
        val undone = LightDraft().edit(LightEdit.shade(Shade.Lots), initial).edit(LightEdit.shade(Shade.Some), initial)
        assertFalse(undone.changed)
        val newer = LightAnswers(sun = SunHours.UnderTwo, shade = Shade.Nothing)
        assertEquals(newer, undone.over(newer))
    }
}
