package app.stikling.today

import app.stikling.ActiveRecords
import app.stikling.core.model.SETTINGS_ID
import app.stikling.core.storage.MainSpaces
import app.stikling.core.tour.ColeusFamily
import app.stikling.storage.contract.MemoryRecordStore
import app.stikling.today.TodayRecords.day
import app.stikling.today.TodayRecords.id
import app.stikling.today.TodayRecords.put
import app.stikling.today.TodayRecords.record
import app.stikling.today.TodayRecords.weeklyWatering
import kotlinx.coroutines.runBlocking
import kotlinx.datetime.TimeZone
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** What the Today tab loads on an easy day. Today is Thursday 17 December 2026. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class TodayEasyDayTest {
    private val store = MemoryRecordStore()

    private suspend fun loadToday(easyDay: Boolean): TodayUi.Ready {
        val easy = if (easyDay) ""","easyDay":"${day(0)}"""" else ""
        store.saveLocal(
            listOf(record("settings", """{"id":"$SETTINGS_ID","wateringReminder":true$easy}""", MainSpaces.person)),
        )
        store.put(
            "plants",
            """{"id":"${id(1)}","nickname":"Thirsty"}""",
            """{"id":"${id(2)}","nickname":"Flagged","attention":{"reason":"Drooping","since":"${day(-3)}"}}""",
            """{"id":"${id(3)}","nickname":"New one","quarantinedSince":"${day(-30)}"}""",
        )
        store.weeklyWatering(plant = 1)
        val builder = TodayUiBuilder(RuntimeEnvironment.getApplication().resources, "en")
        return builder.load(store, ActiveRecords(), TimeZone.UTC, TodayRecords.now, null) as TodayUi.Ready
    }

    private fun TodayUi.Ready.shown() = todo.flatMap { section -> (section.rows + section.coming).map { it.key } }

    @Test
    fun aLoneProfileNeedsABundledPhotoBeforeTodayOffersRemoval() = runBlocking {
        val photo = ColeusFamily.photos.first()
        store.put("plants", """{"id":"${photo.subject}","nickname":"Mine"}""")
        assertEquals(false, loadToday(easyDay = false).hasExample)
        store.put("photos", """{"id":"${photo.id}","subjectId":"${photo.subject}","subjectType":"Plant"}""")
        assertEquals(true, loadToday(easyDay = false).hasExample)
    }

    @Test
    fun anOrdinaryDayAsksForTheWateringAndTheQuarantine() = runBlocking {
        val today = loadToday(easyDay = false)

        assertEquals(setOf(id(1), id(2), id(3)), today.shown().toSet())
        assertNull(today.easyEnd)
    }

    @Test
    fun anEasyDayKeepsOnlyWhatCantWait() = runBlocking {
        val today = loadToday(easyDay = true)

        assertEquals(listOf(id(2)), today.shown())
        assertNull(today.worthALook)
        assertEquals("The rest can wait until tomorrow.", today.easyEnd)
    }

    @Test
    fun anEasyDayWithNothingThatCantWaitSaysSo() = runBlocking {
        store.saveLocal(
            listOf(record("settings", """{"id":"$SETTINGS_ID","easyDay":"${day(0)}"}""", MainSpaces.person)),
        )
        store.put("plants", """{"id":"${id(3)}","nickname":"New one","quarantinedSince":"${day(-30)}"}""")
        val builder = TodayUiBuilder(RuntimeEnvironment.getApplication().resources, "en")

        val today = builder.load(store, ActiveRecords(), TimeZone.UTC, TodayRecords.now, null) as TodayUi.Ready

        assertEquals(emptyList<String>(), today.shown())
        assertEquals("Nothing today that can't wait.", today.easyEnd)
    }
}
