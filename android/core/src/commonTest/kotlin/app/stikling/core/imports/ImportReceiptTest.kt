package app.stikling.core.imports

import app.stikling.core.storage.*
import kotlinx.serialization.json.*
import kotlin.test.*

class ImportReceiptTest {
    private val space=RecordSpace(RecordOwner.Collection,"synthetic-space")
    private fun row(id:String,name:String)=RawRecord.read(space,"plants",buildJsonObject{put("id",id);put("nickname",name)}.toString())
    @Test fun onlyChangedRecordsSurviveRestoration(){
        val edited=row("10000000-0000-4000-8000-000000000001","new")
        val before=row(edited.key.id,"old")
        val untouched=row("10000000-0000-4000-8000-000000000002","unrelated")
        val change=ImportChanges(listOf(edited),mapOf(edited.key to before,untouched.key to untouched),listOf(edited.key.id),listOf(3))
        val encoded=ImportReceipt.encode(change)
        assertFalse("unrelated" in encoded)
        val decoded=ImportReceipt.decode(space,encoded)
        assertEquals(listOf(edited),decoded.records);assertEquals(mapOf(edited.key to before),decoded.originals)
        assertEquals(change.added,decoded.added);assertEquals(listOf(3),decoded.skippedLines)
    }
    @Test fun dismissesReceiptWithAnotherPriorId(){
        val old=row("10000000-0000-4000-8000-000000000002","old")
        val change=row("10000000-0000-4000-8000-000000000001","new")
        val bad=ImportChanges(listOf(change),mapOf(change.key to old),emptyList(),emptyList())
        assertFailsWith<IllegalArgumentException>{ImportReceipt.decode(space,ImportReceipt.encode(bad))}
    }
    @Test fun preservesAbsenceForNewRecord(){
        val record=row("10000000-0000-4000-8000-000000000001","new")
        val change=ImportChanges(listOf(record),mapOf(record.key to null),listOf(record.key.id),emptyList())
        val decoded=ImportReceipt.decode(space,ImportReceipt.encode(change))
        assertTrue(record.key in decoded.originals);assertNull(decoded.originals[record.key])
    }
}
