package app.stikling.batchform

import app.stikling.ActiveRecords
import app.stikling.StiklingApplication
import app.stikling.core.care.SubjectType
import app.stikling.core.edits.EditAnswers
import app.stikling.core.names.NameSearchIndex
import app.stikling.core.names.PlantDictionary
import app.stikling.core.photos.StoredPhoto
import app.stikling.core.plantform.PlantFormRecords
import app.stikling.core.propagations.BatchFormDraft
import app.stikling.core.propagations.BatchFormRequest
import app.stikling.core.propagations.BatchFormSave
import app.stikling.core.propagations.PotChoice
import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.RecordStore
import app.stikling.core.sync.CollectionRole
import app.stikling.core.sync.RecordKinds
import app.stikling.core.today.WriteContext
import app.stikling.plantform.FormSession
import app.stikling.plantform.FormTools
import app.stikling.plantform.FormViewModel
import app.stikling.plantform.FormWrite
import app.stikling.plantform.PlantFormSubject
import kotlin.time.Clock
import kotlin.time.Instant
import kotlin.uuid.Uuid
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.JsonObject

/** The form for one propagation. A new one can be taken from the subject's parent. */
internal class BatchFormSession(
    store: RecordStore, clock: Clock, zone: TimeZone, language: String, subject: PlantFormSubject, active: ActiveRecords,
    isCurrent: () -> Boolean, saved: () -> Unit,
    /** A pot's name as the history has it, in centimetres. */
    private val potName: (PotChoice) -> String,
    dictionary: suspend () -> PlantDictionary = { PlantDictionary.Empty },
    write: FormWrite? = null, changed: () -> Unit = {}, failed: (Exception) -> Unit = {},
    newId: () -> String = { Uuid.random().toString() },
    searchIndex: suspend (PlantDictionary) -> NameSearchIndex = { NameSearchIndex(it, emptyList(), language) },
) : FormSession<BatchFormDraft>(store, clock, zone, language, subject, active, isCurrent, saved, dictionary, write, changed, failed, newId, searchIndex,
    shows = BatchFormSave.kinds, saves = BatchFormSave.kindsToSave) {
    private val space = active.space

    override fun isStored(records: PlantFormRecords) = records.isBatchStored(subject.id)

    override fun opened(records: PlantFormRecords, stored: Boolean, now: Instant, kept: JsonObject?): Opened<BatchFormDraft> {
        val request = if (stored) BatchFormRequest(id = subject.id) else BatchFormRequest(parentId = subject.parentId, lotId = subject.lotId, wishId = subject.wishId)
        val data = records.batch(request, now, language)
            ?: kept?.let { records.replacing(RawRecord.read(space, RecordKinds.propagations.name, it.toString())).batch(request, now, language) }
            ?: return Opened(null)
        return Opened(if (stored) records.editBatch(data) else records.newBatch(subject.id, data, request, now), data)
    }

    override fun plan(draft: BatchFormDraft, records: PlantFormRecords, photos: List<StoredPhoto>, context: WriteContext, answers: EditAnswers, offeredWishId: String?) =
        BatchFormSave.plan(draft, records, photos, CollectionRole.Editor, context, potName, offeredWishId, answers)
}

internal class BatchFormViewModel(app: StiklingApplication, private val subject: PlantFormSubject, formId: String, private val active: ActiveRecords, private val language: String) :
    FormViewModel<BatchFormDraft>(app, subject, formId, active, SubjectType.Propagation, language) {
    override fun session(tools: FormTools) = with(tools) {
        BatchFormSession(store, clock, zone, language, subject, active, isCurrent, saved, potName, dictionary, write, changed, failed,
            searchIndex = searchIndex)
    }
}
