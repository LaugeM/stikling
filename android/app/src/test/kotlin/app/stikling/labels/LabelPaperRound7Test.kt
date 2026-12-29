package app.stikling.labels

import app.stikling.core.labels.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class LabelPaperRound7Test {
    val id = "abcdef00-1234-4567-89ab-cdef01234567"
    private val item = LabelItem(id, true, "17", "Hoya", null, null, LabelRoutes.forId(id))

    @Test
    fun lastA4StickerThenNewSheet() {
        val p =
            LabelPrint(
                listOf(item, item),
                LabelChoices(tab = LabelTab.Sheet, layout = LabelLayout.Stickers),
                21,
            )
        assertEquals(0, p.cell(0).page)
        assertEquals(139.33f, p.cell(0).x, .01f)
        assertEquals(243.75f, p.cell(0).y, .01f)
        assertEquals(PrintCell(1, 7.25f, 15.15f), p.cell(1))
    }

    @Test
    fun lastLetterStickerThenNewSheet() {
        val p =
            LabelPrint(
                listOf(item, item),
                LabelChoices(
                    tab = LabelTab.Sheet,
                    layout = LabelLayout.Stickers,
                    paper = LabelPaper.Letter,
                ),
                30,
            )
        assertEquals(0, p.cell(0).page)
        assertEquals(1, p.cell(1).page)
        assertEquals(12.7f, p.cell(1).y, .01f)
    }

    @Test
    fun pngHasPhysicalRollProportionsAndRealInk() {
        val p = LabelPrint(listOf(item), LabelChoices(tab = LabelTab.App), 1)
        val bmp = p.bitmap(item)
        assertEquals(320, bmp.width)
        assertEquals(96, bmp.height)
        assertTrue(
            (0 until bmp.height).any { y ->
                (0 until bmp.width).any { x -> bmp.getPixel(x, y) == android.graphics.Color.BLACK }
            }
        )
    }

    @Test
    fun aLongNameKeepsItsProportionsAndStaysInsideTheLabel() {
        val name = "Alocasia lauterbachiana"
        val long = LabelItem(id, true, null, name, null, null, LabelRoutes.forId(id))
        for (tape in listOf(9, 12, 24)) {
            val p = LabelPrint(listOf(long), LabelChoices(tab = LabelTab.Tape, tapeMm = tape), 1)
            val scale = 20
            val bmp =
                android.graphics.Bitmap.createBitmap(
                    (p.width * scale).toInt(),
                    (p.height * scale).toInt(),
                    android.graphics.Bitmap.Config.ARGB_8888,
                )
            p.paint(android.graphics.Canvas(bmp).apply { scale(scale.toFloat(), scale.toFloat()) }, long)
            val ink =
                (0 until bmp.width).filter { x -> (0 until bmp.height).any { y -> bmp.getPixel(x, y) != 0 } }
            val rows =
                (0 until bmp.height).filter { y -> ink.any { x -> bmp.getPixel(x, y) != 0 } }
            assertTrue("$tape", ink.last() <= (p.width - p.shape.paddingMm) * scale + 1)
            // The same name drawn large, where rounding does not matter
            val large =
                android.graphics.Paint().apply {
                    textSize = 400f
                    typeface = android.graphics.Typeface.DEFAULT_BOLD
                }
            val bounds = android.graphics.Rect().also { large.getTextBounds(name, 0, name.length, it) }
            val drawn = (ink.last() - ink.first()).toDouble() / (rows.last() - rows.first())
            assertEquals("$tape", bounds.width().toDouble() / bounds.height(), drawn, .6)
        }
    }

    @Test
    fun pdfContainsOnlyRequestedPages() {
        val print =
            LabelPrint(
                listOf(item, item),
                LabelChoices(tab = LabelTab.Sheet, layout = LabelLayout.Stickers),
                21,
            )
        // Robolectric has no native PDF writer. Draw the same pages into a bitmap.
        val second = android.print.PageRange(1, 1)
        val bitmap = android.graphics.Bitmap.createBitmap(595, 842, android.graphics.Bitmap.Config.ARGB_8888)
        val done = print.drawPages(arrayOf(second), android.os.CancellationSignal()) { info, draw ->
            assertEquals(2, info.pageNumber)
            assertEquals(bitmap.width, info.pageWidth)
            assertEquals(bitmap.height, info.pageHeight)
            draw(android.graphics.Canvas(bitmap))
        }
        assertEquals(listOf(second), done)
        assertTrue((20..200).any { x -> (42..155).any { y -> bitmap.getPixel(x,y) != 0 } })
    }

    @Test
    fun sharesOnlyReadAccessToPrivatePicturesAndCleansUp() {
        app.stikling.photos.forgetFileProviderFolders()
        val context = org.robolectric.RuntimeEnvironment.getApplication()
        val parent = java.io.File(context.cacheDir, "label-pictures")
        val print = LabelPrint(listOf(item, item), LabelChoices(tab = LabelTab.App), 1)
        assertTrue(runCatching { print.pictures(context) { error("no provider") } }.isFailure)
        assertTrue(parent.listFiles()!!.isEmpty())
        val intent =
            print.pictures(context) {
                androidx.core.content.FileProvider.getUriForFile(
                    context,
                    context.packageName + ".photos",
                    it,
                )
            }
        assertEquals(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION, intent.flags)
        assertEquals(2, intent.clipData!!.itemCount)
        assertEquals("content", intent.clipData!!.getItemAt(0).uri.scheme)
        cleanLabelCopies(context.cacheDir)
        val directory = parent.listFiles()!!.single()
        // The URI path must remain valid after the accepted handoff, even after a process restart.
        assertTrue(LabelCopyCache(context.cacheDir).offer(directory, { true }) {
            assertEquals(2, intent.clipData!!.itemCount)
        })
        LabelCopyCache(context.cacheDir, "new-process").clean(System.currentTimeMillis() - 86_400_000L)
        assertTrue(directory.isDirectory)
        assertTrue(context.contentResolver.openInputStream(intent.clipData!!.getItemAt(0).uri)!!.use { it.read() } >= 0)
        assertTrue(directory.setLastModified(1L))
        cleanLabelCopies(context.cacheDir)
        assertFalse(directory.exists())
    }

    @Test
    fun matrixHasVersionThreeFinderAndDoesNotTruncateInvalidPayloads() {
        val m = LabelMatrix.make(item.link)
        assertEquals(29, m.size)
        assertTrue(m[0][0])
        assertFalse(m[1][1])
        assertTrue(m[2][2])
        assertTrue(m[22][22])
        assertTrue(runCatching { LabelMatrix.make("a".repeat(90)) }.isFailure)
    }
}
