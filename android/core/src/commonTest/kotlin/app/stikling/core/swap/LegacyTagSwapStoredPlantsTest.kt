package app.stikling.core.swap

import app.stikling.core.plantform.PlantActionWrites
import app.stikling.core.storage.webField
import app.stikling.core.sync.CollectionRole
import app.stikling.core.today.RecordWrite
import app.stikling.core.today.WriteContext
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.JsonPrimitive
import kotlin.test.*
import kotlin.time.Instant

class LegacyTagSwapStoredPlantsTest {
    @Test fun convertOnlyThePlantsWhoseLegacyTagMatchesTheWebsRule() = runTest {
        val yes = plant(1, """"nickname":"Mine","Tags":["  FOR   Swap  "],"future":{"n":7}""")
        val no = plant(2, """"nickname":"Keep private","tags":["For ſwap"]""")
        val marked = plant(3, """"nickname":"Already marked","tags":["For swap"],"spare":"CuttingsToSpare"""")
        val list = swapList(yes, no, marked)
        assertEquals(listOf(yes.key), list.tagged.map { it.key })
        val ctx = WriteContext(yes.key.space, Instant.parse("2026-01-02T12:00:00Z"), TimeZone.UTC, null) { error("new id") }
        val update = PlantActionWrites.setSpare(list.tagged, "UpForSwap", CollectionRole.Editor, ctx).single() as RecordWrite.Edit
        val saved = yes.editToSave(update.edits)
        assertEquals(JsonPrimitive("UpForSwap"), saved.data.webField("spare"))
        assertEquals(yes.data["Tags"], saved.data["Tags"])
        assertEquals(yes.data["future"], saved.data["future"])
        assertEquals(listOf("Already marked", "Mine"), swapList(saved, no, marked).pictures("-", false).map { it.name })
        for (role in listOf(CollectionRole.Helper, CollectionRole.Viewer)) {
            assertFails { PlantActionWrites.setSpare(list.tagged, "UpForSwap", role, ctx) }
        }
    }
}
