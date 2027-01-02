package app.stikling.core.dictionary

import kotlin.test.Test
import kotlin.test.assertEquals

class DictionaryPathTest {
    @Test fun aPageKeepsItsIdAndTheWordsTypedForItTravelWithIt() {
        assertEquals("dictionary:group/Aroids", DictionaryPage.Group(DictionaryGroup.Aroids).path(""))
        assertEquals("dictionary:species/Hoya/carnosa", DictionaryPage.Species("Hoya", "carnosa").path(""))
        val path = DictionaryPage.Index.path("zinc & 17/%  ")
        assertEquals(DictionaryPage.Index to "zinc & 17/%  ", dictionaryAt(path.substringAfter(':')))
        // A slash or a bar would be read as part of the page's own id
        assertEquals(DictionaryPage.Index to "a/b|c", dictionaryAt(DictionaryPage.Index.path("a/b|c").substringAfter(':')))
    }

    @Test fun aPathWithoutWordsOpensThePageItNames() {
        assertEquals(DictionaryPage.Species("Hoya", "carnosa") to "", dictionaryAt("species/Hoya/carnosa"))
        assertEquals(DictionaryPage.Index to "", dictionaryAt(""))
    }
}
