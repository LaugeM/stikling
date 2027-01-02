package app.stikling.core.timeline

import app.stikling.core.care.SubjectType
import app.stikling.core.model.*
import app.stikling.core.pots.LibraryPot
import app.stikling.core.storage.*
import app.stikling.core.sync.guid
import app.stikling.core.sync.string
import app.stikling.core.sync.timestamp
import app.stikling.core.today.Mentions
import app.stikling.core.today.displayName
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import kotlinx.serialization.json.*

private val SubjectType.storeKind get() = when (this) {
    SubjectType.Plant -> "plants"
    SubjectType.Propagation -> "propagations"
    SubjectType.Pot -> "pots"
    else -> error("Not a mention target")
}

// System.Text.Json accepts the enum's integer as well as its name. Only a genuinely absent field has its default.
private fun <T : Enum<T>> JsonObject.webEnum(key: String, entries: List<T>): T? {
    val value = webField(key) ?: return entries.first()
    return (value as? JsonPrimitive)?.contentOrNull?.let { DotNetEnum.parse(it, entries, ignoreCase = true) }
}

/** Names are snapshots in the note; the kind and id, not the name, decide where a link opens. */
data class MentionTarget(val kind: SubjectType, val id: String) {
    companion object {
        fun read(raw: JsonObject): MentionTarget? {
            val kind = raw.webEnum("kind", SubjectType.entries) ?: return null
            return if (kind !in kinds) null else guid(raw.webField("id").string)?.let { MentionTarget(kind, it) }
        }
        internal val kinds = listOf(SubjectType.Plant, SubjectType.Propagation, SubjectType.Pot)
    }
}

data class MentionChoice(val target: MentionTarget, val name: String, val detail: String? = null) {
    fun raw() = buildJsonObject { put("kind", target.kind.name); put("id", target.id); put("name", name) }
}

data class MentionedNote(
    val day: LocalDate, val snippet: String, val sourceId: String, val entryId: String,
    val source: MentionChoice? = null, val pest: Pest? = null,
)
data class MentionProfile(val live: Set<MentionTarget> = emptySet(), val notes: List<MentionedNote> = emptyList())

/** Reads only local records. The full name catalogue is needed only after someone types @. */
class MentionReader(private val store: RecordStore, private val space: RecordSpace, private val zone: TimeZone,
    private val language: String, private val potFamily: (LibraryPot) -> String) {
    private val reader = RecordReader(zone)

    suspend fun choices(own: String): List<MentionChoice> {
        val ownId = guid(own)
        return MentionTarget.kinds.flatMap { kind ->
            store.select(space, kind.storeKind) { row ->
                if (row.key.id == ownId) null else choice(row, kind)
            }
        }
    }

    private fun choice(row: RawRecord, kind: SubjectType): MentionChoice? {
        if (!row.isLiveForLinks()) return null
        val target = MentionTarget(kind, row.key.id)
        return try {
            when (kind) {
                SubjectType.Plant -> reader.decode<Plant>(row.data)?.let { p ->
                    val name = p.displayName(language)
                    val botanical = p.copy(nickname = null).displayName(language).takeIf { it != name &&
                        listOf(p.genus, p.species, p.cultivar, p.nameNote).any { value -> !value.isNullOrBlank() } }
                    MentionChoice(target, name, botanical)
                }
                SubjectType.Propagation -> reader.decode<Propagation>(row.data)?.let { MentionChoice(target, it.displayName(language)) }
                SubjectType.Pot -> LibraryPot.from(row.data).let { MentionChoice(target, it.name?.let(DotNetText::trim)?.ifEmpty { null } ?: potFamily(it)) }
                else -> null
            }
        } catch (_: IllegalArgumentException) { null } // A single unreadable record is not a target.
    }

    /**
     * Which of [outgoing] are live links, and the notes that name [own]. A note that names no record of its own, as one
     * on a pest case, has only the links.
     */
    suspend fun profile(own: String, outgoing: List<JsonObject>): MentionProfile {
        val live = outgoing.mapNotNull(MentionTarget::read).distinct().groupBy { it.kind }.flatMap { (kind, targets) ->
            store.findMany(space, kind.storeKind, targets.map { it.id }).filter { it.isLiveForLinks() }
                .map { MentionTarget(kind, it.key.id) }
        }.toSet()
        val id = guid(own) ?: return MentionProfile(live)
        val notes = mutableListOf<MentionedNote>()
        data class Line(val target: MentionTarget, val day: LocalDate, val snippet: String, val entryId: String)
        val lines = mutableListOf<Line>()
        for (row in store.mentioning(space, "timeline", id)) {
            val data = row.data
            if (row.isDeleted()) continue
            val picked = Mentions.stored(data)
            if (picked.none { guid(it.webField("id").string) == id }) continue
            val text = data.webField("text").string
            if (Mentions.keep(text, picked).none { guid(it.webField("id").string) == id }) continue
            val sourceId = guid(data.webField("subjectId").string)?.takeIf { it != id } ?: continue
            val kind = data.webEnum("subjectType", SubjectType.entries) ?: continue
            if (kind != SubjectType.Plant && kind != SubjectType.Propagation) continue
            val target = MentionTarget(kind, sourceId)
            val day = timestamp(data.webField("occurredAt").string, zone)?.toLocalDateTime(zone)?.date ?: continue
            lines += Line(target, day, Mentions.snippet(text), row.key.id)
        }
        // Fetch each set of sources in one go. A history containing many notes does not mean one query per row.
        val sources = lines.map { it.target }.distinct().groupBy { it.kind }.flatMap { (kind, targets) ->
            store.findMany(space, kind.storeKind, targets.map { it.id }).mapNotNull { choice(it, kind) }
        }.associateBy { it.target }
        for (line in lines) sources[line.target]?.let { source ->
            notes += MentionedNote(line.day, line.snippet, line.target.id, line.entryId, source)
        }
        // A treatment written on the web can mention this plant too. Opening it does not edit the case.
        val cases = mutableMapOf<String, Pest?>()
        for (row in store.mentioning(space, "pestTreatments", id)) {
            val data = row.data
            if (row.isDeleted() || Mentions.stored(data).none { guid(it.webField("id").string) == id }) continue
            val caseId = guid(data.webField("caseId").string) ?: continue
            val day = data.webField("occurredOn").string?.let { runCatching { LocalDate.parse(it) }.getOrNull() } ?: continue
            if (caseId !in cases) cases[caseId] = store.find(RecordKey(space, "pestCases", caseId))?.takeIf { it.isLiveForLinks() }?.let {
                it.data.webEnum("pest", Pest.entries)
            }
            val pest = cases[caseId] ?: continue
            notes += MentionedNote(day, Mentions.snippet(data.webField("notes").string), caseId, row.key.id, pest = pest)
        }
        return MentionProfile(live, notes.sortedByDescending { it.day })
    }
}
