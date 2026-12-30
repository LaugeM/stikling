package app.stikling.core.backup

import app.stikling.core.model.DotNetEnum
import app.stikling.core.model.GrowingMedium
import app.stikling.core.model.MIN_INSTANT
import app.stikling.core.model.NameQualifier
import app.stikling.core.model.Plant
import app.stikling.core.model.PlantStatus
import app.stikling.core.model.Place
import app.stikling.core.model.Propagation
import app.stikling.core.model.PropagationStage
import app.stikling.core.model.RecordReader
import app.stikling.core.model.displayNameOrder
import app.stikling.core.plantform.PlantOriginName
import app.stikling.core.plantform.RaisedName
import app.stikling.core.stock.roundedSize
import app.stikling.core.stock.storedDecimal
import app.stikling.core.storage.webField
import app.stikling.core.sync.guid
import app.stikling.core.sync.string
import app.stikling.core.sync.timestamp
import app.stikling.core.today.Places
import app.stikling.core.today.day
import app.stikling.core.today.displayName
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.intOrNull

/**
 * Plants and propagations as CSV bytes for a spreadsheet, as the web's CsvExport writes them.
 * This is a one-way copy and not a backup, so it only holds what is worth reading in a table.
 *
 * The names are English and the rows are sorted in the English name order, since the file has no
 * language of its own; the web uses the language of the device that made it.
 */
object CsvExport {
    /** The fixed columns. The person's own fields follow, one column each, headed with the field's name. */
    private val plantHeader = listOf(
        "Name", "Number", "Nickname", "Genus", "Species", "Cultivar", "Name sure", "Locality or code",
        "Status", "Room", "Acquired", "Origin", "Raised", "Source", "Price paid", "How many", "Potted with",
        "Tags", "Notes", "Added",
    )

    private val propagationHeader =
        listOf("Name", "Number", "Parent plant", "Stage", "Medium", "Started", "Room", "Notes")

    /** The characters a spreadsheet reads as the start of a formula. */
    private const val formulaStarts = "=+-@\t\r"

    private val plainNumber = Regex("^[+-]?[0-9]+([.,][0-9]+)?$")

    /**
     * The plants as CSV bytes: UTF-8 with a byte order mark, so Excel reads æøå properly.
     * Deleted plants and ones that live with someone else are left out. [zone] gives the day each
     * plant was added in.
     */
    fun plants(file: BackupFile, zone: TimeZone): ByteArray {
        val fields = ownFields(file)
        val places = readPlaces(file, zone)

        // Each plant's name once, and the live ones by id for the Potted with column
        val named = file.records(BackupLists.plants).mapNotNull { record ->
            val id = guid(record.text("id")) ?: return@mapNotNull null
            NamedPlant(id, record, record.plantName(id), record.deleted())
        }
        val byId = HashMap<String, String>()
        for (plant in named) {
            if (!plant.deleted && plant.id !in byId) byId[plant.id] = plant.name
        }

        val rows = named
            .filter { !it.deleted && !it.record.flag("livesElsewhere") }
            .sortedWith(compareBy(displayNameOrder("en")) { it.name })
            .map { plant ->
                val record = plant.record
                val origin = record.choice("origin", PlantOriginName.entries, PlantOriginName.Purchased)
                val qualifier = record.text("nameQualifier")?.let { DotNetEnum.parse(it, NameQualifier.entries) }
                val pottedWith = record.idOf("pottedWithPlantId")
                val own = record.webField("ownFields") as? JsonObject
                listOf(
                    plant.name,
                    record.text("collectionNumber"),
                    record.text("nickname"),
                    record.text("genus"),
                    // The species that counts: none while sp. or a lost name hides it. The stored value stays.
                    if (qualifier == NameQualifier.Sp || qualifier == NameQualifier.Unknown) null
                    else record.text("species"),
                    record.text("cultivar"),
                    qualifierText(qualifier),
                    record.text("nameNote"),
                    record.choice("status", PlantStatus.entries, PlantStatus.Active).name,
                    places.nameOf(record.idOf("placeId")),
                    record.text("acquiredOn"),
                    origin.name,
                    raised(record, origin)?.name,
                    record.text("source"),
                    pricePaid(record),
                    (record.whole("count") ?: 1).toString(),
                    if (pottedWith != null && pottedWith != plant.id) byId[pottedWith] else null,
                    record.tags(),
                    record.text("notes"),
                    (timestamp(record.text("createdAt"), zone) ?: MIN_INSTANT).day(zone).toString(),
                ) + fields.map { (id, _) -> own?.entries?.lastOrNull { guid(it.key) == id }?.value.string }
            }
        return encode(write(plantHeader + fields.map { it.second }, rows))
    }

    /**
     * The propagations as CSV bytes, with the parent plant named where it is known. Deleted ones
     * are left out. The signature has no zone, and none is needed but for reading place timestamps,
     * which only order the places of a merge loop.
     */
    fun propagations(file: BackupFile): ByteArray {
        val places = readPlaces(file, TimeZone.UTC)

        // The web passes the live plants, so a deleted parent is not named; the first copy wins
        val parents = HashMap<String, String>()
        for (record in file.records(BackupLists.plants)) {
            if (record.deleted()) continue
            val id = guid(record.text("id")) ?: continue
            if (id !in parents) parents[id] = record.plantName(id)
        }

        val rows = file.records(BackupLists.propagations)
            .filter { !it.deleted() }
            .mapNotNull { record ->
                val id = guid(record.text("id")) ?: return@mapNotNull null
                val name = record.propagationName(id)
                val parent = record.idOf("parentPlantId")
                name to listOf(
                    name,
                    record.text("collectionNumber"),
                    if (parent != null) parents[parent] else null,
                    record.choice("stage", PropagationStage.entries, PropagationStage.Started).name,
                    record.choice("medium", GrowingMedium.entries, GrowingMedium.Water).name,
                    record.text("startedOn") ?: "0001-01-01",
                    places.nameOf(record.idOf("placeId")),
                    record.text("notes"),
                )
            }
            .sortedWith(compareBy(displayNameOrder("en")) { it.first })
            .map { it.second }
        return encode(write(propagationHeader, rows))
    }

    /**
     * A cell a spreadsheet would run as a formula, like a note that starts with "=" or "@", gets a '
     * in front, so it is shown as the text it is. A plain number like -5 is left alone. Reading the
     * file back takes the ' off again.
     */
    fun neutralised(field: String): String =
        if (field.isNotEmpty() && field[0] in formulaStarts && !plainNumber.matches(field)) "'$field" else field

    /** The own fields that aren't deleted, each a column after Added, by name as the web lists them. */
    private fun ownFields(file: BackupFile): List<Pair<String, String>> =
        file.records("ownFields")
            .filter { !it.deleted() }
            .mapNotNull { record -> guid(record.text("id"))?.let { it to (record.text("name") ?: "") } }
            .sortedWith(compareBy(displayNameOrder("en")) { it.second })

    /** The rooms and spots, with merged ones kept so what points at them finds where they went. */
    private fun readPlaces(file: BackupFile, zone: TimeZone): Places {
        val reader = RecordReader(zone)
        return Places(file.records("places").mapNotNull { record ->
            try {
                reader.decode<Place>(record, keepMerges = true)
            } catch (_: IllegalArgumentException) {
                null
            }
        })
    }

    private class NamedPlant(val id: String, val record: JsonObject, val name: String, val deleted: Boolean)

    /** "cf.", "aff.", "sp." or "name lost". Null when the name is sure. */
    private fun qualifierText(qualifier: NameQualifier?): String? = when (qualifier) {
        NameQualifier.Cf -> "cf."
        NameQualifier.Aff -> "aff."
        NameQualifier.Sp -> "sp."
        NameQualifier.Unknown -> "name lost"
        null -> null
    }

    /** Seed for a plant grown from seed and cutting for a propagated one, otherwise what raisedAs says. */
    private fun raised(record: JsonObject, origin: PlantOriginName): RaisedName? = when (origin) {
        PlantOriginName.GrownFromSeed -> RaisedName.Seed
        PlantOriginName.Propagated -> RaisedName.Cutting
        else -> record.text("raisedAs")?.let { DotNetEnum.parse(it, RaisedName.entries) }
    }

    /** What was paid, with no currency and no trailing zeros, as "0.##" writes it invariant. */
    private fun pricePaid(record: JsonObject): String? =
        runCatching { storedDecimal(record.webField("pricePaid"))?.let(::roundedSize) }.getOrNull()

    private fun write(header: List<String>, rows: List<List<String?>>): String = buildString {
        appendRow(header)
        for (row in rows) appendRow(row)
    }

    private fun StringBuilder.appendRow(fields: List<String?>) {
        append(fields.joinToString(",") { quote(it) })
        append("\r\n")
    }

    private fun quote(field: String?): String {
        if (field.isNullOrEmpty()) return ""
        val text = neutralised(field)
        return if (text.any { it == ',' || it == '"' || it == '\r' || it == '\n' })
            "\"${text.replace("\"", "\"\"")}\""
        else text
    }

    /** The bytes to save: UTF-8 with a byte order mark, so Excel reads æøå properly. */
    private fun encode(csv: String): ByteArray =
        byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()) + csv.encodeToByteArray()

    private fun JsonObject.text(name: String): String? = webField(name).string

    private fun JsonObject.flag(name: String): Boolean =
        (webField(name) as? JsonPrimitive)?.booleanOrNull == true

    private fun JsonObject.whole(name: String): Int? =
        (webField(name) as? JsonPrimitive)?.takeIf { !it.isString }?.intOrNull

    private fun JsonObject.idOf(name: String): String? = guid(text(name))

    /** Deleted as the web reads it: the last spelling of deletedAt decides. */
    private fun JsonObject.deleted(): Boolean = webField("deletedAt")?.let { it !== JsonNull } == true

    /** A strict enum, read as the web's string enum converter reads it, with Core's default when absent. */
    private fun <T : Enum<T>> JsonObject.choice(name: String, entries: List<T>, default: T): T =
        text(name)?.let { DotNetEnum.parse(it, entries, ignoreCase = true) } ?: default

    private fun JsonObject.tags(): String =
        (webField("tags") as? JsonArray)
            ?.mapNotNull { (it as? JsonPrimitive)?.takeIf { part -> part.isString }?.content }
            ?.joinToString("; ")
            .orEmpty()

    /** The name to show in lists: the nickname, else the botanical name, in English. */
    private fun JsonObject.plantName(id: String): String = Plant(
        id = id,
        nickname = text("nickname"),
        genus = text("genus"),
        species = text("species"),
        cultivar = text("cultivar"),
        nameQualifier = text("nameQualifier")?.let { DotNetEnum.parse(it, NameQualifier.entries) },
        nameNote = text("nameNote"),
    ).displayName("en")

    private fun JsonObject.propagationName(id: String): String = Propagation(
        id = id,
        nickname = text("nickname"),
        genus = text("genus"),
        species = text("species"),
        cultivar = text("cultivar"),
        nameQualifier = text("nameQualifier")?.let { DotNetEnum.parse(it, NameQualifier.entries) },
        nameNote = text("nameNote"),
    ).displayName("en")
}
