package app.stikling.ownkinds

import app.stikling.ActiveRecords
import app.stikling.account.Login
import app.stikling.core.care.CareKind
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
import kotlinx.coroutines.runBlocking
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

private val space = MainSpaces.collection

private fun id(n: Int) = "abcdef00-1234-4567-89ab-${n.toString().padStart(12, '0')}"

private fun record(kind: String, json: String) = RawRecord.read(space, kind, json)

private fun careKind(n: Int, json: String) = record("ownCareKinds", """{"id":"${id(n)}",$json}""")

private fun measureKind(n: Int, json: String) = record("ownMeasureKinds", """{"id":"${id(n)}",$json}""")

private fun careLog(n: Int, json: String) = record("careLogs", """{"id":"${id(n)}",$json}""")

private fun measurement(n: Int, json: String) = record("measurements", """{"id":"${id(n)}",$json}""")

/** Counts the writes, and can fail them. */
private class GatedStore(private val inner: MemoryRecordStore) : RecordStore by inner {
    val saves = AtomicInteger()
    var fails = false

    override suspend fun saveLocal(records: List<RawRecord>) {
        saves.incrementAndGet()
        if (fails) error("The database failed")
        inner.saveLocal(records)
    }
}

class OwnKindsSessionTest {
    private val memory = MemoryRecordStore()
    private val store = GatedStore(memory)
    private var current = true
    private var sent = 0

    private fun session(role: CollectionRole = CollectionRole.Editor, login: Login? = null, danish: Boolean = false) =
        OwnKindsSession(
            store,
            ActiveRecords(login = login, role = role),
            Clock.System,
            TimeZone.UTC,
            danish = danish,
            isCurrent = { current },
            saved = { sent++ },
        )

    private fun rows(kind: String): List<JsonObject> = runBlocking { memory.list(space, kind) }.map { it.data }

    private fun JsonObject.text(field: String) = this[field]?.jsonPrimitive?.contentOrNull

    @Test
    fun addCareCreatesAKind() {
        runBlocking { session().addCare("Misted", CareKind.Watered, true) }

        val saved = rows("ownCareKinds").single()
        assertEquals("Misted", saved.text("name"))
        assertEquals("Watered", saved.text("countsAs"))
        assertEquals("true", saved.text("onHistory"))
        assertEquals(1, sent)
    }

    @Test
    fun addCareWithANameThatIsThereWithOtherCapitalsSaysSo() {
        runBlocking {
            memory.saveLocal(listOf(
                careKind(1, """"name":"Misted","countsAs":"Watered","onHistory":false"""),
            ))
        }
        val refused = runCatching {
            runBlocking { session().addCare("MISTED", CareKind.Fertilised, false) }
        }

        assertTrue(refused.isFailure)
        assertTrue(refused.exceptionOrNull() is KindAlreadyExistsException)
        assertEquals("Misted", (refused.exceptionOrNull() as KindAlreadyExistsException).existingName)
        assertEquals(0, store.saves.get())
        assertEquals(1, rows("ownCareKinds").size)
    }

    @Test
    fun saveCareDoesTheThreeStepsInOneSave() {
        runBlocking {
            memory.saveLocal(listOf(
                careKind(1, """"name":"Misted","countsAs":null,"onHistory":false"""),
            ))
        }
        runBlocking {
            session().saveCare(
                id(1), "Sprayed", "Misted",
                CareKind.Watered.ordinal, null,
                true, false,
                alsoChange = false,
            )
        }

        val saved = rows("ownCareKinds").single()
        assertEquals("Sprayed", saved.text("name"))
        assertEquals("Watered", saved.text("countsAs"))
        assertEquals("true", saved.text("onHistory"))
        assertEquals("All three steps are stored in one transaction", 1, store.saves.get())
        assertEquals(1, sent)
    }

    @Test
    fun aFailedSaveChangesNothing() {
        runBlocking {
            memory.saveLocal(listOf(
                careKind(1, """"name":"Misted","countsAs":null,"onHistory":false"""),
            ))
        }
        store.fails = true
        val refused = runCatching {
            runBlocking {
                session().saveCare(
                    id(1), "Sprayed", "Misted",
                    CareKind.Watered.ordinal, null,
                    true, false,
                    alsoChange = false,
                )
            }
        }

        assertTrue(refused.isFailure)
        val saved = rows("ownCareKinds").single()
        assertEquals("Misted", saved.text("name"))
        assertNull(saved.text("countsAs"))
        assertEquals("false", saved.text("onHistory"))
        assertEquals(0, sent)
    }

    @Test
    fun alsoChangeEntriesReclassifiesThem() {
        runBlocking {
            memory.saveLocal(listOf(
                careKind(1, """"name":"Misted","countsAs":null,"onHistory":false"""),
                careLog(11, """"ownKindId":"${id(1)}","ownKindName":"Misted","kind":"Rotated","occurredOn":"2024-01-15","plantId":"${id(21)}","future":"stays""""),
                careLog(12, """"ownKindId":"${id(1)}","ownKindName":"Misted","kind":"Rotated","occurredOn":"2024-01-16","plantId":"${id(21)}""""),
            ))
        }
        val result = runBlocking {
            session().saveCare(
                id(1), "Misted", "Misted",
                CareKind.Watered.ordinal, null,
                false, false,
                alsoChange = true,
            )
        }

        assertEquals(2, result.changedEntries)
        assertEquals(2, result.entryCount)
        assertEquals("The kind and its entries are stored in one save", 1, store.saves.get())
        assertEquals("Watered", rows("ownCareKinds").single().text("countsAs"))
        val logs = rows("careLogs")
        assertEquals("Watered", logs.first { it.text("id") == id(11) }.text("kind"))
        assertEquals("Watered", logs.first { it.text("id") == id(12) }.text("kind"))
        assertEquals("stays", logs.first { it.text("id") == id(11) }.text("future"))
    }

    @Test
    fun noAlsoChangeLeavesTheEntriesAlone() {
        runBlocking {
            memory.saveLocal(listOf(
                careKind(1, """"name":"Misted","countsAs":null,"onHistory":false"""),
                careLog(11, """"ownKindId":"${id(1)}","ownKindName":"Misted","kind":"Rotated","occurredOn":"2024-01-15","plantId":"${id(21)}""""),
            ))
        }
        val result = runBlocking {
            session().saveCare(
                id(1), "Misted", "Misted",
                CareKind.Watered.ordinal, null,
                false, false,
                alsoChange = false,
            )
        }

        assertEquals(0, result.changedEntries)
        assertEquals(1, result.entryCount)
        assertEquals("Rotated", rows("careLogs").single().text("kind"))
    }

    @Test
    fun anEditKeepsAnUnknownField() {
        runBlocking {
            memory.saveLocal(listOf(
                careKind(1, """"name":"Misted","countsAs":"Watered","onHistory":false,"futureField":"kept""""),
            ))
        }
        runBlocking {
            session().saveCare(
                id(1), "Sprayed", "Misted",
                CareKind.Watered.ordinal, CareKind.Watered.ordinal,
                false, false,
                alsoChange = false,
            )
        }

        val saved = rows("ownCareKinds").single()
        assertEquals("Sprayed", saved.text("name"))
        assertEquals("kept", saved.text("futureField"))
    }

    @Test
    fun aKindMadeInANewerVersionIsNotSavedButCanBeRemoved() {
        runBlocking {
            memory.saveLocal(listOf(
                careKind(1, """"name":"Misted","countsAs":99,"onHistory":false"""),
                careKind(2, """"name":"Fed","countsAs":"Fertilised","onHistory":false"""),
            ))
        }
        val refused = runCatching {
            runBlocking {
                session().saveCare(
                    id(1), "Sprayed", "Misted",
                    99, 99,
                    false, false,
                    alsoChange = false,
                )
            }
        }

        assertTrue(refused.exceptionOrNull() is KindNewerVersionException)
        assertEquals(0, store.saves.get())
        assertEquals("Misted", rows("ownCareKinds").first { it.text("id") == id(1) }.text("name"))

        // Another kind changes all the same, and the newer one can still be removed
        runBlocking {
            session().saveCare(
                id(2), "Fed", "Fed",
                CareKind.Watered.ordinal, CareKind.Fertilised.ordinal,
                false, false,
                alsoChange = false,
            )
            session().removeCare(id(1))
        }
        assertEquals("Watered", rows("ownCareKinds").first { it.text("id") == id(2) }.text("countsAs"))
        assertTrue(rows("ownCareKinds").first { it.text("id") == id(1) }.text("deletedAt") != null)
    }

    @Test
    fun aKindThatCountsAsAnUnknownWordDoesNotStopTheOthers() {
        runBlocking {
            memory.saveLocal(listOf(
                careKind(1, """"name":"Misted","countsAs":"FutureKind","onHistory":false"""),
                careKind(2, """"name":"Fed","countsAs":"Fertilised","onHistory":false"""),
            ))
        }
        runBlocking {
            session().addCare("Sprayed", null, false)
            session().saveCare(id(2), "Feed", "Fed", CareKind.Fertilised.ordinal, CareKind.Fertilised.ordinal,
                false, false, alsoChange = false)
        }
        val names = rows("ownCareKinds").map { it.text("name") }
        assertTrue(names.containsAll(listOf("Misted", "Feed", "Sprayed")))

        val refused = runCatching {
            runBlocking {
                session().saveCare(id(1), "Dew", "Misted", null, null, false, false, alsoChange = false)
            }
        }
        assertTrue(refused.exceptionOrNull() is KindNewerVersionException)

        runBlocking { session().removeCare(id(1)) }
        val removed = rows("ownCareKinds").first { it.text("id") == id(1) }
        assertNotNull(removed.text("deletedAt"))
        assertEquals("FutureKind", removed.text("countsAs"))
    }

    @Test
    fun anEditOnTopOfAChangeFromAnotherDevice() {
        runBlocking {
            memory.saveLocal(listOf(
                careKind(1, """"name":"Misted","countsAs":"Fertilised","onHistory":false"""),
            ))
        }
        // The sheet was opened with countsAs=null (neither). Another device changed it to Fertilised.
        // The person only changed the name. The save keeps the other device's countsAs.
        runBlocking {
            session().saveCare(
                id(1), "Sprayed", "Misted",
                null, null,
                false, false,
                alsoChange = false,
            )
        }

        val saved = rows("ownCareKinds").single()
        assertEquals("Sprayed", saved.text("name"))
        assertEquals("The other device's change is kept", "Fertilised", saved.text("countsAs"))
    }

    @Test
    fun aNameThatWasChangedElsewhereTooIsAskedAbout() {
        runBlocking {
            memory.saveLocal(listOf(
                careKind(1, """"name":"Showered","countsAs":null,"onHistory":false"""),
                measureKind(2, """"name":"Stems","isLength":false"""),
            ))
        }
        fun asked(save: suspend () -> Unit) =
            ((runCatching { runBlocking { save() } }.exceptionOrNull() as AskFirst).question as EditQuestion.Newer).conflicts.map { it.unit.name }

        assertEquals(listOf("name"), asked {
            session().saveCare(id(1), "Sprayed", "Misted", null, null, false, false, alsoChange = false)
        })
        assertEquals(listOf("name"), asked { session().renameMeasure(id(2), "Shoots", "Nodes") })
        assertEquals("Showered", rows("ownCareKinds").single().text("name"))
        assertEquals(0, store.saves.get())
    }

    @Test
    fun oneRemovedWhileItsSheetWasOpenCanComeBack() {
        val opened = careKind(1, """"name":"Misted","countsAs":null,"onHistory":true,"future":"stays"""")
        val removed = careKind(1, """"name":"Misted","updatedAt":"2024-01-20T00:00:00Z","deletedAt":"2024-01-20T00:00:00Z"""")
        val measure = measureKind(2, """"name":"Nodes","isLength":true""")
        runBlocking { memory.saveLocal(listOf(removed, measureKind(2, """"name":"Nodes","deletedAt":"2024-01-20T00:00:00Z""""))) }
        suspend fun saveCare(answers: EditAnswers) =
            session().saveCare(id(1), "Sprayed", "Misted", null, null, true, true, alsoChange = false, opened, answers)

        val asked = runCatching { runBlocking { saveCare(EditAnswers()) } }.exceptionOrNull() as AskFirst
        assertEquals(EditQuestion.Deleted, asked.question)
        assertEquals(0, store.saves.get())
        runBlocking {
            saveCare(EditAnswers(bringBack = true))
            session().renameMeasure(id(2), "Stems", "Nodes", measure, EditAnswers(bringBack = true))
        }

        val care = rows("ownCareKinds").single()
        assertEquals("Sprayed", care.text("name"))
        assertEquals("stays", care.text("future"))
        assertEquals(null, care.text("deletedAt"))
        assertEquals("Stems", rows("ownMeasureKinds").single().text("name"))
        assertEquals(null, rows("ownMeasureKinds").single().text("deletedAt"))
    }

    @Test
    fun oneRemovedElsewhereIsNotBroughtBack() {
        runBlocking {
            memory.saveLocal(listOf(
                careKind(1, """"name":"Misted","countsAs":null,"onHistory":false,"deletedAt":"2024-01-20T00:00:00Z""""),
            ))
        }
        val refused = runCatching {
            runBlocking {
                session().saveCare(
                    id(1), "Sprayed", "Misted",
                    CareKind.Watered.ordinal, null,
                    true, false,
                    alsoChange = false,
                )
            }
        }

        assertTrue(refused.isFailure)
        assertTrue(refused.exceptionOrNull() is KindGoneException)
        assertEquals(0, store.saves.get())
        assertEquals(0, sent)
    }

    @Test
    fun removeCareMarksTheKindDeleted() {
        runBlocking {
            memory.saveLocal(listOf(
                careKind(1, """"name":"Misted","countsAs":"Watered","onHistory":false"""),
            ))
        }
        runBlocking { session().removeCare(id(1)) }

        val saved = rows("ownCareKinds").single()
        assertTrue(saved.text("deletedAt") != null)
        assertEquals(1, sent)
    }

    @Test
    fun addMeasureCreatesAKind() {
        runBlocking { session().addMeasure("Nodes", true) }

        val saved = rows("ownMeasureKinds").single()
        assertEquals("Nodes", saved.text("name"))
        assertEquals("true", saved.text("isLength"))
        assertEquals(1, sent)
    }

    @Test
    fun renameMeasureChangesTheName() {
        runBlocking {
            memory.saveLocal(listOf(
                measureKind(1, """"name":"Nodes","isLength":true"""),
            ))
        }
        runBlocking { session().renameMeasure(id(1), "Aerial roots", "Nodes") }

        assertEquals("Aerial roots", rows("ownMeasureKinds").single().text("name"))
        assertEquals(1, sent)
    }

    @Test
    fun removeMeasureMarksTheKindDeleted() {
        runBlocking {
            memory.saveLocal(listOf(
                measureKind(1, """"name":"Nodes","isLength":true"""),
            ))
        }
        runBlocking { session().removeMeasure(id(1)) }

        assertTrue(rows("ownMeasureKinds").single().text("deletedAt") != null)
        assertEquals(1, sent)
    }

    @Test
    fun aHelperCannotWrite() {
        runBlocking {
            memory.saveLocal(listOf(
                careKind(1, """"name":"Misted","countsAs":null,"onHistory":false"""),
            ))
        }
        val refused = runCatching {
            runBlocking {
                session(role = CollectionRole.Helper, login = Login("synthetic"))
                    .addCare("Sprayed", CareKind.Watered, false)
            }
        }

        assertTrue(refused.isFailure)
        assertEquals(0, store.saves.get())
        assertEquals(0, sent)
        assertEquals(1, rows("ownCareKinds").size)
    }

    @Test
    fun aViewerCannotWrite() {
        runBlocking {
            memory.saveLocal(listOf(
                measureKind(1, """"name":"Nodes","isLength":true"""),
            ))
        }
        val refused = runCatching {
            runBlocking {
                session(role = CollectionRole.Viewer, login = Login("synthetic"))
                    .renameMeasure(id(1), "Aerial roots", "Nodes")
            }
        }

        assertTrue(refused.isFailure)
        assertEquals(0, store.saves.get())
        assertEquals(0, sent)
        assertEquals("Nodes", rows("ownMeasureKinds").single().text("name"))
    }

    @Test
    fun nothingIsSavedAfterAChangeOfCollection() {
        runBlocking {
            memory.saveLocal(listOf(
                careKind(1, """"name":"Misted","countsAs":null,"onHistory":false"""),
            ))
        }
        current = false
        val refused = runCatching {
            runBlocking { session().addCare("Sprayed", CareKind.Watered, false) }
        }

        assertTrue(refused.isFailure)
        assertEquals(0, store.saves.get())
        assertEquals(0, sent)
        assertEquals(1, rows("ownCareKinds").size)
    }

    @Test
    fun loadGivesBothListsWithUseCounts() {
        runBlocking {
            memory.saveLocal(listOf(
                careKind(1, """"name":"Misted","countsAs":"Watered","onHistory":true"""),
                careKind(2, """"name":"Bottom watered","countsAs":null,"onHistory":false"""),
                measureKind(3, """"name":"Nodes","isLength":false"""),
                careLog(11, """"ownKindId":"${id(1)}","ownKindName":"Misted","kind":"Watered","occurredOn":"2024-01-15","plantId":"${id(21)}""""),
                careLog(12, """"ownKindId":"${id(1)}","ownKindName":"Misted","kind":"Watered","occurredOn":"2024-01-16","plantId":"${id(21)}""""),
                measurement(13, """"ownKindId":"${id(3)}","value":5"""),
            ))
        }
        val data = runBlocking { session().load() }

        assertEquals(2, data.careKinds.size)
        // Sorted by name: "Bottom watered" before "Misted"
        assertEquals("Bottom watered", data.careKinds[0].name)
        assertEquals("Misted", data.careKinds[1].name)
        assertEquals(2, data.careKinds[1].entryCount)
        assertEquals(CareKind.Watered, data.careKinds[1].countsAs)
        assertTrue(data.careKinds[1].onHistory)

        assertEquals(1, data.measureKinds.size)
        assertEquals("Nodes", data.measureKinds[0].name)
        assertEquals(1, data.measureKinds[0].useCount)
        assertEquals(false, data.measureKinds[0].isLength)
    }

    @Test
    fun theSaveResultSaysWhetherTheCountsAsChangedWithAlsoChange() {
        runBlocking {
            memory.saveLocal(listOf(
                careKind(1, """"name":"Misted","countsAs":"Watered","onHistory":false"""),
                careLog(11, """"ownKindId":"${id(1)}","ownKindName":"Misted","kind":"Watered","occurredOn":"2024-01-15","plantId":"${id(21)}""""),
                careLog(12, """"ownKindId":"${id(1)}","ownKindName":"Misted","kind":"Watered","occurredOn":"2024-01-16","plantId":"${id(21)}","waterLitres":"0.5""""),
            ))
        }
        // With the box ticked, the entry with water on it stays, so fewer change than there are
        val withBox = runBlocking {
            session().saveCare(id(1), "Misted", "Misted",
                null, CareKind.Watered.ordinal,
                false, false, alsoChange = true)
        }
        assertEquals(true, withBox.countsAsChanged)
        assertEquals(true, withBox.alsoChange)
        assertEquals(1, withBox.changedEntries)
        assertEquals(2, withBox.entryCount)

        // A counts-as change without the box changes no entries
        val noBox = runBlocking {
            session().saveCare(id(1), "Misted", "Misted",
                CareKind.Watered.ordinal, null,
                false, false, alsoChange = false)
        }
        assertEquals(true, noBox.countsAsChanged)
        assertEquals(false, noBox.alsoChange)
        assertEquals(0, noBox.changedEntries)
        assertEquals(2, noBox.entryCount)

        // A new name alone says nothing about entries
        val renamed = runBlocking {
            session().saveCare(id(1), "Sprayed", "Misted",
                CareKind.Watered.ordinal, CareKind.Watered.ordinal,
                false, false, alsoChange = false)
        }
        assertEquals(false, renamed.countsAsChanged)
        assertEquals(false, renamed.alsoChange)
    }

    @Test
    fun renamingCareToATakenNameSaysSoFromWhatIsStored() {
        runBlocking {
            memory.saveLocal(listOf(
                careKind(1, """"name":"Misted","countsAs":null,"onHistory":false"""),
                careKind(2, """"name":"Fed","countsAs":null,"onHistory":false"""),
            ))
        }
        val refused = runCatching {
            runBlocking {
                session().saveCare(id(1), "fed", "Misted",
                    null, null, false, false, alsoChange = false)
            }
        }

        val error = refused.exceptionOrNull()
        assertTrue(error is KindNameTakenException)
        assertEquals("Fed", (error as KindNameTakenException).existingName)
        assertEquals(0, store.saves.get())
        assertEquals("Misted", rows("ownCareKinds").first { it.text("id") == id(1) }.text("name"))
    }

    @Test
    fun renamingMeasureToATakenNameSaysSoFromWhatIsStored() {
        runBlocking {
            memory.saveLocal(listOf(
                measureKind(1, """"name":"Nodes","isLength":true"""),
                measureKind(2, """"name":"Aerial roots","isLength":false"""),
            ))
        }
        val refused = runCatching {
            runBlocking { session().renameMeasure(id(1), "aerial roots", "Nodes") }
        }

        val error = refused.exceptionOrNull()
        assertTrue(error is KindNameTakenException)
        assertEquals("Aerial roots", (error as KindNameTakenException).existingName)
        assertEquals(0, store.saves.get())
    }

    @Test
    fun aMeasureNameThatIsAlwaysThereIsRefusedByName() {
        val added = runCatching { runBlocking { session().addMeasure("Height", true) } }
        assertTrue(added.exceptionOrNull() is KindBuiltInException)
        assertEquals("Height", (added.exceptionOrNull() as KindBuiltInException).name)

        runBlocking {
            memory.saveLocal(listOf(measureKind(1, """"name":"Nodes","isLength":true""")))
        }
        val renamed = runCatching { runBlocking { session().renameMeasure(id(1), "Root length", "Nodes") } }
        assertTrue(renamed.exceptionOrNull() is KindBuiltInException)

        // In Danish the Danish names are always there too
        val danish = runCatching { runBlocking { session(danish = true).addMeasure("Højde", true) } }
        assertTrue(danish.exceptionOrNull() is KindBuiltInException)
        assertEquals(0, store.saves.get())
    }

    @Test
    fun removingAKindThatIsGoneAlreadyCountsAsRemoved() {
        runBlocking {
            memory.saveLocal(listOf(
                careKind(1, """"name":"Misted","countsAs":null,"onHistory":false,"deletedAt":"2024-01-20T00:00:00Z""""),
                measureKind(2, """"name":"Nodes","isLength":true,"deletedAt":"2024-01-20T00:00:00Z""""),
            ))
        }
        runBlocking {
            session().removeCare(id(1))
            session().removeMeasure(id(2))
        }
        assertEquals(0, store.saves.get())
        assertEquals(0, sent)
    }

    @Test
    fun renamingAMeasureKindThatIsGoneSaysSoEvenWithTheSameName() {
        runBlocking {
            memory.saveLocal(listOf(
                measureKind(1, """"name":"Nodes","isLength":true,"deletedAt":"2024-01-20T00:00:00Z""""),
            ))
        }
        val refused = runCatching {
            runBlocking { session().renameMeasure(id(1), "Nodes", "Nodes") }
        }
        assertTrue(refused.exceptionOrNull() is KindGoneException)
        assertEquals(0, store.saves.get())
    }

    @Test
    fun danishNamesSortWithAaAsÅ() {
        runBlocking {
            memory.saveLocal(listOf(
                careKind(1, """"name":"Aa","countsAs":null,"onHistory":false"""),
                careKind(2, """"name":"Ab","countsAs":null,"onHistory":false"""),
                measureKind(3, """"name":"Aa","isLength":true"""),
                measureKind(4, """"name":"Ab","isLength":true"""),
            ))
        }
        val data = runBlocking { session(danish = true).load() }
        // Danish reads aa as å, which sorts after z, so Ab comes first
        assertEquals(listOf("Ab", "Aa"), data.careKinds.map { it.name })
        assertEquals(listOf("Ab", "Aa"), data.measureKinds.map { it.name })

        val english = runBlocking { session(danish = false).load() }
        assertEquals(listOf("Aa", "Ab"), english.careKinds.map { it.name })
    }
}
