package app.stikling.today

import app.stikling.ActiveRecords
import app.stikling.account.Login
import app.stikling.core.storage.*
import app.stikling.core.sync.CollectionRole
import app.stikling.core.today.*
import app.stikling.storage.contract.MemoryRecordStore
import app.stikling.today.TodayRecords.id
import app.stikling.today.TodayRecords.record
import kotlin.time.Clock
import kotlin.time.Instant
import kotlinx.coroutines.runBlocking
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.*
import org.junit.Test

class FloweringPutOffTest {
    @Test fun anOpenChoiceCannotHideTheSamePlantInTheNextCollectionOrAfterLosingEditAccess() = runBlocking {
        val db = MemoryRecordStore()
        val editor = ActiveRecords(Login(id(9)), id(9), id(8), CollectionRole.Editor)
        val other = editor.copy(collectionId = id(7))
        val day = LocalDate(2028, 2, 29)
        val since = LocalDate(2028, 2, 27)
        val clock = object : Clock { override fun now() = Instant.parse("2028-02-29T12:00:00Z") }
        val zone = TimeZone.UTC
        for (active in listOf(editor, other)) db.saveLocal(listOf(
            record("plants", """{"id":"${id(1)}","nickname":"Flower","genus":"Hoya"}""", active.space),
            record("floweringMarks", """{"id":"${id(2)}","plantId":"${id(1)}","stage":"Buds","on":"$since"}""", active.space),
            record("pollen", """{"id":"${id(3)}","genus":"Hoya","fromName":"Donor","collectedOn":"$since"}""", active.space),
        ))
        val data = TodayLoader(db, editor.person).load(editor.space, day, zone)
        val item = "flowers:${id(1)}"
        val target = TodayButtonTargets.of(data, TodaySections.forDay(data, day, zone, clock.now()).shown()).later.getValue(item)
        val skip = BoardAction.Delay(item, target, days = null)
        var current = editor
        var saved = 0
        val open = TodayButtonStore(db, editor, { current }, { saved++ }, clock, zone)
        for (replacement in listOf(other, editor.copy(role = CollectionRole.Helper), editor.copy(role = CollectionRole.Viewer))) {
            current = replacement
            assertTrue(runCatching { open.perform(day, skip) }.exceptionOrNull() is IllegalStateException)
        }
        assertEquals(0, saved)
        current = editor
        assertEquals(1, open.perform(day, skip))
        assertTrue(runCatching { open.perform(day, skip) }.exceptionOrNull() is BoardChanged)
        assertEquals(1, saved)
        val held = db.list(editor.space, "putOffs").single()
        assertEquals(PutOffs.id(PutOffs.pollen(id(1), since)), held.key.id)
        assertEquals(JsonPrimitive("2029-02-28"), held.data.webField("until"))
        assertTrue(db.list(other.space, "putOffs").isEmpty())
    }
}
