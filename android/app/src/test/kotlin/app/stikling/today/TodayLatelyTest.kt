package app.stikling.today

import app.stikling.ActiveRecords
import app.stikling.DisplayFormats
import app.stikling.R
import app.stikling.core.care.AwayStretch
import app.stikling.core.care.SubjectType
import app.stikling.core.care.TimelineEntry
import app.stikling.core.care.TimelineKind
import app.stikling.core.model.Plant
import app.stikling.core.model.SETTINGS_ID
import app.stikling.core.model.Propagation
import app.stikling.core.model.UserSettings
import app.stikling.core.sync.CollectionRole
import app.stikling.core.today.TodayData
import app.stikling.core.today.TodaySections
import app.stikling.today.TodayRecords.day
import app.stikling.today.TodayRecords.id
import app.stikling.today.TodayRecords.today
import app.stikling.storage.contract.MemoryRecordStore
import kotlin.time.Instant
import kotlinx.coroutines.runBlocking
import kotlinx.datetime.TimeZone
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** The Lately list and the line about photos waiting, as the builder works them out. Today is 17 December 2026. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class TodayLatelyTest {

    private fun build(
        data: TodayData, role: CollectionRole = CollectionRole.Editor,
    ): TodayUi.Ready {
        val resources = RuntimeEnvironment.getApplication().resources
        val language = resources.getString(R.string.today_language)
        val sections = TodaySections.forDay(data, today, TimeZone.UTC, TodayRecords.now, language)
        return TodayUiBuilder(resources, language)
            .build(data, sections, role = role, zone = TimeZone.UTC) as TodayUi.Ready
    }

    private fun entry(
        number: Int, subject: Int, text: String?, occurredAt: String, kind: TimelineKind = TimelineKind.Note,
        photoIds: List<String> = emptyList(), subjectType: SubjectType = SubjectType.Plant,
    ) = TimelineEntry(
        id = id(number), subjectId = id(subject), subjectType = subjectType, kind = kind, text = text,
        occurredAt = Instant.parse(occurredAt), photoIds = photoIds,
    )

    @Test
    fun latelyShowsTheNewestEntriesWithNamesAndDays() {
        val data = TodayData(
            plants = listOf(Plant(id(1), nickname = "Fern"), Plant(id(2), nickname = "Mint")),
            propagations = listOf(Propagation(id(3), nickname = "Jar")),
            entries = listOf(
                entry(12, 1, "Watered well", "2026-12-10T09:00:00Z"),
                entry(10, 1, "Repotted into a bigger pot", "2026-12-17T09:00:00Z"),
                entry(11, 3, "Rooted", "2026-12-16T09:00:00Z", subjectType = SubjectType.Propagation),
            ),
        )
        val lately = build(data).lately
        // Newest first, whichever order the history was read in
        assertEquals(listOf(id(10), id(11), id(12)), lately.map { it.id })
        assertEquals("Fern", lately[0].name)
        assertEquals("Repotted into a bigger pot", lately[0].summary)
        assertEquals("today", lately[0].day)
        assertEquals("plant:${id(1)}", lately[0].page)
        assertEquals("Jar", lately[1].name)
        assertEquals("propagation:${id(3)}", lately[1].page)
        assertEquals("yesterday", lately[1].day)
        assertEquals("10 Dec 2026", lately[2].day)
    }

    @Test
    fun matchingPlantAndBatchIdsOpenTheirOwnPagesAndOrphansDoNotUseUpTheEightPlaces() {
        val data = TodayData(
            plants = listOf(Plant(id(1), nickname = "Fern")),
            propagations = listOf(Propagation(id(1), nickname = "Jar")),
            entries = (1..8).map {
                entry(100 + it, 1, "Plant note", "2026-12-16T09:00:00Z")
            } + entry(20, 1, "Batch note", "2026-12-17T09:00:00Z", subjectType = SubjectType.Propagation),
        )
        val both = build(data).lately
        assertEquals("Jar", both.first().name)
        assertEquals("propagation:${id(1)}", both.first().page)
        assertEquals("Fern", both[1].name)
        assertEquals("plant:${id(1)}", both[1].page)
        val plantsOnly = build(data.copy(propagations = emptyList())).lately
        assertEquals(8, plantsOnly.size)
        assertTrue(plantsOnly.all { it.summary == "Plant note" })
    }

    @Test
    @Config(qualifiers = "da-rDK")
    fun aColdReadUsesTheStoredDateStyleAndShowsTheWholeNoteOnOneLine() = runBlocking {
        val owner = ActiveRecords()
        val store = MemoryRecordStore()
        val resources = RuntimeEnvironment.getApplication().resources
        // Before the Activity has applied the newly loaded settings, the previous display format is day first.
        val builder = TodayUiBuilder(resources, "da", DisplayFormats())
        store.saveLocal(listOf(
            TodayRecords.record("plants", """{"id":"${id(1)}","nickname":"Bregne"}"""),
            TodayRecords.record("timeline", """{"id":"${id(2)}","subjectId":"${id(1)}","kind":"Note","occurredAt":"2026-12-10T09:00:00Z","text":"Et\rto\r\ntre\u2028fire"}"""),
        ))
        for ((style, shown) in listOf("YearFirst" to "2026-12-10", "MonthFirst" to "dec. 10, 2026")) {
            store.saveLocal(listOf(TodayRecords.record("settings", """{"id":"$SETTINGS_ID","dates":"$style"}""", owner.person)))
            val page = builder.load(store, owner, TimeZone.UTC, TodayRecords.now, null) as TodayUi.Ready
            val row = page.lately.single()
            assertEquals(shown, row.day)
            assertEquals("Bregne, Et · to · tre · fire, $shown", row.description)
        }
    }

    @Test
    @Config(qualifiers = "da-rDK")
    fun aStoredActionListWithANullStillShowsTheTranslatedHistoryLine() = runBlocking {
        val store = MemoryRecordStore()
        store.saveLocal(listOf(
            TodayRecords.record("plants", """{"id":"${id(1)}","nickname":"Bregne"}"""),
            TodayRecords.record("timeline", """{
                "id":"${id(2)}","subjectId":"${id(1)}","kind":"Change","occurredAt":"${TodayRecords.now}",
                "text":"Watered less","lines":[{"key":"ProblemUpdateActions","args":[{"enums":["ProblemAction.WateredLess",null]}]}]
            }"""),
        ))
        val builder = TodayUiBuilder(RuntimeEnvironment.getApplication().resources, "da")
        val page = builder.load(store, ActiveRecords(), TimeZone.UTC, TodayRecords.now, null) as TodayUi.Ready
        val row = page.lately.single()
        assertEquals("Bregne, Vandede mindre, i dag", row.description)
        assertEquals("plant:${id(1)}", row.page)
    }

    @Test
    fun latelyShowsAtMostEight() {
        val data = TodayData(
            plants = listOf(Plant(id(1), nickname = "Fern")),
            entries = (1..10).map { entry(100 + it, 1, "Note $it", "2026-12-${"%02d".format(17 - it)}T09:00:00Z") },
        )
        val lately = build(data).lately
        assertEquals(8, lately.size)
        assertEquals(id(101), lately.first().id)
        assertEquals(id(108), lately.last().id)
    }

    @Test
    fun anEntryOnADeletedPlantIsNotShown() {
        val data = TodayData(
            plants = listOf(
                Plant(id(1), nickname = "Fern"),
                Plant(id(2), nickname = "Gone", deletedAt = Instant.parse("2026-12-01T00:00:00Z")),
            ),
            entries = listOf(
                entry(11, 2, "Left behind", "2026-12-17T10:00:00Z"),
                entry(10, 1, "Still here", "2026-12-17T09:00:00Z"),
            ),
        )
        assertEquals(listOf(id(10)), build(data).lately.map { it.id })
    }

    @Test
    fun anEntryWithOnlyReferencePhotosAndNoWordsIsNotShown() {
        val data = TodayData(
            plants = listOf(Plant(id(1), nickname = "Fern")),
            entries = listOf(
                entry(10, 1, null, "2026-12-17T09:00:00Z", kind = TimelineKind.Photo, photoIds = listOf("ref")),
                entry(11, 1, null, "2026-12-17T10:00:00Z", kind = TimelineKind.Photo, photoIds = listOf("own", "own2")),
            ),
            referencePhotoIds = setOf("ref"),
        )
        val lately = build(data).lately
        assertEquals(listOf(id(11)), lately.map { it.id })
        assertEquals("2 photos added", lately[0].summary)
    }

    @Test
    fun latelyIsEmptyOnAnEasyDay() {
        val data = TodayData(
            plants = listOf(Plant(id(1), nickname = "Fern")),
            entries = listOf(entry(10, 1, "Repotted", "2026-12-17T09:00:00Z")),
            settings = UserSettings(easyDay = today),
        )
        assertTrue(build(data).lately.isEmpty())
    }

    @Test
    fun waitingPhotosAreCountedOnlyWhenOneMayLogAndIsNotAway() {
        val data = TodayData(plants = listOf(Plant(id(1), nickname = "Fern")))
        assertTrue(build(data).showWaitingPhotos)
        assertFalse(build(data, role = CollectionRole.Viewer).showWaitingPhotos)
        assertFalse(build(data.copy(settings = UserSettings(easyDay = today))).showWaitingPhotos)
        val away = data.copy(stretches = listOf(AwayStretch("away", from = day(-2), until = day(2))))
        assertFalse(build(away).showWaitingPhotos)
    }
}
