package app.stikling.core.plants

import app.stikling.core.search.SearchLoader
import app.stikling.core.today.TodayStore
import kotlin.test.*
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.*

/** A tag's count in the search and the plants on its page. */
class TaggedPlantsTest {
    private fun id(n: Int) = "abcdef00-1234-4567-89ab-" + n.toString().padStart(12, '0')

    private suspend fun countAndPage(plants: String): Pair<String?, Set<String>> {
        // The fake store allows one read of each kind, so each side gets its own
        fun store() = TodayStore(Json.parseToJsonElement("""{"plants":[$plants]}""").jsonObject)
        val searched = store()
        val index = SearchLoader(searched, searched.space, TimeZone.UTC).load("en").index
        val count = index.find("gift").tags.singleOrNull()?.meta
        val shown = store()
        val page = PlantReader(shown, shown.space, TimeZone.UTC).loadTagged("Gift", "en").map { it.plant.id }
        return count to page.toSet()
    }

    @Test
    fun thePageListsThePlantsTheCountIsMadeOf() = runTest {
        val (count, page) = countAndPage("""
            {"id":"${id(1)}","tags":["Gift"]},
            {"id":"${id(2)}","tags":[" gift "],"livesElsewhere":true,"livesWith":"Grandma"},
            {"id":"${id(3)}","tags":["GIFT","gift"],"status":"Died"},
            {"id":"${id(4)}","tags":["Gift"],"deletedAt":"2026-12-10T10:00:00Z"},
            {"id":"${id(5)}","tags":["Other"]}
        """)
        assertEquals("3 plants", count)
        assertEquals(setOf(id(1), id(2), id(3)), page)
    }

    @Test
    fun deletedInASecondSpellingIsDeletedForBoth() = runTest {
        val (count, page) = countAndPage("""
            {"id":"${id(1)}","tags":["Gift"]},
            {"id":"${id(2)}","tags":["Gift"],"deletedAt":null,"DeletedAt":"2026-12-10T10:00:00Z"}
        """)
        assertEquals("1 plant", count)
        assertEquals(setOf(id(1)), page)
    }
}
