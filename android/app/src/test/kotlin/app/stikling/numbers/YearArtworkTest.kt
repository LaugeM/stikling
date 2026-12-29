package app.stikling.numbers

import android.graphics.Bitmap
import android.graphics.Color
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import app.stikling.ActiveRecords
import app.stikling.StiklingApplication
import app.stikling.core.stats.*
import app.stikling.core.sync.PhotoSize
import java.io.ByteArrayOutputStream
import java.util.zip.ZipFile
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[34])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class YearArtworkTest {
    private val app get() = ApplicationProvider.getApplicationContext<Context>() as StiklingApplication
    private val photoId="00000000-0000-4000-8000-000000000057"
    private val words = YearCardWords("title","Synthetic 2026",null,listOf(YearFigure(2,"plants")), "Two plants.")
    private fun fixture(): ByteArray {
        val picture=Bitmap.createBitmap(64,64,Bitmap.Config.ARGB_8888)
        return try {
            picture.eraseColor(Color.RED)
            ByteArrayOutputStream().use { out -> picture.compress(Bitmap.CompressFormat.PNG,100,out);out.toByteArray() }
        } finally { picture.recycle() }
    }

    @Test fun ownPhotoIsDrawnAndMissingPhotoIsReportedWithoutNetwork(): Unit=runBlocking {
        val owner=ActiveRecords()
        app.media.putFetchedPhoto(owner.space,photoId,PhotoSize.Thumbnail,fixture())
        val access=YearMediaAccess(app,owner,{owner})
        val image=drawYearArtwork(YearArtwork(words,listOf(YearPhoto(photoId)),YearCardFormat.Square),432,access::photo)
        try {
            assertEquals(432,image.bitmap.width);assertEquals(432,image.bitmap.height)
            assertEquals(0,image.missing)
            assertTrue(Color.red(image.bitmap.getPixel(110,110))>220)
        } finally { image.bitmap.recycle() }
        val absent=drawYearArtwork(YearArtwork(words,listOf(YearPhoto("00000000-0000-4000-8000-000000000058")),YearCardFormat.Story),432,access::photo)
        try { assertEquals(1,absent.missing) } finally { absent.bitmap.recycle() }
    }

    @Test fun onlyIncludedCardsAreFilesAndShareGrantsOnlyThoseUris(): Unit=runBlocking {
        val owner=ActiveRecords()
        val files=YearFiles(YearMediaAccess(app,owner,{owner}))
        val cards=listOf(words,words.copy(id="plants-added"),words.copy(id="collage"))
        val chosen=includedYearCards(cards.map { it.id },setOf("plants-added"))
        val rendered=files.images(2026,cards.filter { it.id in chosen }.map { YearArtwork(it,emptyList(),YearCardFormat.Square) })
        assertEquals(listOf("stikling-2026-title.jpg","stikling-2026-collage.jpg"),rendered.map { it.name })
        ZipFile(files.archive(2026,rendered)).use { zip ->
            assertEquals(rendered.map { it.name },zip.entries().toList().map { it.name })
        }
        val intent=yearShareIntent(app,rendered,"image/jpeg")
        assertEquals(android.content.Intent.ACTION_SEND_MULTIPLE,intent.action)
        assertEquals(2,intent.clipData!!.itemCount)
        assertTrue(intent.flags and android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION != 0)
        rendered.first().parentFile!!.deleteRecursively()
    }

    @Test fun changedOwnerCannotStartAnExportEvenWithAlreadySelectedPhotos(): Unit=runBlocking {
        val owner=ActiveRecords()
        val access=YearMediaAccess(app,owner,{null})
        assertTrue(runCatching { YearFiles(access).images(2026,listOf(YearArtwork(words,emptyList(),YearCardFormat.Square))) }.isFailure)
    }

    @Test fun durablePickerPayloadSurvivesFreshStoreAndRejectsChangedContentBeforeOpeningDestination(): Unit=runBlocking {
        val root=kotlin.io.path.createTempDirectory("year-save-test").toFile()
        try {
            val files=java.io.File(root,"files").apply { mkdir() }
            val cache=java.io.File(root,"cache").apply { mkdir() }
            val folder=java.io.File(cache,"year-cards/source").apply { mkdirs() }
            val content=byteArrayOf(4,17,99)
            val source=java.io.File(folder,"stikling-2026-title.jpg").apply { writeBytes(content) }
            val owner="a".repeat(64);val deck="b".repeat(64);val photos="c".repeat(64)
            val ticket=YearPendingStore(files,cache).preparePayload(source,owner,deck,photos,{})
            source.delete()
            val restored=YearSaveTicket.restore(ticket.saved())!!
            val restarted=YearPendingStore(files,cache)
            var opened=0
            assertTrue(runCatching { restarted.writePayload(restored,"d".repeat(64),deck,photos,{}) {
                opened++;ByteArrayOutputStream()
            } }.isFailure)
            assertEquals(0,opened)
            val output=ByteArrayOutputStream()
            restarted.writePayload(restored,owner,deck,photos,{}) { opened++;output }
            assertArrayEquals(content,output.toByteArray())
            assertEquals(1,opened)
            restarted.remove(restored)
            assertTrue(runCatching { restarted.writePayload(restored,owner,deck,photos,{}) { opened++;ByteArrayOutputStream() } }.isFailure)
            assertEquals(1,opened)
        } finally { root.deleteRecursively() }
    }

    @Test fun blackAndWhiteYuvConversionMatchesTheVideoFormat() {
        val output=ByteArray(6)
        yearYuv420(IntArray(4){Color.BLACK},2,2,true,output)
        assertEquals(listOf(16,16,16,16,128,128),output.map { it.toInt() and 255 })
        yearYuv420(IntArray(4){Color.WHITE},2,2,false,output)
        assertEquals(listOf(235,235,235,235,128,128),output.map { it.toInt() and 255 })
    }
}
