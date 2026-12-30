package app.stikling.share

import kotlinx.datetime.LocalDate
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.*
import org.junit.Test

class PropagationShareWordsTest {
    // Compare the exact resource choices and their arguments, independent of the phone's language.
    private val words = CardText({ it.toString() }, { id, args -> "$id:${args.toList()}" },
        { id, count -> "$id:$count" }, { id, count, value -> "$id:$count:$value" },
        { id, value -> "$id:$value" })
    private val today = LocalDate(2026, 12, 31)

    @Test fun aFinishedSeedInAWebBackupIsNotAnOngoingCutting() {
        fun card(fields: String) = cardWords(Json.parseToJsonElement(
            """{"startedOn":"2026-03-01","firstGerminatedOn":"2026-03-06","finishedOn":"2026-04-04",$fields}"""
        ).jsonObject, true, today, "Mint", null, 0, words)
        val expected = card(""""type":"Seed","stage":"Failed","medium":"Water"""")
        assertEquals(5, expected.number)
        assertEquals(expected, card(""""type":3,"stage":"failed","medium":6"""))
        assertEquals(expected, card(""""type":"seed","stage":4"""))
    }
}
