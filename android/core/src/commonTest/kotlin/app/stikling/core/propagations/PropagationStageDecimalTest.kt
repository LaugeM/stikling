package app.stikling.core.propagations

import app.stikling.core.model.PropagationStage
import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.RecordOwner
import app.stikling.core.storage.RecordSpace
import app.stikling.core.sync.CollectionRole
import app.stikling.core.today.RecordWrite
import app.stikling.core.today.WriteContext
import kotlinx.datetime.TimeZone
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.time.Instant

class PropagationStageDecimalTest {
    private val space = RecordSpace(RecordOwner.Collection, "synthetic-collection")
    private val context = WriteContext(space, Instant.parse("2026-01-15T12:00:00Z"), TimeZone.UTC, null) {
        "aaaa0000-0000-4000-8000-000000000003"
    }

    @Test
    fun changingStageRejectsAStoredCormSizeJustAboveTheLimit() {
        fun advance(size: String): String {
            val row = RawRecord.read(space, "propagations", """{"id":"aaaa0000-0000-4000-8000-000000000001",
                "nickname":"Test corm","type":"Corm","stage":"Started","initialCount":1,
                "startedOn":"2026-01-01","cormSizeMm":$size}""")
            val change = PropagationWrites.setStage(row, PropagationStage.Rooting, false, CollectionRole.Editor, context)
                .filterIsInstance<RecordWrite.Edit>().single()
            return row.edit(change.edits).data.getValue("cormSizeMm").toString()
        }
        for (size in listOf("200.00000000000000000000000001", """"200.00000000000000000000000001"""")) {
            assertFailsWith<IllegalArgumentException>(size) { advance(size) }
        }
        for (size in listOf("200", """"+.5"""", """"199.99999999999999999999999999"""")) {
            assertEquals(size, advance(size), size)
        }
    }
}
