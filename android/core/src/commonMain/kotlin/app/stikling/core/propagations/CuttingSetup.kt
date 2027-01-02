package app.stikling.core.propagations

import app.stikling.core.model.DotNetEnum
import app.stikling.core.plantform.ArrivalName
import app.stikling.core.plantform.ArrivalProblemName
import app.stikling.core.model.Propagation
import app.stikling.core.model.RecordReader
import app.stikling.core.today.displayName
import app.stikling.core.sync.string
import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.RecordKey
import app.stikling.core.storage.isLiveForLinks
import app.stikling.core.sync.RecordKinds
import kotlinx.datetime.LocalDate

/** Values already saved by the web and the Android form. These projections never write a record. */
data class CuttingSetup(
    val splitFromId: String? = null, val splitFromName: String? = null,
    val container: String? = null, val mix: MixChoice? = null, val mixedOn: LocalDate? = null,
    val rootingAids: List<String> = emptyList(), val traits: List<String> = emptyList(),
    val poorArrival: Boolean = false, val arrivalProblems: List<String> = emptyList(), val arrivalNote: String? = null,
)

internal suspend fun PropagationLoader.cuttingSetup(batch: Batch, language: String): CuttingSetup {
    suspend fun live(kind: String, id: String?): RawRecord? {
        if (id == null) return null
        val key = RecordKey(space, kind, id)
        return store.find(key)?.takeIf { it.key == key && it.data.id("id") == id && it.isLiveForLinks() }
    }
    val data = live(RecordKinds.propagations.name, batch.id)?.data ?: return CuttingSetup()
    val from = live(RecordKinds.propagations.name, data.id("splitFromId")?.takeUnless { it == batch.id })
    val source = from?.let { row ->
        try { RecordReader(zone).decode<Propagation>(row.data)?.displayName(language) } catch (_: IllegalArgumentException) { null }
    }

    val mix = live(RecordKinds.soilMixes.name, data.id("soilMixId"))?.let { row ->
        row.data.text("name")?.let { MixChoice(row.key.id, it, soilMixRecipe(row.data, language), row.data.batchPresent("retiredOn")) }
    }
    val mixedOn = if (mix == null) null else live(RecordKinds.soilBatches.name, data.id("soilBatchId"))
        ?.data?.takeIf { it.id("soilMixId") == mix.id }?.day("mixedOn")

    val potId = data.id("containerPotId")
    val oldName = data.text("container")
    val pots = when {
        potId != null -> listOfNotNull(live(RecordKinds.pots.name, potId))
        oldName != null -> store.list(space, RecordKinds.pots.name).filter { it.isLiveForLinks() && it.data.id("id") == it.key.id }
        else -> emptyList()
    }
    val container = batchContainer(batchContainers(pots, zone), data)?.data?.text("name") ?: oldName

    // A bad optional field from another version must not hide the rest of the profile.
    fun words(field: String) = try { data.batchList(field) } catch (_: IllegalArgumentException) { emptyList<String>() }
    val poor = data.batchChoice("arrivedIn")?.let { element ->
        element.string?.let { DotNetEnum.parse(it, ArrivalName.entries) }
    } == ArrivalName.Poor
    val problems = (data.batchChoice("arrivalProblems") as? kotlinx.serialization.json.JsonArray).orEmpty().mapNotNull { item ->
        item.string?.let { DotNetEnum.parse(it, ArrivalProblemName.entries)?.name }
    }.distinct()
    return CuttingSetup(from?.key?.id.takeIf { source != null }, source, container, mix, mixedOn,
        words("rootingAids").distinct().sortedBy(PropagationFormRow.aids::indexOf), words("traits"), poor,
        if (poor) problems else emptyList(), data.text("arrivalNote"))
}

/** The existing edit form can start at a date from the profile without inventing another writer. */
enum class CuttingProfileField(val route: String, val field: String) {
    Root("first-root", "firstRootOn"),
    Leaf("first-leaf", "firstLeafOn"),
}
