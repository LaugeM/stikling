package app.stikling.crosses

import app.stikling.ActiveRecords
import app.stikling.core.compare.CrossComparisonLoader
import app.stikling.core.names.namesInUse
import app.stikling.core.crosses.*
import app.stikling.core.edits.*
import app.stikling.core.storage.*
import app.stikling.core.sync.CollectionRole
import app.stikling.core.today.*
import app.stikling.storage.saveWrites
import kotlin.time.Clock
import kotlin.uuid.Uuid
import kotlinx.datetime.*
import kotlinx.serialization.json.*

internal fun JsonObject.word(name: String): String? = (webField(name) as? JsonPrimitive)?.contentOrNull
internal open class RowGone: Exception()
internal class GerminationReceiptChanged : Exception()
internal class DeleteChanged(val latest: RawRecord): RowGone()
internal class BreedingDeleteFailed(val kind: SeedRecordKind, cause: Exception): Exception(cause)

/** Real reads and atomic writes for one collection; never opens a network connection. */
internal class BreedingSession(
    private val store: RecordStore, private val active: ActiveRecords, internal val language: String,
    private val current: () -> Boolean, private val saved: () -> Unit,
    private val clock: Clock = Clock.System, internal val zone: TimeZone = TimeZone.currentSystemDefault(),
) {
    val space get() = active.space
    suspend fun lotNames() = store.namesInUse(space)
    val today get() = clock.now().toLocalDateTime(zone).date
    private val role = if(active.canEdit) CollectionRole.Editor else active.role ?: CollectionRole.Viewer
    private fun fresh() { if (!current()) throw RowGone() }
    suspend fun load(withCovers: Boolean = false): BreedingPages { fresh(); return BreedingPageLoader(store,space,zone).load(language,role,withCovers).also { fresh() } }
    suspend fun compare(details: Boolean) = CrossComparisonLoader(store,space,zone).load(details,language,role).also { fresh() }
    private fun ctx(ids: () -> String = { Uuid.random().toString() }) = WriteContext(space,clock.now(),zone,createdBy=active.personId,newId=ids)
    private suspend fun row(kind: SeedRecordKind,id: String) = store.find(RecordKey(space,kind.wire,id))
    private fun live(r: RawRecord?) = r?.takeIf { it.isLiveForLinks() }
    private suspend fun <T> write(build: suspend () -> Pair<List<RecordWrite>,T>) =
        store.saveWrites({ current() && active.canEdit },saved,::RowGone,build).second

    /** [opened] and [newId] belong to this opening, not to the most recent refresh. */
    suspend fun save(kind: SeedRecordKind, opened: String?, newId: String, fields: JsonObject, route: BreedingRoute,
                     answers: EditAnswers, lotOpening: String? = null, derivedAtOpen: String? = null,
                     tombstoneAtOpen: String? = null, sourceAtOpen: String? = null): String = write {
        val pages = load()
        var before = opened?.let { RawRecord.read(space,kind.wire,it) }
        val start = if (before == null && kind == SeedRecordKind.Lot)
            BreedingForms.newLot(pages,today,route.cross,route.another) else null
        val id = before?.key?.id ?: derivedAtOpen ?: start?.derived?.id ?: start?.redirect ?: newId
        if(derivedAtOpen != null && id !in listOf(start?.derived?.id,start?.redirect)) throw RowGone()
        val stored = row(kind,id)
        // Only a deletion both readers agree on can be reused without a restore question.
        val contested = before == null && derivedAtOpen != null && lotOpening != null && stored != null &&
            (!stored.data.isDeletedToAll() || tombstoneAtOpen != stored.json)
        if(contested){
            // The very first lot has the same id on every device. Merge against what this user opened, not
            // against the changed parent or against the other device's already-completed lot.
            val baseline=Json.parseToJsonElement(requireNotNull(lotOpening)).jsonObject
            before=RawRecord.read(space,kind.wire,JsonObject(baseline + ("id" to JsonPrimitive(id))).toString())
        } else if (before == null && (start?.redirect != null || stored != null && start?.derived == null)) {
            if (live(stored) == null) throw RowGone()
            return@write emptyList<RecordWrite>() to id
        }
        // SellerWrites can create a seller before the lot. Never give both records the form's id.
        val context = ctx()
        BreedingEditRules.save(kind,before,stored,id,fields,pages,if(contested)null else start,context,today,role,answers,sourceAtOpen ?: before?.data?.word("source")) to id
    }

    /** Reject a stale destructive confirmation or stale quick action; re-read and show the new record first. */
    suspend fun remove(kind: SeedRecordKind, shown: RawRecord) = write {
        val latest = row(kind,shown.key.id)?.takeUnless { it.isDeleted() } ?: return@write emptyList<RecordWrite>() to Unit
        if (latest.json != shown.json) throw DeleteChanged(latest)
        BreedingForms.delete(kind,latest,shown.key.id,ctx(),role) to Unit
    }
    suspend fun outcome(shown: RawRecord,took: Boolean) = write {
        val latest=live(row(SeedRecordKind.Cross,shown.key.id)) ?: throw RowGone()
        if (latest.data.word("outcome") != shown.data.word("outcome") || shown.data.word("outcome") != null) throw RowGone()
        listOf(BreedingForms.setOutcome(latest,took,ctx(),role)) to Unit
    }
    suspend fun used(shown: RawRecord, used: Boolean) = write {
        val latest=live(row(SeedRecordKind.Lot,shown.key.id)) ?: throw RowGone()
        if(latest.data.word("usedUpOn")!=shown.data.word("usedUpOn")) throw RowGone()
        listOf(BreedingForms.setUsedUp(latest,used,today,ctx(),role)) to Unit
    }
    suspend fun test(lot: String,id: String,day: LocalDate,sown: Int?,up: Int?,note: String?) = write {
        val subject=live(row(SeedRecordKind.Lot,lot)) ?: throw RowGone()
        row(SeedRecordKind.Test,id)?.let { previous ->
            if (!previous.matchesGerminationDraft(lot, day, sown, up, note)) throw GerminationReceiptChanged()
            return@write emptyList<RecordWrite>() to Unit
        }
        listOf(BreedingForms.addTest(subject,day,sown,up,note,ctx { id },role)) to Unit
    }
}