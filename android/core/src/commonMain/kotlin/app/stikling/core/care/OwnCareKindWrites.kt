package app.stikling.core.care

import app.stikling.core.fields.FieldNames
import app.stikling.core.measurements.*
import app.stikling.core.model.DotNetText
import app.stikling.core.model.OwnCareKind
import app.stikling.core.model.RecordReader
import app.stikling.core.plantform.formEpoch
import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.webField
import app.stikling.core.sync.CollectionRole
import app.stikling.core.today.RecordWrite
import app.stikling.core.today.WriteContext
import kotlinx.datetime.LocalDate
import kotlinx.datetime.toLocalDateTime
import kotlinx.serialization.json.*

data class OwnCareKindAdded(val id: String, val writes: List<RecordWrite>)
data class CareEntriesReclassified(val count: Int, val writes: List<RecordWrite>)

/** Plans changes to a collection's custom care types without applying any writes. */
class OwnCareKindWrites(private val context: WriteContext, private val role: CollectionRole, danish: Boolean = false) {
    private val store = "ownCareKinds"
    private val names = FieldNames(danish)
    private fun permitted(kinds: List<RawRecord>) = kinds.scoped(context,store).also {
        authorize(context,role,store)
    }

    private fun checkReadable(row: RawRecord) = with(row.data) {
        require(idAt("id") == row.key.id)
        text("name")
        flag("onHistory")
        enumCode<CareKind>("countsAs")
        instant("createdAt",context)
        instant("updatedAt",context)
        row.live(context)
    }

    // GetAsync and DeleteAsync decode only the selected row. A full name lookup decodes all.
    private fun selected(kinds: List<RawRecord>, key: String): RawRecord? {
        val target = id(key)
        return kinds.find { it.key.id == target }?.takeIf(::checkReadable)
    }

    private fun live(kinds: List<RawRecord>, key: String) = requireNotNull(selected(kinds,key))
    private fun allowed(code: Int?) {
        require(code == null || code == CareKind.Watered.ordinal || code == CareKind.Fertilised.ordinal)
    }
    private fun JsonObject.checked(c: CareKind?) {
        require(DotNetText.trim(text("name").orEmpty()).isNotEmpty())
        allowed(c?.ordinal)
    }
    private fun JsonObjectBuilder.putCounts(old: Int?, new: CareKind?) {
        if (old != new?.ordinal) {
            put("countsAs",JsonPrimitive(new?.name))
            val logKind = new ?: CareKind.Rotated
            if ((old ?: CareKind.Rotated.ordinal) != logKind.ordinal) put("logKind",logKind.name)
        }
    }

    fun add(stored: List<RawRecord>, name: String, countsAs: CareKind?, onHistory: Boolean): OwnCareKindAdded {
        val kinds = permitted(stored)
        val clean = DotNetText.trim(name)
        require(clean.isNotEmpty())
        allowed(countsAs?.ordinal)
        kinds.forEach { checkReadable(it) }
        val existing = kinds.firstOrNull { it.live(context) && names.equal(it.data.text("name").orEmpty(),clean) }
        if (existing != null) return OwnCareKindAdded(existing.key.id,emptyList())
        val preferred = careNameId(clean)
        val holder = kinds.find { it.key.id == preferred }
        if (holder != null && !holder.live(context)) {
            val fields = buildJsonObject {
                put("name",clean); putCounts(holder.data.enumCode<CareKind>("countsAs"),countsAs)
                if (holder.data.flag("onHistory") != onHistory) put("onHistory",onHistory)
                put("deletedAt", JsonNull)
            }
            return OwnCareKindAdded(preferred,listOf(edit(holder,fields,context)))
        }
        val key = if (holder == null) preferred else id(context.newId())
        require(kinds.none { it.key.id == key })
        val new = makeRecord(store, {
            put("name",clean); put("countsAs",JsonPrimitive(countsAs?.name)); put("onHistory",onHistory)
            put("logKind",(countsAs ?: CareKind.Rotated).name)
        }, key, context)
        return OwnCareKindAdded(key,listOf(new))
    }

    /** The care sheet picks the actual kind returned by Add, including the stored name and use of an existing kind. */
    fun forCareSheet(stored: List<RawRecord>, name: String, countsAs: CareKind?, onHistory: Boolean): Pair<List<RecordWrite>, OwnCareKind> {
        val added = add(stored, name, countsAs, onHistory)
        val row = when (val write = added.writes.singleOrNull()) {
            is RecordWrite.New -> write.record
            is RecordWrite.Edit -> stored.single { it.key == write.key }.editToSave(write.edits)
            null -> stored.single { it.key.id == added.id }
        }
        val picked = requireNotNull(RecordReader(context.zone).decode<OwnCareKind>(row.data))
        allowed(picked.countsAs?.ordinal)
        return added.writes to picked
    }

    fun rename(stored: List<RawRecord>, key: String, name: String): List<RecordWrite> {
        val kinds = permitted(stored)
        val row = live(kinds,key)
        val clean = DotNetText.trim(name)
        require(clean.isNotEmpty())
        if (row.data.text("name") == clean) return emptyList()
        kinds.forEach { checkReadable(it) }
        require(kinds.none { it.key != row.key && it.live(context) && names.equal(it.data.text("name").orEmpty(),clean) })
        allowed(row.data.enumCode<CareKind>("countsAs"))
        return listOf(edit(row,buildJsonObject { put("name", clean) },context))
    }

    fun setOnHistory(stored: List<RawRecord>, key: String, value: Boolean): List<RecordWrite> {
        val row = live(permitted(stored),key)
        if (row.data.flag("onHistory") == value) return emptyList()
        allowed(row.data.enumCode<CareKind>("countsAs"))
        require(DotNetText.trim(row.data.text("name").orEmpty()).isNotEmpty())
        return listOf(edit(row,buildJsonObject { put("onHistory",value) },context))
    }

    /**
     * Changes what the kind counts as, and with [alsoChangeEntries] the care already logged with it.
     *
     * One entry dated in the future refuses the whole change, before anything is saved. The web saves the
     * kind and the entries before that one and then stops, which leaves the history counted two ways.
     */
    fun setCountsAs(stored: List<RawRecord>, key: String, countsAs: CareKind?, alsoChangeEntries: Boolean,
                    logs: List<RawRecord>): CareEntriesReclassified {
        val row = live(permitted(stored),key)
        row.data.checked(countsAs)
        val before = row.data.enumCode<CareKind>("countsAs")
        val changes = mutableListOf<RecordWrite>()
        if (countsAs?.ordinal != before) changes += edit(row,buildJsonObject { putCounts(before,countsAs) },context)
        if (!alsoChangeEntries) return CareEntriesReclassified(0,changes)
        val logKind = countsAs ?: CareKind.Rotated
        var count = 0
        for (log in logs.scoped(context,"careLogs")) {
            if (!log.live(context) || log.data.idAt("ownKindId") != row.key.id) continue
            require(log.data.idAt("id") == log.key.id)
            val existingKind = log.data.enumCode<CareKind>("kind",false) ?: CareKind.Watered.ordinal
            if (existingKind == logKind.ordinal) continue
            val proposed = log.data.asReclassifiedEntry(context,logKind)
            require(log.data.webField("plantId") != JsonNull)
            if (log.data.idAt("plantId").let { it == null || it == EMPTY }) continue
            try {
                proposed.validate(LocalDate(9999, 12, 31))
            } catch (_: IllegalArgumentException) {
                continue
            }
            proposed.validate(context.now.toLocalDateTime(context.zone).date)
            val fields = buildJsonObject {
                put("kind",logKind.name)
                if (log.data.instant("createdAt",context) == formEpoch && log.data.idAt("createdBy") == null)
                    context.createdBy?.let { put("createdBy",id(it)) }
            }
            changes += edit(log,fields,context)
            count++
        }
        return CareEntriesReclassified(count,changes)
    }

    fun remove(stored: List<RawRecord>, key: String): List<RecordWrite> {
        val row = selected(permitted(stored),key) ?: return emptyList()
        return listOf(app.stikling.core.measurements.remove(row,context))
    }
}
