package app.stikling.core.wishes

import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.RecordOwner
import app.stikling.core.storage.RecordSpace
import kotlin.test.Test
import kotlin.test.assertEquals

/** The wishes the plant list's search asks for, as the web's WishSearch.OpenWishes finds them. */
class WishSearchTest {
    private val space = RecordSpace(RecordOwner.Collection, "00000000-0000-4000-8000-000000000000")
    private val labels = WishFallbacks("Unnamed wish", "Name lost")
    private fun id(n: Int) = "abcdef00-1234-4567-89ab-" + n.toString().padStart(12, '0')
    private fun wish(n: Int, fields: String) = RawRecord.read(space, "wishes", """{"id":"${id(n)}"$fields}""")

    private fun search(wishes: List<RawRecord>, text: String?, language: String = "en") =
        WishSearch.openWishes(wishes, text, WishNames.None, labels, language)

    private val wishes = listOf(
        // The ones the person still wants
        wish(1, ""","name":"Fern one""""),
        wish(2, ""","genus":"Monstera","species":"deliciosa""""),
        wish(3, ""","name":"Zebra fern""""),
        // The ones the search leaves out
        wish(4, ""","name":"Fern got","gotOn":"2026-02-01""""),
        wish(5, ""","name":"Fern gone","deletedAt":"2026-03-01T10:00:00Z""""),
    )

    @Test fun findsOnlyTheOpenWishesThatHoldEveryWordTyped() {
        assertEquals(listOf(id(1), id(3)), search(wishes, "fern").map { it.id })
        assertEquals(listOf(id(1)), search(wishes, "fern one").map { it.id })
        assertEquals(listOf(id(2)), search(wishes, "monstera deliciosa").map { it.id })
        assertEquals(listOf(id(2)), search(wishes, "Monstera DELICIOSA").map { it.id })
        assertEquals(emptyList(), search(wishes, "fern mint").map { it.id })
        assertEquals(emptyList(), search(wishes, "deliciosa fern").map { it.id })
    }

    @Test fun nothingTypedFindsNothing() {
        for (text in listOf(null, "", "   ")) assertEquals(emptyList(), search(wishes, text).map { it.id })
    }

    @Test fun theNameShownIsSortedAndABotanicalOneIsMarkedForItalics() {
        val found = search(wishes, "e")
        assertEquals(listOf("Fern one", "Monstera deliciosa", "Zebra fern"), found.map { it.name })
        assertEquals(listOf(false, true, false), found.map { it.botanical })
    }

    @Test fun onlyTheNamesAreSearchedAndAWishWithNoNameAtAllIsStillShown() {
        val unnamed = listOf(wish(6, ""","notes":"from the plant fair""""), wish(7, ""","genus":"Monstera""""))
        assertEquals(listOf("Monstera"), search(unnamed, "monstera").map { it.name })
        assertEquals(emptyList(), search(unnamed, "fair").map { it.id })
    }
}
