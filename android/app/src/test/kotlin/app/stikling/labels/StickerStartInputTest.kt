package app.stikling.labels

import app.stikling.core.labels.*
import org.junit.Assert.*
import org.junit.Test

class StickerStartInputTest {
    private val a4 = LabelChoices(tab = LabelTab.Sheet, layout = LabelLayout.Stickers)
    private val letter = a4.copy(paper = LabelPaper.Letter)
    private val id = "abcdef00-1234-4567-89ab-000000000001"
    private val item = LabelItem(id, true, "17", "Hoya", null, null, LabelRoutes.forId(id))

    @Test
    fun changingA4ToLetterKeepsTheFifthStickerInTheFieldAndPrintCell() {
        val state = StickerStartInput().edit("5", a4).forPaper(letter)
        assertTrue(state.valid(letter))
        assertEquals("5", state.text)
        assertEquals(5, state.start)
        assertEquals(2 to 2, letter.stickerCell(state.start))
        val first = LabelPrint(listOf(item), letter, state.start).cell(0)
        assertEquals(0, first.page)
        assertEquals(74.6125f, first.x, .01f)
        assertEquals(38.1f, first.y, .01f)
    }

    @Test
    fun movingFromFullyUsedLetterToA4ClampsBothVisibleAndPrintedCell() {
        val state = StickerStartInput().edit("30", letter).forPaper(a4)
        assertTrue(state.valid(a4))
        assertEquals("21", state.text)
        assertEquals(21, state.start)
        assertEquals(7 to 3, a4.stickerCell(state.start))
        val print = LabelPrint(listOf(item, item), a4, state.start)
        assertEquals(PrintCell(0, 139.33f, 243.75f), print.cell(0))
        assertEquals(PrintCell(1, 7.25f, 15.15f), print.cell(1))
    }

    @Test
    fun invalidInputBlocksOutputAndPaperChangeUsesLastValidCell() {
        val state = StickerStartInput().edit("5", a4).edit("", a4)
        assertFalse(state.valid(a4))
        assertEquals(StickerStartInput(5, "5"), state.forPaper(letter))
        assertFalse(state.edit("31", letter).valid(letter))
    }
}
