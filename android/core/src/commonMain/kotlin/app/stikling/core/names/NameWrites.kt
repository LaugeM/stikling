package app.stikling.core.names

import app.stikling.core.care.SubjectType
import app.stikling.core.measurements.*
import app.stikling.core.model.*
import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.webField
import app.stikling.core.sync.CollectionRole
import app.stikling.core.today.*
import kotlinx.datetime.LocalDate
import kotlinx.datetime.toLocalDateTime
import kotlinx.serialization.json.*
import kotlin.uuid.Uuid

enum class NoteLevel { Genus, Species, Cultivar }

/** The name dictionary follows one species or genus rename. A species rename takes precedence. */
class CurrentNames(dictionaryEntries: List<Entry> = emptyList()) {
    data class Entry(val genus: String, val now: String? = null, val synonyms: Map<String,String> = emptyMap())
    private val genera = buildMap { dictionaryEntries.forEach { e -> e.now?.let { put(nameKey(e.genus), it) } } }
    private val species = buildMap {
        for (e in dictionaryEntries) for ((old, now) in e.synonyms) {
            val parts=now.split(' ',limit=2)
            if(parts.size==2) put(nameKey(e.genus) to nameKey(old),parts[0] to parts[1])
        }
    }
    fun current(genus: String?, speciesName: String?): Pair<String?,String?> {
        val g=nameKey(genus)
        if(g.isEmpty()) return genus to speciesName
        return species[g to nameKey(speciesName)] ?: ((genera[g] ?: genus) to speciesName)
    }
}

object NameWrites {
    fun saveNote(rows: List<RawRecord>, dictionary: CurrentNames, level: NoteLevel, genus: String?, species: String?,
                 cultivar: String?, text: String?, c: WriteContext, role: CollectionRole): List<RecordWrite> {
        authorize(c,role,"nameNotes")
        val (g,s)=dictionary.current(genus,species)
        return writeNote(rows,level,requireNotNull(noteKey(level,g,s,cultivar)),text,c,role)
    }

    /**
     * The key a note on this name has, from names that are already the current ones. Null when the level needs a part the
     * name doesn't have. A cultivar's key leaves the species out, since it isn't always written down.
     */
    internal fun noteKey(level: NoteLevel, genus: String?, species: String?, cultivar: String?): String? {
        val g=nameKey(genus).ifEmpty { return null }
        return when(level) {
            NoteLevel.Genus -> g
            NoteLevel.Species -> nameKey(species).ifEmpty { null }?.let { "$g $it" }
            NoteLevel.Cultivar -> nameKey(clean(cultivar)?.trim('\'','"')).ifEmpty { null }?.let { "$g|$it" }
        }
    }

    /** Writes the note with [key], which [noteKey] gives. Nothing in [text] removes it. */
    internal fun writeNote(rows: List<RawRecord>, level: NoteLevel, key: String, text: String?, c: WriteContext,
                           role: CollectionRole): List<RecordWrite> {
        authorize(c,role,"nameNotes")
        val id=noteId(level,key)
        val holder=rows.scoped(c,"nameNotes").singleOrNull { it.key.id==id }
        val value=DotNetText.trim(text.orEmpty())
        val live=holder?.live(c)==true
        if(value.isEmpty()) return if(live) listOf(remove(holder,c)) else emptyList()
        if(live && holder.data.text("text")==value) return emptyList()
        require(value.length<=2000)
        val fields=buildJsonObject { put("level",level.name);put("key",key);put("text",value) }
        return listOf(if(holder==null) makeRecord("nameNotes",{fields.forEach{(k,v)->put(k,v)}},id,c)
            else {
                val raw = holder.data.webField("level")
                val oldLevel = if (raw == null) NoteLevel.Genus else {
                    val token = requireNotNull(raw as? JsonPrimitive)
                    if (token.isString) DotNetEnum.parse(token.content,NoteLevel.entries,true)
                        ?: token.content.toIntOrNull()?.let { NoteLevel.entries.getOrNull(it) }
                        ?: throw IllegalArgumentException("Unknown stored note level.")
                    else NoteLevel.entries.getOrNull(requireNotNull(token.intOrNull))
                }
                // A deleted note may have lost its fields, so one that is missing is written
                val effective = if (raw != null && level == oldLevel) fields - "level" else fields
                edit(holder,JsonObject(effective + ("deletedAt" to JsonNull)),c)
            })
    }

    internal fun noteId(level: NoteLevel,key: String): String {
        val namespace=Uuid.parse("3d9b7e52-6c1a-4f08-a5d4-91e2b7c80f36").toByteArray()
        val hash=sha1Prefix(namespace+(level.name+"|"+key).encodeToByteArray())
        hash[6]=(hash[6].toInt() and 15 or 0x50).toByte();hash[8]=(hash[8].toInt() and 63 or 0x80).toByte()
        return Uuid.fromByteArray(hash).toString()
    }

    // Reading the photo is a prerequisite to keeping its id as evidence. Ignore extension data.
    private fun verifyPhotoMetadata(data: JsonObject, c: WriteContext) {
        for (field in listOf("takenAt", "createdAt", "updatedAt")) data.instant(field, c)
        for (field in listOf("createdBy", "receivedHistoryId")) data.idAt(field)
        data.text("description")
        data.webField("hiddenFromPublicPage")?.let { requireNotNull(data.bool("hiddenFromPublicPage")) }
        for (field in listOf("width", "height"))
            data.webField(field)?.let { requireNotNull((it as? JsonPrimitive)?.content?.toIntOrNull()) }
        data.webField("frame")?.takeUnless { it == JsonNull }?.let {
            val frame = requireNotNull(it as? JsonObject)
            for (field in listOf("x", "y", "zoom"))
                frame.webField(field)?.let { v -> requireNotNull((v as? JsonPrimitive)?.content?.toDoubleOrNull()) }
        }
    }

    fun appendCheck(plants: List<RawRecord>, photos: List<RawRecord>, plantId: String, day: LocalDate,
                    how: String?, photoId: String?, c: WriteContext, role: CollectionRole): RecordWrite.New {
        authorize(c,role,"nameChecks")
        val pid=id(plantId)
        val plant=requireNotNull(plants.scoped(c,"plants").singleOrNull { it.key.id==pid && it.live(c) })
        // A plant must be readable, but does not have to pass the validation for saving a plant.
        val readablePlant = TidyWrites.validationPlant(plant, JsonObject(emptyMap()))
        requireNotNull(RecordReader(c.zone).decode<Plant>(readablePlant))
        plant.data.instant("createdAt", c)
        plant.data.instant("updatedAt", c)
        val qualifier=(plant.data.webField("nameQualifier") as? JsonPrimitive)?.takeIf { it.isString }
            ?.let{ DotNetEnum.parse(it.content,NameQualifier.entries) }
        require(qualifier in setOf(NameQualifier.Cf,NameQualifier.Aff,NameQualifier.Sp))
        require(day.year in 1..9999 && day!=LocalDate(1,1,1) && day<=c.now.toLocalDateTime(c.zone).date)
        val wanted=photoId?.let { app.stikling.core.sync.guid(it) ?: throw IllegalArgumentException("Invalid photo id.") }
        val evidence=photos.scoped(c,"photos").singleOrNull{ it.key.id==wanted && it.live(c) }?.takeIf{ row ->
            verifyPhotoMetadata(row.data, c)
            val ref = row.data.webField("isReference")
            val isReference = if (ref == null) false else requireNotNull(row.data.bool("isReference"))
            val field = row.data.webField("subjectType")
            val number = if (field == null) SubjectType.Plant.ordinal else {
                val p = requireNotNull(field as? JsonPrimitive)
                if (p.isString) DotNetEnum.parse(p.content,SubjectType.entries,true)?.ordinal
                    ?: requireNotNull(clean(p.content)?.toIntOrNull()) { "Invalid photo subject." }
                else requireNotNull(p.intOrNull) { "Invalid photo subject." }
            }
            val subject = if (row.data.webField("subjectId") == null) EMPTY else requireNotNull(row.data.idAt("subjectId"))
            !isReference && number == SubjectType.Plant.ordinal && subject == pid
        }?.key?.id
        val label=listOf("sellerTag","societyList","key","person","other").firstOrNull{
            DotNetText.ignoreCaseKey(it)==DotNetText.ignoreCaseKey(clean(how).orEmpty())
        } ?: "other"
        return makeRecord("nameChecks",{put("plantId",pid);put("checkedOn",day.toString());put("how",label);put("photoId",str(evidence))},c.newId(),c)
    }
}
// UUID v5 takes the first 16 bytes of SHA-1 in network order.
private fun sha1Prefix(input: ByteArray): ByteArray {
    val padded = input.copyOf((input.size + 72) / 64 * 64)
    padded[input.size] = 0x80.toByte()
    val bits = input.size * 8L
    repeat(8) { padded[padded.lastIndex - it] = (bits ushr (8 * it)).toByte() }
    val state = intArrayOf(0x67452301, 0xefcdab89.toInt(), 0x98badcfe.toInt(), 0x10325476, 0xc3d2e1f0.toInt())
    val w = IntArray(80)
    for (offset in padded.indices step 64) {
        for (i in 0..15) {
            var word = 0
            repeat(4) { word = (word shl 8) or (padded[offset + 4 * i + it].toInt() and 255) }
            w[i] = word
        }
        for (i in 16..79) w[i] = (w[i-3] xor w[i-8] xor w[i-14] xor w[i-16]).rotateLeft(1)
        var (a, b, c, d, e) = state
        for (i in w.indices) {
            val term = when (i) {
                in 0..19 -> ((b and c) or (b.inv() and d)) + 0x5a827999
                in 20..39 -> (b xor c xor d) + 0x6ed9eba1
                in 40..59 -> ((b and c) or (b and d) or (c and d)) + 0x8f1bbcdc.toInt()
                else -> (b xor c xor d) + 0xca62c1d6.toInt()
            }
            val next = a.rotateLeft(5) + term + e + w[i]
            e = d
            d = c
            c = b.rotateLeft(30)
            b = a
            a = next
        }
        state[0] += a
        state[1] += b
        state[2] += c
        state[3] += d
        state[4] += e
    }
    return ByteArray(16) { (state[it / 4] ushr (24 - 8 * (it % 4))).toByte() }
}
