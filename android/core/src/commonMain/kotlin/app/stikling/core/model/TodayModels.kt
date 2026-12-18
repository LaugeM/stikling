package app.stikling.core.model

import app.stikling.core.care.*
import kotlin.time.Instant
import kotlin.uuid.Uuid
import kotlinx.datetime.LocalDate
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject

enum class LightLevel { Low, Medium, BrightIndirect, DirectSun }
enum class PlantStatus { Active, Died, GivenAway, Sold }
enum class GrowingMedium { Soil, OrchidBark, Leca, Pon, Perlite, Sphagnum, Water, CormRiser, Other }
enum class PropagationType { Cutting, Corm, Offset, Seed, Division, AirLayer, Leaf, Other }
enum class PropagationCareKind { Watered, ChangedWater, MoistureReading }
enum class PropagationStage { Started, Rooting, Rooted, Done, Failed }
enum class Weekday { Monday, Tuesday, Wednesday, Thursday, Friday, Saturday, Sunday }
enum class NameQualifier { Cf, Aff, Sp, Unknown }
enum class TimelineEvent { PottedUp, Failed, LookedOver, GaveAway, Arrived, Flowering, Problem, Identified, NewLeaf, Pest, Measured, MovedHouse }
enum class PotWatering { Wick, Submerged }
enum class CareScope { Everywhere, Room, Tag, PickedPlants }
enum class IntervalUnit { Days, Weeks, Months, Years }
enum class StocktakeAnswer { Here, NotFound, LabelLost }
enum class Pest { SpiderMites, Thrips, FungusGnats, Mealybugs, Scale, Aphids, Whitefly, Other }
enum class PestScope { Everywhere, Room, PickedPlants }
enum class PestCaseStatus { Active, Monitoring, Resolved }
enum class PestTreatmentKind { Treated, Checked, TrapCount }

@Serializable
data class Plant(
    override val id: String,
    override val nickname: String? = null,
    override val genus: String? = null,
    override val species: String? = null,
    override val cultivar: String? = null,
    @Serializable(with = QualifierReader::class)
    override val nameQualifier: NameQualifier? = null,
    override val nameNote: String? = null,
    override val placeId: String? = null,
    override val dormantSince: LocalDate? = null,
    override val attention: Attention? = null,
    override val attentionLater: AttentionLater? = null,
    val growingSeason: GrowingSeason? = null,
    val status: PlantStatus = PlantStatus.Active,
    val pottedWithPlantId: String? = null,
    val livesElsewhere: Boolean = false,
    val medium: GrowingMedium = GrowingMedium.Soil,
    val acquiredOn: LooseDate? = null,
    val likesLight: LightLevel? = null,
    val lowestTemperature: Double? = null,
    val goodMonths: Map<String, List<Int>?>? = null,
    val eatsIt: Boolean = false,
    val innerPotId: String? = null,
    val outerPotId: String? = null,
    val waterInOuterPot: Boolean = false,
    val wateringReminder: Boolean = true,
    val waterAt: Int? = null,
    val wateringSince: LocalDate? = null,
    val notLogged: List<NotLoggedStretch> = emptyList(),
    val wateringFeedId: String? = null,
    val wateringFeedEvery: Int? = null,
    val tags: List<String> = emptyList(),
    /** Marks like "High up" or "Heavy" for a helper. A list from another version can hold nulls. */
    val needsAHand: List<String?> = emptyList(),
    val quarantinedSince: LocalDate? = null,
    val quarantineDays: Int? = null,
    val transitionSince: LocalDate? = null,
    val rootsWashedOn: LocalDate? = null,
    val firstWaterRootOn: LocalDate? = null,
    val firstNewLeafOn: LocalDate? = null,
    val transitionCheckWeeks: Int? = null,
    val createdAt: Instant = MIN_INSTANT,
    val updatedAt: Instant = MIN_INSTANT,
    val deletedAt: Instant? = null,
) : Subject {
    val isDeleted get() = deletedAt != null
    val inCollection get() = status == PlantStatus.Active && pottedWithPlantId == null && !livesElsewhere
    val quarantineEnds get() = quarantinedSince?.plusDays(quarantineDays ?: 14)
    val inTransition get() = transitionSince != null && (firstNewLeafOn == null || firstWaterRootOn == null)
    val transitionLastNews get() = transitionSince?.let {
        listOfNotNull(it, rootsWashedOn, firstWaterRootOn, firstNewLeafOn).max()
    }

    fun care(displayName: String = "") = PlantCareSubject(
        id, growingSeason, dormantSince, waterAt, wateringSince, notLogged, inCollection, deletedAt, displayName,
    )
}

@Serializable
data class Propagation(
    override val id: String,
    override val nickname: String? = null,
    override val genus: String? = null,
    override val species: String? = null,
    override val cultivar: String? = null,
    @Serializable(with = QualifierReader::class)
    override val nameQualifier: NameQualifier? = null,
    override val nameNote: String? = null,
    override val placeId: String? = null,
    override val dormantSince: LocalDate? = null,
    override val attention: Attention? = null,
    override val attentionLater: AttentionLater? = null,
    val stage: PropagationStage = PropagationStage.Started,
    val type: PropagationType = PropagationType.Cutting,
    val medium: GrowingMedium = GrowingMedium.Water,
    val startedOn: LocalDate = MIN_DAY,
    val finishedOn: LocalDate? = null,
    val waterChangeDays: Int? = null,
    val pottedUpCount: Int = 0,
    val failedCount: Int = 0,
    val createdAt: Instant = MIN_INSTANT,
    val updatedAt: Instant = MIN_INSTANT,
    val deletedAt: Instant? = null,
) : Subject {
    val isDeleted get() = deletedAt != null
    val isActive get() = stage != PropagationStage.Done && stage != PropagationStage.Failed
}

@Serializable
data class PropagationCareLog(
    val id: String,
    val propagationId: String = EMPTY_ID,
    val occurredOn: LocalDate = MIN_DAY,
    val kind: PropagationCareKind = PropagationCareKind.Watered,
    val moisture: Int? = null,
    val createdAt: Instant = MIN_INSTANT,
    val updatedAt: Instant = MIN_INSTANT,
    val deletedAt: Instant? = null,
) {
    val isDeleted get() = deletedAt != null
}

@Serializable
data class Photo(
    val id: String,
    val subjectType: SubjectType = SubjectType.Plant,
    val subjectId: String = EMPTY_ID,
    val takenAt: Instant = MIN_INSTANT,
    val isReference: Boolean = false,
    val createdAt: Instant = MIN_INSTANT,
    val updatedAt: Instant = MIN_INSTANT,
    val deletedAt: Instant? = null,
) {
    val isDeleted get() = deletedAt != null
}

@Serializable
data class UserSettings(
    val id: String = SETTINGS_ID,
    val easyDay: LocalDate? = null,
    val photoReminder: Boolean = false,
    val goodMonthsLine: Boolean = false,
    val stocktakeReminder: Boolean = false,
    val firstFrost: String? = null,
    val lastFrost: String? = null,
    val dailyRound: Boolean = false,
    val wateringReminder: Boolean = false,
    val backListLength: Int? = null,
    val roundDays: List<Weekday>? = null,
    val cleanWeeks: Int? = null,
    val latitude: Double? = null,
    val emptyOuterPotMinutes: Int? = null,
    val createdAt: Instant = MIN_INSTANT,
    val updatedAt: Instant = MIN_INSTANT,
    val deletedAt: Instant? = null,
) {
    val isDeleted get() = deletedAt != null
}

@Serializable
data class Place(
    override val id: String,
    override val name: String = "",
    val roomId: String? = null,
    override val mergedIntoId: String? = null,
    val outdoors: Boolean = false,
    val frostFree: Boolean = false,
    val leftOn: LocalDate? = null,
    val roundOrder: List<String>? = null,
    override val createdAt: Instant = MIN_INSTANT,
    val updatedAt: Instant = MIN_INSTANT,
    override val deletedAt: Instant? = null,
) : Mergeable {
    val isDeleted get() = deletedAt != null
}

@Serializable
data class Seller(
    override val id: String,
    override val name: String = "",
    override val mergedIntoId: String? = null,
    override val createdAt: Instant = MIN_INSTANT,
    val updatedAt: Instant = MIN_INSTANT,
    override val deletedAt: Instant? = null,
) : Mergeable {
    val isDeleted get() = deletedAt != null
}

@Serializable
data class GrowLight(
    val id: String,
    val name: String = "",
    val placeId: String? = null,
    val createdAt: Instant = MIN_INSTANT,
    val updatedAt: Instant = MIN_INSTANT,
    val deletedAt: Instant? = null,
) {
    val isDeleted get() = deletedAt != null
}

@Serializable
data class Pot(
    val id: String,
    val selfWatering: PotWatering? = null,
    val createdAt: Instant = MIN_INSTANT,
    val updatedAt: Instant = MIN_INSTANT,
    val deletedAt: Instant? = null,
) {
    val isDeleted get() = deletedAt != null
}

@Serializable
data class CareInterval(
    val id: String,
    val kind: CareKind = CareKind.Fertilised,
    val ownKindId: String? = null,
    val feedId: String? = null,
    val every: Int = 2,
    val unit: IntervalUnit = IntervalUnit.Weeks,
    val fromMonth: Int? = null,
    val toMonth: Int? = null,
    val scope: CareScope = CareScope.Everywhere,
    val onlySemiHydro: Boolean = false,
    val placeId: String? = null,
    val tag: String? = null,
    val plantIds: List<String> = emptyList(),
    val startsOn: LocalDate = MIN_DAY,
    val createdAt: Instant = MIN_INSTANT,
    val updatedAt: Instant = MIN_INSTANT,
    val deletedAt: Instant? = null,
) {
    val isDeleted get() = deletedAt != null
}

@Serializable
data class OwnCareKind(
    val id: String,
    val name: String = "",
    val countsAs: CareKind? = null,
    val createdAt: Instant = MIN_INSTANT,
    val updatedAt: Instant = MIN_INSTANT,
    val deletedAt: Instant? = null,
) {
    val isDeleted get() = deletedAt != null
}

@Serializable
data class Feed(
    val id: String,
    val name: String? = null,
    val products: List<JsonObject> = emptyList(),
    val createdAt: Instant = MIN_INSTANT,
    val updatedAt: Instant = MIN_INSTANT,
    val deletedAt: Instant? = null,
) {
    val isDeleted get() = deletedAt != null
}

@Serializable
data class Problem(
    val id: String,
    val subjectId: String = EMPTY_ID,
    val startedOn: LocalDate = MIN_DAY,
    val lookAgainOn: LocalDate? = null,
    val closedOn: LocalDate? = null,
    val reopenedOn: LocalDate? = null,
    val reopenedAt: Instant? = null,
    /** The names of [ProblemSign] values, kept as text so a sign from a newer version survives. */
    val signs: List<String> = emptyList(),
    val createdAt: Instant = MIN_INSTANT,
    val updatedAt: Instant = MIN_INSTANT,
    val deletedAt: Instant? = null,
) {
    val isDeleted get() = deletedAt != null

    /** The signs this version knows, in the order they were stored. Others are skipped. */
    val knownSigns: List<ProblemSign> get() = signs.mapNotNull { ProblemSign.parse(it) }
}

/** What someone sees wrong on a plant. The order is the order they are offered in. */
enum class ProblemSign {
    YellowLeaves, BrownTips, Drooping, Spots, LeafDrop, RootRot, MushyStem, Sunburn, Leggy, Edema,
    PaleLeaves, PaleNewGrowth, LostVariegation, Speckled, Sticky, Curled, Other;

    companion object {
        /**
         * What `Enum.TryParse<ProblemSign>` followed by `Enum.IsDefined` accepts in Core: a name (case
         * sensitive), a whole number, or several names joined by commas, which combine their numbers bit by bit.
         * Surrounding spaces are allowed.
         */
        internal fun parse(text: String): ProblemSign? {
            val value = DotNetText.trimStart(text)
            val first = value.firstOrNull() ?: return null
            val number = if (first in '0'..'9' || first == '-' || first == '+') parseNumber(value) else parseNames(value)
            return number?.let { entries.getOrNull(it) }
        }

        // Like int.Parse with a leading sign. Spaces and line breaks may follow, then only NULs.
        private fun parseNumber(value: String): Int? {
            var i = 0
            val negative = value[0] == '-'
            if (value[0] == '-' || value[0] == '+') i++
            val start = i
            while (i < value.length && value[i] in '0'..'9') i++
            if (i == start) return null
            val digits = value.substring(start, i).trimStart('0')
            while (i < value.length && (value[i] == ' ' || value[i] in '\t'..'\r')) i++
            if (value.substring(i).any { it != '\u0000' }) return null
            // Only 0 to 16 can name a sign, so anything longer, or negative, is not one
            if (digits.length > 2) return null
            val number = digits.toIntOrNull() ?: 0
            return if (negative && number != 0) null else number
        }

        private fun parseNames(value: String): Int? {
            var number = 0
            for (token in value.split(',')) {
                val sign = entries.firstOrNull { it.name == DotNetText.trim(token) } ?: return null
                number = number or sign.ordinal
            }
            return number
        }
    }
}

@Serializable
data class ProblemUpdate(
    val id: String,
    val problemId: String = EMPTY_ID,
    val occurredOn: LocalDate = MIN_DAY,
    val lookAgainOn: LocalDate? = null,
    val createdAt: Instant = MIN_INSTANT,
    val updatedAt: Instant = MIN_INSTANT,
    val deletedAt: Instant? = null,
) {
    val isDeleted get() = deletedAt != null
}

@Serializable
data class Order(
    val id: String,
    val sellerId: String? = null,
    val sellerName: String? = null,
    val orderedOn: LocalDate = MIN_DAY,
    val expectedOn: LocalDate? = null,
    val createdAt: Instant = MIN_INSTANT,
    val updatedAt: Instant = MIN_INSTANT,
    val deletedAt: Instant? = null,
) {
    val isDeleted get() = deletedAt != null
}

@Serializable
data class OrderItem(
    val id: String,
    val orderId: String = EMPTY_ID,
    val plantId: String? = null,
    val propagationId: String? = null,
    val didNotCome: Boolean = false,
    val createdAt: Instant = MIN_INSTANT,
    val updatedAt: Instant = MIN_INSTANT,
    val deletedAt: Instant? = null,
) {
    val isDeleted get() = deletedAt != null
}

@Serializable
data class StocktakeEntry(
    val id: String,
    val plantId: String = EMPTY_ID,
    val on: LocalDate = MIN_DAY,
    @Serializable(with = AnswerReader::class)
    val answer: StocktakeAnswer? = null,
    val createdAt: Instant = MIN_INSTANT,
    val updatedAt: Instant = MIN_INSTANT,
    val deletedAt: Instant? = null,
) {
    val isDeleted get() = deletedAt != null
}

@Serializable
data class PutOff(
    val id: String,
    val key: String = "",
    val until: LocalDate = MIN_DAY,
    val createdAt: Instant = MIN_INSTANT,
    val updatedAt: Instant = MIN_INSTANT,
    val deletedAt: Instant? = null,
) {
    val isDeleted get() = deletedAt != null
}

@Serializable
data class PestCase(
    val id: String,
    val pest: Pest = Pest.SpiderMites,
    val startedOn: LocalDate = MIN_DAY,
    val status: PestCaseStatus = PestCaseStatus.Active,
    val treatingAgainOn: LocalDate? = null,
    val scope: PestScope = PestScope.Everywhere,
    val placeId: String? = null,
    val plantIds: List<String> = emptyList(),
    val foundOnPlantIds: List<String> = emptyList(),
    val intervalDays: Int = 4,
    val planSteps: List<PlanStep> = emptyList(),
    val planRepeatAfterDays: Int? = null,
    val planStartedOn: LocalDate? = null,
    val planStoppedOn: LocalDate? = null,
    val createdAt: Instant = MIN_INSTANT,
    val updatedAt: Instant = MIN_INSTANT,
    val deletedAt: Instant? = null,
) {
    val isDeleted get() = deletedAt != null
    val isOpen get() = status != PestCaseStatus.Resolved
    val planRunning get() = planStartedOn != null && planStoppedOn == null && status == PestCaseStatus.Active
}

@Serializable
data class PestTreatment(
    val id: String,
    val caseId: String = EMPTY_ID,
    val planRound: Int = 0,
    val kind: PestTreatmentKind = PestTreatmentKind.Treated,
    val occurredOn: LocalDate = MIN_DAY,
    val nextDueOn: LocalDate? = null,
    val onTrap: Int? = null,
    val planStepId: String? = null,
    val skipped: Boolean = false,
    val daysBeforeEating: Int? = null,
    val createdAt: Instant = MIN_INSTANT,
    val updatedAt: Instant = MIN_INSTANT,
    val deletedAt: Instant? = null,
) {
    val isDeleted get() = deletedAt != null
}

@Serializable
data class PlanStep(
    val id: String = Uuid.random().toString(),
    val daysAfter: Int = 0,
    val what: String? = null,
    val recipeId: String? = null,
    val notes: String? = null,
)
