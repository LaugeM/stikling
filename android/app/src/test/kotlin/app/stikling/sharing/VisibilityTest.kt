package app.stikling.sharing

import app.stikling.ActiveRecords
import app.stikling.account.Login
import app.stikling.core.storage.RawRecord
import app.stikling.core.sync.CollectionRole
import app.stikling.storage.contract.MemoryRecordStore
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.*
import org.junit.Test

class VisibilityTest {
    private val id = "77777777-1111-4444-aaaa-123456789abc"
    private val editor = ActiveRecords(Login(null), id, id, CollectionRole.Editor)
    private val row = RawRecord.read(editor.space, "plants",
        """{"id":"$id","nickname":"Small","futureField":33,"hiddenFromPublicPage":false}""")

    @Test fun onlyAnEditorCanHideTheVersionThatWasShown() = runBlocking {
        val store = MemoryRecordStore()
        store.saveLocal(listOf(row))
        var changes = 0
        suspend fun hide(owner: ActiveRecords) = setVisibility(store, owner, { true }, { changes++ }, row, false)
        for (role in listOf(CollectionRole.Helper, CollectionRole.Viewer)) {
            assertTrue(runCatching { hide(editor.copy(role = role)) }.isFailure)
        }
        hide(editor)
        val hidden = store.find(row.key)!!
        assertTrue(hidden.hidden())
        assertEquals(JsonPrimitive(33), hidden.data["futureField"])
        assertTrue(runCatching { hide(editor) }.isFailure)
        assertEquals(1, changes)
    }

    @Test fun hiddenSubjectsNeverMatchAnyPartAndTagsOnlySelectPlants() {
        val item = PublicItem(row, "Small", false, "Hoya", listOf("Trade"), true, emptyList())
        val tag = PageFilter("Tag", "trade")
        assertTrue(item.matches(tag))
        assertFalse(item.copy(propagation = true).matches(tag))
        val hidden = item.copy(row = RawRecord.read(editor.space, "plants", row.json.replace("false", "true")))
        for (filter in listOf(null, tag, PageFilter("Swap", null), PageFilter("Genus", "hoya"))) {
            assertTrue(item.matches(filter))
            assertFalse(hidden.matches(filter))
        }
    }
}
