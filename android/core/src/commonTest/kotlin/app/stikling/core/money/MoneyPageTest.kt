package app.stikling.core.money

import app.stikling.core.goldenVectors
import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.RecordOwner
import app.stikling.core.storage.RecordSpace
import app.stikling.core.sync.wireJson
import kotlinx.datetime.LocalDate
import kotlinx.datetime.UtcOffset
import kotlinx.datetime.asTimeZone
import kotlinx.serialization.json.*
import kotlin.test.*

class MoneyPageTest {
    private val today = LocalDate(2026,1,1)
    private val space = RecordSpace(RecordOwner.Collection,"synthetic")
    private fun amount(value: String, lang: String) = buildJsonObject { put("exact",value); put("shown",showMoney(value,lang)) }

    @Test
    fun everyLineAndEveryTotalAgreeWithTheWebForBothLanguages() {
        val cases = wireJson.parseToJsonElement(goldenVectors("money-page")).jsonObject.getValue("cases").jsonArray
        assertTrue(cases.isNotEmpty())
        for (one in cases.map { it.jsonObject }) {
            val input = one.getValue("input").jsonObject
            val language = input.getValue("culture").jsonPrimitive.content
            val rows = input.getValue("stored").jsonObject.mapValues { (kind,items) ->
                items.jsonArray.map { RawRecord.read(space,kind,it.toString()) }
            }
            val zone = UtcOffset(hours=input.getValue("offsetHours").jsonPrimitive.int).asTimeZone()
            fun load() = MoneyLoader.read(rows,today,zone,language) { error("No pot is referenced in the C# examples.") }
            if (one["expected"] == JsonNull) {
                assertFailsWith<IllegalArgumentException>(one["name"].toString()) { load() }
                continue
            }
            val page = load()
            val actual = JsonArray(page.years.map { year -> buildJsonObject {
                put("year",year.year); put("spent",amount(year.spent,language))
                for ((part,value) in year.totals) put(part.name.replaceFirstChar(Char::lowercaseChar),amount(value,language))
                put("lines", JsonArray(year.lines.map { line -> buildJsonObject {
                    put("date",line.date.toString()); put("name",line.name?.let(::JsonPrimitive) ?: JsonNull)
                    put("amount",amount(line.amount,language)); put("part",line.part.name); put("link",line.link.name)
                    put("linkId",line.linkId?.let(::JsonPrimitive) ?: JsonNull)
                } }))
            } })
            assertEquals(one["expected"], actual, one["name"].toString())
        }
    }

    @Test
    fun theYearPickerFallsBackOnReloadButDoesNotChangeForAnUnknownChoice() {
        val a = MoneyYear(2027,emptyList())
        val b = MoneyYear(2026,listOf(MoneyLine(today,"test","1",MoneyPart.BroughtIn,MoneyLink.Plant,"abc")))
        val page = MoneyPage(listOf(a,b),today)
        assertTrue(page.showPicker); assertTrue(page.showSoFar(2026)); assertFalse(page.showSoFar(2027))
        assertEquals(b,page.yearOnLoad()); assertEquals(a,page.yearOnLoad(2024))
        assertEquals(a,page.yearAfterPick("2027",b)); assertEquals(b,page.yearAfterPick("bad",b))
        assertEquals(b,page.yearAfterPick("2023",b)); assertTrue(b.showBroughtIn); assertTrue(b.spentParts.isEmpty())
        assertFalse(MoneyPage(listOf(b),today).showPicker); assertNull(MoneyPage(emptyList(),today).yearOnLoad())
    }

    @Test
    fun cardsLinkToTheSameDestinationsAsTheReadOnlyMoneyPage() {
        val urls=MoneyLink.entries.map { MoneyLine(today,null,"1",MoneyPart.Other,it,"some-id").href }
        assertEquals(listOf("plants/some-id","propagations/some-id","orders/some-id","stock","shopping-list",
            "seedlots/some-id","pollen/some-id/edit"),urls)
    }

    @Test
    fun largeTotalsFailRatherThanTurningIntoAFloatOrWrappingAround() {
        fun line(amount:String)=MoneyLine(today,null,amount,MoneyPart.Plants,MoneyLink.Plant,null)
        assertFailsWith<IllegalArgumentException> { MoneyYear(2026,listOf(line("79228162514264337593543950335"),line("1"))) }
    }
}
