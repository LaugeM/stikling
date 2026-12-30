package app.stikling.settings

import app.stikling.ActiveRecords
import app.stikling.SettingsUnavailableException
import app.stikling.account.Login
import app.stikling.core.model.Weekday
import app.stikling.core.settings.LengthUnit
import app.stikling.core.settings.TextSize
import app.stikling.core.settings.ThemeMode
import app.stikling.core.settings.personalUnits
import app.stikling.core.storage.JsonEdit
import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.RecordKey
import app.stikling.core.storage.RecordStore
import app.stikling.core.sync.CollectionRole
import app.stikling.core.sync.SyncState
import app.stikling.storage.contract.MemoryRecordStore
import app.stikling.today.TodayRecords
import app.stikling.today.TodayRecords.id
import java.io.IOException
import kotlin.time.Clock
import kotlin.time.Instant
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The choices on the Settings page against the in-memory store. Today is Thursday 17 December 2026. */
class PersonalSettingsSessionTest {
    private val store = MemoryRecordStore()
    private val saved = mutableListOf<PersonalSetting>()
    private var current = true
    private var rechecks = 0
    private var recheck: suspend () -> Unit = {}
    private val clock = object : Clock {
        override fun now(): Instant = TodayRecords.now
    }

    private fun session(active: ActiveRecords = ActiveRecords(), records: RecordStore = store) = PersonalSettingsSession(
        active, { records }, recheck = { rechecks++; recheck() }, isCurrent = { current }, saved = { saved += it },
        clock = clock, zone = { TimeZone.UTC },
    )

    private fun signedIn(role: CollectionRole) = ActiveRecords(Login(id(900)), id(900), id(901), role)

    private suspend fun settings(active: ActiveRecords = ActiveRecords()) = store.list(active.person, "settings").map { it.data }

    /** The person's settings after a pull. The cursor says whether the server had any. */
    private suspend fun pulled(active: ActiveRecords, json: String?) {
        store.saveSyncState(active.person, SyncState(if (json == null) 2 else 1, "settings"))
        if (json != null) store.saveLocal(listOf(RawRecord.read(active.person, "settings", json)))
    }

    @Test
    fun aViewerAndAHelperChangeTheirOwnSettings() = runBlocking {
        for (role in listOf(CollectionRole.Viewer, CollectionRole.Helper)) {
            val active = signedIn(role)
            pulled(active, """{"id":"${id(7)}","updatedAt":"2026-12-01T08:00:00Z","lengths":"Centimetres","later":{"n":1.0}}""")
            val session = session(active)

            session.choose(PersonalSetting.Lengths) { setLengths(LengthUnit.Inches) }

            val record = settings(active).single()
            assertEquals(JsonPrimitive("Inches"), record["lengths"])
            assertEquals("""{"n":1.0}""", record["later"].toString())
            assertEquals(LengthUnit.Inches, session.state.value.page?.lengths)
            assertTrue(session.state.value.troubles.isEmpty())
            assertTrue(store.personalUnits(active.person, TimeZone.UTC).inches)
        }
        assertEquals(List(2) { PersonalSetting.Lengths }, saved)
        assertEquals(0, rechecks)
    }

    @Test
    fun aWebAppearanceChoiceSurvivesEditsToOtherSettings() = runBlocking {
        val active = signedIn(CollectionRole.Viewer)
        pulled(active, """{"id":"${id(7)}","updatedAt":"2026-12-01T08:00:00Z","theme":"Light","textSize":"Larger","keepScreenOn":null,"later":{"n":1.0}}""")
        val session = session(active)
        session.choose(PersonalSetting.KeepScreenOn) { setKeepScreenOn(false) }
        val page = checkNotNull(session.state.value.page)
        assertEquals(ThemeMode.Light, page.theme)
        assertEquals(TextSize.Larger, page.textSize)
        assertFalse(page.keepScreenOn)

        session.choose(PersonalSetting.ThemeMode) { setTheme(ThemeMode.Dark) }
        session.choose(PersonalSetting.TextSize) { setTextSize(TextSize.Largest) }
        val record = settings(active).single()
        assertEquals(JsonPrimitive("Dark"), record["theme"])
        assertEquals(JsonPrimitive("Largest"), record["textSize"])
        assertEquals(JsonPrimitive(false), record["keepScreenOn"])
        assertEquals("""{"n":1.0}""", record["later"].toString())
    }

    @Test
    fun aHelperCanChooseDisplayOptionsOffline() = runBlocking {
        val active = signedIn(CollectionRole.Helper)
        pulled(active, null)
        val session = session(active)
        session.choose(PersonalSetting.HighContrast) { setHighContrast(true) }
        session.choose(PersonalSetting.ReduceMotion) { setReduceMotion(true) }
        session.choose(PersonalSetting.LargeButtons) { setLargeButtons(true) }
        session.choose(PersonalSetting.Language) { setLanguage("da") }
        session.choose(PersonalSetting.EverydayNames) { setEverydayNames(app.stikling.core.settings.EverydayNameLanguage.English) }
        session.choose(PersonalSetting.Dates) { setDates(app.stikling.core.settings.DateStyle.YearFirst) }
        session.choose(PersonalSetting.Clock) { setClock(app.stikling.core.settings.ClockStyle.TwelveHour) }
        session.choose(PersonalSetting.RecentChangesDays) { setRecentChangesDays(0) }
        session.load()
        val page = checkNotNull(session.state.value.page)
        assertTrue(page.highContrast && page.reduceMotion && page.largeButtons)
        assertEquals("da", page.language)
        assertEquals("English", page.everydayNames?.name)
        assertEquals("YearFirst", page.dates.name)
        assertEquals("TwelveHour", page.clock.name)
        assertEquals(0, page.recentChangesDays)
    }

    @Test
    fun pickingTheSameAgainWritesNothing() = runBlocking {
        val session = session()
        session.choose(PersonalSetting.DailyRound) { setDailyRound(false) }
        assertEquals(1, saved.size)
        session.choose(PersonalSetting.DailyRound) { setDailyRound(false) }
        assertEquals(1, saved.size)
        assertEquals(1, settings().size)
    }

    @Test
    fun choicesMadeAtOnceAllCount() = runBlocking {
        val session = session()
        listOf(Weekday.Friday, Weekday.Monday, Weekday.Sunday).map { day ->
            async { session.choose(PersonalSetting.RoundDays) { setRoundDay(day, true) } }
        }.awaitAll()
        assertEquals(listOf(Weekday.Monday, Weekday.Friday, Weekday.Sunday), session.state.value.page?.roundDays)
        assertEquals("""["Monday","Friday","Sunday"]""", settings().single()["roundDays"].toString())
    }

    @Test
    fun aFailedSaveIsSaidAndShowsWhatIsStored() = runBlocking {
        session().choose(PersonalSetting.PotWarning) { setPotUpWarnCm("4") }
        var broken = true
        val full = object : RecordStore by store {
            override suspend fun edit(key: RecordKey, edits: List<JsonEdit>): RawRecord? =
                if (broken) throw IOException("No room") else store.edit(key, edits)
        }
        val session = session(records = full)

        session.choose(PersonalSetting.PotWarning, typed = "7") { setPotUpWarnCm("7") }

        assertEquals(mapOf(PersonalSetting.PotWarning to SettingTrouble(needsSync = false, typed = "7")), session.state.value.troubles)
        assertEquals("4", session.state.value.page?.potWarningCm)
        assertTrue(session.state.value.saves.isEmpty())
        assertEquals(1, saved.size)

        broken = false
        session.choose(PersonalSetting.PotWarning, typed = "7") { setPotUpWarnCm("7") }
        assertTrue(session.state.value.troubles.isEmpty())
        assertEquals("7", session.state.value.page?.potWarningCm)
        assertEquals(mapOf(PersonalSetting.PotWarning to 1), session.state.value.saves)
    }

    @Test
    fun aSaveOfAnotherSettingKeepsTheMessageAndWhatWasTyped() = runBlocking {
        session().choose(PersonalSetting.PotWarning) { setPotUpWarnCm("4") }
        var broken = true
        val full = object : RecordStore by store {
            override suspend fun edit(key: RecordKey, edits: List<JsonEdit>): RawRecord? =
                if (broken) throw IOException("No room") else store.edit(key, edits)
        }
        val session = session(records = full)
        val notSaved = SettingTrouble(needsSync = false, typed = "7")
        session.choose(PersonalSetting.PotWarning, typed = "7") { setPotUpWarnCm("7") }
        session.choose(PersonalSetting.PhotoReminder) { setPhotoReminder(true) }
        assertEquals(setOf(PersonalSetting.PotWarning, PersonalSetting.PhotoReminder), session.state.value.troubles.keys)

        broken = false
        session.choose(PersonalSetting.DailyRound) { setDailyRound(true) }
        assertEquals(notSaved, session.state.value.troubles[PersonalSetting.PotWarning])
        assertNull(session.state.value.saves[PersonalSetting.PotWarning])

        session.choose(PersonalSetting.PotWarning, typed = "7") { setPotUpWarnCm("7") }
        assertEquals(setOf(PersonalSetting.PhotoReminder), session.state.value.troubles.keys)
        session.forget(PersonalSetting.PhotoReminder)
        assertTrue(session.state.value.troubles.isEmpty())
    }

    @Test
    fun aMessageIsStillThereInAnotherCollection() = runBlocking {
        val active = signedIn(CollectionRole.Editor)
        pulled(active, null)
        recheck = { throw SettingsUnavailableException(IOException("Offline")) }
        val session = session(active)
        session.choose(PersonalSetting.Latitude, typed = "55") { setLatitude(55.0) }

        session.load(active.copy(collectionId = id(902), role = CollectionRole.Viewer))

        assertEquals(mapOf(PersonalSetting.Latitude to SettingTrouble(needsSync = true, "55")), session.state.value.troubles)
    }

    @Test
    fun theFirstSettingsAskTheServerFirst() = runBlocking {
        val active = signedIn(CollectionRole.Editor)
        pulled(active, null)
        recheck = { throw SettingsUnavailableException(IOException("Offline")) }
        val session = session(active)

        session.choose(PersonalSetting.PhotoReminder) { setPhotoReminder(true) }
        assertEquals(mapOf(PersonalSetting.PhotoReminder to SettingTrouble(needsSync = true)), session.state.value.troubles)
        assertEquals(0, settings(active).size)
        assertEquals(false, session.state.value.page?.photoReminder)

        // Another device had made some in the meantime, and they are what is changed
        recheck = { pulled(active, """{"id":"${id(7)}","updatedAt":"2026-12-01T08:00:00Z","dailyRound":true}""") }
        session.choose(PersonalSetting.PhotoReminder) { setPhotoReminder(true) }
        val record = settings(active).single()
        assertEquals(listOf(JsonPrimitive(true), JsonPrimitive(true)), listOf(record["dailyRound"], record["photoReminder"]))
        assertEquals(2, rechecks)
    }

    @Test
    fun nothingIsSavedForSomeoneWhoSignedOut() = runBlocking {
        current = false
        session().choose(PersonalSetting.DailyRound) { setDailyRound(true) }
        assertEquals(0, settings().size)
        assertEquals(0, saved.size)
    }

    @Test
    fun aViewerCanRetryAnEasyDayButCannotQueueAnotherTapWhileSaving() = runBlocking {
        val active = signedIn(CollectionRole.Viewer)
        pulled(active, null)
        val session = session(active)
        recheck = {
            assertTrue(session.state.value.savingEasyDay)
            session.choose(PersonalSetting.EasyDay) { error("Repeated tap") }
            throw SettingsUnavailableException(IOException("Offline"))
        }
        session.choose(PersonalSetting.EasyDay) { setEasyDay(it) }
        assertFalse(session.state.value.savingEasyDay)
        assertEquals(SettingTrouble(needsSync = true), session.state.value.troubles[PersonalSetting.EasyDay])
        assertTrue(settings(active).isEmpty())

        recheck = {}
        session.choose(PersonalSetting.EasyDay) { setEasyDay(it) }
        assertFalse(session.state.value.savingEasyDay)
        assertTrue(session.state.value.troubles.isEmpty())
        assertEquals(JsonPrimitive("2026-12-17"), settings(active).single()["easyDay"])
        assertEquals(listOf(PersonalSetting.EasyDay), saved)
    }

    @Test
    fun anEasyDayIsTheDayOfTheTap() = runBlocking {
        val session = session()
        session.choose(PersonalSetting.EasyDay) { today -> setEasyDay(today) }
        assertEquals(JsonPrimitive("2026-12-17"), settings().single()["easyDay"])
    }

    @Test
    fun settingsThatCantBeReadAreNotShown() = runBlocking {
        store.saveLocal(listOf(RawRecord.read(ActiveRecords().person, "settings", """{"id":"${id(7)}","dailyRound":"perhaps"}""")))
        val session = session()
        session.load()
        assertNull(session.state.value.page)
        assertTrue(session.state.value.unreadable)
        session.choose(PersonalSetting.DailyRound) { setDailyRound(true) }
        assertEquals(JsonPrimitive("perhaps"), settings().single()["dailyRound"])
        assertEquals(setOf(PersonalSetting.DailyRound), session.state.value.troubles.keys)
    }
}
