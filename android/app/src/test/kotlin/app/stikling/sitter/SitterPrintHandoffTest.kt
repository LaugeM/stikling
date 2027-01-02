package app.stikling.sitter

import android.content.Context
import android.graphics.Bitmap
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import android.print.PageRange
import android.print.PrintAttributes
import app.stikling.core.care.*
import app.stikling.core.model.Plant
import app.stikling.core.model.VisitPattern
import app.stikling.core.plantform.PlantFormUnits
import app.stikling.core.today.TodayData
import java.io.File
import java.util.Locale
import kotlinx.coroutines.*
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SitterPrintHandoffTest {
    @get:Rule val temp = TemporaryFolder()
    private val attrs = PrintAttributes.Builder().setMediaSize(PrintAttributes.MediaSize.ISO_A4)
        .setResolution(PrintAttributes.Resolution("test", "Test", 300, 300))
        .setMinMargins(PrintAttributes.Margins.NO_MARGINS).setColorMode(PrintAttributes.COLOR_MODE_MONOCHROME).build()
    private val ranges = arrayOf(PageRange(0, 0))
    private val sheet = SitterData(SitterChoices(), null, TodayData(), emptyMap(), emptySet())
    private fun dest(file: File) = ParcelFileDescriptor.open(file,
        ParcelFileDescriptor.MODE_READ_WRITE or ParcelFileDescriptor.MODE_TRUNCATE)
    private suspend fun CoroutineScope.queue() =
        SitterChoiceQueue(SitterChoiceJournal(temp.newFolder()), this) { true }.also {
            it.restore()
            assertTrue(it.loaded(Any(), 0, sheet))
        }

    private fun hide(q: SitterChoiceQueue) {
        q.choose("places", "false", sheet) { _, _ -> error("synthetic database is unavailable") }
        assertTrue(q.paper(sheet).choices.hidePlaces)
    }

    @Test fun hidingDuringAnAlreadyStartedRendererRejectsEvenItsLateCompletion() = runBlocking {
        val q = queue()
        val original = q.generation
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val target = temp.newFile()
        var done = 0; var cancelled = 0; var failed = 0
        val adapter = SitterPrintAdapter("Test sheet", temp.root, q.prints, { q.generation == original },
            render = { _, _, out, _ ->
                out.write("%PDF old synthetic room %%EOF".toByteArray())
                entered.complete(Unit)
                // Models a renderer which still answers after it was told to stop.
                withContext(NonCancellable) { release.await() }
                ranges
            }, scope = this)
        val started = adapter.write(attrs, ranges, dest(target), CancellationSignal(),
            { done++ }, { cancelled++ }, { failed++ })
        try {
            withTimeout(15_000) { entered.await() }
            assertEquals(0L, target.length()) // renderer only has its unlinked private descriptor
            hide(q)
        } finally { release.complete(Unit) }
        started.join()
        assertEquals(listOf(0, 1, 0), listOf(done, cancelled, failed))
        assertEquals(0L, target.length())
    }

    @Test fun hidingAfterAnOutputPrefixWasCopiedStillWithdrawsTheFileAndSuccessReceipt() = runBlocking {
        val q = queue()
        val original = q.generation
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val target = temp.newFile()
        var done = 0; var cancelled = 0; var failed = 0
        val adapter = SitterPrintAdapter("Test sheet", temp.root, q.prints, { q.generation == original },
            render = { _, _, out, _ -> out.write("%PDF synthetic".toByteArray()); ranges }, scope = this,
            copyBody = { _, out, _ ->
                out.write("%PDF incomplete prefix".toByteArray())
                entered.complete(Unit)
                withContext(NonCancellable) { release.await() }
                "%%EOF".toByteArray()
            })
        val started = adapter.write(attrs, ranges, dest(target), CancellationSignal(),
            { done++ }, { cancelled++ }, { failed++ })
        try {
            withTimeout(15_000) { entered.await() }
            assertTrue(target.length() > 0)
            hide(q)
        } finally { release.complete(Unit) }
        started.join()
        assertEquals(listOf(0, 1, 0), listOf(done, cancelled, failed))
        assertEquals(0L, target.length())
    }

    @Test fun anUnchangedSheetReallyDeliversTheSelectedPdfPageInAllThreeLayouts() = runBlocking {
        val context: Context = RuntimeEnvironment.getApplication()
        val words = SitterAndroidWords(context, Locale.UK, PlantFormUnits())
        val day = LocalDate(2026, 12, 20)
        val data = TodayData(plants = listOf(Plant("fern", nickname = "Synthetic fern")),
            stretches = listOf(AwayStretch("trip", LocalDate(2026, 12, 21), LocalDate(2026, 12, 25))))
        for (layout in SitterLayout.entries) {
            val page = SitterPageRules.build(sheet.copy(choices = SitterChoices(layout = layout, visits = VisitPattern.EveryDay),
                collection = data), day, TimeZone.UTC, words)
            // SDK 34 in Robolectric has no native PdfDocument writer. Check the real public rows and
            // spool a known one-page PDF here; SitterPlatformPrintTest also exercises the real writer.
            assertTrue(sitterPdfRows(page, words).flatten().any { "Synthetic fern" in it.text })
            val source = checkNotNull(SitterPrintHandoffTest::class.java.getResourceAsStream("/sitter/one-page.pdf")).use { it.readBytes() }
            assertTrue(source.size > 256) // both the streamed body and the held-back trailer are exercised
            val target = temp.newFile()
            val adapter = SitterPrintAdapter("Test sheet", temp.root, SitterPrints(), { true },
                render = { a, requested, out, check ->
                    assertEquals(attrs, a)
                    assertEquals(ranges.toList(), requested.toList())
                    check()
                    out.write(source)
                    ranges
                },
                scope = this)
            var delivered = emptyList<PageRange>()
            var cancelled = false; var failed = false
            adapter.write(attrs, ranges, dest(target), CancellationSignal(),
                { delivered = it.toList() }, { cancelled = true }, { failed = true }).join()
            assertFalse(cancelled)
            assertFalse(failed)
            assertEquals(ranges.toList(), delivered)
            val bytes = target.readBytes()
            assertArrayEquals(source, bytes)
            assertEquals("%PDF", bytes.decodeToString(0, 4))
            assertTrue(bytes.decodeToString(bytes.size - 20, bytes.size).contains("%%EOF"))
        }
    }
}

/** Capture the same typed rows as the PDF canvas, including the actual photo and column grouping. */
internal fun sitterPdfRows(page: SitterPage, words: SitterWords, photos: Map<String, Bitmap> = emptyMap()): List<List<PaperCell>> = buildList {
    drawSitterSheet(page, words, photos, object : SitterPaperRows {
        override val width = 545
        override fun freshPage() = Unit
        override fun row(cells: List<PaperCell>, size: Float, bold: Boolean, bordered: Boolean, weights: List<Float>) {
            add(cells)
        }
    })
}

internal fun sitterPdfText(page: SitterPage, words: SitterWords): String =
    sitterPdfRows(page, words).flatten().joinToString("\n") { it.text }
