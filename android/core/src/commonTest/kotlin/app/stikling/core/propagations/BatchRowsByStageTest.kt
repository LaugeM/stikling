package app.stikling.core.propagations

import app.stikling.core.today.TodayStore
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlin.test.Test
import kotlin.test.assertEquals

class BatchRowsByStageTest {
    private fun id(n: Int) = "fe190000-0000-4000-8000-" + n.toString().padStart(12, '0')

    private suspend fun batches(): PropagationList {
        val store = TodayStore(Json.parseToJsonElement("""{"propagations":[
            {"id":"${id(1)}","nickname":"Mint by sink","stage":"Started","startedOn":"2026-03-08","collectionNumber":"117a"},
            {"id":"${id(2)}","nickname":"Mint by bed","stage":"Started","startedOn":"2026-03-04","collectionNumber":"117b"},
            {"id":"${id(3)}","nickname":"Rose by sink","stage":"Rooting","startedOn":"2026-03-01"},
            {"id":"${id(4)}","nickname":"Mint trial","stage":"Rooting","startedOn":"2026-03-09","experiment":"Tray","collectionNumber":"117c"},
            {"id":"${id(5)}","nickname":"Early finish","stage":"Done","updatedAt":"2026-04-01T10:00:00Z"},
            {"id":"${id(6)}","nickname":"Late finish","stage":"Failed","updatedAt":"2026-04-02T10:00:00Z"},
            {"id":"${id(7)}","nickname":"Next stage","stage":"Future","startedOn":"2026-03-05"},
            {"id":"${id(8)}","nickname":"Mint not here","stage":"Started","deletedAt":"2026-04-01T10:00:00Z"}
        ]}""").jsonObject)
        return PropagationLoader(store, store.space, TimeZone.UTC).load(LocalDate(2026, 4, 5), "en")
    }

    @Test fun activeSectionsCountOnlyOrdinaryVisibleBatchesAndKeepTheOrderWhilePicking() = runTest {
        val list = batches()
        fun active(search: String = "") = BatchRows(list.filter(Progress.Active, search), Progress.Active, "en")
        val screen = active()
        val keys = listOf("experiment:Tray", id(4), "stage:Started", id(2), id(1), "stage:Rooting", id(3),
            "stage:unknown", id(7))
        assertEquals(keys, screen.items.map { it.key })
        assertEquals(keys.drop(1), screen.pickingItems.map { it.key })
        assertEquals(listOf(2, 1, 1), screen.items.filterIsInstance<BatchListItem.StageHeading>().map { it.count })

        val mint = active("MINT #117")
        assertEquals(keys.take(5), mint.items.map { it.key })
        assertEquals(listOf(2), mint.items.filterIsInstance<BatchListItem.StageHeading>().map { it.count })
        val one = active("sink #117")
        assertEquals(listOf("stage:Started", id(1)), one.items.map { it.key })
        assertEquals(1, one.items.filterIsInstance<BatchListItem.StageHeading>().single().count)
        assertEquals(emptyList(), active("nothing here").items)
        assertEquals(keys, active().items.map { it.key })
    }

    @Test fun allAndFinishedKeepTheWebOrderWithoutStageHeadings() = runTest {
        val list = batches()
        fun page(progress: Progress) = BatchRows(list.filter(progress), progress, "en")
        val all = page(Progress.All)
        val ordinary = listOf(3, 2, 7, 1, 6, 5).map(::id)
        assertEquals(listOf("experiment:Tray", id(4)) + ordinary, all.items.map { it.key })
        assertEquals(listOf(id(4)) + ordinary, all.pickingItems.map { it.key })
        assertEquals(listOf(id(6), id(5)), page(Progress.Finished).items.map { it.key })
    }
}
