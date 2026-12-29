package app.stikling.core.stats

import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.*
import kotlin.test.*

class StoredRootingAidsTest {
    private val day=LocalDate(2027,1,1)
    private fun batch(id:Int, started:String, aids:JsonElement) = buildJsonObject {
        put("id","00000000-0000-0000-0000-00000000000"+id); put("startedOn",started)
        put("rootedOn","2027-01-01"); put("rootingAids",aids); put("initialCount",3); put("stage","Rooted")
    }
    @Test fun anEmptyStoredAidListDoesNotHideTheYearOrFalseCountAPowder() {
        val rows=listOf(batch(1,"2026-12-31",JsonNull),batch(2,"2027-01-01",buildJsonArray { add(JsonNull); add("HeatMat") }))
        val stats=results(rows, emptyList(), emptyList(), emptyList(), TimeZone.UTC)
        assertEquals(6,stats.overall?.succeeded); assertEquals(1,stats.aids.single().with.batches)
        assertEquals(Aid.HeatMat.ordinal,stats.aids.single().code)
        val now=year(2027,day,"da",emptySet(),emptyList(),rows,emptyList(),emptyList(),TimeZone.UTC)
        val last=year(2026,day,"en",emptySet(),emptyList(),rows,emptyList(),emptyList(),TimeZone.UTC)
        assertEquals(listOf(2027,2026),now.years); assertTrue(now.soFar); assertFalse(last.soFar)
        assertEquals(1,now.started); assertEquals(2,now.rooted); assertEquals(1,last.started); assertEquals(0,last.rooted)
        assertTrue(year(2025,day,"da",emptySet(),emptyList(),rows,emptyList(),emptyList(),TimeZone.UTC).empty)
    }
    @Test fun nonListValuesAreNotAcceptedAsEmptyOrSilentlyDropped() {
        assertFails { results(listOf(batch(1,"2026-12-31",JsonPrimitive("HeatMat"))),emptyList(),emptyList(),emptyList(),TimeZone.UTC) }
    }
}
