package app.stikling.sharing

import app.stikling.core.storage.MainSpaces
import app.stikling.core.storage.RawRecord
import org.junit.Assert.*
import org.junit.Test

class PublicTagPreviewTest {
    @Test fun aTagPagePreviewsEverySpellingThePublishedPageShows() {
        val row = RawRecord.read(MainSpaces.collection, "plants",
            """{"id":"00000000-0000-4000-8000-000000000057"}""")
        fun plant(vararg tags: String) = PublicItem(row, "Mint", false, null, tags.toList(), false, emptyList())
        val filter = PageFilter("Tag", "For swap")
        assertTrue(plant(" for   SWAP ").matches(filter))
        assertTrue(plant("For swap").matches(PageFilter("Tag", "  For  swap ")))
        assertFalse(plant("For swapping").matches(filter))
        assertFalse(plant("For swap").copy(propagation = true).matches(filter))
    }
}
