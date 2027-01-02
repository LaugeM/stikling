package app.stikling.core.dictionary

import app.stikling.core.names.EverydayNameBook
import app.stikling.core.names.EverydayNames
import app.stikling.core.names.NameSearchIndex
import app.stikling.core.names.NameSuggester
import app.stikling.core.names.NameSuggestion
import app.stikling.core.names.PlantDictionary
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class DictionarySearchTest {
    // A handful of genera, enough to see the groups and the names
    private val names = PlantDictionary.read("""{"genera":[
        {"name":"Monstera","family":"Araceae","species":["deliciosa","adansonii"]},
        {"name":"Begonia","family":"Begoniaceae","species":["rex"]},
        {"name":"Hoya","family":"Apocynaceae","species":["carnosa"]}]}""")
    private val everyday = EverydayNames.read("""{"language":"en","plants":[
        {"genus":"Monstera","species":"deliciosa","names":["Swiss cheese plant"],"common":true},
        {"genus":"Hoya","species":"carnosa","names":["Wax plant"]}]}""")
    private val browser = DictionaryBrowser(names, EverydayNameBook(listOf(everyday), "en"))
    private val suggester = NameSuggester(names, emptyList(), NameSearchIndex(names, listOf(everyday), "en"))

    // The groups are looked for by their name in the app's language and in English
    private val labels = mapOf(
        DictionaryGroup.Aroids to listOf("Aroider", "Aroids"),
        DictionaryGroup.PrayerPlants to listOf("Bedeplanter", "Prayer plants"),
        DictionaryGroup.Begonias to listOf("Begonier", "Begonias"),
        DictionaryGroup.Carnivorous to listOf("Kødædende planter", "Carnivorous plants"),
        DictionaryGroup.Cacti to listOf("Kaktus", "Cacti"),
        DictionaryGroup.Succulents to listOf("Sukkulenter", "Succulents"),
        DictionaryGroup.Orchids to listOf("Orkidéer", "Orchids"),
        DictionaryGroup.Bromeliads to listOf("Bromelier", "Bromeliads"),
        DictionaryGroup.Other to listOf("Andre stueplanter", "Other houseplants"),
    )

    private val hoya = DictionaryHit(NameSuggestion("Hoya", "carnosa", null, everyday = "Wax plant"),
        DictionaryPage.Species("Hoya", "carnosa"))

    @Test fun groupsComeInTheOrderTheyAreShownAndTheNamesWithThem() {
        val found = browser.search("pl", suggester) { labels[it].orEmpty() }
        assertEquals(
            listOf(DictionaryGroup.PrayerPlants, DictionaryGroup.Carnivorous, DictionaryGroup.Other),
            found.groups.map { it.group },
        )
        assertTrue(found.names.isNotEmpty())
        // The rows shown are the first of each list, the groups filling up the room first
        assertEquals(found.groups.take(DictionarySearch.Rows), found.shownGroups)
        assertEquals(found.names.take(DictionarySearch.Rows - found.shownGroups.size), found.shownNames)
    }

    @Test fun bothLanguagesFindAGroupAndNothingTypedOrNoNameSearchFindsNothing() {
        assertEquals(listOf(DictionaryGroup.Aroids), browser.search("aroid", suggester) { labels[it].orEmpty() }.groups.map { it.group })
        assertEquals(listOf(DictionaryGroup.Aroids), browser.search("AROIDER", suggester) { labels[it].orEmpty() }.groups.map { it.group })
        assertEquals(listOf(DictionaryGroup.Other), browser.search("stueplanter", suggester) { labels[it].orEmpty() }.groups.map { it.group })
        assertEquals(DictionarySearch.Empty, browser.search("   ", suggester) { labels[it].orEmpty() })
        assertEquals(DictionarySearch.Empty, browser.search("aroid", null) { labels[it].orEmpty() })
        assertFalse(DictionarySearch.Empty.many)
    }

    @Test fun theUnfoldedRowsHoldEightTogetherTheGroupsFirst() {
        val groups = (0..4).map { GroupSummary(DictionaryGroup.entries[it], it + 1, it + 1) }
        val found = DictionarySearch(groups, List(12) { hoya })
        assertEquals(17, found.count)
        assertEquals(5, found.shownGroups.size)
        assertEquals(3, found.shownNames.size)
        assertFalse(found.many)
    }

    @Test fun aHundredNamesAreNotCountedAndMentionMany() {
        val hundred = DictionarySearch(emptyList(), List(DictionarySearch.Max) { hoya })
        assertTrue(hundred.many)
        assertEquals(DictionarySearch.Rows, hundred.shownNames.size)
        assertFalse(DictionarySearch(emptyList(), List(DictionarySearch.Max - 1) { hoya }).many)
    }
}
