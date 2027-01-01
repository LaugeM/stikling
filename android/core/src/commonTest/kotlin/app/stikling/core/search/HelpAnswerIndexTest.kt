package app.stikling.core.search

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class HelpAnswerIndexTest {
    private fun answer(id: String, q: String, body: String, topic: String = "rooms", title: String = "Rooms") =
        HelpAnswer(topic, title, "A short introduction.", "Getting started", id, q, body)

    @Test fun englishQuestionOpensTheExactTopicAndEntryNotItsSibling() {
        val wanted = answer("shelf-photo", "How do I take a shelf photo?", "Open the shelf, then Photo.")
        val other = answer("feed", "How much feed?", "Open the product.")
        val match = HelpAnswerIndex(listOf(other, wanted)).search("take shelf photo")
        assertEquals(listOf("rooms" to "shelf-photo"), match.preview.map { it.row.topicId to it.row.id })
        assertTrue(match.preview.single().questionMarks().isNotEmpty())
        assertTrue(match.preview.single().snippet().ranges.isNotEmpty())
    }

    @Test fun danishWordsAndTheirEnglishSynonymsFindTheDanishAnswer() {
        val one = answer("work", "Hvor stort er rummet?", "Se rummet her.", title = "Rum")
        val two = answer("plante", "Hvordan måler jeg højden?", "Mål fra jorden.", "plants", "Planter")
        val index = HelpAnswerIndex(listOf(two, one))
        for (q in listOf("room", "rum", "rummet")) {
            val result = index.search(q)
            assertEquals("rooms", result.topic?.topicId)
            assertEquals("Hvor stort er rummet?", result.preview.single().row.question)
        }
        assertEquals("plante", index.search("hojden").preview.single().row.id)
    }

    @Test fun aWordThatOnlyMatchesTheHeadingDoesNotBeatAnAnswerAndPreviewEndsAtThree() {
        val heading = answer("heading", "What grows here?", "On the shelf.")
        val first = answer("b", "Where is my room?", "In the map.", "maps", "Map")
        val second = first.copy(id = "a")
        val third = first.copy(id = "d")
        val result = HelpAnswerIndex(listOf(heading, first, second, third)).search("room")
        assertEquals(listOf("b", "a", "d"), result.preview.map { it.row.id })
        assertEquals(listOf("b", "a", "d", "heading"), result.hits.map { it.row.id })
        assertEquals("rooms", result.topic?.topicId)
    }

    @Test fun aLateAnswerMatchIsVisibleInTheSnippet() {
        val text = "This is a very long introduction. ".repeat(9) + "Find the wishlist again."
        val hit = HelpAnswerIndex(listOf(answer("details", "Details", text))).search("wish").preview.single()
        val snippet = hit.snippet()
        assertTrue(snippet.text.startsWith("…"))
        assertTrue(snippet.text.contains("wishlist"))
        assertEquals("wishlist", snippet.ranges.single().let { snippet.text.substring(it.start, it.start + it.length) })
    }

    @Test fun foldedDanishWordsUseTheSameStopWordLookupAsTheWeb() {
        val shelf = answer("shelf", "Skud på hylden", "Læs om skud.")
        val other = answer("garden", "Skud i haven", "Læs om skud.")
        val index = HelpAnswerIndex(listOf(other, shelf))
        for (q in listOf("skud på", "skud pa"))
            assertEquals(listOf("shelf"), index.search(q).hits.map { it.row.id })
    }

    @Test fun blankPunctuationAndAnyMissingKeywordLeaveNoHelpGroup() {
        val index = HelpAnswerIndex(listOf(answer("leaf", "How are the leaves?", "The leaves are green.")))
        for (q in listOf("", "   ", "?!", "xyzzy", "green xyzzy")) {
            assertTrue(index.search(q).isEmpty)
            assertTrue(index.search(q).hits.isEmpty())
        }
        assertFalse(index.search("how are the green leaves").isEmpty)
    }
}
