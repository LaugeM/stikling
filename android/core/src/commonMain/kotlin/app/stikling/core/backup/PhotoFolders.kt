package app.stikling.core.backup

import app.stikling.core.care.SubjectType
import app.stikling.core.model.DotNetEnum
import app.stikling.core.model.DotNetText
import app.stikling.core.model.MIN_INSTANT
import app.stikling.core.model.PlantStatus
import app.stikling.core.model.Place
import app.stikling.core.model.PropagationStage
import app.stikling.core.model.RecordReader
import app.stikling.core.model.isDanish
import app.stikling.core.pots.LibraryColour
import app.stikling.core.pots.LibraryGroup
import app.stikling.core.pots.LibraryMaterial
import app.stikling.core.storage.webField
import app.stikling.core.sync.guid
import app.stikling.core.sync.string
import app.stikling.core.sync.timestamp
import app.stikling.core.today.Places
import kotlin.time.Instant
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.TimeZone
import kotlinx.datetime.number
import kotlinx.datetime.toLocalDateTime
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull

/**
 * Where each photo goes in a download of the photos on their own: one folder per plant,
 * propagation, pot and place, each file named by when the photo was taken, as the web's
 * PhotoFolders plans it. Meant for looking through outside the app, unlike the backup, which is
 * made for the app to read back.
 *
 * Folder roots match the web. Subject names follow the app language.
 */
object PhotoFolders {
    private const val maxNameLength = 80
    private const val unnamed = "Unnamed"
    private const val removedPlace = "Place removed"
    private const val emptyId = "00000000-0000-0000-0000-000000000000"

    /** The removed places' folder sorts after every real place, like DateTimeOffset.MaxValue does. */
    private val farFuture = Instant.parse("9999-12-31T23:59:59.9999999Z")

    /** Windows can't make a file or folder with one of these names, whatever comes after a dot. */
    private val reservedOnWindows = buildSet {
        val names = listOf("CON", "PRN", "AUX", "NUL") + (1..9).flatMap { listOf("COM$it", "LPT$it") }
        for (name in names) add(DotNetText.ignoreCaseKey(name))
    }

    /**
     * The photos to include with the path each gets, without an extension, in a stable order.
     * [includeGone] keeps plants that are no longer in the collection and finished propagations;
     * [includeReferences] keeps reference photos, in a Reference folder inside their subject's.
     */
    fun plan(file: BackupFile, zone: TimeZone, includeGone: Boolean, includeReferences: Boolean, language: String = "en"): List<Pair<String, String>> {
        val places = readPlaces(file, zone)
        val photos = file.records(BackupLists.photos)

        // Shelf photos go in a folder for each place, by the place's whole name, following a merged
        // place to where it went. Photos of a place that was removed share one folder.
        fun placeKey(photo: JsonObject): String = places.find(photo.idOf("subjectId"))?.id ?: emptyId
        val placeSubjects = photos
            .filter { !it.deleted() && it.subjectType() == SubjectType.Place.name }
            .map(::placeKey)
            .distinct()
            .mapNotNull { id ->
                if (id == emptyId) Subject(id, farFuture, removedPlace)
                else places.find(id)?.let { Subject(id, it.createdAt, places.nameOf(id) ?: removedPlace) }
            }

        val folders = HashMap<Pair<String, String>, String>()
        addFolders(folders, SubjectType.Plant.name, "Plants", file.records(BackupLists.plants)
            .filter { !it.deleted() && (includeGone || it.inCollection()) }
            .mapNotNull { it.subject(zone) { row -> plantFolderName(row, language) } })
        addFolders(folders, SubjectType.Propagation.name, "Propagations", file.records(BackupLists.propagations)
            .filter { !it.deleted() && (includeGone || it.isActivePropagation()) }
            .mapNotNull { it.subject(zone) { row -> propagationFolderName(row, language) } })
        addFolders(folders, SubjectType.Pot.name, "Pots", file.records("pots")
            .filter { !it.deleted() }
            .mapNotNull { it.subject(zone) { record -> record.familyName(language) } })
        addFolders(folders, SubjectType.Place.name, "Shelf photos", placeSubjects)

        val result = mutableListOf<Pair<String, String>>()
        val used = HashSet<String>()
        fun keyOf(photo: JsonObject): Pair<String, String> =
            if (photo.subjectType() == SubjectType.Place.name) SubjectType.Place.name to placeKey(photo)
            else photo.subjectType() to (photo.idOf("subjectId") ?: "")

        val ordered = photos
            .filter { photo ->
                !photo.deleted() && keyOf(photo) in folders && (includeReferences || !photo.flag("isReference"))
            }
            .sortedWith(compareBy({ moment(it, "takenAt", zone) }, { moment(it, "createdAt", zone) }, { it.idOf("id") ?: "" }))
        for (photo in ordered) {
            val folder = folders.getValue(keyOf(photo)) + if (photo.flag("isReference")) "/Reference" else ""
            val stem = "$folder/${stamp(moment(photo, "takenAt", zone).toLocalDateTime(zone))}"
            var path = stem
            var n = 2
            while (!used.add(DotNetText.ignoreCaseKey(path))) {
                path = "$stem ($n)"
                n++
            }
            result += (photo.idOf("id") ?: emptyId) to path
        }
        return result
    }

    /** A name that is allowed as a file or folder name on Windows, macOS and Android. */
    fun safeName(name: String?): String {
        val builder = StringBuilder()
        for (c in name.orEmpty()) {
            if (c.category == CharCategory.CONTROL) continue
            builder.append(if (c in "\\/:*?\"<>|") ' ' else c)
        }
        var text = builder.toString().split(' ').filter { it.isNotEmpty() }.joinToString(" ")
        if (text.length > maxNameLength) text = text.substring(0, maxNameLength).dropLastWhile { it.isHighSurrogate() }
        text = text.trimEnd('.', ' ')
        if (text.isEmpty()) return unnamed
        return if (DotNetText.ignoreCaseKey(text.substringBefore('.')) in reservedOnWindows) "_$text" else text
    }

    private class Subject(val id: String, val createdAt: Instant, val name: String)

    /** One folder per subject, numbered from 2 when two names collide, oldest first. */
    private fun addFolders(
        folders: MutableMap<Pair<String, String>, String>,
        type: String,
        root: String,
        subjects: List<Subject>,
    ) {
        val taken = HashSet<String>()
        for (subject in subjects.sortedWith(compareBy({ it.createdAt }, { it.id }))) {
            val name = safeName(subject.name)
            var candidate = name
            var n = 2
            while (!taken.add(DotNetText.ignoreCaseKey(candidate))) {
                candidate = "$name ($n)"
                n++
            }
            folders[type to subject.id] = "$root/$candidate"
        }
    }

    private fun JsonObject.subject(zone: TimeZone, name: (JsonObject) -> String): Subject? {
        val id = idOf("id") ?: return null
        return Subject(id, moment(this, "createdAt", zone), name(this))
    }

    /** The number written on the pot in front of the name, when there is one. */
    private fun plantFolderName(record: JsonObject, language: String): String {
        val number = record.text("collectionNumber")
        val name = record.plantName(record.idOf("id") ?: emptyId, language)
        return if (number == null || number.all(DotNetText::isWhiteSpace)) name
        else "${DotNetText.trim(number)} $name"
    }

    private fun propagationFolderName(record: JsonObject, language: String): String {
        val started = record.text("startedOn")?.let { runCatching { LocalDate.parse(it) }.getOrNull() }
        val month = started?.let {
            "${it.year.toString().padStart(4, '0')}-${it.month.number.toString().padStart(2, '0')}"
        } ?: "0001-01"
        return "${record.propagationName(record.idOf("id") ?: emptyId, language)} $month"
    }

    /** The name shared by every size of the same pot: the name, or one made from colour, material and kind. */
    private fun JsonObject.familyName(language: String): String {
        val name = text("name")
        return if (name == null || name.all(DotNetText::isWhiteSpace)) generatedPotName(isDanish(language))
        else DotNetText.trim(name)
    }

    /** The words the web's Supplies resources put together for a pot without a name. */
    private fun JsonObject.generatedPotName(danish: Boolean): String {
        val colour = text("colour")?.let { DotNetEnum.parse(it, LibraryColour.entries, ignoreCase = true) }
        val material = text("material")?.let { DotNetEnum.parse(it, LibraryMaterial.entries, ignoreCase = true) }
            ?: LibraryMaterial.Plastic
        val group = text("group")?.let { DotNetEnum.parse(it, LibraryGroup.entries, ignoreCase = true) }
            ?: LibraryGroup.Inner
        val colourWord = colour?.let { if (danish) danishColour(it) else it.name }
        val materialWord = when (material) {
            LibraryMaterial.Plastic -> if (danish) "plastik" else "plastic"
            LibraryMaterial.Ceramic -> if (danish) "keramik" else "ceramic"
            LibraryMaterial.Terracotta -> if (danish) "terrakotta" else "terracotta"
            LibraryMaterial.Glass -> if (danish) "glas" else "glass"
            LibraryMaterial.Metal -> "metal"
            LibraryMaterial.Other -> null
        }
        val kindWord = when (group) {
            LibraryGroup.Inner -> if (danish) "inderpotte" else "nursery pot"
            LibraryGroup.Outer -> if (danish) "yderpotte" else "outer pot"
            LibraryGroup.Standalone -> if (danish) "potte" else "pot"
        }
        // Danish puts the material after the kind, as in "Hvid yderpotte i keramik"
        val name = when {
            materialWord == null -> listOfNotNull(colourWord, kindWord).joinToString(" ")
            danish -> listOfNotNull(colourWord, kindWord, "i", materialWord).joinToString(" ")
            else -> listOfNotNull(colourWord, materialWord, kindWord).joinToString(" ")
        }
        return name.replaceFirstChar { it.uppercaseChar() }
    }

    private fun danishColour(colour: LibraryColour): String = when (colour) {
        LibraryColour.White -> "Hvid"
        LibraryColour.Black -> "Sort"
        LibraryColour.Grey -> "Grå"
        LibraryColour.Clear -> "Klar"
        LibraryColour.Beige -> "Beige"
        LibraryColour.Brown -> "Brun"
        LibraryColour.Green -> "Grøn"
        LibraryColour.Blue -> "Blå"
        LibraryColour.Pink -> "Lyserød"
        LibraryColour.Patterned -> "Mønstret"
    }

    /** In the collection as a plant of its own: not gone, not potted in with another, not living elsewhere. */
    private fun JsonObject.inCollection(): Boolean {
        val status = text("status")?.let { DotNetEnum.parse(it, PlantStatus.entries, ignoreCase = true) }
            ?: PlantStatus.Active
        return status == PlantStatus.Active && idOf("pottedWithPlantId") == null && !flag("livesElsewhere")
    }

    private fun JsonObject.isActivePropagation(): Boolean {
        val stage = text("stage")?.let { DotNetEnum.parse(it, PropagationStage.entries, ignoreCase = true) }
            ?: PropagationStage.Started
        return stage != PropagationStage.Done && stage != PropagationStage.Failed
    }

    /** What a photo belongs to, as the web's string enum converter reads it. A missing one is a plant. */
    private fun JsonObject.subjectType(): String {
        val token = webField("subjectType") as? JsonPrimitive ?: return SubjectType.Plant.name
        return DotNetEnum.parse(token.content, SubjectType.entries, ignoreCase = true)?.name ?: token.content
    }

    /** "yyyy-MM-dd HH-mm" in the zone the download is made in. */
    private fun stamp(local: LocalDateTime): String {
        fun two(value: Int) = value.toString().padStart(2, '0')
        return "${local.year.toString().padStart(4, '0')}-${two(local.month.number)}-${two(local.dayOfMonth)}" +
            " ${two(local.hour)}-${two(local.minute)}"
    }

    private fun moment(record: JsonObject, field: String, zone: TimeZone): Instant =
        timestamp(record.text(field), zone) ?: MIN_INSTANT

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

    private fun JsonObject.text(name: String): String? = webField(name).string

    private fun JsonObject.flag(name: String): Boolean =
        (webField(name) as? JsonPrimitive)?.booleanOrNull == true

    private fun JsonObject.idOf(name: String): String? = guid(text(name))

    /** Deleted as the web reads it: the last spelling of deletedAt decides. */
    private fun JsonObject.deleted(): Boolean = webField("deletedAt")?.let { it !== JsonNull } == true
}
