package app.stikling.core.care

import app.stikling.core.model.*
import kotlinx.datetime.LocalDate
import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.PrimitiveSerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.json.JsonDecoder
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.JsonObject
import kotlin.time.Instant

enum class Hemisphere { Northern, Southern }

/** Summer means it grows in summer and rests in winter. Winter is the other way round. */
enum class GrowingSeason { Summer, Winter, NoRest }

/** How a plant gets its water, which decides how the reminder reads the log. */
enum class WateringForm { TopWatered, Reservoir, InWater }

/** How the app has come to its guess for a plant. */
enum class WateringMode { Learning, Interval, Meter }

/** Something done to a plant. */
enum class CareKind {
    Watered,
    Fertilised,
    ToppedUp,
    Flushed,
    Repotted,
    Pruned,
    Rotated,
    LeavesCleaned,
    Harvested,
    MoistureReading,
}

private enum class KnownAwayKind { Away, Quiet }

/** The C# enum is a signed integer. Future numbers stay distinct when touching stretches are grouped. */
@Serializable(with = AwayKindWire::class)
data class AwayKind(val number: Int) {
    internal fun wire(): JsonPrimitive =
        KnownAwayKind.entries.getOrNull(number)?.let { JsonPrimitive(it.name) } ?: JsonPrimitive(number)

    val name: String get() = wire().content

    companion object {
        val Away = AwayKind(KnownAwayKind.Away.ordinal)
        val Quiet = AwayKind(KnownAwayKind.Quiet.ordinal)
    }
}

internal object AwayKindWire : KSerializer<AwayKind> {
    override val descriptor = PrimitiveSerialDescriptor("AwayKindWire", PrimitiveKind.STRING)

    fun read(value: JsonElement): AwayKind {
        val text = (value as? JsonPrimitive)?.content
        val number = text?.let {
            DotNetEnum.parse(it, KnownAwayKind.entries, ignoreCase = true)?.ordinal
                ?: DotNetText.trim(it).toIntOrNull()
        }
        return AwayKind(requireNotNull(number) { "The stored stretch has an unknown kind." })
    }

    override fun deserialize(decoder: Decoder) = read((decoder as JsonDecoder).decodeJsonElement())
    override fun serialize(encoder: Encoder, value: AwayKind) {
        if (value.number in KnownAwayKind.entries.indices) encoder.encodeString(value.name)
        else encoder.encodeInt(value.number)
    }
}

/** What a timeline entry or photo belongs to. */
enum class SubjectType { Plant, Propagation, Pot, Wish, Place }

enum class TimelineKind { Created, Note, Photo, Change, Propagated }

/**
 * Days a plant was looked after without anything being logged. The watering reminder leaves out
 * every gap between waterings that crosses the stretch.
 */
@Serializable
data class NotLoggedStretch(val from: LocalDate = MIN_DAY, val to: LocalDate = MIN_DAY) {
    /**
     * True when the days from [start] to [end] cross the stretch. A gap that ends on [from] or
     * starts on [to] only touches it, so it counts.
     */
    fun crosses(start: LocalDate, end: LocalDate): Boolean = start < to && end > from

    companion object {
        /** True when any of the plant's stretches crosses the days from [start] to [end]. */
        fun anyCrosses(plant: PlantCareSubject, start: LocalDate, end: LocalDate): Boolean =
            plant.notLogged.any { it.crosses(start, end) }
    }
}

/**
 * A stretch of days set aside, either away from home or as a break from the app. While one is
 * on, Today stops asking for anything.
 */
@Serializable
data class AwayStretch(
    val id: String,
    val from: LocalDate = MIN_DAY,
    val until: LocalDate = MIN_DAY,
    val kind: AwayKind = AwayKind.Away,
    val deletedAt: Instant? = null,
) {
    val isDeleted: Boolean get() = deletedAt != null

    /** True on the days from [from] up to, but not including, [until]. */
    fun isOn(day: LocalDate): Boolean = from <= day && day < until
}

/** One entry in a plant's care log: watered, fertilised, repotted and so on. */
@Serializable
data class CareLog(
    val id: String,
    val plantId: String = EMPTY_ID,
    val occurredOn: LocalDate = MIN_DAY,
    val kind: CareKind = CareKind.Watered,
    val moisture: Int? = null,
    val createdAt: Instant = MIN_INSTANT,
    val deletedAt: Instant? = null,
    val updatedAt: Instant = MIN_INSTANT,
    val ownKindId: String? = null,
    val products: List<JsonObject> = emptyList(),
    val outerPotEmptiedAt: Instant? = null,
) {
    val isDeleted: Boolean get() = deletedAt != null
}

/** One event in the history of a plant or propagation. */
@Serializable
data class TimelineEntry(
    val id: String,
    val subjectId: String = EMPTY_ID,
    val subjectType: SubjectType = SubjectType.Plant,
    val kind: TimelineKind = TimelineKind.Created,
    val text: String? = null,
    val occurredAt: Instant = MIN_INSTANT,
    val deletedAt: Instant? = null,
    val createdAt: Instant = MIN_INSTANT,
    @Serializable(with = EventReader::class)
    val event: TimelineEvent? = null,
    val photoIds: List<String> = emptyList(),
    val lines: List<HistoryLine>? = null,
    val comesBackOn: LocalDate? = null,
    val cameBackDoneOn: LocalDate? = null,
    /** Who wrote it, which decides what a helper may change. */
    val createdBy: String? = null,
) {
    val isDeleted: Boolean get() = deletedAt != null
}

/** What the care rules need to know about a plant. */
data class PlantCareSubject(
    val id: String,
    val growingSeason: GrowingSeason? = null,
    val dormantSince: LocalDate? = null,
    val waterAt: Int? = null,
    val wateringSince: LocalDate? = null,
    val notLogged: List<NotLoggedStretch> = emptyList(),
    val inCollection: Boolean = true,
    val deletedAt: Instant? = null,
    val displayName: String = "",
) {
    val isDormant: Boolean get() = dormantSince != null
    val isDeleted: Boolean get() = deletedAt != null

    companion object {
        /** The top of the dry part of a 1 to 10 meter. */
        const val DEFAULT_WATER_AT = 3
    }
}

/** The newest moisture meter reading and when it was taken. */
data class MoistureReading(val value: Int, val on: LocalDate, val daysAgo: Int)

/** [days] after this date, the way DateOnly.AddDays counts. */
internal fun LocalDate.plusDays(days: Int): LocalDate = LocalDate.fromEpochDays(toEpochDays() + days)
