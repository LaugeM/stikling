package app.stikling.catalogueprint

import android.graphics.Bitmap
import android.os.CancellationSignal
import android.print.PageRange
import android.print.PrintAttributes
import android.print.pdf.PrintedPdfDocument
import androidx.test.core.app.ApplicationProvider
import app.stikling.StiklingApplication
import app.stikling.core.media.MediaStore
import app.stikling.core.storage.MainSpaces
import app.stikling.core.storage.RecordSpace
import app.stikling.core.sync.PhotoSize
import java.io.ByteArrayOutputStream
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class CataloguePrintTest {
    @Test fun hundredsOfPhotosUseOnlyThumbnailsAndRespectPageRanges(): Unit = runBlocking {
        val app = ApplicationProvider.getApplicationContext<StiklingApplication>()
        val bitmap = Bitmap.createBitmap(640, 480, Bitmap.Config.ARGB_8888)
        val bytes = ByteArrayOutputStream().use { out ->
            bitmap.compress(Bitmap.CompressFormat.JPEG, 85, out)
            out.toByteArray()
        }
        bitmap.recycle()
        var reads = 0
        val media = object : MediaStore by app.media {
            override suspend fun photo(space: RecordSpace, id: String, size: PhotoSize): ByteArray {
                assertEquals(PhotoSize.Thumbnail, size)
                reads++
                return bytes
            }
        }
        val lines = List(300) { CataloguePaperLine.Row("photo-$it", "", null, "Plant $it", null, null, null, null, null) }
        val adapter = CataloguePrint(app, "Catalogue", lines, media, MainSpaces.collection, { true }, { true }, "Changed")
        val attrs = PrintAttributes.Builder().setMediaSize(PrintAttributes.MediaSize.ISO_A4)
            .setMinMargins(PrintAttributes.Margins.NO_MARGINS).build()
        val doc = PrintedPdfDocument(app, attrs)
        try {
            val pages = adapter.draw(doc, arrayOf(PageRange.ALL_PAGES), CancellationSignal())
            assertTrue(pages.size > 10)
            assertEquals(300, reads)
            ByteArrayOutputStream().use { out ->
                doc.writeTo(out)
                assertTrue(out.size() > 0)
            }
        } finally { doc.close() }
        reads = 0
        val selected = PrintedPdfDocument(app, attrs)
        try {
            assertEquals(listOf(PageRange(1, 1)), adapter.draw(selected, arrayOf(PageRange(1, 1)), CancellationSignal()))
            assertTrue(reads in 1..20)
        } finally { selected.close() }
    }
}
