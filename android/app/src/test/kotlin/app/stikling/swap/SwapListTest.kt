package app.stikling.swap

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import app.stikling.core.model.RecordReader
import app.stikling.core.names.EverydayNameBook
import app.stikling.core.storage.MainSpaces
import app.stikling.core.storage.RawRecord
import app.stikling.core.swap.loadSwap
import app.stikling.storage.contract.MemoryRecordStore
import kotlinx.coroutines.runBlocking
import kotlinx.datetime.TimeZone
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "en-rGB")
class SwapListTest {
    private val space = MainSpaces.collection
    private val store = MemoryRecordStore()
    private fun id(n: Int) = "00000000-0000-4000-8000-" + n.toString().padStart(12, '0')
    private fun row(kind: String, n: Int, fields: String) =
        RawRecord.read(space, kind, """{"id":"${id(n)}",$fields}""")
    private suspend fun list() = loadSwap(store, space, RecordReader(TimeZone.UTC), EverydayNameBook(emptyList(), "en"), "en")
    private val res get() = ApplicationProvider.getApplicationContext<Context>().resources

    @Test fun sharingStartsPrivateAndOnlyTextCanIncludeReservations() = runBlocking {
        store.saveLocal(listOf(
            row("plants", 1, """"genus":"Hoya","nickname":"Private","spare":"UpForSwap","notes":"SECRET","price":555,"collectionNumber":"12""""),
            row("plants", 2, """"genus":"Aloe","spare":"CuttingsToSpare""""),
            row("plants", 3, """"genus":"Gone","spare":"UpForSwap","status":"Sold""""),
            row("propagations", 4, """"genus":"Mint","stage":"Rooting","spareCount":5,"initialCount":4,"failedCount":1"""),
            row("promises", 5, """"of":"Plant","subjectId":"${id(2)}","state":"Reserved","to":"Anne","price":25.5"""),
            row("promises", 6, """"of":"Propagation","subjectId":"${id(4)}","state":"Reserved","count":2,"to":"Bo","price":42"""),
        ))
        val shown = list()
        assertEquals(3, shown.rows.size)
        val plain = res.swapText(shown, false, false, false)
        assertEquals("Available for swap\n\nCuttings\nMint ×1, rooting\n\nPlants\n#12 Hoya", plain)
        val detailed = res.swapText(shown, true, true, true)
        assertTrue(detailed.contains("Anne (25.5)"))
        assertTrue(detailed.contains("Bo (42)"))
        assertTrue(detailed.contains("Hoya \"Private\""))
        assertFalse(detailed.contains("SECRET"))
        assertFalse(detailed.contains("555"))
        val pictures = shown.pictures("Unnamed", false)
        assertEquals(listOf("Mint", "#12 Hoya"), pictures.map { it.name })
        assertTrue(pictures.all { it.details.isEmpty() })
        assertEquals(plain, res.swapText(shown, false, false, false))
    }

    @Test fun plantCanKeepItsOwnPropagationCover() = runBlocking {
        store.saveLocal(listOf(
            row("plants", 1, """"genus":"Mint","spare":"UpForSwap","fromPropagationId":"${id(2)}","coverPhotoId":"${id(3)}""""),
            row("photos", 3, """"subjectType":"Propagation","subjectId":"${id(2)}""""),
        ))
        assertEquals(id(3), list().pictures("Unnamed", false).single().cover?.id)
    }

    @Test fun referencePhotosAndFullyReservedCuttingsStayOffThePictures() = runBlocking {
        store.saveLocal(listOf(
            row("plants", 1, """"nickname":"One","spare":"UpForSwap","coverPhotoId":"${id(3)}""""),
            row("plants", 2, """"nickname":"Two","spare":"UpForSwap","coverPhotoId":"${id(4)}""""),
            row("photos", 3, """"subjectId":"${id(1)}","isReference":true"""),
            row("photos", 4, """"subjectId":"${id(1)}""""),
            row("propagations", 5, """"nickname":"All gone","spareCount":1,"initialCount":1"""),
            row("promises", 6, """"of":"Propagation","subjectId":"${id(5)}","state":"Reserved","to":"Jo""""),
            row("plants", 7, """"nickname":"Old","tags":["For swap"]"""),
        ))
        val shown = list()
        assertEquals(id(7), shown.tagged.single().key.id)
        assertEquals(0, shown.rows.first().count)
        assertEquals(listOf(null, null), shown.pictures("Unnamed", true).map { it.cover })
        assertFalse(res.swapText(shown, true, false, true).contains("All gone"))
    }
}
