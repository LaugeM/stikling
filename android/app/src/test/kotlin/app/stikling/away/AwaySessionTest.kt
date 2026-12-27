package app.stikling.away

import app.stikling.ActiveRecords
import app.stikling.account.Login
import app.stikling.core.care.AwayKind
import app.stikling.core.care.AwayStretch
import app.stikling.core.edits.AskFirst
import app.stikling.core.edits.EditAnswers
import app.stikling.core.edits.EditQuestion
import app.stikling.core.storage.MainSpaces
import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.RecordStore
import app.stikling.core.sync.CollectionRole
import app.stikling.storage.contract.MemoryRecordStore
import java.util.concurrent.atomic.AtomicInteger
import kotlin.time.Clock
import kotlin.time.Instant
import kotlinx.coroutines.runBlocking
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

private val space = MainSpaces.collection

private fun id(n: Int) = "abcdef00-1234-4567-89ab-${n.toString().padStart(12, '0')}"

private fun record(kind: String, json: String) = RawRecord.read(space, kind, json)

private fun stretch(n: Int, json: String) = record("awayStretches", """{"id":"${id(n)}",$json}""")

/** Counts the writes, and can fail them, before or after they reach the database. */
private class GatedStore(private val inner: MemoryRecordStore) : RecordStore by inner {
    val saves = AtomicInteger()
    var fails = false
    var failsAfter = false

    override suspend fun saveLocal(records: List<RawRecord>) {
        saves.incrementAndGet()
        if (fails) error("The database failed")
        inner.saveLocal(records)
        if (failsAfter) error("The answer was lost")
    }
}

class AwaySessionTest {
    private val memory = MemoryRecordStore()
    private val store = GatedStore(memory)
    private var current = true
    private var sent = 0
    private val fixedClock = object : Clock {
        override fun now() = Instant.parse("2025-06-15T12:00:00Z")
    }

    private fun session(
        role: CollectionRole = CollectionRole.Editor,
        login: Login? = null,
        clock: Clock = Clock.System,
    ) = AwaySession(
            store,
            ActiveRecords(login = login, role = role),
            clock,
            TimeZone.UTC,
            isCurrent = { current },
            saved = { sent++ },
        )

    private fun stretches(): List<JsonObject> = runBlocking { memory.list(space, "awayStretches") }.map { it.data }

    private fun settings(): List<JsonObject> = runBlocking { memory.list(MainSpaces.person, "settings") }.map { it.data }

    private fun JsonObject.text(field: String) = this[field]?.jsonPrimitive?.contentOrNull

    @Test
    fun aNewStretchIsCreated() {
        runBlocking {
            session().save(null, LocalDate(2025, 6, 10), LocalDate(2025, 6, 20), AwayKind.Away)
        }

        val saved = stretches().single()
        assertEquals("2025-06-10", saved.text("from"))
        assertEquals("2025-06-20", saved.text("until"))
        assertEquals("Away", saved.text("kind"))
        assertEquals(JsonNull, saved["deletedAt"])
        assertNotEquals(null, saved.text("createdAt"))
        assertNotEquals(null, saved.text("updatedAt"))
        assertEquals(1, store.saves.get())
        assertEquals(1, sent)
    }

    @Test
    fun anEditKeepsAnUnknownField() {
        runBlocking {
            memory.saveLocal(listOf(
                stretch(1, """"from":"2025-06-10","until":"2025-06-20","kind":"Away","future":"stays""""),
            ))
        }
        val opened = runBlocking { session().load() }.stretches.single()
        runBlocking {
            session().save(id(1), LocalDate(2025, 6, 11), LocalDate(2025, 6, 20), AwayKind.Away, opened)
        }

        val saved = stretches().single()
        assertEquals("2025-06-11", saved.text("from"))
        assertEquals("2025-06-20", saved.text("until"))
        assertEquals("stays", saved.text("future"))
        assertEquals(1, sent)
    }

    @Test
    fun theDisplayedAwayListUsesTheSameDatesAndDeletesAsComingBack() {
        val first = stretch(1, """"from":"2025-06-10","until":"2025-06-12","Until":"2025-06-25","kind":"Away"""")
        val gone = stretch(2, """"from":"2025-06-11","until":"2025-06-19","kind":"Away","deletedAt":null,"DeletedAt":"2025-06-14T12:00:00Z"""")
        runBlocking { memory.saveLocal(listOf(first, gone)) }

        val rows = runBlocking { session(clock = fixedClock).load() }.stretches
        assertEquals(listOf(id(1) to LocalDate(2025, 6, 25)), rows.map { it.id to it.until })
    }

    @Test
    fun aNewStretchTriedAgainAfterAFailedSaveIsNotAddedTwice() {
        val session = session(clock = fixedClock)
        val save = suspend {
            session.save(null, LocalDate(2025, 6, 10), LocalDate(2025, 6, 20), AwayKind.Away, draftId = id(9))
        }
        store.failsAfter = true
        assertTrue(runCatching { runBlocking { save() } }.isFailure)
        store.failsAfter = false
        runBlocking { save() }

        assertEquals(listOf(id(9)), stretches().map { it.text("id") })
        assertEquals(1, store.saves.get())
    }

    @Test
    fun aSecondTryOfANewStretchWritesWhatTheFormHoldsNow() {
        val session = session(clock = fixedClock)
        runBlocking {
            session.save(null, LocalDate(2025, 6, 10), LocalDate(2025, 6, 20), AwayKind.Away, draftId = id(9))
            session.save(null, LocalDate(2025, 6, 12), LocalDate(2025, 6, 28), AwayKind.Quiet, draftId = id(9))
        }

        val saved = stretches().single()
        assertEquals(id(9), saved.text("id"))
        assertEquals("2025-06-12", saved.text("from"))
        assertEquals("2025-06-28", saved.text("until"))
        assertEquals("Quiet", saved.text("kind"))
    }

    @Test
    fun aSecondTryLeavesWhatAnotherDeviceChangedInTheMeantime() {
        val session = session(clock = fixedClock)
        fun tried(from: Int, until: Int) = AwayStretch(id(9), LocalDate(2025, 6, from), LocalDate(2025, 6, until))
        fun save(from: Int, until: Int, vararg tries: AwayStretch) = runBlocking {
            session.save(null, LocalDate(2025, 6, from), LocalDate(2025, 6, until), AwayKind.Away,
                draftId = id(9), tried = tries.toList())
        }
        save(10, 20)
        // Another device moves the day back, after which the first try is made again
        runBlocking { memory.saveLocal(listOf(stretch(9, """"from":"2025-06-10","until":"2025-06-25","kind":"Away""""))) }
        val writes = store.saves.get()
        save(10, 20, tried(10, 20))
        assertEquals(writes, store.saves.get())
        assertEquals("2025-06-25", stretches().single().text("until"))

        // The day of leaving is typed anew, which doesn't fit with days that were moved elsewhere
        assertTrue(runCatching { save(12, 20, tried(10, 20)) }.exceptionOrNull() is AskFirst)
        assertEquals("2025-06-10", stretches().single().text("from"))
        assertEquals("2025-06-25", stretches().single().text("until"))
    }

    @Test
    fun aTryThatWasNeverStoredDoesNotHideWhatTheFormHolds() {
        val session = session(clock = fixedClock)
        fun tried(until: Int) = AwayStretch(id(9), LocalDate(2025, 6, 10), LocalDate(2025, 6, until))
        fun save(until: Int, vararg tries: AwayStretch) = runBlocking {
            session.save(null, LocalDate(2025, 6, 10), LocalDate(2025, 6, until), AwayKind.Away,
                draftId = id(9), tried = tries.toList())
        }
        save(20)
        store.fails = true
        assertTrue(runCatching { save(28, tried(20)) }.isFailure)
        store.fails = false
        save(28, tried(20), tried(28))

        assertEquals("2025-06-28", stretches().single().text("until"))
    }

    @Test
    fun aNewStretchDeletedElsewhereBeforeTheSecondTryIsNotBroughtBack() {
        val session = session(clock = fixedClock)
        val save = suspend {
            session.save(null, LocalDate(2025, 6, 10), LocalDate(2025, 6, 20), AwayKind.Away, draftId = id(9))
        }
        runBlocking {
            save()
            session.remove(id(9))
        }
        val writes = store.saves.get()

        assertTrue(runCatching { runBlocking { save() } }.exceptionOrNull() is AwayGoneException)
        assertNotEquals(JsonNull, stretches().single()["deletedAt"])
        assertEquals(writes, store.saves.get())
    }

    @Test
    fun savingReadsADeleteAndTheDaysInTheSpellingTheListReads() {
        val days = """"from":"2025-06-10","until":"2025-06-12","Until":"2025-06-25","kind":"Away""""
        val stamp = "2025-06-14T12:00:00Z"
        runBlocking {
            memory.saveLocal(listOf(
                stretch(1, days),
                stretch(2, """$days,"deletedAt":null,"DeletedAt":"$stamp""""),
                stretch(3, """$days,"deletedAt":"$stamp","DeletedAt":null"""),
            ))
        }
        val session = session(clock = fixedClock)
        val rows = runBlocking { session.load() }.stretches.associateBy { it.id }
        assertEquals(setOf(id(1), id(3)), rows.keys)
        for (n in listOf(1, 3)) {
            val opened = rows.getValue(id(n))
            runBlocking { session.save(id(n), LocalDate(2025, 6, 11), opened.until, AwayKind.Away, opened) }
        }
        val refused = runCatching {
            runBlocking { session.save(id(2), LocalDate(2025, 6, 11), LocalDate(2025, 6, 25), AwayKind.Away) }
        }

        assertTrue(refused.exceptionOrNull() is AwayGoneException)
        val saved = stretches().first { it.text("id") == id(1) }
        assertEquals("2025-06-11", saved.text("from"))
        assertEquals("2025-06-25", saved.text("Until"))
        assertEquals("2025-06-12", saved.text("until"))
        // Sync reads the exact name, so the one that is shown must not be sent as deleted
        val shown = stretches().first { it.text("id") == id(3) }
        assertEquals("2025-06-11", shown.text("from"))
        assertEquals(listOf(JsonNull, JsonNull), listOf(shown["deletedAt"], shown["DeletedAt"]))
    }

    @Test
    fun aStretchThatSpellsAnotherIdIsListedAndDeletedAsItself() {
        runBlocking {
            memory.saveLocal(listOf(
                stretch(1, """"Id":"${id(2)}","from":"2025-06-10","until":"2025-06-20","kind":"Away""""),
            ))
        }
        val session = session(clock = fixedClock)

        assertEquals(listOf(id(1)), runBlocking { session.load() }.stretches.map { it.id })
        runBlocking { session.remove(id(1)) }
        assertTrue(runBlocking { session.load() }.stretches.isEmpty())
    }

    @Test
    fun anEditOnTopOfAnotherDevicesChangeKeepsWhatThePersonDidNotTouch() {
        runBlocking {
            memory.saveLocal(listOf(
                stretch(1, """"from":"2025-06-10","until":"2025-06-20","kind":"Away""""),
            ))
        }
        val opened = runBlocking { session().load() }.stretches.single()
        // Another device moved the day back while the form was open
        runBlocking {
            memory.saveLocal(listOf(
                stretch(1, """"from":"2025-06-10","until":"2025-06-25","kind":"Away""""),
            ))
        }
        // Opened and saved with nothing changed
        runBlocking {
            session().save(id(1), LocalDate(2025, 6, 10), LocalDate(2025, 6, 20), AwayKind.Away, opened)
        }
        assertEquals("2025-06-25", stretches().single().text("until"))

        // The days mean something together, so changing the day of leaving asks about both
        val writes = store.saves.get()
        val asked = runCatching {
            runBlocking {
                session().save(id(1), LocalDate(2025, 6, 12), LocalDate(2025, 6, 20), AwayKind.Away, opened)
            }
        }.exceptionOrNull() as AskFirst
        assertEquals(listOf("kind+from+until"), (asked.question as EditQuestion.Newer).conflicts.map { it.unit.name })
        assertEquals("2025-06-10", stretches().single().text("from"))
        assertEquals(writes, store.saves.get())
    }

    @Test
    fun oneDeletedElsewhereIsNotBroughtBack() {
        runBlocking {
            memory.saveLocal(listOf(
                stretch(1, """"from":"2025-06-10","until":"2025-06-20","kind":"Away","deletedAt":"2025-06-01T00:00:00.0000000+00:00""""),
            ))
        }
        val opened = runBlocking { session().load() }.stretches.singleOrNull()
        assertEquals(null, opened)
        val refused = runCatching {
            runBlocking {
                session().save(id(1), LocalDate(2025, 6, 11), LocalDate(2025, 6, 20), AwayKind.Away)
            }
        }

        assertTrue(refused.isFailure)
        assertTrue(refused.exceptionOrNull() is AwayGoneException)
        assertEquals(0, store.saves.get())
        assertEquals(0, sent)
        assertNotEquals(null, stretches().single().text("deletedAt"))
    }

    @Test
    fun oneDeletedWhileItsFormWasOpenCanComeBack() {
        val row = stretch(1, """"from":"2025-06-10","until":"2025-06-20","kind":"Away","future":"stays"""")
        runBlocking { memory.saveLocal(listOf(row)) }
        val data = runBlocking { session().load() }
        assertEquals(row.json, data.rows.getValue(id(1)).json)
        // Sync leaves only the dates of a deleted record
        runBlocking { memory.saveLocal(listOf(stretch(1, """"updatedAt":"2025-06-01T00:00:00Z","deletedAt":"2025-06-01T00:00:00Z""""))) }
        suspend fun save(answers: EditAnswers) = session().save(id(1), LocalDate(2025, 6, 11), LocalDate(2025, 6, 20),
            AwayKind.Away, data.stretches.single(), row = data.rows.getValue(id(1)), answers = answers)

        val asked = runCatching { runBlocking { save(EditAnswers()) } }.exceptionOrNull() as AskFirst
        assertEquals(EditQuestion.Deleted, asked.question)
        assertEquals(0, store.saves.get())
        runBlocking { save(EditAnswers(bringBack = true)) }

        val saved = stretches().single()
        assertEquals("2025-06-11", saved.text("from"))
        assertEquals("2025-06-20", saved.text("until"))
        assertEquals("stays", saved.text("future"))
        assertEquals(JsonNull, saved["deletedAt"])
    }

    @Test
    fun oneMissingElsewhereIsNotBroughtBack() {
        val refused = runCatching {
            runBlocking {
                session().save(id(9), LocalDate(2025, 6, 11), LocalDate(2025, 6, 20), AwayKind.Away)
            }
        }

        assertTrue(refused.isFailure)
        assertTrue(refused.exceptionOrNull() is AwayGoneException)
        assertEquals(0, store.saves.get())
    }

    @Test
    fun deleteSetsDeletedAtAndDeletingAgainWritesNothing() {
        runBlocking {
            memory.saveLocal(listOf(
                stretch(1, """"from":"2025-06-10","until":"2025-06-20","kind":"Away""""),
            ))
        }
        runBlocking { session().remove(id(1)) }

        val saved = stretches().single()
        assertNotEquals(null, saved.text("deletedAt"))
        assertEquals(1, sent)

        runBlocking { session().remove(id(1)) }
        assertEquals(1, store.saves.get())
        assertEquals(1, sent)
    }

    @Test
    fun aViewerAndAHelperCantWriteAStretchButCanSetTheLength() {
        for (role in listOf(CollectionRole.Viewer, CollectionRole.Helper)) {
            val refused = runCatching {
                runBlocking {
                    session(role = role, login = Login("synthetic"))
                        .save(null, LocalDate(2025, 6, 10), LocalDate(2025, 6, 20), AwayKind.Away)
                }
            }
            assertTrue("$role could write a stretch", refused.isFailure)
        }
        assertEquals(0, store.saves.get())
        assertEquals(0, sent)
        assertEquals(0, stretches().size)

        runBlocking {
            session(role = CollectionRole.Viewer, login = Login("synthetic")).setBackLength(10)
        }
        assertEquals("10", settings().single().text("backListLength"))
        assertEquals(1, sent)
    }

    @Test
    fun nothingIsSavedAfterAChangeOfCollection() {
        current = false
        val refused = runCatching {
            runBlocking {
                session().save(null, LocalDate(2025, 6, 10), LocalDate(2025, 6, 20), AwayKind.Away)
            }
        }

        assertTrue(refused.isFailure)
        assertEquals(0, store.saves.get())
        assertEquals(0, sent)
        assertEquals(0, stretches().size)
    }

    @Test
    fun theListIsTheLastStartFirstAndThenTheLastEnd() {
        runBlocking {
            memory.saveLocal(listOf(
                stretch(1, """"from":"2025-06-10","until":"2025-06-20","kind":"Away""""),
                stretch(2, """"from":"2025-07-01","until":"2025-07-08","kind":"Quiet""""),
                stretch(3, """"from":"2025-07-01","until":"2025-07-15","kind":"Away""""),
                stretch(4, """"from":"2025-05-01","until":"2025-05-08","kind":"Away","deletedAt":"2025-05-02T00:00:00.0000000+00:00""""),
            ))
        }

        val data = runBlocking { session().load() }
        assertEquals(listOf(id(3), id(2), id(1)), data.stretches.map { it.id })
        assertEquals(5, data.backLength)
    }

    @Test
    fun theBackListLengthComesFromTheSettings() {
        // The settings record lives in the person's space
        runBlocking {
            memory.saveLocal(listOf(
                RawRecord.read(MainSpaces.person, "settings",
                    """{"id":"${id(50)}","backListLength":3,"updatedAt":"2025-06-01T00:00:00.0000000+00:00"}"""),
            ))
        }

        val data = runBlocking { session().load() }
        assertEquals(3, data.backLength)
    }

    @Test
    fun quietTimeEndsAsTheWebWorksItOut() {
        assertEquals(LocalDate(2025, 2, 28), quietEnd(LocalDate(2025, 1, 31), QuietLength.Month, LocalDate(2025, 1, 31)))
        assertEquals(LocalDate(2024, 2, 29), quietEnd(LocalDate(2024, 1, 31), QuietLength.Month, LocalDate(2024, 1, 31)))
        assertEquals(LocalDate(2025, 4, 30), quietEnd(LocalDate(2025, 3, 31), QuietLength.Month, LocalDate(2025, 3, 31)))
        assertEquals(LocalDate(2026, 1, 31), quietEnd(LocalDate(2025, 12, 31), QuietLength.Month, LocalDate(2025, 12, 31)))
        assertEquals(LocalDate(2025, 6, 17), quietEnd(LocalDate(2025, 6, 10), QuietLength.Week, LocalDate(2025, 1, 1)))
        assertEquals(LocalDate(2025, 6, 24), quietEnd(LocalDate(2025, 6, 10), QuietLength.TwoWeeks, LocalDate(2025, 1, 1)))
        assertEquals(LocalDate(2025, 7, 4), quietEnd(LocalDate(2025, 6, 10), QuietLength.Date, LocalDate(2025, 7, 4)))

        assertEquals(QuietLength.Week, quietLength(LocalDate(2025, 6, 10), LocalDate(2025, 6, 17)))
        assertEquals(QuietLength.TwoWeeks, quietLength(LocalDate(2025, 6, 10), LocalDate(2025, 6, 24)))
        assertEquals(QuietLength.Month, quietLength(LocalDate(2025, 1, 31), LocalDate(2025, 2, 28)))
        assertEquals(QuietLength.Date, quietLength(LocalDate(2025, 6, 10), LocalDate(2025, 7, 4)))
    }

    @Test
    fun imBackEndsTheStretchToday() {
        runBlocking {
            memory.saveLocal(listOf(
                stretch(1, """"from":"2025-06-10","until":"2025-06-20","kind":"Away""""),
            ))
            session(clock = fixedClock).imBack()
        }

        val saved = stretches().single()
        assertEquals("2025-06-15", saved.text("until"))
        assertNull(saved.text("deletedAt"))
        assertEquals(1, store.saves.get())
        assertEquals(1, sent)
    }

    @Test
    fun imBackDeletesAStretchThatWouldHaveNoDaysLeft() {
        runBlocking {
            memory.saveLocal(listOf(
                stretch(1, """"from":"2025-06-15","until":"2025-06-20","kind":"Away""""),
            ))
            session(clock = fixedClock).imBack()
        }

        val saved = stretches().single()
        assertEquals("2025-06-15", saved.text("until"))
        assertNotEquals(null, saved.text("deletedAt"))
        assertEquals(1, store.saves.get())
        assertEquals(1, sent)
    }

    @Test
    fun imBackEndsTwoJoinedStretchesInOneSave() {
        runBlocking {
            memory.saveLocal(listOf(
                stretch(1, """"from":"2025-06-10","until":"2025-06-16","kind":"Away""""),
                stretch(2, """"from":"2025-06-16","until":"2025-06-20","kind":"Away""""),
            ))
            session(clock = fixedClock).imBack()
        }

        val saved = stretches().associateBy { it.text("id") }
        assertEquals("2025-06-15", saved.getValue(id(1)).text("until"))
        assertEquals("2025-06-15", saved.getValue(id(2)).text("until"))
        assertNotEquals(null, saved.getValue(id(2)).text("deletedAt"))
        assertEquals(1, store.saves.get())
        assertEquals(1, sent)
    }

    @Test
    fun imBackKeepsAnUnknownField() {
        runBlocking {
            memory.saveLocal(listOf(
                stretch(1, """"from":"2025-06-10","until":"2025-06-20","kind":"Away","future":"stays""""),
            ))
            session(clock = fixedClock).imBack()
        }

        assertEquals("stays", stretches().single().text("future"))
    }

    @Test
    fun imBackDoesNothingWhenNoneIsOn() {
        runBlocking {
            memory.saveLocal(listOf(
                stretch(1, """"from":"2025-06-20","until":"2025-06-25","kind":"Away""""),
            ))
            session(clock = fixedClock).imBack()
        }

        assertEquals("2025-06-25", stretches().single().text("until"))
        assertEquals(0, store.saves.get())
        assertEquals(0, sent)
    }

    @Test
    fun imBackRefusesAViewerAndAHelper() {
        runBlocking {
            memory.saveLocal(listOf(
                stretch(1, """"from":"2025-06-10","until":"2025-06-20","kind":"Away""""),
            ))
        }
        for (role in listOf(CollectionRole.Viewer, CollectionRole.Helper)) {
            val refused = runCatching {
                runBlocking {
                    session(role = role, login = Login("synthetic"), clock = fixedClock).imBack()
                }
            }
            assertTrue("$role could say I'm back", refused.isFailure)
        }

        assertEquals("2025-06-20", stretches().single().text("until"))
        assertEquals(0, store.saves.get())
        assertEquals(0, sent)
    }

    @Test
    fun imBackAFailedSaveChangesNothing() {
        runBlocking {
            memory.saveLocal(listOf(
                stretch(1, """"from":"2025-06-10","until":"2025-06-20","kind":"Away""""),
            ))
        }
        store.fails = true
        val refused = runCatching {
            runBlocking { session(clock = fixedClock).imBack() }
        }

        assertTrue(refused.isFailure)
        assertEquals("2025-06-20", stretches().single().text("until"))
        assertNull(stretches().single().text("deletedAt"))
        assertEquals(0, sent)
    }

    @Test
    fun aFailedSaveLeavesNothingHalfDone() {
        store.fails = true
        val refused = runCatching {
            runBlocking {
                session().save(null, LocalDate(2025, 6, 10), LocalDate(2025, 6, 20), AwayKind.Away)
            }
        }
        assertTrue(refused.isFailure)
        assertEquals(0, stretches().size)
        if (refused.isSuccess) fail("the save should have failed")
    }

    @Test
    fun aDeletedSettingsRecordDoesNotCountForTheBackLength() {
        runBlocking {
            memory.saveLocal(listOf(
                RawRecord.read(MainSpaces.person, "settings",
                    """{"id":"${id(50)}","backListLength":3,"deletedAt":"2025-06-01T00:00:00.0000000+00:00","updatedAt":"2025-06-01T00:00:00.0000000+00:00"}"""),
            ))
        }

        val data = runBlocking { session().load() }
        assertEquals(5, data.backLength)
    }

    @Test
    fun aStretchWithASmallLetterKindIsRead() {
        runBlocking {
            memory.saveLocal(listOf(
                stretch(1, """"from":"2025-06-10","until":"2025-06-20","kind":"away""""),
            ))
        }

        val data = runBlocking { session().load() }
        assertEquals(1, data.stretches.size)
        assertEquals(AwayKind.Away, data.stretches.single().kind)
    }

    @Test
    fun aStretchWithACapitalIdIsReadAndSavedUnderItsOwnKey() {
        val capitalId = id(1).uppercase()
        runBlocking {
            memory.saveLocal(listOf(
                record("awayStretches", """{"id":"$capitalId","from":"2025-06-10","until":"2025-06-20","kind":"Away"}"""),
            ))
        }

        val data = runBlocking { session().load() }
        assertEquals(1, data.stretches.size)
        val opened = data.stretches.single()

        runBlocking {
            session().save(opened.id, LocalDate(2025, 6, 11), LocalDate(2025, 6, 20), AwayKind.Away, opened)
        }

        val saved = stretches().single()
        assertEquals("2025-06-11", saved.text("from"))
    }

    @Test
    fun aStretchWithADayWithoutAnOffsetIsRead() {
        runBlocking {
            memory.saveLocal(listOf(
                stretch(1, """"from":"2025-06-10","until":"2025-06-20","kind":"Away","deletedAt":"2025-06-01T00:00:00""""),
            ))
        }

        // The deleted stretch is left out, and the page does not fail
        val data = runBlocking { session().load() }
        assertEquals(0, data.stretches.size)
    }

    @Test
    fun anUnreadableStoredStretchIsNotOverwritten() {
        runBlocking {
            memory.saveLocal(listOf(
                stretch(1, """"from":"2025-06-10","until":"2025-06-20","kind":"Something","future":"stays""""),
            ))
        }
        val opened = AwayStretch(id(1), LocalDate(2025, 6, 10), LocalDate(2025, 6, 20), AwayKind.Away)

        val refused = runCatching {
            runBlocking {
                session().save(id(1), LocalDate(2025, 6, 11), LocalDate(2025, 6, 20), AwayKind.Away, opened)
            }
        }

        assertTrue(refused.isFailure)
        assertTrue(refused.exceptionOrNull() is AwayUnreadableException)
        assertEquals(0, store.saves.get())
        // What was stored is still there, unchanged
        assertEquals("stays", stretches().single().text("future"))
        assertEquals("2025-06-10", stretches().single().text("from"))
    }

    @Test
    fun backLengthIsNotSavedBeforeTheSettingsAreRead() {
        // A signed-in person whose settings have not been pulled yet
        val personId = "person-1"
        val active = ActiveRecords(login = Login("synthetic"), personId = personId, role = CollectionRole.Editor)
        val session = AwaySession(
            store, active, Clock.System, TimeZone.UTC,
            isCurrent = { current }, saved = { sent++ },
        )

        val refused = runCatching {
            runBlocking { session.setBackLength(10) }
        }

        assertTrue(refused.isFailure)
        assertTrue(refused.exceptionOrNull() is AwaySettingsNotReadyException)
        assertEquals(0, store.saves.get())
        assertEquals(0, sent)
    }

    @Test
    fun daysMovedByAnotherDeviceSoTheyDontFitAreAskedAbout() {
        runBlocking {
            memory.saveLocal(listOf(
                stretch(1, """"from":"2025-06-10","until":"2025-06-20","kind":"Away""""),
            ))
        }
        val opened = runBlocking { session().load() }.stretches.single()
        // Another device moved the day back before the first day while the form was open
        runBlocking {
            memory.saveLocal(listOf(
                stretch(1, """"from":"2025-06-10","until":"2025-06-05","kind":"Away""""),
            ))
        }

        val refused = runCatching {
            runBlocking {
                session().save(id(1), LocalDate(2025, 6, 10), LocalDate(2025, 6, 20), AwayKind.Away, opened)
            }
        }

        val question = (refused.exceptionOrNull() as AskFirst).question as EditQuestion.Newer
        assertEquals(listOf("kind+from+until"), question.conflicts.map { it.unit.name })
        assertEquals(1, question.reasons.size)
        assertEquals(0, store.saves.get())
    }
}
