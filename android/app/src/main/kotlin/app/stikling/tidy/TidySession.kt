package app.stikling.tidy

import app.stikling.ActiveRecords
import app.stikling.edits.sheetOwner
import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.RecordKey
import app.stikling.core.storage.RecordSpace
import app.stikling.core.storage.RecordStore
import app.stikling.core.sync.CollectionRole
import app.stikling.core.tidy.TidyPair
import app.stikling.core.tidy.TidyRemoval
import app.stikling.core.tidy.TidyRemovalKind
import app.stikling.core.tidy.TidyReport
import app.stikling.core.tidy.TidyUpActions
import app.stikling.core.tidy.TidyUpLoader
import app.stikling.core.today.RecordWrite
import app.stikling.core.today.WriteContext
import java.security.MessageDigest
import kotlin.time.Clock
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlinx.datetime.TimeZone

/** Only a short witness, not a collection of raw records, travels with a saved confirmation. */
internal data class TidyChoice(val kind: TidyRemovalKind, val item: String, val label: String, val witness: String) {
    val removal get() = TidyRemoval(kind, item)

    // No plant name, tag text or full source record goes into Android's saved-state Bundle.
    val confirmationId get() = stamp(listOf(kind.name, item, label, witness))
}

private fun stamp(parts: Iterable<String>): String {
    val digest = MessageDigest.getInstance("SHA-256")
    for (part in parts) {
        val bytes = part.toByteArray(Charsets.UTF_8)
        // Length-prefix: a name may itself contain a separator (including NUL).
        for (shift in listOf(24, 16, 8, 0)) digest.update((bytes.size ushr shift).toByte())
        digest.update(bytes)
    }
    return digest.digest().toHexString()
}

internal data class PairChoice(val pair: TidyPair, val witness: String)

internal data class TidySnapshot(
    val report: TidyReport,
    val removals: Map<TidyRemoval, TidyChoice>,
    val pairs: Map<Pair<String, String>, PairChoice>,
)

internal enum class TidyOutcome { Removed, Kept, Dismissed, Changed }

/** Read and apply one choice to one collection. Merely opening the page never writes. */
internal class TidySession(
    private val store: RecordStore,
    private val active: ActiveRecords,
    private val clock: Clock,
    private val zone: TimeZone,
    private val current: () -> Boolean,
    private val saved: () -> Unit,
) {
    private val space = active.space

    private fun checkOwner() = check(active.canEdit && current()) { "The collection is no longer open for editing." }

    // Hash only the input to an individual suggestion. A tag may span several old plant records.
    private fun witness(rows: List<RawRecord>) = stamp(buildList {
        add(active.sheetOwner)
        for (row in rows.sortedBy { it.key.id }) { add(row.key.kind); add(row.key.id); add(row.json) }
    })

    private suspend fun snapshot(language: String, inputs: MutableMap<String, List<RawRecord>> = mutableMapOf()): TidySnapshot {
        checkOwner()
        val reading = object : RecordStore by store {
            override suspend fun list(space: RecordSpace, kind: String): List<RawRecord> =
                store.list(space, kind).also { rows ->
                    inputs[kind] = rows
                }
        }
        val report = TidyUpLoader(reading, space, zone).load(CollectionRole.Editor, language)
        val plants = inputs.getValue("plants").associateBy { it.key.id }
        val products = inputs.getValue("products").associateBy { it.key.id }
        val mixes = inputs.getValue("soilMixes").associateBy { it.key.id }
        // A tag can change several old plants. A changed plant snapshot requires a new
        // confirmation. Never run validation or prepare a write merely to display the report.
        val tagWitness = if (report.unusedTags.isEmpty()) "" else witness(plants.values.toList())
        val choices = buildList {
            for (tag in report.unusedTags) add(TidyChoice(TidyRemovalKind.Tag, tag, tag, tagWitness))
            for (p in report.unusedProducts) add(TidyChoice(TidyRemovalKind.Product, p.id, p.name, witness(listOf(products.getValue(p.id)))))
            for (m in report.unusedMixes) add(TidyChoice(TidyRemovalKind.Mix, m.id, m.name, witness(listOf(mixes.getValue(m.id)))))
        }
        val pairs = report.maybeSame.associate { pair ->
            (pair.first.id to pair.second.id) to PairChoice(pair, witness(listOf(plants.getValue(pair.first.id), plants.getValue(pair.second.id))))
        }
        checkOwner()
        return TidySnapshot(report, choices.associateBy { it.removal }, pairs)
    }

    suspend fun load(language: String): TidySnapshot = store.withPullLock { snapshot(language) }

    /** The write rule and its CAS originals must see the exact report used for the second tap. */
    private fun actions(inputs: Map<String, List<RawRecord>>) = TidyUpActions(object : RecordStore by store {
        override suspend fun list(space: RecordSpace, kind: String): List<RawRecord> {
            require(space == this@TidySession.space)
            return inputs.getValue(kind)
        }
    })

    suspend fun remove(choice: TidyChoice, language: String): TidyOutcome = change { c, inputs ->
        val fresh = snapshot(language, inputs)
        val newest = fresh.removals[choice.removal]
        if (newest == null) return@change emptyList<RecordWrite>() to TidyOutcome.Kept
        if (newest != choice) return@change emptyList<RecordWrite>() to TidyOutcome.Changed
        val result = actions(inputs).remove(c, CollectionRole.Editor, false, choice.removal, choice.removal)
        result.writes to if (result.removed) TidyOutcome.Removed else TidyOutcome.Kept
    }

    suspend fun dismiss(choice: PairChoice, language: String): TidyOutcome = change { c, inputs ->
        val fresh = snapshot(language, inputs).pairs[choice.pair.first.id to choice.pair.second.id]
        if (fresh != choice) return@change emptyList<RecordWrite>() to TidyOutcome.Changed
        listOf(actions(inputs).notTheSame(c, CollectionRole.Editor, false, choice.pair)) to TidyOutcome.Dismissed
    }

    private suspend fun change(
        build: suspend (WriteContext, MutableMap<String, List<RawRecord>>) -> Pair<List<RecordWrite>, TidyOutcome>,
    ): TidyOutcome {
        var committed = false
        try {
            return store.withPullLock {
                checkOwner()
                val inputs = mutableMapOf<String, List<RawRecord>>()
                val context = WriteContext(space, clock.now(), zone, createdBy = active.personId, newId = { kotlin.uuid.Uuid.random().toString() })
                val (writes, outcome) = build(context, inputs)
                val originals = linkedMapOf<RecordKey, RawRecord?>()
                val changed = linkedMapOf<RecordKey, RawRecord>()
                val rows = inputs.values.flatten().associateBy { it.key }
                for (write in writes) when (write) {
                    is RecordWrite.New -> {
                        require(write.record.key.space == space && write.record.key !in rows && write.record.key !in changed)
                        originals[write.record.key] = null
                        changed[write.record.key] = write.record
                    }
                    is RecordWrite.Edit -> {
                        require(write.key.space == space)
                        val original = checkNotNull(rows[write.key])
                        val old = changed[write.key] ?: original
                        val next = old.editToSave(write.edits)
                        if (next != old) { originals[write.key] = original; changed[write.key] = next }
                    }
                }
                checkOwner()
                if (changed.isNotEmpty()) {
                    try {
                        // One guarded transaction compares original bytes for every affected row. Never
                        // re-fetch a newer original and then apply edits computed from an older one.
                        store.saveRestore(changed.values.toList(), originals, null, ::checkOwner)
                        committed = true
                    } catch (cancelled: CancellationException) {
                        // SQLite might have committed before its caller was cancelled. No retry or old UI.
                        try {
                            withContext(NonCancellable) { committed = changed.all { (key, row) -> store.find(key) == row } }
                        } catch (receiptFailure: Exception) {
                            if (receiptFailure !== cancelled) cancelled.addSuppressed(receiptFailure)
                        }
                        throw cancelled
                    } catch (failure: Exception) {
                        if (!changed.all { (key, row) -> store.find(key) == row }) throw failure
                        committed = true
                    }
                }
                outcome
            }
        } finally {
            // Exactly once, for the captured owner only, after releasing the pull lock (also on cancellation).
            if (committed) saved()
        }
    }
}
