package app.stikling.core.crosses

import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.isLiveForLinks
import app.stikling.core.storage.webField
import app.stikling.core.sync.guid
import kotlinx.datetime.LocalDate
import kotlinx.serialization.json.*

/** A restored form can acknowledge only its own live result, never a tombstone or a later correction. */
fun RawRecord.matchesGerminationDraft(lot: String, on: LocalDate, sown: Int?, cameUp: Int?, note: String?): Boolean {
    if (key.kind != "germinationTests" || !isLiveForLinks()) return false
    val fields = data
    fun text(k: String) = (fields.webField(k) as? JsonPrimitive)?.takeIf { it.isString }?.content
    fun count(k: String) = (fields.webField(k) as? JsonPrimitive)?.intOrNull
    val savedNote = fields.webField("note")
    if (savedNote != null && savedNote != JsonNull && text("note") == null) return false
    val expectedLot = guid(lot) ?: return false
    return guid(text("id")) == key.id && guid(text("seedLotId")) == expectedLot &&
        text("testedOn") == on.toString() && sown != null && cameUp != null &&
        count("sown") == sown && count("cameUp") == cameUp && text("note").clean() == note.clean()
}
