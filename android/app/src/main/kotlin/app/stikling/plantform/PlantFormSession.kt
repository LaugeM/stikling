package app.stikling.plantform

import app.stikling.ActiveRecords
import app.stikling.core.edits.EditAnswers
import app.stikling.core.names.NameSearchIndex
import app.stikling.core.names.PlantDictionary
import app.stikling.core.photos.StoredPhoto
import app.stikling.core.plantform.PlantFormDraft
import app.stikling.core.plantform.PlantFormRecords
import app.stikling.core.plantform.PlantFormSave
import app.stikling.core.plantform.startFromWish
import app.stikling.core.plantform.withGotWish
import app.stikling.core.propagations.PotChoice
import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.RecordStore
import app.stikling.core.sync.CollectionRole
import app.stikling.core.sync.RecordKinds
import app.stikling.core.today.WriteContext
import kotlin.time.Clock
import kotlin.time.Instant
import kotlin.uuid.Uuid
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.JsonObject

/** The form for one plant. A new one can be a young plant of the subject's parent. */
internal class PlantFormSession(
    store: RecordStore, clock: Clock, zone: TimeZone, language: String, subject: PlantFormSubject, active: ActiveRecords,
    isCurrent: () -> Boolean, saved: () -> Unit,
    /** A pot's name as the history has it, in centimetres. */
    private val potName: (PotChoice) -> String,
    dictionary: suspend () -> PlantDictionary = { PlantDictionary.Empty },
    write: FormWrite? = null, changed: () -> Unit = {}, failed: (Exception) -> Unit = {},
    newId: () -> String = { Uuid.random().toString() },
    searchIndex: suspend (PlantDictionary) -> NameSearchIndex = { NameSearchIndex(it, emptyList(), language) },
) : FormSession<PlantFormDraft>(store, clock, zone, language, subject, active, isCurrent, saved, dictionary, write, changed, failed, newId, searchIndex,
    shows = listOf(RecordKinds.wishes), saves = listOf(RecordKinds.wishes, RecordKinds.photos)) {
    private val space = active.space

    override fun isStored(records: PlantFormRecords) = records.isStored(subject.id)

    override fun opened(records: PlantFormRecords, stored: Boolean, now: Instant, kept: JsonObject?): Opened<PlantFormDraft> =
        Opened(
            if (!stored) records.startFromWish(records.new(subject.id, subject.parentId, now, subject.name, subject.copyOf), subject.wishId).let {
                if (subject.inbox.isEmpty()) it else it.copy(fromInbox = true)
            }
            else records.edit(subject.id) ?: kept?.let { records.replacing(RawRecord.read(space, RecordKinds.plants.name, it.toString())).edit(subject.id) },
        )

    override fun plan(draft: PlantFormDraft, records: PlantFormRecords, photos: List<StoredPhoto>, context: WriteContext, answers: EditAnswers, offeredWishId: String?): app.stikling.core.plantform.PlantFormOutcome {
        val result = PlantFormSave.plan(draft, records, photos, CollectionRole.Editor, context, language == "da", answers, potName)
        return records.withGotWish(result, draft, offeredWishId, CollectionRole.Editor, context)
    }
}
