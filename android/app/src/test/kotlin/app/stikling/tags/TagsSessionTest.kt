package app.stikling.tags

import app.stikling.ActiveRecords
import app.stikling.account.Login
import app.stikling.core.storage.MainSpaces
import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.RecordStore
import app.stikling.core.sync.CollectionRole
import app.stikling.core.tags.TagMessage
import app.stikling.storage.contract.MemoryRecordStore
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.*
import org.junit.Test

internal fun tagId(n: Int) = "abcdef00-1234-4567-89ab-" + n.toString().padStart(12, '0')
internal fun tagPlant(n: Int, extra: String = "") = RawRecord.read(MainSpaces.collection, "plants",
    """{"id":"${tagId(n)}","nickname":"Plant $n","future":12$extra}""")

class TagsSessionTest {
    private val memory = MemoryRecordStore()
    private var saves = 0
    private var failAfter = false
    private var current = true
    private var notified = 0
    private val store = object : RecordStore by memory {
        override suspend fun saveLocal(records: List<RawRecord>) {
            saves++
            memory.saveLocal(records)
            if (failAfter) error("synthetic acknowledgement failure")
        }
    }
    private fun session(owner: ActiveRecords = ActiveRecords()) = TagsSession(store, owner, { current }, { notified++ })
    private val space = MainSpaces.collection

    @Test fun replayAfterCommitDoesNotDuplicateHistoryOrOverwriteAnotherField() = runBlocking {
        memory.saveLocal(listOf(tagPlant(1)))
        failAfter = true
        assertTrue(runCatching { session().save(null, " Mint ", setOf(tagId(1)), "en") }.isFailure)
        val before = memory.list(space, "plants").single().data
        assertEquals("12", before.getValue("future").jsonPrimitive.content)
        assertEquals(listOf("Mint"), before.getValue("tags").jsonArray.map { it.jsonPrimitive.content })
        val history = memory.list(space, "timeline").map { it.data }
        assertEquals(1, history.size)
        failAfter = false
        assertEquals(TagMessage.Already, session().save(null, "Mint", setOf(tagId(1)), "en").message)
        assertEquals(1, saves)
        assertEquals(before, memory.list(space, "plants").single().data)
        assertEquals(history, memory.list(space, "timeline").map { it.data })
    }

    @Test fun mergeUsesLatestRowsIncludingGonePlantsButNotTombstones() = runBlocking {
        memory.saveLocal(listOf(tagPlant(1, ""","tags":["Old","New"]"""), tagPlant(2, ""","status":101,"tags":["Old"]"""),
            tagPlant(3, ""","deletedAt":"2026-01-02T00:00:00Z","tags":["Old"]""")))
        val session = session()
        assertEquals(listOf(tagId(1)), session.load("da").activePlants.map { it.id })
        assertEquals(TagReceipt(TagMessage.Merged, 2, "New"), session.save("Old", "New", emptySet(), "da", session.load("da").renameTargets("Old")))
        val after = memory.list(space, "plants").associate { it.key.id to it.data.getValue("tags").jsonArray.map { t -> t.jsonPrimitive.content } }
        assertEquals(listOf("New"), after[tagId(1)])
        assertEquals(listOf("New"), after[tagId(2)])
        assertEquals(listOf("Old"), after[tagId(3)])
        assertEquals(1, notified)
        assertTrue(runCatching { session.save("Old", "Something", emptySet(), "da") }.exceptionOrNull() is TagSelectionGone)
        assertEquals(1, saves)
    }

    @Test fun aRenameNeedsFreshConsentEvenWhenTheCountStaysTheSame() = runBlocking {
        val session = session()
        memory.saveLocal(listOf(tagPlant(1, ""","tags":["Old"]""")))
        val opened = session.load("en").renameTargets("Old")
        memory.saveLocal(listOf(tagPlant(1), tagPlant(2, ""","tags":["Old"]""")))
        suspend fun rename(targets: List<String>) = session.save("Old", "New", emptySet(), "en", targets)
        val changed = runCatching { rename(opened) }.exceptionOrNull() as TagChanged
        memory.saveLocal(listOf(tagPlant(2, ""","tags":["OLD"]""")))
        val again = runCatching { rename(changed.targets) }.exceptionOrNull() as TagChanged
        assertEquals(0, saves)
        assertEquals(TagMessage.Renamed, rename(again.targets).message)
        assertEquals(1, saves)
    }

    @Test fun noPartialSaveAfterSelectionWasDeletedAndNoWriteAfterOwnerChanged() = runBlocking {
        memory.saveLocal(listOf(tagPlant(1), tagPlant(2)))
        assertEquals(2, session().load("en").activePlants.size)
        memory.saveLocal(listOf(tagPlant(2, ""","deletedAt":"2026-06-03T00:00:00Z" """)))
        assertTrue(runCatching { session().save(null,"Rare",setOf(tagId(1),tagId(2)),"en") }.exceptionOrNull() is TagSelectionGone)
        current = false
        assertTrue(runCatching { session().save(null,"Rare",setOf(tagId(1)),"en") }.isFailure)
        assertEquals(0, saves)
        assertEquals(0, notified)
        assertTrue(memory.list(space,"plants").none { "tags" in it.data })
    }

    @Test fun aViewerAndAHelperCannotReadOrWriteEvenThroughDirectCalls() = runBlocking {
        memory.saveLocal(listOf(tagPlant(1)))
        for (role in listOf(CollectionRole.Viewer, CollectionRole.Helper)) {
            val session = session(ActiveRecords(login = Login("synthetic"), role = role))
            assertTrue(runCatching { session.load("en") }.isFailure)
            assertTrue(runCatching { session.save(null, "rare", setOf(tagId(1)), "en") }.isFailure)
        }
        assertEquals(0, saves)
    }
}
