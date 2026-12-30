package app.stikling.identify

import app.stikling.ActiveRecords
import app.stikling.core.model.*
import app.stikling.core.plantform.FullPlantFormWrites
import app.stikling.core.plantform.PlantLookups
import app.stikling.core.propagations.PropagationFormWrites
import app.stikling.core.storage.*
import app.stikling.core.sync.CollectionRole
import app.stikling.core.sync.guid
import app.stikling.core.today.RecordWrite
import app.stikling.core.today.WriteContext
import kotlin.time.Clock
import kotlin.uuid.Uuid
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.*

/** A suggestion on a profile is a guess. Keep newer unrelated edits and refuse a different name. */
internal suspend fun saveIdentified(
    store: RecordStore, active: ActiveRecords, opened: RawRecord, genus: String, species: String, current: () -> Boolean,
) = withContext(Dispatchers.Default) {
    check(active.canEdit && active.space == opened.key.space && current())
    store.withPullLock {
        val row = checkNotNull(store.find(opened.key))
        check(!row.isDeleted() && !opened.isDeleted())
        for (field in listOf("genus", "species", "cultivar", "nameQualifier", "parentPlantId")) {
            check(row.data.webField(field) == opened.data.webField(field))
        }
        val zone = TimeZone.currentSystemDefault()
        val reader = RecordReader(zone)
        val subject: Subject = when (row.key.kind) {
            "plants" -> checkNotNull(reader.decode<Plant>(row.data)).also { check(it.status == PlantStatus.Active) }
            "propagations" -> checkNotNull(reader.decode<Propagation>(row.data)).also { check(it.isActive) }
            else -> error("Expected a plant or propagation.")
        }
        check(subject.genus.isNullOrBlank() || subject.nameQualifier != null)
        if (subject is Propagation && subject.genus.isNullOrBlank()) {
            val parent = guid((row.data.webField("parentPlantId") as? JsonPrimitive)?.contentOrNull)
            if (parent != null) {
                val plant = store.find(RecordKey(active.space, "plants", parent))?.takeUnless { it.isDeleted() }?.let { reader.decode<Plant>(it.data) }
                check(plant?.genus.isNullOrBlank())
            }
        }
        val fields = buildJsonObject {
            put("genus", genus)
            put("species", species)
            if (!subject.genus?.trim().equals(genus, true) || !subject.species?.trim().equals(species, true)) {
                put("cultivar", JsonNull)
            }
            put("nameQualifier", if (subject.nameQualifier == NameQualifier.Aff) "Aff" else "Cf")
        }
        val context = WriteContext(active.space, Clock.System.now(), zone, active.personId) { Uuid.random().toString() }
        val writes = if (subject is Plant) {
            FullPlantFormWrites.edit(row, fields, PlantLookups(), CollectionRole.Editor, context)
        } else {
            PropagationFormWrites(context, CollectionRole.Editor)
                .update(row, row, fields, store.list(active.space, "plants")).writes
        }
        val records = writes.map { write ->
            when (write) {
                is RecordWrite.New -> write.record
                is RecordWrite.Edit -> {
                    check(write.key == row.key)
                    row.editToSave(write.edits)
                }
            }
        }
        check(current())
        store.saveLocal(records)
    }
}
