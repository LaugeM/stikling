package app.stikling.story

import app.stikling.core.plants.StoryPaper
import org.junit.Assert.*

internal fun assertNoPrivateStoryLines(paper: StoryPaper, lines: List<PaperLine>, child: String) {
    assertEquals("Sold", paper.children.single { it.id == child }.status)
    val all = lines.joinToString("\n") { line ->
        when (line) {
            is PaperLine.Heading -> line.text
            is PaperLine.Words -> line.text
            is PaperLine.Pictures -> line.photos.joinToString { it.id + ":" + it.day }
        }
    }
    assertTrue("the off-screen child row is really present", "Sold fern child" in all)
    assertFalse("recipient on the printed paper", "Private recipient" in all)
    val digits = all.filter { it in '0'..'9' }
    for (privateAmount in listOf("987654","654321")) assertFalse("private amount on the paper",privateAmount in digits)
}
