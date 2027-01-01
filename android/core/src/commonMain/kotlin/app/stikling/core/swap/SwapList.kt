package app.stikling.core.swap

import app.stikling.core.care.SubjectType
import app.stikling.core.model.*
import app.stikling.core.names.EverydayNameBook
import app.stikling.core.plantform.PlantActionWrites
import app.stikling.core.plantform.PlantFormChecks
import app.stikling.core.plantform.SpareName
import app.stikling.core.storage.*
import app.stikling.core.sync.CollectionRole
import app.stikling.core.sync.guid
import app.stikling.core.stats.YearPhoto
import app.stikling.core.stats.yearPhoto
import app.stikling.core.tags.TagPageRules
import app.stikling.core.today.RecordWrite
import app.stikling.core.today.WriteContext
import app.stikling.core.today.displayName
import kotlinx.serialization.json.*

enum class Offer { Cutting, OnRequest, Plant }

data class Held(val name: String, val price: String?)

data class SwapRow(
    val kind: Offer, val id: String, val display: String, val subtitle: String?, val count: Int,
    /** The mixed list names the kind of batch; its sort order and share text do not use that prefix. */
    val listName: String, val type: PropagationType?, val stage: PropagationStage?, val cover: YearPhoto?, val held: List<Held>,
    internal val reserved: Boolean, internal val botanical: String?, internal val nickname: String?,
    internal val everyday: String?, internal val number: String?,
)

data class SharedOffer(
    val kind: Offer, val name: String, val count: Int, val stage: PropagationStage?,
    val cover: YearPhoto?, val details: List<Held>,
)

private data class Group(val kind: Offer, val name: String, val stage: PropagationStage?, val number: String?)
private fun List<Held>.distinctNames() = distinctBy { DotNetText.ignoreCaseKey(it.name) }

class SwapList internal constructor(val rows: List<SwapRow>, val tagged: List<RawRecord>, private val language: String) {
    fun pictures(unnamed: String, nicknames: Boolean) = group(unnamed, nicknames, picture = true, details = false)
    fun text(unnamed: String, nicknames: Boolean, details: Boolean) = group(unnamed, nicknames, picture = false, details)

    /** Called with the live list inside the write lock; the button can convert only the reviewed plants. */
    fun convertTagged(shown: SwapList, mark: String, role: CollectionRole, ctx: WriteContext): List<RecordWrite> {
        check(tagged.map { it.key }.toSet() == shown.tagged.map { it.key }.toSet())
        return PlantActionWrites.setSpare(tagged, mark, role, ctx)
    }

    private fun group(unnamed: String, nicknames: Boolean, picture: Boolean, details: Boolean): List<SharedOffer> {
        val offered = rows.filter { it.count > 0 && (it.kind == Offer.Cutting || !it.reserved || details) }
        val groups = offered.groupBy { row ->
            val name = if (row.botanical == null) row.nickname ?: unnamed else buildString {
                append(row.botanical)
                if (!picture && row.everyday != null) append(" (${row.everyday})")
                if (nicknames && row.nickname != null) append(" \"${row.nickname}\"")
            }
            Group(row.kind, name, row.stage, row.number)
        }
        val order = compareBy<Group> { it.kind }.thenBy(displayNameOrder(language)) { it.name }
            .thenBy { it.stage }.thenBy { it.number }
        return groups.keys.sortedWith(order).map { key ->
            val members = groups.getValue(key)
            SharedOffer(key.kind, key.number?.let { "#$it " }.orEmpty() + key.name,
                members.sumOf { it.count }, key.stage, if (picture) members.firstNotNullOfOrNull { it.cover } else null,
                if (details) members.flatMap { it.held }.distinctNames() else emptyList())
        }
    }
}

private fun RawRecord.value(field: String) = data.webField(field)?.jsonPrimitive?.contentOrNull

suspend fun loadSwap(
    store: RecordStore, space: RecordSpace, reader: RecordReader, book: EverydayNameBook, language: String,
): SwapList {
    val reservations = store.list(space, "promises").mapNotNull { raw ->
        reader.decode<Promise>(raw.data)?.takeIf { it.isReserved }?.let { it to raw.value("price") }
    }.sortedBy { it.first.madeOn }.groupBy { it.first.of to it.first.subjectId }
    val covers = store.list(space, "photos").mapNotNull { raw ->
        reader.decode<Photo>(raw.data)?.takeUnless { it.isReference }?.let { it.id to (it to yearPhoto(raw.data)) }
    }.toMap()
    val rows = mutableListOf<SwapRow>()
    val tagged = mutableListOf<RawRecord>()
    fun add(raw: RawRecord, subject: Subject, kind: Offer, available: Int) {
        val propagation = subject as? Propagation
        val batch = propagation != null
        val of = if (batch) PromiseOf.Propagation else PromiseOf.Plant
        val held = reservations[of to subject.id].orEmpty()
        val names = held.mapNotNull { (promise, price) ->
            promise.to?.trim()?.takeIf(String::isNotEmpty)?.let { Held(it, price) }
        }.distinctNames()
        val left = if (!batch) 1 else (available - held.sumOf { it.first.count ?: 1 }).coerceAtLeast(0)
        if (left == 0 && names.isEmpty()) return
        val nick = subject.nickname?.trim()?.ifEmpty { null }
        val species = subject.species.takeUnless { subject.nameQualifier in listOf(NameQualifier.Sp, NameQualifier.Unknown) }
        val botanical = if (listOf(subject.genus, species, subject.cultivar, subject.nameNote).all { it.isNullOrBlank() }) null
            else Plant("", null, subject.genus, species, subject.cultivar, subject.nameQualifier, subject.nameNote).displayName(language)
        val called = book.of(subject.genus, species, subject.cultivar)
        val type = if (batch) SubjectType.Propagation else SubjectType.Plant
        val cover = covers[guid(raw.value("coverPhotoId"))]?.takeIf { (photo, _) ->
            (photo.subjectId == subject.id && photo.subjectType == type) ||
                (!batch && photo.subjectType == SubjectType.Propagation &&
                    photo.subjectId == guid(raw.value("fromPropagationId")))
        }
        val display = subject.displayName(language)
        rows += SwapRow(kind, subject.id, display,
            if (nick != null && botanical != null) botanical else called, left,
            if (batch) subject.displayName(language, list = true) else display, propagation?.type, propagation?.stage,
            cover?.second, names, held.isNotEmpty(), botanical, nick, called,
            if (batch) null else PlantFormChecks.number(raw.value("collectionNumber")))
    }
    for (raw in store.list(space, "plants")) {
        val plant = reader.plantForList(raw.data)?.takeIf { it.inCollection } ?: continue
        val mark = raw.value("spare")
        when (mark?.let { DotNetEnum.parse(it, SpareName.entries, ignoreCase = true) }) {
            SpareName.CuttingsToSpare -> add(raw, plant, Offer.OnRequest, 1)
            SpareName.UpForSwap -> add(raw, plant, Offer.Plant, 1)
            // Converting is a write, not a way to restore a plant deleted by sync.
            null -> if (mark == null && raw.isLiveForLinks() && plant.tags.any { TagPageRules.same(it, "For swap") }) tagged += raw
        }
    }
    for (raw in store.list(space, "propagations")) {
        val batch = reader.decode<Propagation>(raw.data)?.takeIf { it.isActive } ?: continue
        val count = minOf(raw.value("spareCount")?.toIntOrNull() ?: 0, batch.remainingCount)
        if (count > 0) add(raw, batch, Offer.Cutting, count)
    }
    return SwapList(rows.sortedWith(compareBy<SwapRow> { it.kind }.thenBy(displayNameOrder(language)) { it.display }), tagged, language)
}
