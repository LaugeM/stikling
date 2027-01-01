package app.stikling.core.tour

import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.RecordSpace
import app.stikling.core.sync.SyncRules
import app.stikling.core.timeline.HistoryText
import kotlin.time.Instant
import kotlinx.datetime.*
import kotlinx.serialization.json.*

/** Names and hand-written notes follow the language selected when the example is first loaded. */
data class ExampleWords(
    val mother: String, val young: String, val first: String, val current: String, val tag: String, val container: String,
    val motherNotes: String, val youngNotes: String, val cuttingNotes: String, val motherNote: String,
    val youngNote: String, val dayOne: String, val firstRoot: String, val roots: String,
)

data class ExamplePhoto(val id: String, val file: String, val kind: String, val subject: String, val daysAgo: Int)

/** ExampleFamily.cs. These are ordinary records; ids and relationships must match the web on every device. */
object ColeusFamily {
    const val mother = "7db60cf3-d06e-457c-a97c-ff19251aa1a5"
    const val young = "12144010-7f4f-46b1-a1d8-375e6e9f8b84"
    const val first = "dcb06f2f-8458-4ffe-bcb0-98dcecfaa774"
    const val current = "3a2b6072-d59d-48ef-a2b8-9a0509697dd4"

    val plants = setOf(mother, young)
    val propagations = setOf(first, current)

    private val motherShot = ExamplePhoto("891ec11d-4cfd-4d27-b77f-80b1760313f8", "mother.jpg", "Plant", mother, 12)
    private val dayShot = ExamplePhoto("76c4d9f6-b797-4073-967e-69a1d079496d", "cutting-day-1.jpg", "Propagation", current, 12)
    private val rootShot = ExamplePhoto("9948c964-d5be-4864-af62-7bb79dea41f3", "first-roots.jpg", "Propagation", current, 6)
    private val potShot = ExamplePhoto("4bcae88b-f56c-4c89-babf-d95c8a7664ed", "potted-up.jpg", "Plant", young, 28)
    private val youngShot = ExamplePhoto("fdbe328c-e5c0-48ce-945a-ec66a0734be0", "young-plant.jpg", "Plant", young, 2)
    val photos = listOf(motherShot, dayShot, rootShot, potShot, youngShot)

    private val motherNote = "2d464788-f76c-4a80-b73b-3947d0d3339d" to mother
    private val youngNote = "17635168-99dd-414d-bb7b-cc56edf75e45" to young
    private val dayOne = "d109a720-6efc-4c07-b380-64b7d30a7fe1" to current
    private val firstRoot = "5e8ca736-bfb6-4b53-aa77-7c110684baea" to current
    private val roots = "a124e968-365e-4e27-9e62-ada00a36cec3" to current
    internal val notes = mapOf(motherNote, youngNote, dayOne, firstRoot, roots)

    fun records(
        space: RecordSpace, now: Instant, zone: TimeZone, person: String?, words: ExampleWords,
        omittedPhotos: Set<String> = emptySet(),
        size: (ExamplePhoto) -> Pair<Int, Int>,
    ): List<RawRecord> = buildList {
        val today = now.toLocalDateTime(zone).date
        fun ago(days: Int) = today.minus(days, DateTimeUnit.DAY)
        val acquired = today.minus(5, DateTimeUnit.MONTH).let { LocalDate(it.year, it.month, 1) }
        fun noon(day: LocalDate) = day.atTime(12, 0).toInstant(zone).toString()
        fun record(kind: String, id: String, day: LocalDate, fields: JsonObjectBuilder.() -> Unit) {
            add(RawRecord.read(space, kind, buildJsonObject {
                // An example first loaded offline must lose to a real edit or removal on another device.
                put("id", id); put("createdAt", noon(day)); put("updatedAt", SyncRules.adoptedAt.toString())
                if (person != null && kind in listOf("photos", "timeline")) put("createdBy", person)
                fields()
            }.toString()))
        }
        fun JsonObjectBuilder.species(nickname: String) {
            put("nickname", nickname); put("genus", "Coleus"); put("species", "scutellarioides")
        }
        fun plant(id: String, nickname: String, day: LocalDate, cover: ExamplePhoto, fields: JsonObjectBuilder.() -> Unit) =
            record("plants", id, day) {
                species(nickname); put("status", "Active"); put("medium", "Soil")
                if (cover.id !in omittedPhotos) put("coverPhotoId", cover.id)
                putJsonArray("tags") { add(words.tag) }; fields()
            }
        plant(mother, words.mother, acquired, motherShot) {
            put("origin", "Purchased"); put("acquiredOn", acquired.toString().dropLast(3)); put("notes", words.motherNotes)
        }
        plant(young, words.young, ago(28), youngShot) {
            put("origin", "Propagated"); put("acquiredOn", ago(28).toString()); put("notes", words.youngNotes)
            put("parentPlantId", mother); put("fromPropagationId", first)
        }
        fun cutting(id: String, nickname: String, days: Int, fields: JsonObjectBuilder.() -> Unit) =
            record("propagations", id, ago(days)) {
                species(nickname); put("parentPlantId", mother); put("type", "Cutting"); put("medium", "Water")
                put("container", words.container); put("initialCount", 1); put("startedOn", ago(days).toString()); fields()
            }
        cutting(first, words.first, 45) {
            put("firstRootOn", ago(39).toString()); put("rootedOn", ago(35).toString()); put("firstLeafOn", ago(33).toString())
            put("pottedUpCount", 1); put("stage", "Done"); put("finishedOn", ago(28).toString())
        }
        cutting(current, words.current, 12) {
            put("firstRootOn", ago(6).toString()); put("stage", "Rooting")
            if (rootShot.id !in omittedPhotos) put("coverPhotoId", rootShot.id)
            put("notes", words.cuttingNotes)
        }
        for (photo in photos) if (photo.id !in omittedPhotos) record("photos", photo.id, ago(photo.daysAgo)) {
            val (width, height) = size(photo)
            require(width > 0 && height > 0)
            put("subjectType", photo.kind); put("subjectId", photo.subject); put("takenAt", noon(ago(photo.daysAgo)))
            put("width", width); put("height", height)
        }
        fun type(id: String) = if (id == mother || id == young) "Plant" else "Propagation"
        fun entry(id: String, subject: String, day: LocalDate, kind: String, text: String? = null,
                  photo: ExamplePhoto? = null, related: String? = null, event: String? = null, line: String? = null) {
            if (kind == "Photo" && photo?.id in omittedPhotos) return
            record("timeline", id, day) {
                put("subjectType", type(subject)); put("subjectId", subject); put("occurredAt", noon(day)); put("kind", kind)
                putJsonArray("photoIds") { if (photo != null && photo.id !in omittedPhotos) add(photo.id) }
                if (related != null) { put("relatedId", related); put("relatedType", type(related)) }
                if (event != null) put("event", event)
                if (text != null) put("text", text)
                if (line != null) {
                    put("text", line)
                    put("lines", JsonArray(HistoryText.parse(line).map { requireNotNull(it) }))
                }
            }
        }
        fun note(owner: Pair<String, String>, days: Int, text: String, photo: ExamplePhoto? = null) =
            entry(owner.first, owner.second, ago(days), "Note", text, photo)

        // The text of generated history lines is always saved in English; the structured lines are shown in the reader's language.
        val batch = "1× cutting in Water"
        val month = acquired.month.name.lowercase().replaceFirstChar { it.uppercase() }
        entry("82d45105-f10e-437d-9bc0-000d99eed95f", mother, acquired, "Created", line = "Added to collection, $month ${acquired.year}")
        entry("bfb9db5a-3627-44a8-8ce0-3acb63934d9d", mother, ago(45), "Propagated", related = first, line = batch)
        note(motherNote, 12, words.motherNote, motherShot)
        entry("917b69e2-0a6e-4063-922c-1e673bf4468c", mother, ago(12), "Propagated", related = current, line = batch)
        entry("fe68092a-dd99-4fd6-81d0-835675e545d5", first, ago(45), "Created", line = "Started $batch")
        entry("ea1ee814-27f7-4513-bce6-72679dfddec2", first, ago(28), "Change", related = young, event = "PottedUp",
            line = "Potted up 1: ${words.young}\nFinished: 1 potted up")
        entry("59f52745-2fc5-4429-aa06-281688921a15", young, ago(28), "Created", related = first, line = "Potted up from a propagation")
        entry("0d73aad4-c1f9-407e-b98f-44192fcbe52a", young, ago(28), "Photo", photo = potShot)
        note(youngNote, 2, words.youngNote, youngShot)
        entry("6efde6e3-e041-4272-8ba5-ae5fe59a9935", current, ago(12), "Created", line = "Started $batch")
        note(dayOne, 12, words.dayOne, dayShot)
        note(firstRoot, 6, words.firstRoot, rootShot)
        note(roots, 2, words.roots)
    }
}
