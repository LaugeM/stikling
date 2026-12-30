package app.stikling.edits

import app.stikling.ActiveRecords
import app.stikling.core.edits.CollectionNumberFlow
import app.stikling.core.edits.NumberResult
import app.stikling.core.plants.CollectionNumberPlan
import app.stikling.core.storage.KindSnapshot
import app.stikling.core.storage.RecordStore
import app.stikling.core.today.WriteContext
import app.stikling.storage.saveWrites
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.util.Base64
import kotlin.time.Clock
import kotlinx.coroutines.CancellationException
import kotlinx.datetime.TimeZone

/** Binds the Settings actions to the sign-in and collection which opened them. */
internal class CollectionNumberSession(
    store: RecordStore, private val owner: ActiveRecords, current: () -> ActiveRecords?,
    private val saved: () -> Unit, clock: Clock = Clock.System, zone: TimeZone = TimeZone.currentSystemDefault(),
) {
    private val flow = CollectionNumberFlow(store,
        context = { WriteContext(owner.space, clock.now(), zone, owner.personId) { error("Numbering creates no records") } },
        checkEditor = { check(current() == owner && owner.canEdit) }, witness = ::witness, commit = store::saveWrites)

    // Only this fixed-size witness, not a collection's notes, belongs in Android saved state.
    private fun witness(source: KindSnapshot, plan: CollectionNumberPlan): String {
        val digest = MessageDigest.getInstance("SHA-256")
        val length = ByteBuffer.allocate(Int.SIZE_BYTES)
        fun add(text: String) {
            val bytes = text.encodeToByteArray()
            length.putInt(0, bytes.size)
            digest.update(length.array()); digest.update(bytes)
        }
        add(owner.sheetOwner)
        for ((kind, rows) in source.kinds) {
            add(kind)
            rows.forEach { add(it.json) } // Each source list is in id order
        }
        // A zone change can reorder old timestamps without offsets, even if no record changed.
        // Confirm only the actual ordered assignments and names that were shown.
        add("preview")
        for (line in plan.plants + plan.cuttings) {
            add(line.key.kind); add(line.key.id); add(line.code); add(line.name)
        }
        return Base64.getEncoder().encodeToString(digest.digest())
    }

    suspend fun open(language: String) = flow.open(language)

    suspend fun apply(stamp: String, language: String): NumberResult {
        val result = flow.apply(stamp, language)
        // The records and sync marks are committed. A failed refresh must not offer to save again.
        if (result is NumberResult.Saved && result.plants + result.cuttings > 0) {
            try { saved() }
            catch (e: CancellationException) { throw e }
            catch (_: Exception) { return result.copy(refreshNeeded = true) }
        }
        return result
    }
}
