package app.stikling.core.care

import app.stikling.core.goldenVectors
import app.stikling.core.storage.*
import app.stikling.core.sync.CollectionRole
import app.stikling.core.today.TodayStore
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.*
import kotlin.test.*

/** Run raw web records all the way through the page, including its locale and collection reader. */
class SitterReviewTest {
    private val zone = TimeZone.UTC
    private fun words(locale: String) = object : SitterWords {
        override val language = locale
        override val inches = false
        override fun text(resource: String, vararg args: String) = resource
        override fun count(resource: String, quantity: Int) = resource
        override fun day(date: LocalDate, long: Boolean) = date.toString()
        override fun length(cm: Double) = cm.toString()
        override fun weight(grams: Double) = grams.toString()
    }

    private fun compare(group: String) = runTest {
        val failures = mutableListOf<String>()
        val cases = Json.parseToJsonElement(goldenVectors("sitter-sheet-review")).jsonObject.getValue("cases").jsonArray
        for (c in cases.map { it.jsonObject }) {
            val i = c.getValue("input").jsonObject
            if (i.getValue("group").jsonPrimitive.content != group) continue
            val result = runCatching {
                val store = TodayStore(buildJsonObject { put("plants", i.getValue("rows")) })
                val source = object : RecordStore by store {
                    override suspend fun find(key: RecordKey) = RawRecord.read(key.space,key.kind,i.getValue("sheet").toString())
                }
                val data = SitterSheetLoader(source).load(store.space, CollectionRole.Editor, zone)
                val page = SitterPageRules.build(data, LocalDate.parse("2026-11-01"), zone, words(i.getValue("language").jsonPrimitive.content))
                // Normalisation for the page must not change the stored shape, including unknown numbers.
                for (raw in i.getValue("rows").jsonArray.map { it.jsonObject }) {
                    val id = raw.getValue("id").jsonPrimitive.content
                    assertEquals(raw,data.extra.getValue(SitterSubjectId(SubjectType.Plant,id)))
                }
                val actual = buildJsonObject {
                    put("cards",buildJsonArray { for (card in page.groups.flatMap { it.cards }) add(buildJsonObject {
                        put("name",card.candidate.name); put("rain",card.water != null); put("special",card.how != null)
                    }) })
                    put("steps",page.box.steps.size); put("labels",JsonArray(page.box.steps.map { JsonPrimitive(it.first != null) }))
                }
                assertEquals(c.getValue("expected"), actual)
            }
            result.exceptionOrNull()?.let { failures += c.getValue("name").jsonPrimitive.content + ": " + it.message }
        }
        assertTrue(failures.isEmpty(),failures.joinToString("\n"))
    }

    @Test fun waterTypesUseThePropertyConverter() = compare("water")
    @Test fun numbersInPlantRecordsKeepTheSheetReadable() = compare("plant")
    @Test fun futureWateringMethodsRemainDistinctFromNoMethod() = compare("method")
    @Test fun theWalkKeepsTheStableCultureOrder() = compare("order")
}
