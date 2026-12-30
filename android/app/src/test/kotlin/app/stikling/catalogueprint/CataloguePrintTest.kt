package app.stikling.catalogueprint

import android.graphics.Bitmap
import android.os.CancellationSignal
import android.print.PageRange
import android.graphics.Canvas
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
        // Robolectric has no PDF writer. Paint the adapter's pages on a reusable canvas.
        val paper = Bitmap.createBitmap(540, 780, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(paper)
        var finished = 0
        suspend fun draw(range: PageRange) = adapter.draw(540, 780, arrayOf(range), CancellationSignal(),
            start = { canvas }, finish = { finished++ })
        try {
            val pages = draw(PageRange.ALL_PAGES)
            assertTrue(pages.size > 10)
            assertEquals(pages.size, finished)
            assertEquals(300, reads)
            reads = 0
            assertEquals(listOf(PageRange(1, 1)), draw(PageRange(1, 1)))
            assertTrue(reads in 1..20)
        } finally { paper.recycle() }
    }
}
