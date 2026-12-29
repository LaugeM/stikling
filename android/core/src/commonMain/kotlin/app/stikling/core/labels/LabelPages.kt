package app.stikling.core.labels

import app.stikling.core.storage.webField
import app.stikling.core.model.DotNetEnum
import app.stikling.core.model.DotNetText
import app.stikling.core.model.NameQualifier
import app.stikling.core.names.PlantNames
import app.stikling.core.plantform.PlantFormChecks
import app.stikling.core.plantform.formText
import app.stikling.core.plantform.looseStart
import app.stikling.core.settings.DateStyle
import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.RecordKey
import app.stikling.core.storage.RecordOwner
import app.stikling.core.storage.RecordSpace
import app.stikling.core.storage.RecordStore
import app.stikling.core.sync.RecordKinds
import app.stikling.core.sync.guid
import app.stikling.core.sync.string
import app.stikling.core.sync.timestamp
import app.stikling.core.today.TodayStrings
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.number
import kotlinx.serialization.json.*

/** Supplies the platform's localized month abbreviation and the Got/Started resource with its single argument. */
interface LabelWords {
    val language: String
    val dateStyle: DateStyle
    fun shortMonth(month: Int): String
    fun dateLine(plant: Boolean, date: String): String
}

data class LabelItem(
    val id: String, val isPlant: Boolean, val number: String?, val name: String,
    val botanical: String?, val dateLine: String?, val link: String,
) {
    fun shown(choices: LabelChoices): LabelInk = choices.visibleParts().let { p ->
        LabelInk(number.takeIf { p.number },name.takeIf { p.name },botanical.takeIf { p.botanical },
            dateLine.takeIf { p.date },link.takeIf { p.qr })
    }
}

/** Fields to lay out in this order; the link, if present, is the payload, not a QR image. */
data class LabelInk(val number: String?, val name: String?, val botanical: String?, val date: String?, val qr: String?)

data class LabelSelection(val plants: List<String>, val cuttings: List<String>) {
    private val plantIds = plants.toSet()
    private val cuttingIds = cuttings.toSet()
    fun includes(item: LabelItem) = item.id in if (item.isPlant) plantIds else cuttingIds

    /** Like the web's new query, an explicit removal keeps only the labels still on this sheet. */
    fun without(item: LabelItem, loaded: LabelPage): LabelSelection =
        loaded.copy(items = loaded.items.filter(::includes)).without(item).selection()

    companion object {
        fun read(plants: String?, cuttings: String?): LabelSelection {
            fun ids(s: String?) = s.orEmpty().split(',').mapNotNull { LabelRoutes.guidInput(it, wrappers = true) }.distinct()
            return LabelSelection(ids(plants),ids(cuttings))
        }
    }
}

data class LabelPage(val items: List<LabelItem>, val backToCuttings: Boolean, val choices: LabelChoices) {
    /** Excludes only this label. The new query contains the items actually found, in their current order. */
    fun without(item: LabelItem): LabelPage {
        val remaining = items.filterNot { it.id == item.id && it.isPlant == item.isPlant }
        return copy(items = remaining,backToCuttings = remaining.isNotEmpty() && remaining.none { it.isPlant })
    }
    fun selection() = LabelSelection(items.filter { it.isPlant }.map { it.id },items.filterNot { it.isPlant }.map { it.id })
}

/** Reads each requested collection kind once, in the active collection. The page never writes a collection record. */
class LabelPageLoader(private val store: RecordStore, private val space: RecordSpace, private val zone: TimeZone) {
    init { require(space.owner == RecordOwner.Collection) }

    suspend fun load(plants: String?, cuttings: String?, words: LabelWords, deviceChoices: String? = null,
                     base: String = LabelRoutes.defaultBase): LabelPage {
        val selected = LabelSelection.read(plants,cuttings)
        suspend fun items(ids: List<String>, plant: Boolean): List<LabelItem> {
            if (ids.isEmpty()) return emptyList()
            val kind = if (plant) RecordKinds.plants.name else RecordKinds.propagations.name
            val lookup = mutableMapOf<String,JsonObject>()
            for (record in store.list(space,kind)) {
                if (record.data.deleted(zone)) continue
                val id = requireNotNull(guid(record.data.word("id"))) { "A label has an unreadable id." }
                require(lookup.put(id,record.data) == null) { "Two live rows have the same label id." }
            }
            return ids.mapNotNull { id -> lookup[id]?.let { content(id,plant,it,words,base) } }
        }
        // The back link is based on the original query even when an id is not found.
        return LabelPage(items(selected.plants,true) + items(selected.cuttings,false),
            formText(plants) == null && formText(cuttings) != null, LabelChoices.fromDeviceJson(deviceChoices))
    }

    /** The label link is a lookup by storage id. A live plant wins over a cutting, and a live cutting wins over a deleted plant. */
    suspend fun open(code: String?, access: LabelAccess): LabelDestination {
        val id = LabelRoutes.parseCode(code) ?: return LabelDestination.Bad
        suspend fun row(kind: String): RawRecord? = store.find(RecordKey(space,kind,id))
        val plant = row(RecordKinds.plants.name)
        if (plant != null && !plant.data.deleted(zone)) return LabelDestination.Open("plants/$id")
        val cutting = row(RecordKinds.propagations.name)
        if (cutting != null && !cutting.data.deleted(zone)) return LabelDestination.Open("propagations/$id")
        return access.missing(id,plant != null || cutting != null)
    }

    companion object {
        fun content(id: String, plant: Boolean, row: JsonObject, words: LabelWords, base: String = LabelRoutes.defaultBase): LabelItem {
            val nickname = formText(row.word("nickname"))
            val q = row.bound("nameQualifier").string?.let { DotNetEnum.parse(it,NameQualifier.entries) }
            val rawGenus = formText(row.word("genus"))
            val genus = if (rawGenus != null && (rawGenus[0].code > 127 || 'İ' in rawGenus)) {
                val first = rawGenus[0]
                (if (first == 'ı') first else first.uppercaseChar()).toString() + invariantLower(rawGenus.drop(1))
            } else PlantNames.genus(rawGenus)
            val rawSpecies = PlantNames.speciesToLookUp(row.word("species"),q?.name)
            val species = if (rawSpecies != null && 'İ' in rawSpecies) formText(rawSpecies)?.let(::invariantLower)
                else PlantNames.species(rawSpecies)
            val cultivar = PlantNames.cultivar(row.word("cultivar"))
            val prefix = when {
                q == NameQualifier.Sp && genus != null -> "sp."
                q == NameQualifier.Cf && species != null -> "cf."
                q == NameQualifier.Aff && species != null -> "aff."
                else -> null
            }
            val botanical = listOfNotNull(genus,prefix,species,cultivar?.let { "'$it'" },formText(row.word("nameNote")))
                .joinToString(" ").ifEmpty { null }
            val name = nickname ?: botanical ?: TodayStrings.format(words.language,when {
                plant && q == NameQualifier.Unknown -> "Plants.NameUnknown"
                plant -> "NameNone"
                q == NameQualifier.Unknown -> "Propagations.NameUnknown"
                else -> "UnnamedPropagation"
            })
            val rawNumber = row.word("collectionNumber")
            val number = if (rawNumber != null && 'İ' in rawNumber) {
                formText(rawNumber)?.let(::invariantLower)?.removePrefix("#")?.let(::formText)
            } else PlantFormChecks.number(rawNumber)
            val date = if (plant) row.word("acquiredOn")?.let(DotNetText::trim) else {
                val value = row.bound("startedOn")
                if (value == null) null else requireNotNull(value.string) { "Cannot read the start date." }.also {
                    require(it.length == 10) { "A cutting needs a complete start date." }
                }.takeUnless { it == "0001-01-01" }
            }
            val line = date?.let { text ->
                val d = requireNotNull(looseStart(text)) { "Cannot read the label date." }
                words.dateLine(plant,formatDate(d,text.length,words))
            }
            return LabelItem(id,plant,number,name,botanical?.takeUnless { DotNetText.ignoreCaseKey(it) == DotNetText.ignoreCaseKey(name) },
                line,LabelRoutes.forId(id,base))
        }

        // Invariant casing leaves dotted capital I unchanged; most shared form helpers use English casing.
        private fun invariantLower(s: String) = s.split('İ').joinToString("İ",transform = DotNetText::lower)

        private fun formatDate(d: LocalDate, precision: Int, w: LabelWords): String {
            val year = d.year.toString().padStart(4,'0')
            if (precision == 4) return year
            val month = w.shortMonth(d.month.number)
            if (precision == 7) return "$month $year"
            return when (w.dateStyle) {
                DateStyle.DayFirst -> d.day.toString() + (if (w.language.substringBefore('-').equals("da",true)) ". " else " ") + month + " " + year
                DateStyle.MonthFirst -> "$month ${d.day}, $year"
                DateStyle.YearFirst -> d.toString()
            }
        }
    }
}

// Use the shared web reader for ordinary keys. Kotlin's ignoreCase also matches the long s and dotless i;
// System.Text.Json does not. An unknown extension must not replace a real label field.
private fun JsonObject.bound(name: String): JsonElement? = if (keys.all { k -> k.all { it.code < 128 } }) webField(name)
    else entries.lastOrNull { DotNetText.ignoreCaseKey(it.key) == DotNetText.ignoreCaseKey(name) }?.value
private fun JsonObject.word(name: String): String? = bound(name)?.takeUnless { it == JsonNull }?.let {
    requireNotNull(it.string) { "Cannot read the label field $name." }
}
private fun JsonObject.deleted(zone: TimeZone): Boolean = word("deletedAt")?.let {
    requireNotNull(timestamp(it,zone)) { "Cannot read the deletion time." }; true
} ?: false

sealed interface LabelDestination {
    data class Open(val path: String): LabelDestination
    data object Bad: LabelDestination
    data object Deleted: LabelDestination
    data object Waiting: LabelDestination
    data object SyncFailed: LabelDestination
    data class SignedOut(val signInPath: String?): LabelDestination
    data object NotMine: LabelDestination
}
data class LabelAccess(val accountAvailable: Boolean, val wasSignedIn: Boolean, val syncing: Boolean,
                       val hasSynced: Boolean, val syncFailed: Boolean, val elapsedMs: Long) {
    internal fun missing(id: String, deleted: Boolean): LabelDestination = when {
        deleted -> LabelDestination.Deleted
        !accountAvailable || !wasSignedIn -> LabelDestination.SignedOut(
            if (accountAvailable) "sign-in?return=l%2F" + id.replace("-","") else null)
        syncing || (!hasSynced && !syncFailed && elapsedMs < 20_000) -> LabelDestination.Waiting
        syncFailed -> LabelDestination.SyncFailed
        else -> LabelDestination.NotMine
    }
}
