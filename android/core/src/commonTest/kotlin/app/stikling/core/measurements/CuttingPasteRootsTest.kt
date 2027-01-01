package app.stikling.core.measurements

import app.stikling.core.today.TodayStore
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlin.test.*

class CuttingPasteRootsTest {
    private fun id(n: Int) = "00000000-0000-4000-8000-${n.toString().padStart(12, '0')}"
    private fun entry(n: Int, of: Int = 1, type: String = "Propagation", extra: String = "") =
        """{"id":"${id(n)}","subjectId":"${id(of)}","subjectType":"$type","text":"private diary"$extra}"""
    private fun measure(n: Int, value: String, date: String, entry: Int = 2, of: Int = 1, type: String = "Propagation",
        kind: String = "\"RootLength\"", extra: String = "") =
        """{"id":"${id(n)}","subjectId":"${id(of)}","subjectType":"$type","entryId":"${id(entry)}",
            "kind":$kind,"value":$value,"measuredAt":"$date","ownKindName":"private label"$extra}"""
    private fun store(rows: List<String>, entries: List<String> = listOf(entry(2)), inches: Boolean = false) =
        TodayStore(Json.parseToJsonElement("""{"measurements":[${rows.joinToString()}],"timeline":[${entries.joinToString()}],
            "settings":{"id":"${id(99)}","lengths":"${if (inches) "Inches" else "Centimetres"}"}}""").jsonObject)
    private suspend fun read(s: TodayStore, danish: Boolean = false) =
        cuttingPasteRoots(s, s.space, id(1), s.person, TimeZone.UTC, danish)

    @Test fun onlyThisCuttingsLatestLiveRootMeasurementAndItsEntryCount() = runTest {
        val early = "2026-03-19T13:00:00+02:00"
        val newest = "2026-03-19T11:01:00Z"
        val later = "2026-03-20T12:00:00Z"
        val removed = ""","DeletedAt":"2026-04-04T12:00:00Z""""
        val s = store(listOf(
            measure(11, "3", early), measure(10, "4.5", newest),
            measure(12, "91", later, of = 8), measure(13, "92", later, type = "Plant"),
            measure(14, "93", later, kind = "\"Width\""), measure(15, "94", later, entry = 3),
            measure(16, "95", later, entry = 4), measure(17, "96", later, extra = removed),
            measure(18, "97", later, entry = 5), measure(19, "98", later, entry = 6),
        ), listOf(entry(2), entry(3, extra = removed), entry(4, of = 8), entry(5, type = "Plant")))
        assertEquals(CuttingPasteRoots("4.5", false), read(s))
        assertEquals(setOf("measurements","timeline","settings"), s.reads)
    }

    @Test fun danishInchesUseThePersonalSettingAndTheMeasurementRounding() = runTest {
        val s = store(listOf(measure(9, "\"7.5\"", "2026-03-19T12:00:00Z", kind = "\"3\"")), inches = true)
        assertEquals(CuttingPasteRoots("3", true), read(s, danish = true))
        val cm = store(listOf(measure(9, "2.75", "2026-03-19T12:00:00Z")))
        assertEquals(CuttingPasteRoots("2,8", false), read(cm, danish = true))
    }

    @Test fun recordsUseTheLastWebFieldSpelling() = runTest {
        val s = store(listOf(measure(9, "4", "2026-03-19T12:00:00Z", kind = "\"Width\"",
            extra = ""","Kind":"RootLength","VALUE":"4.2"""" )))
        assertEquals(CuttingPasteRoots("4.2", false), read(s))
    }

    @Test fun unreadableOrMissingValuesAndUnattachedRootsGiveNoNumber() = runTest {
        val day = "2026-03-19T12:00:00Z"
        val s = store(listOf(measure(8, "null", day), measure(9, "\"not an amount\"", day),
            measure(10, "4", day, entry = 99), measure(11, "91", "not a date"), measure(12, "3", day, kind = "3")))
        assertNull(read(s))
        assertFalse("settings" in s.reads)
    }

    @Test fun noRootMeasurementDoesNotReadTheDiaryOrSettings() = runTest {
        val s = store(emptyList())
        assertNull(read(s))
        assertEquals(setOf("measurements"), s.reads)
    }
}
