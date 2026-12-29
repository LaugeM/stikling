package app.stikling.core.money

import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.RecordOwner
import app.stikling.core.storage.RecordSpace
import kotlinx.datetime.LocalDate
import kotlinx.datetime.UtcOffset
import kotlinx.datetime.asTimeZone
import kotlin.test.*

class MoneyCalendarProbeTest {
    @Test fun noCurrencyConversionAndCrossYearSumsStayExactUntilDisplay() {
        val space=RecordSpace(RecordOwner.Collection,"synthetic")
        fun line(id:Int,at:String,amount:String)=RawRecord.read(space,"shoppingItems",
            """{"id":"00000000-0000-0000-0000-00000000000$id","boughtAt":"$at","price":$amount,"text":"Synthetic"}""")
        val purchases=listOf(line(1,"2026-12-31T22:59:00Z","1.25"),line(2,"2026-12-31T23:01:00Z","7.5"),
            line(3,"2027-01-01T10:00:00Z","0.125"))
        for ((language, displayed) in listOf("da-DK" to "7,63","en-GB" to "7.63")) {
            val p=MoneyLoader.read(mapOf("shoppingItems" to purchases), LocalDate(2027,1,1),
                UtcOffset(hours=1).asTimeZone(),language) { error("no pot") }
            assertEquals(listOf(2027,2026),p.years.map { it.year })
            assertEquals(listOf("7.625","1.25"),p.years.map { it.spent })
            assertEquals(displayed,showMoney(p.years.first().spent,language))
            assertEquals("0",p.years.first().totals[MoneyPart.BroughtIn])
        }
    }
}
