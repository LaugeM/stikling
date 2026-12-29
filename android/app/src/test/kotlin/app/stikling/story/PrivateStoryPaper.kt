package app.stikling.story

import app.stikling.StiklingApplication
import app.stikling.core.plants.PlantHistoryPages
import app.stikling.core.settings.DateStyle
import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.RecordSpace
import kotlinx.coroutines.runBlocking
import kotlinx.datetime.TimeZone

/** Use a genuinely sold child. Check the entire projection shared by print and preview, not just visible lazy rows. */
internal fun checkPrivateStoryPaper(app: StiklingApplication, space: RecordSpace, parent: String) = runBlocking {
    val store = app.records.open()
    val child = "abcd0018-0000-4000-8000-000000000033"
    val sold = RawRecord.read(space, "plants",
        """{"id":"$child","parentPlantId":"$parent","nickname":"Sold fern child","status":"Sold","leftTo":"Private recipient","soldPrice":654321,"pricePaid":987654}""")
    store.saveLocal(listOf(sold))
    val source = requireNotNull(PlantHistoryPages(store,space,TimeZone.UTC).story(parent,"en"))
    val paper = source.paper(source.firstChoice().copy(showOffspring=true))
    assertNoPrivateStoryLines(paper, paper.lines(app.resources, StoryDates("en", DateStyle.DayFirst)), child)
}
