package app.stikling.core.model

import app.stikling.core.care.*
import app.stikling.core.settings.DateStyle
import kotlin.time.Instant
import kotlin.uuid.Uuid
import kotlinx.datetime.LocalDate
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject

enum class LightLevel { Low, Medium, BrightIndirect, DirectSun }
enum class PlantStatus { Active, Died, GivenAway, Sold }
enum class GrowingMedium { Soil, OrchidBark, Leca, Pon, Perlite, Sphagnum, Water, CormRiser, Other }
enum class PropagationType { Cutting, Corm, Offset, Seed, Division, AirLayer, Leaf, Other }
enum class PropagationCareKind { Watered, ChangedWater, MoistureReading }
enum class PropagationStage { Started, Rooting, Rooted, Done, Failed }
enum class Weekday { Monday, Tuesday, Wednesday, Thursday, Friday, Saturday, Sunday }

/** Which days the daily notification comes on. */
enum class NotifyDays { EveryDay, RoundDays, Picked }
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
enum class FloweringStage { Buds, InFlower, Done }
enum class PollenStorage { Freezer, Fridge, Room }
enum class VisitPattern { None, EveryDay, EveryTwoDays, EveryThreeDays, TwiceAWeek, Weekly }
enum class PromiseOf { Plant, Propagation, SeedLot, Pollen }
enum class PromiseState { Asked, Reserved, HandedOver, Sold, OwedBack, Dropped }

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
    /** Optional stored WaterMethod. Unknown choices must not hide a plant from its existing reminders. */
    val waterBy: JsonElement? = null,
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
    /** How many units the batch started with. */
    val initialCount: Int = 1,
    val givenAwayCount: Int = 0,
    val splitOffCount: Int = 0,
    val createdAt: Instant = MIN_INSTANT,
    val updatedAt: Instant = MIN_INSTANT,
    val deletedAt: Instant? = null,
) : Subject {
    val isDeleted get() = deletedAt != null
    val isActive get() = stage != PropagationStage.Done && stage != PropagationStage.Failed

    /** Units still in the propagation: not potted up, given away, split off or failed. */
    val remainingCount get() = initialCount - pottedUpCount - failedCount - givenAwayCount - splitOffCount

    /** The units that were this batch's own: the start count without the ones split off into batches of their own. */
    val startedCount get() = initialCount - splitOffCount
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
    val description: String? = null,
    val frame: JsonElement? = null,
) {
    val isDeleted get() = deletedAt != null
}

/** The settings Today and the notification follow. `SettingsReader` reads them. */
data class UserSettings(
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
    /** Null reads as off, like a collection from before the setting. */
    val promisesOnToday: Boolean? = null,
    /** The time of day of the daily notification, as the web writes a TimeOnly ("08:00:00"). Null until turned on somewhere. */
    val notifyAt: String? = null,
    val notifyOn: NotifyDays = NotifyDays.EveryDay,
    /** The weekdays picked when [notifyOn] is [NotifyDays.Picked]. Null or empty means none. */
    val notifyWeekdays: List<Weekday>? = null,
    /** A supported language selected for this person; null follows the phone's language. */
    val language: String? = null,
    val yearHiddenFor: Int? = null,
    val dateStyle: DateStyle = DateStyle.DayFirst,
)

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
    val notes: String? = null,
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
        fun parse(text: String): ProblemSign? = DotNetEnum.parse(text, entries)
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
    /** The name of the plan the case was started on, as it was stored. */
    val planName: String? = null,
    val planStartedOn: LocalDate? = null,
    val planStoppedOn: LocalDate? = null,
    val resolvedOn: LocalDate? = null,
    val createdAt: Instant = MIN_INSTANT,
    val updatedAt: Instant = MIN_INSTANT,
    val deletedAt: Instant? = null,
    /** Already on the wire: identify the specific plan when answering an old Today reminder. */
    val planId: String? = null,
) {
    val isDeleted get() = deletedAt != null
    val isOpen get() = status != PestCaseStatus.Resolved
    val planRunning get() = planStartedOn != null && planStoppedOn == null && status == PestCaseStatus.Active
}

@Serializable
data class PestTreatment(
    val id: String,
    val caseId: String = EMPTY_ID,
    /** Set on a check of a single plant, which has no case. */
    val plantId: String? = null,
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

    /** An inspection of this one plant, not a check recorded against a pest case. */
    fun isCheckOf(id: String) = !isDeleted && kind == PestTreatmentKind.Checked && caseId == EMPTY_ID && plantId == id
}

@Serializable
data class PlanStep(
    val id: String = Uuid.random().toString(),
    val daysAfter: Int = 0,
    val what: String? = null,
    val recipeId: String? = null,
    val notes: String? = null,
)

/** A plant reached a stage of flowering on a day. A mark with a stage from a newer version has none. */
@Serializable
data class FloweringMark(
    val id: String,
    val plantId: String = EMPTY_ID,
    @Serializable(with = StageReader::class)
    val stage: FloweringStage? = null,
    /** Null when the stored mark has none. Such a mark is kept but ignored, since any day put in its place would be made up. */
    val on: LooseDate? = null,
    val createdAt: Instant = MIN_INSTANT,
    val updatedAt: Instant = MIN_INSTANT,
    val deletedAt: Instant? = null,
) {
    val isDeleted get() = deletedAt != null
}

/** Pollen kept for a cross. */
@Serializable
data class Pollen(
    val id: String,
    val fromPlantId: String? = null,
    val fromName: String? = null,
    val genus: String? = null,
    val collectedOn: LocalDate = MIN_DAY,
    @Serializable(with = StorageReader::class)
    val keptIn: PollenStorage? = null,
    val usedUpOn: LocalDate? = null,
    val createdAt: Instant = MIN_INSTANT,
    val updatedAt: Instant = MIN_INSTANT,
    val deletedAt: Instant? = null,
) {
    val isDeleted get() = deletedAt != null
    val isUsedUp get() = usedUpOn != null
}

/** A pollination. Only what Today needs: the plant the pod grew on and the day. */
@Serializable
data class Cross(
    val id: String,
    val podParentPlantId: String? = null,
    val pollinatedOn: LocalDate = MIN_DAY,
    val createdAt: Instant = MIN_INSTANT,
    val updatedAt: Instant = MIN_INSTANT,
    val deletedAt: Instant? = null,
) {
    val isDeleted get() = deletedAt != null
}

/**
 * The choices behind the plant-sitter sheet, one record for the collection under a fixed id. A missing record
 * reads as the defaults.
 */
@Serializable
data class SitterSheet(
    val id: String = SITTER_SHEET_ID,
    /** Null when a newer version wrote a pattern this one doesn't know. Then no visits are shown. */
    @Serializable(with = VisitsReader::class)
    val visits: VisitPattern? = VisitPattern.TwiceAWeek,
    val createdAt: Instant = MIN_INSTANT,
    val updatedAt: Instant = MIN_INSTANT,
    val deletedAt: Instant? = null,
) {
    val isDeleted get() = deletedAt != null
}

/**
 * Something promised to someone. A promise with a kind or state from a newer version has none, and is left out of
 * every list.
 */
@Serializable
data class Promise(
    val id: String,
    @Serializable(with = PromiseOfReader::class)
    val of: PromiseOf? = null,
    val subjectId: String = EMPTY_ID,
    val to: String? = null,
    val count: Int? = null,
    @Serializable(with = PromiseStateReader::class)
    val state: PromiseState? = PromiseState.Reserved,
    val madeOn: LocalDate = MIN_DAY,
    val createdAt: Instant = MIN_INSTANT,
    val updatedAt: Instant = MIN_INSTANT,
    val deletedAt: Instant? = null,
) {
    val isDeleted get() = deletedAt != null

    /** Asked, reserved or owed back: something still to happen. */
    val isOpen get() = !isDeleted && (state == PromiseState.Asked || state == PromiseState.Reserved || state == PromiseState.OwedBack)

    /** Held back for someone. */
    val isReserved get() = !isDeleted && state == PromiseState.Reserved
}
