package app.stikling.scan

import app.stikling.core.labels.LabelRoutes
import app.stikling.core.storage.MainSpaces
import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.RecordOwner
import app.stikling.core.storage.RecordSpace
import app.stikling.labels.LabelMatrix
import app.stikling.storage.contract.MemoryRecordStore
import app.stikling.today.TodayRecords.id
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class LabelReadTest {
    private val store = MemoryRecordStore()
    private val space = MainSpaces.collection
    private val link = LabelRoutes.forId(id(1))

    @Test
    fun readsTheMatrixPrintedByTheAndroidApp() {
        val matrix = LabelMatrix.make(link)
        val width = (matrix.size + 8) * 5
        val y = ByteArray(width * width) { i ->
            val dark = matrix.getOrNull(i / width / 5 - 4)?.getOrNull(i % width / 5 - 4)
            if (dark == true) 0 else -1
        }
        assertEquals(link, LabelDecoder().decode(y, width, width))
    }

    @Test
    fun onlyInternalLabelAndProfileRoutes() {
        for (text in listOf(
            "https://example.org/l/${id(1)}", "https://stikling.app.example.org/plants/${id(1)}",
            "https://stikling.app@example.org/l/${id(1)}", "https://example.org@stikling.app/l/${id(1)}",
            "https://stikling.app/received/${id(1)}", "https://stikling.app/l/bad", "not a URL",
            "javascript:alert(1)", "https://stikling.app/l/${id(1)}/more", id(1),
        )) assertNull(text, labelPath(text))
    }

    @Test
    fun looksOnlyInTheActiveCollectionAndRespectsTheKindInOlderLinks() = runBlocking {
        val path = checkNotNull(labelPath(link))
        assertEquals(LabelResult.Missing, findLabel(store, space, path))
        val row = """{"id":"${id(1)}"}"""
        store.saveLocal(listOf(RawRecord.read(space, "propagations", row)))
        assertEquals(LabelResult.Open("propagation:${id(1)}"), findLabel(store, space, path))
        val other = RecordSpace(RecordOwner.Collection, id(2))
        assertEquals(LabelResult.Missing, findLabel(store, other, path))
        val plants = checkNotNull(labelPath("https://stikling.app/plants/${id(1)}"))
        assertEquals(LabelResult.Missing, findLabel(store, space, plants))
        store.saveLocal(listOf(RawRecord.read(space, "plants", row)))
        assertEquals(LabelResult.Open("plant:${id(1)}"), findLabel(store, space, path))
        val batches = checkNotNull(labelPath("https://stikling.app/propagations/${id(1)}"))
        assertEquals(LabelResult.Open("propagation:${id(1)}"), findLabel(store, space, batches))
    }

    @Test
    fun aRemovedRecordHasItsOwnMessage() = runBlocking {
        for (kind in listOf("plants", "propagations")) {
            val store = MemoryRecordStore()
            store.saveLocal(listOf(RawRecord.read(space, kind,
                """{"id":"${id(1)}","deletedAt":"2026-01-03T10:00:00Z"}""")))
            assertEquals(LabelResult.Removed, findLabel(store, space, checkNotNull(labelPath(link))))
        }
    }
}
