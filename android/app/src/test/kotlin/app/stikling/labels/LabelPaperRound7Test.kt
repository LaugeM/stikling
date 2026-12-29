package app.stikling.labels

import app.stikling.core.labels.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class) @Config(sdk=[34]) @GraphicsMode(GraphicsMode.Mode.NATIVE)
class LabelPaperRound7Test{
    val id="abcdef00-1234-4567-89ab-cdef01234567"
    private val item=LabelItem(id,true,"17","Hoya",null,null,LabelRoutes.forId(id))
    @Test fun lastA4StickerThenNewSheet(){
        val p=LabelPrint(listOf(item,item),LabelChoices(tab=LabelTab.Sheet,layout=LabelLayout.Stickers),21)
        assertEquals(0,p.cell(0).page);assertEquals(139.33f,p.cell(0).x,.01f);assertEquals(243.75f,p.cell(0).y,.01f)
        assertEquals(PrintCell(1,7.25f,15.15f),p.cell(1))
    }
    @Test fun lastLetterStickerThenNewSheet(){
        val p=LabelPrint(listOf(item,item),LabelChoices(tab=LabelTab.Sheet,layout=LabelLayout.Stickers,paper=LabelPaper.Letter),30)
        assertEquals(0,p.cell(0).page);assertEquals(1,p.cell(1).page);assertEquals(12.7f,p.cell(1).y,.01f)
    }
    @Test fun pngHasPhysicalRollProportionsAndRealInk(){
        val p=LabelPrint(listOf(item),LabelChoices(tab=LabelTab.App),1)
        val bmp=p.bitmap(item)
        assertEquals(480,bmp.width);assertEquals(144,bmp.height)
        assertTrue((0 until bmp.height).any{y->(0 until bmp.width).any{x->bmp.getPixel(x,y)==android.graphics.Color.BLACK}})
    }
    @Test fun matrixHasVersionThreeFinderAndDoesNotTruncateInvalidPayloads(){
        val m=LabelMatrix.make(item.link);assertEquals(29,m.size)
        assertTrue(m[0][0]);assertFalse(m[1][1]);assertTrue(m[2][2]);assertTrue(m[22][22])
        assertTrue(runCatching{LabelMatrix.make("a".repeat(90))}.isFailure)
    }
}
