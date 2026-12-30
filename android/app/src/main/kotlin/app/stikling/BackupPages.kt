package app.stikling

import android.content.res.Resources
import app.stikling.core.backup.*
import app.stikling.core.care.CareKind
import app.stikling.core.care.CareLog
import app.stikling.core.model.*
import app.stikling.core.storage.webField
import app.stikling.core.sync.PhotoRules
import app.stikling.core.today.Places
import app.stikling.propagations.PropagationText
import app.stikling.storage.backup.ReadableBackup
import java.io.Writer
import java.util.Base64
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import kotlinx.serialization.json.*

private fun JsonObject.field(key: String) = (webField(key) as? JsonPrimitive)?.contentOrNull
private fun String.html() = replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
    .replace("\"", "&quot;").replace("'", "&#39;")

/** One standalone file. A browser opened from the Android picker cannot read sibling files. */
internal class BackupPages(private val resources: Resources) : ReadableBackup {
    private val language = resources.getString(R.string.today_language)
    private val words = PropagationText(resources)
    override val instructions = resources.getString(R.string.backup_read_me)

    override suspend fun write(
        out: Writer, file: BackupFile, part: BackupPart, count: Int, small: Boolean,
        thumbnail: suspend (String) -> ByteArray?,
    ) {
        val zone = TimeZone.currentSystemDefault()
        val reader = RecordReader(zone)
        val day = file.exportedAt.toLocalDateTime(zone).date
        fun label(id: Int) = resources.getString(id).html()
        fun live(kind: String) = file.records(kind).filter { it.field("deletedAt") == null }
        // An unfamiliar enum must not prevent a backup. Keep the original in data.json.
        val places = Places(file.records("places").mapNotNull {
            runCatching { reader.decode<Place>(it, keepMerges = true) }.getOrNull()
        })
        data class Page(val id: String, val name: String, val group: String, val details: String, val row: JsonObject)
        fun page(row: JsonObject, cutting: Boolean): Page {
            val id = row.field("id").orEmpty().lowercase()
            val plant = if (cutting) null else runCatching { reader.decode<Plant>(row) }.getOrNull()
            val batch = if (cutting) runCatching { reader.decode<Propagation>(row) }.getOrNull() else null
            val room = places.nameOf(row.field("placeId")?.lowercase())
            val group = when {
                cutting -> words.stage(batch?.stage, batch?.type == PropagationType.Seed)
                plant?.status == PlantStatus.Died -> resources.getString(R.string.plants_status_died)
                plant?.status == PlantStatus.GivenAway -> resources.getString(R.string.plants_status_given_away)
                plant?.status == PlantStatus.Sold -> resources.getString(R.string.plants_status_sold)
                plant?.livesElsewhere == true -> resources.getString(R.string.backup_elsewhere)
                else -> room ?: resources.getString(R.string.collection_no_room)
            }
            val name = (plant ?: batch)?.backupName(language) ?: row.field("nickname") ?: row.field("genus") ?: id
            val details = listOfNotNull(row.field("collectionNumber"), room, row.field("acquiredOn"),
                row.field("statusSince"), row.field("startedOn"), row.field("rootedOn"), row.field("finishedOn"),
                batch?.let { words.typeName(it.type) }, batch?.let { words.medium(it.medium) }, row.field("source")).joinToString(" · ")
            return Page(id, name, group, details, row)
        }
        val sections = listOf(R.string.plants to live("plants").map { page(it, false) },
            R.string.collection_propagations to live("propagations").map { page(it, true) })
        val pages = sections.flatMap { it.second }.associateBy { it.id }
        val children = pages.values.groupBy { it.row.field("parentPlantId")?.lowercase() }
        val history = live("timeline").groupBy { it.field("subjectId")?.lowercase() }
        val captions = buildMap {
            for (entry in live("timeline")) {
                val text = entry.field("text")?.trim()?.ifEmpty { null } ?: continue
                for (id in (entry.webField("photoIds") as? JsonArray).orEmpty()) {
                    (id as? JsonPrimitive)?.contentOrNull?.let { putIfAbsent(it.lowercase(), text) }
                }
            }
        }
        val photos = live("photos").filter { it.field("id")?.lowercase() in part.photoIds }
            .groupBy { it.field("subjectId")?.lowercase() }
        val care = live("careLogs").mapNotNull { runCatching { reader.decode<CareLog>(it) }.getOrNull() }
            .filter { it.occurredOn <= day }.groupBy { it.plantId }
        fun link(p: Page) = "<a href='#p${p.id.html()}'>${p.name.html()}</a>"
        out.write("""<!doctype html><html lang="$language"><meta charset="utf-8">
            <meta name="viewport" content="width=device-width, initial-scale=1">
            <title>Stikling · $day</title><style>
            body{font:1rem/1.5 system-ui;margin:auto;max-width:42rem;padding:1rem;background:#f6f7f4;color:#1d2520;overflow-wrap:anywhere}
            h1,h2,h3,a{color:#1f5a37} li{padding:.5rem} p{white-space:pre-wrap}
            article{display:none}article:target{display:block}body:has(article:target) nav{display:none}
            figure{display:inline-block;margin:.4rem;max-width:100%}img{max-width:100%;border-radius:.5rem}
            @media print{article{display:block;break-before:page}}
            </style><body><nav id="list"><h1>Stikling · $day</h1>""")
        if (count > 1) out.write("<p>${resources.getString(R.string.backup_part, part.number, count).html()}</p>")
        if (small) out.write("<p>${label(R.string.backup_small_warning)}</p>")
        for ((title, items) in sections) {
            out.write("<h2>${label(title)} (${items.size})</h2>")
            for ((group, rows) in items.groupBy { it.group }.toSortedMap()) {
                out.write("<h3>${group.html()}</h3><ul>")
                for (p in rows.sortedBy { it.name.lowercase() }) out.write("<li>${link(p)}<br>${p.details.html()}</li>")
                out.write("</ul>")
            }
        }
        out.write("</nav>")
        for ((id, p) in pages) {
            currentCoroutineContext().ensureActive()
            out.write("<article id='p${id.html()}'><a href='#list'>Stikling</a><h1>${p.name.html()}</h1>")
            out.write("<p>${p.group.html()}<br>${p.details.html()}</p>")
            for ((kind, title) in listOf(CareKind.Watered to R.string.import_rows_field_last_watered,
                CareKind.Fertilised to R.string.import_rows_field_last_fed)) {
                care[id]?.filter { it.kind == kind }?.maxOfOrNull { it.occurredOn }?.let {
                    out.write("<p>${label(title)} · $it</p>")
                }
            }
            val parent = pages[p.row.field("parentPlantId")?.lowercase()]
            (parent ?: pages[p.row.field("fromPropagationId")?.lowercase()])?.let {
                val guess = parent != null && p.row.field("parentIsGuess") == "true"
                val title = if (guess) R.string.backup_guess else R.string.plant_page_parent
                out.write("<p>${label(title)} ${link(it)}</p>")
            }
            children[id]?.let { out.write("<p>${label(R.string.backup_children)} · ${it.joinToString(", ", transform = ::link)}</p>") }
            p.row.field("notes")?.let { out.write("<p>${it.html()}</p>") }
            for (photo in photos[id].orEmpty().sortedBy { it.field("takenAt") }) {
                val image = thumbnail(photo.field("id")!!.lowercase()) ?: continue
                val format = PhotoRules.formatOf(image) ?: continue
                val taken = photo.field("takenAt")?.let { app.stikling.core.sync.timestamp(it, zone) }
                    ?.toLocalDateTime(zone)?.date?.let(words::date)
                val note = captions[photo.field("id")?.lowercase()]
                val reference = if (photo.field("isReference") == "true") resources.getString(R.string.backup_reference) else null
                val caption = listOfNotNull(taken, reference, note).joinToString(" · ")
                val alt = (photo.field("description") ?: note ?: taken.orEmpty()).html()
                out.write("<figure><img alt='$alt' src='data:${format.contentType};base64,")
                out.write(Base64.getEncoder().encodeToString(image))
                out.write("'><figcaption>${caption.html()}</figcaption></figure>")
            }
            history[id]?.let { entries ->
                out.write("<h2>${label(R.string.prop_history)}</h2>")
                for (entry in entries.sortedByDescending { it.field("occurredAt") }) {
                    val lines = (entry.webField("lines") as? JsonArray).orEmpty().filterIsInstance<JsonObject>()
                    val saved = entry.field("text")
                    val text = runCatching { words.lines(saved, lines) }.getOrNull() ?: saved ?: continue
                    val date = app.stikling.core.sync.timestamp(entry.field("occurredAt"), zone)
                        ?.toLocalDateTime(zone)?.date?.let(words::date).orEmpty()
                    out.write("<p>${date.html()} · ${text.html()}</p>")
                }
            }
            out.write("</article>")
        }
        out.write("</body></html>")
    }
}
