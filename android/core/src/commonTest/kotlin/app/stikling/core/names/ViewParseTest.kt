package app.stikling.core.names

import app.stikling.core.model.LightLevel
import app.stikling.core.model.PlantStatus
import app.stikling.core.today.GoodMonthKind
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ViewParseTest {
    private val fid = "abcdef00-1234-4567-89ab-000000000002"
    private val rid = "abcdef00-1234-4567-89ab-000000000003"

    @Test fun nullBlankAndUnknownTextGiveTheDefaults() {
        for (text in listOf(null, "", "   ", "foo=bar", "noequals", "&&", "=value"))
            assertEquals(ViewFilters(), parseViewFilters(text), "text: $text")
        assertEquals(ViewFilters(), parseViewFilters(ViewFilters().encode()))
    }

    @Test fun writtenFiltersReadBackTheSame() {
        val filters = ViewFilters(
            search = "Monstera", status = ViewStatus.Gone, goneAs = PlantStatus.Died,
            room = rid, genus = "Hoya", noGenus = true, likes = ViewLikes.StaysMoist,
            tags = listOf("blue", "easy"),
            picks = listOf(ViewPick(fid, "low"), ViewPick(null, "From cuttings")),
            quarantine = true, dormant = true, problem = true, underGrowLight = true,
            lightAt = LightLevel.BrightIndirect, goodFor = GoodMonthKind.Repotting
        )
        assertEquals(filters, parseViewFilters(filters.encode()))
    }

    @Test fun escapesAreReadAsUtf8AndAPlusStaysAPlus() {
        assertEquals("Monstera deliciosa", parseViewFilters("q=Monstera%20deliciosa").search)
        assertEquals("Blåbær", parseViewFilters("q=Bl%C3%A5b%C3%A6r").search)
        assertEquals("a+b", parseViewFilters("q=a+b").search)
        assertEquals("100%", parseViewFilters("q=100%25").search)
        assertEquals("%zz", parseViewFilters("q=%zz").search)
        assertEquals("%2", parseViewFilters("q=%2").search)
        assertEquals("\uFFFD", parseViewFilters("q=%E9").search)
    }

    @Test fun aSecondPickForTheSameFieldReplacesTheFirst() {
        assertEquals(listOf(ViewPick(fid, "b")), parseViewFilters("field=$fid:a&field=$fid:b").picks)
        assertEquals(listOf(ViewPick(null, "y")), parseViewFilters("raised=x&raised=y").picks)
        assertEquals(listOf(ViewPick(fid, "a"), ViewPick(null, "y")),
            parseViewFilters("raised=x&field=$fid:a&raised=y").picks)
        assertEquals(listOf(ViewPick(fid, null)), parseViewFilters("field=$fid").picks)
        assertEquals(listOf(ViewPick(fid, "")), parseViewFilters("field=$fid:").picks)
        assertEquals(listOf(ViewPick(fid, "low")), parseViewFilters("field=$fid%3Alow").picks)
        assertEquals(emptyList(), parseViewFilters("field=not-a-guid:x").picks)
    }

    @Test fun unknownKeysAndValuesAreSkipped() {
        val filters = parseViewFilters("status=Sideways&gone=Whatever&room=nope&spot=&likes=Sometimes" +
            "&light=Bench&goodfor=Ever&nogenus=0&quarantine=true&zzz=1")
        assertEquals(ViewFilters(), filters)
    }

    @Test fun enumsReadInAnyCaseAndAsNumbers() {
        assertEquals(ViewStatus.Gone, parseViewFilters("status=gone").status)
        assertEquals(ViewStatus.All, parseViewFilters("status=ALL").status)
        assertEquals(ViewStatus.Gone, parseViewFilters("status=1").status)
        assertEquals(PlantStatus.GivenAway, parseViewFilters("gone=GivenAway").goneAs)
        assertEquals(ViewLikes.DriesOut, parseViewFilters("likes=driesout").likes)
        assertEquals(LightLevel.DirectSun, parseViewFilters("light=DirectSun").lightAt)
        assertEquals(GoodMonthKind.Dividing, parseViewFilters("goodfor=dividing").goodFor)
    }

    @Test fun flagsAndTrimmedText() {
        val filters = parseViewFilters("q=%20Monstera%20&genus=%20Hoya%20&nogenus=1&quarantine=1" +
            "&dormant=1&problem=1&growlight=1&tag=%20blue%20%20jay%20")
        assertEquals("Monstera", filters.search)
        assertEquals("Hoya", filters.genus)
        assertTrue(filters.noGenus && filters.quarantine && filters.dormant && filters.problem && filters.underGrowLight)
        assertEquals(listOf<String?>("blue jay"), filters.tags)
        assertEquals(null, parseViewFilters("q=%20%20").search)
        assertEquals(rid, parseViewFilters("room=$rid").room)
        assertEquals(rid, parseViewFilters("room=${rid.uppercase()}").room)
    }
}
