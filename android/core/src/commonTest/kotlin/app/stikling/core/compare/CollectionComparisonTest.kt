package app.stikling.core.compare

import app.stikling.core.dictionary.DictionaryPage
import app.stikling.core.dictionary.dictionaryAt
import app.stikling.core.dictionary.path
import app.stikling.core.storage.MainSpaces
import app.stikling.core.storage.RawRecord
import app.stikling.core.sync.CollectionRole
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class CollectionComparisonTest {
    @Test fun anExactNicknameKeepsItsPlaceAndAnOfferedExactPlantWinsOverAClosePlant() {
        val space = MainSpaces.collection
        fun row(kind: String, n: Int, fields: String) = RawRecord.read(space, kind,
            """{"id":"10000000-0000-4000-8000-${n.toString().padStart(12, '0')}",$fields}""")
        val wish1 = row("wishes", 1, """"name":"Synthetic mint"""")
        val wish2 = row("wishes", 2, """"genus":"Mentha","species":"aquatica"""")
        val notOffered = row("plants", 3, """"genus":"Hoya","species":"carnosa","cultivar":"Cloud"""")
        val offered = row("plants", 4, """"genus":"Hoya","species":"carnosa","cultivar":"Cloud","SPARE":"0"""")
        val near = row("plants", 5, """"genus":"Hoya","species":"carnosa","cultivar":"Fog","spare":"UpForSwap"""")
        val all = MyCompareList(space, listOf(wish1, wish2, notOffered, offered, near), "en", CollectionRole.Editor)
        val mine = TheirPlant(CompareName("Synthetic mint", "Mentha", "aquatica"))
        val other = TheirPlant(CompareName("Synthetic blue"))
        val wish = CompareName("Synthetic cloud", "Hoya", "carnosa", "Cloud")
        val result = all.compare(TheirList(plants = listOf(mine, other), wishes = listOf(wish), wishlistShared = true))
        assertEquals(wish1.key.id, result.forYou.single().wishId)
        assertEquals(offered.key.id, result.forThem.single().id)
        assertTrue(result.forThem.single().cuttingsToSpare)
        assertEquals(listOf(other), result.more)
    }

    @Test fun punctuationInACultivarCannotBecomeAQueryOrAnotherForm() {
        val name = DictionaryPage.Cultivar("Mentha", "Mist?/|%3F", "aquatica")
        val route = name.path("water & glass")
        assertEquals(name to "water & glass", dictionaryAt(route.substringAfter(':')))
    }
}
