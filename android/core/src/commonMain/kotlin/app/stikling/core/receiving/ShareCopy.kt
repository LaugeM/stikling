package app.stikling.core.receiving

import app.stikling.core.care.SubjectType
import app.stikling.core.model.GrowingMedium
import app.stikling.core.model.PropagationType
import app.stikling.core.pots.nameBasedRecordId
import kotlin.time.Instant
import kotlin.uuid.Uuid
import kotlinx.datetime.LocalDate
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

private val namespace = Uuid.parse("6f3c1f0e-8a52-4d6b-9b8e-2d4a7c1e5f93")
private fun named(name: String) = nameBasedRecordId(namespace, name)
private val json = Json { ignoreUnknownKeys = true }

@Serializable
class SharedFrame(val x: Double, val y: Double, val zoom: Double)

@Serializable
class SharedPhoto(
    val id: String, val width: Int, val height: Int, val takenAt: String,
    val frame: SharedFrame? = null, val description: String? = null,
) {
    init {
        require(Uuid.parse(id).toString() == id && width >= 0 && height >= 0)
        Instant.parse(takenAt)
    }
}

@Serializable
class SharedItem(
    val day: String, val kind: String, val photos: List<SharedPhoto>,
    val dayCount: String? = null, val text: String? = null,
) {
    init {
        require(kind in setOf("Photos", "Note", "Milestone"))
        LocalDate.parse(day)
    }
}

@Serializable
class SharedBatch(
    val type: String, val medium: String, val startedOn: String, val firstRootOn: String? = null,
    val firstLeafOn: String? = null, val firstGerminatedOn: String? = null, val rootedOn: String? = null,
) {
    init {
        PropagationType.valueOf(type)
        GrowingMedium.valueOf(medium)
        listOfNotNull(startedOn, firstRootOn, firstLeafOn, firstGerminatedOn, rootedOn).forEach { LocalDate.parse(it) }
    }
}

/** Only fields on the public page can enter a received record. The giver's ids are never local keys. */
@Serializable
class ShareCopy private constructor(
    val version: Int, val subjectType: String, val subjectId: String, val name: String,
    val items: List<SharedItem>, val genus: String? = null, val species: String? = null,
    val cultivar: String? = null, val nameQualifier: String? = null, val nameNote: String? = null,
    val propagation: SharedBatch? = null, val coverPhotoId: String? = null,
) {
    init {
        require(version == 1 && subjectType in setOf("Plant", "Propagation"))
        require(Uuid.parse(subjectId).toString() == subjectId)
        if (coverPhotoId != null) require(Uuid.parse(coverPhotoId).toString() == coverPhotoId)
    }

    val plant get() = subjectType == SubjectType.Plant.name
    val kind get() = if (plant) "plants" else "propagations"
    val localId by lazy { named("received/$subjectType/$subjectId") }
    val historyId by lazy { named("$localId/history") }
    val arrivalId by lazy { named("$localId/arrived") }
    val photos by lazy { items.flatMap { it.photos }.distinctBy { it.id } }
    val ids by lazy { photos.associate { it.id to named("$historyId/${it.id}") } }
    val ordered by lazy { photos.sortedWith(compareBy({ Instant.parse(it.takenAt) }, { it.id })) }

    companion object {
        fun read(text: String) = json.decodeFromString<ShareCopy>(text)
    }
}
