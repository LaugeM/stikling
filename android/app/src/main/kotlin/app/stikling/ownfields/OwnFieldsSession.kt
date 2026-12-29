package app.stikling.ownfields

import app.stikling.ActiveRecords
import app.stikling.core.fields.OwnFieldsPageRow
import app.stikling.core.edits.EditAnswers
import app.stikling.core.edits.EditShape
import app.stikling.core.fields.OwnFieldNameEdit
import app.stikling.core.storage.webField
import app.stikling.core.fields.FieldNames
import app.stikling.core.fields.FieldValues
import app.stikling.core.fields.FieldKind
import app.stikling.core.fields.OwnFieldsPageActions
import app.stikling.core.fields.OwnFieldsPageLoader
import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.RecordKey
import app.stikling.core.storage.RecordStore
import app.stikling.core.storage.RecordSpace
import java.security.MessageDigest
import app.stikling.core.sync.CollectionRole
import app.stikling.core.today.RecordWrite
import app.stikling.core.today.WriteContext
import kotlin.time.Clock
import kotlin.uuid.Uuid
import kotlinx.coroutines.CancellationException
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonPrimitive

/** A field edit always keeps the id it opened with. Only an explicit Add may reuse a removed field. */
internal sealed interface FieldEdit {
    data class Add(val name: String, val kind: FieldKind, val choices: String, val link: Boolean, val several: Boolean, val witness: String? = null) : FieldEdit
    sealed interface Existing : FieldEdit { val id: String }
    data class Rename(val opened: RawRecord, val name: String) : FieldEdit
    data class Kind(override val id: String, val to: FieldKind, val expected: FieldKind) : Existing
    data class Link(override val id: String, val on: Boolean) : Existing
    data class Several(override val id: String, val on: Boolean, val confirmed: Boolean = false) : Existing
    data class AddChoice(override val id: String, val name: String, val origin: String) : Existing
    data class RenameChoice(override val id: String, val from: String, val to: String) : Existing
    data class RemoveChoice(override val id: String, val name: String) : Existing
    data class Remove(override val id: String, val expected: String? = null) : Existing
}

internal data class FieldCatalog(val rows: List<OwnFieldsPageRow>, val witness: String, val fieldOrigins: Map<String, String>, val records: Map<String, RawRecord>)
/** [witness] and [origin] are what the check found, so that saving again after the message starts from them. */
internal class FieldCatalogChanged(val witness: String, val origin: String? = null) : Exception()
internal class FieldGone : Exception()
internal class FieldSeveralConfirmationRequired(val count: Int) : Exception()

private fun fieldOrigin(row: RawRecord) = MessageDigest.getInstance("SHA-256")
    .digest(row.data.toString().toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(java.util.Locale.ROOT, it) }

// Identity, name and removal are the only things which affect whether Add can revive a field or
// choose another id. A tiny saved witness survives process death, even for a very large catalog.
private fun witness(fields: List<RawRecord>): String {
    val digest = MessageDigest.getInstance("SHA-256")
    fun part(value: String) {
        val bytes = value.toByteArray(Charsets.UTF_8)
        digest.update(java.nio.ByteBuffer.allocate(4).putInt(bytes.size).array()); digest.update(bytes)
    }
    for (row in fields.sortedBy { it.key.id }) {
        part(row.key.id)
        for (key in listOf("name", "deletedAt")) part(row.data.webField(key).toString())
    }
    return digest.digest().joinToString("") { "%02x".format(java.util.Locale.ROOT, it) }
}


/** Calls the same field rules as the reviewed package. All of a choice rename, including plants,
 * belongs to one transaction. Reading the latest records inside the pull lock preserves sync edits. */
internal class OwnFieldsSession(
    private val store: RecordStore, private val active: ActiveRecords, private val danish: Boolean,
    private val current: () -> Boolean, private val clock: Clock = Clock.System,
    private val zone: TimeZone = TimeZone.currentSystemDefault(),
) {
    // Take the same whitespace as the reviewed form writer. All three of these input names
    // are capped at 40 UTF-16 units by the form; no storage or public core API changes.
    private fun formText(value: String) =
        FieldValues.normalize(FieldKind.Text, emptyList(), false, false, value, danish).orEmpty()

    private fun checkOwner() {
        if (!active.canEdit || !current()) throw CancellationException("This field editor is no longer open")
    }

    suspend fun catalog() = store.withPullLock {
        checkOwner()
        val fields = store.list(active.space, "ownFields")
        val snapshot = object : RecordStore by store {
            override suspend fun list(space: RecordSpace, kind: String): List<RawRecord> =
                if (space == active.space && kind == "ownFields") fields else store.list(space, kind)
        }
        val rows = OwnFieldsPageLoader(snapshot, active.space, zone).load(CollectionRole.Editor, danish)
        checkOwner()
        FieldCatalog(rows, witness(fields), fields.associate { it.key.id to fieldOrigin(it) }, fields.associateBy { it.key.id })
    }
    suspend fun load() = catalog().rows

    private suspend fun originNow(id: String, left: (String) -> Unit) {
        store.list(active.space, "ownFields").firstOrNull { it.key.id == id }?.let { left(fieldOrigin(it)) }
    }

    /** True means a new transaction was stored; repeated no-op actions do not wake the upload queue.
     * [left] gets the field as this edit of it left it, which a choice being typed then starts from. */
    suspend fun apply(edit: FieldEdit, answers: EditAnswers = EditAnswers(), renamed: (RawRecord) -> Unit = {},
                      left: (String) -> Unit = {}): Boolean = store.withPullLock {
        checkOwner()
        val fields = store.list(active.space, "ownFields")
        val ctx = WriteContext(active.space, clock.now(), zone, createdBy = active.personId,
            newId = { Uuid.random().toString() })
        // Newer versions and explicit recoveries from main's shared edit sheet apply only
        // to the rename form. Other commands use the live rows under this same lock.
        if (edit is FieldEdit.Rename) {
            val writes = OwnFieldNameEdit.writes(edit.opened, fields, edit.name, answers, ctx, CollectionRole.Editor, danish)
            val fresh = writes.map { write -> when (write) {
                is RecordWrite.New -> write.record
                is RecordWrite.Edit -> fields.single { it.key == write.key }.editToSave(write.edits)
            } }
            checkOwner()
            if (fresh.isNotEmpty()) store.saveLocal(fresh)
            // The next rename opens on the exact committed record (or the chosen newer
            // record when no write was needed), not on a later asynchronously loaded row.
            renamed(fresh.singleOrNull() ?: fields.single { it.key == edit.opened.key })
            originNow(edit.opened.key.id, left)
            return@withPullLock fresh.isNotEmpty()
        }
        val plants = store.list(active.space, "plants")
        var chosenKind: FieldKind? = null
        if (edit is FieldEdit.Existing) {
            val row = fields.firstOrNull { it.key.id == edit.id } ?: throw FieldGone()
            val deleted = row.data.webField("deletedAt")
            if (deleted != null && deleted != JsonNull) throw FieldGone()
            // The edit sheet shows controls for its current kind and choices only. Sync may
            // remove a choice but leave its value on existing plants. A stale Rename must
            // not rewrite those values if the choice was removed in the meantime.
            val snap = object : RecordStore by store {
                override suspend fun list(space: RecordSpace, kind: String): List<RawRecord> =
                    if (kind == "ownFields") listOf(row) else if (kind == "plants") plants else emptyList()
            }
            val live = OwnFieldsPageLoader(snap, active.space, zone).load(CollectionRole.Editor, danish).single()
            val stale = when (edit) {
                is FieldEdit.Link -> live.kind != FieldKind.Text
                is FieldEdit.Several, is FieldEdit.RemoveChoice -> live.kind != FieldKind.Choice
                is FieldEdit.AddChoice -> live.kind != FieldKind.Choice ||
                    (live.choices.none { FieldNames(danish).equal(it, formText(edit.name)) } && edit.origin != fieldOrigin(row))
                // A missing source is ambiguous: an independent removal is not a successful
                // rename, even when the target exists. In particular do not rewrite residual
                // plant values just to guess whether an old operation had once been stored.
                is FieldEdit.RenameChoice -> live.kind != FieldKind.Choice || edit.from !in live.choices
                is FieldEdit.Remove -> edit.expected != null && edit.expected != live.name
                is FieldEdit.Kind -> {
                    fun value(kind: FieldKind) = JsonObject(mapOf("kind" to JsonPrimitive(kind.name)))
                    // A change elsewhere must neither change this selection silently nor receive
                    // a stale answer about an earlier kind. Revalidate under this same pull lock.
                    val merged = EditShape().merge(value(edit.expected), value(edit.to), value(live.kind), answers)
                    chosenKind = FieldKind.valueOf(merged.getValue("kind").jsonPrimitive.content)
                    false
                }
            }
            if (stale) throw FieldCatalogChanged(witness(fields), fieldOrigin(row))
            // The web checks the plants at the moment of switching to one pick. Do this
            // under the same pull lock as the write, not against the cached display count.
            if (edit is FieldEdit.Several && live.severalPicks && !edit.confirmed &&
                live.confirmsTurningOffSeveral(edit.on)) throw FieldSeveralConfirmationRequired(live.multiple)
        }
        checkOwner()
        val actions = OwnFieldsPageActions(fields, plants, ctx, CollectionRole.Editor, danish)
        val writes = when (edit) {
            is FieldEdit.Add -> actions.add(edit.name, edit.kind, edit.choices, edit.link, edit.several).writes
            is FieldEdit.Rename -> error("Rename was planned from its opening above.")
            is FieldEdit.Kind -> actions.changeKind(edit.id, checkNotNull(chosenKind))
            is FieldEdit.Link -> actions.setLink(edit.id, edit.on)
            is FieldEdit.Several -> actions.setSeveral(edit.id, edit.on)
            is FieldEdit.AddChoice -> actions.addChoice(edit.id, edit.name)
            is FieldEdit.RenameChoice -> actions.renameChoice(edit.id, edit.from, edit.to).writes
            is FieldEdit.RemoveChoice -> actions.removeChoice(edit.id, edit.name)
            is FieldEdit.Remove -> actions.remove(edit.id)
        }
        if (edit is FieldEdit.Add && writes.isNotEmpty() && edit.witness != null && edit.witness != witness(fields))
            throw FieldCatalogChanged(witness(fields))
        val original = (fields + plants).associateBy { it.key }
        val changes = linkedMapOf<RecordKey, RawRecord>()
        writes.forEach { write -> when (write) {
            is RecordWrite.New -> changes[write.record.key] = write.record
            is RecordWrite.Edit -> changes[write.key] = (changes[write.key] ?: original.getValue(write.key)).editToSave(write.edits)
        } }
        checkOwner()
        if (changes.isNotEmpty()) store.saveLocal(changes.values.toList())
        if (edit is FieldEdit.Existing) originNow(edit.id, left)
        changes.isNotEmpty()
    }
}
