package app.stikling.storage.perf

import app.stikling.core.model.SETTINGS_ID
import app.stikling.core.model.SITTER_SHEET_ID
import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.RecordOwner
import app.stikling.core.storage.RecordSpace
import app.stikling.core.storage.RecordStore
import app.stikling.core.sync.RecordKinds
import app.stikling.core.sync.SyncRecord
import kotlin.time.Instant
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.LocalDate
import kotlinx.datetime.minus
import kotlinx.datetime.plus

/** Counts for a synthetic, deterministic Stikling collection. */
internal data class CollectionSpec(
    val plants: Int = 600,
    val propagations: Int = 150,
    val rooms: Int = 25,
    val careLogs: Int = 40_000,
    val timelineEntries: Int = 15_000,
    val photos: Int = 6_000,
) {
    companion object {
        val BIG = CollectionSpec()

        fun scaled(factor: Double): CollectionSpec = CollectionSpec(
            plants = maxOf(10, (BIG.plants * factor).toInt()),
            propagations = maxOf(5, (BIG.propagations * factor).toInt()),
            rooms = maxOf(2, (BIG.rooms * factor).toInt()),
            careLogs = maxOf(100, (BIG.careLogs * factor).toInt()),
            timelineEntries = maxOf(50, (BIG.timelineEntries * factor).toInt()),
            photos = maxOf(20, (BIG.photos * factor).toInt()),
        )
    }
}

/** A generated collection ready to load into a [RecordStore] or a fake [app.stikling.core.sync.SyncServer]. */
internal class GeneratedCollection(
    val collectionSpace: RecordSpace,
    val personSpace: RecordSpace,
    val today: LocalDate,
    val now: Instant,
    val plantIds: List<String>,
    val propagationIds: List<String>,
    val roomIds: List<String>,
    val photoIds: List<String>,
    val collectionRecords: List<RawRecord>,
    val personRecords: List<RawRecord>,
) {
    val totalRecords: Int get() = collectionRecords.size + personRecords.size

    fun toSyncRecords(): List<SyncRecord> =
        collectionRecords.map { SyncRecord(it.key.kind, it.json) }

    suspend fun populate(store: RecordStore) {
        // Save in large batches so test setup on SQLite takes a fraction of a second.
        collectionRecords.chunked(5_000).forEach { store.saveLocal(it) }
        if (personRecords.isNotEmpty()) store.saveLocal(personRecords)
    }
}

/**
 * Generates made-up, deterministic records shaped like a real multi-year collection.
 * No real user data is ever read.
 */
internal object LargeCollectionGenerator {
    val TODAY = LocalDate(2026, 12, 22)
    val NOW = Instant.parse("2026-12-22T09:00:00Z")
    private const val FIVE_YEARS_DAYS = 1825

    private val genera = listOf(
        "Monstera", "Philodendron", "Hoya", "Anthurium", "Alocasia",
        "Ficus", "Calathea", "Syngonium", "Epipremnum", "Begonia",
        "Peperomia", "Scindapsus", "Maranta", "Aglaonema", "Sansevieria",
        "Tradescantia", "Pilea", "Spathiphyllum", "Zamioculcas", "Dracaena",
    )
    private val species = listOf(
        "deliciosa", "adansonii", "carnosa", "clarinervium", "reginula",
        "elastica", "orbifolia", "podophyllum", "aureum", "maculata",
        "obtusifolia", "pictus", "leuconeura", "commutatum", "trifasciata",
        "zebrina", "peperomioides", "wallisii", "zamiifolia", "fragrans",
    )
    private val cultivars = listOf(
        "Thai Constellation", "Albo", "Pink Princess", "Silver Dragon", "Crimson Queen",
        "White Wizard", "Birkin", "Tineke", "Neon", "Marble Queen",
    )
    private val roomNames = listOf(
        "Living room", "Kitchen", "Bedroom", "Office", "Hallway",
        "Bathroom", "Sunroom", "Dining room", "Guest room", "Balcony",
        "Conservatory", "Attic", "Landing", "Utility room", "Studio",
        "Porch", "Greenhouse", "Library", "Nursery", "Veranda",
        "Basement", "Workshop", "Pantry", "Den", "Terrace",
    )
    private val tags = listOf("variegated", "rare", "hanging", "shelf", "humid", "easy", "pet-safe", "big")

    fun generate(
        spec: CollectionSpec = CollectionSpec.BIG,
        collectionSpace: RecordSpace = RecordSpace(RecordOwner.Collection, "perf-collection"),
        personSpace: RecordSpace = RecordSpace(RecordOwner.Person, "perf-person"),
    ): GeneratedCollection {
        val records = mutableListOf<RawRecord>()
        fun add(kind: String, json: String) {
            records += RawRecord.read(collectionSpace, kind, json)
        }

        // 1. Places: rooms + 2 spots per room + 2 merged places
        val roomIds = (1..spec.rooms).map { id(1, it) }
        val spotIds = mutableListOf<String>()
        for (r in 1..spec.rooms) {
            val roomId = roomIds[r - 1]
            val name = roomNames[(r - 1) % roomNames.size] + if (r > roomNames.size) " $r" else ""
            val outdoors = r == spec.rooms
            val created = stamp(TODAY.minus(FIVE_YEARS_DAYS, DateTimeUnit.DAY))
            add(
                RecordKinds.places.name,
                """{"id":"$roomId","name":"$name","roomId":null,"outdoors":$outdoors,"frostFree":false,"createdAt":"$created","updatedAt":"$created","deletedAt":null}""",
            )
            for (s in 1..2) {
                val spotSeq = (r - 1) * 2 + s
                val spotId = id(2, spotSeq)
                spotIds += spotId
                val spotName = if (s == 1) "Windowsill" else "Plant shelf"
                add(
                    RecordKinds.places.name,
                    """{"id":"$spotId","name":"$spotName","roomId":"$roomId","outdoors":$outdoors,"frostFree":false,"createdAt":"$created","updatedAt":"$created","deletedAt":null}""",
                )
            }
        }
        // Two merged places to exercise merge target lookups
        if (roomIds.size >= 2) {
            val mergedId = id(2, spec.rooms * 2 + 1)
            val created = stamp(TODAY.minus(1500, DateTimeUnit.DAY))
            val deleted = stamp(TODAY.minus(400, DateTimeUnit.DAY))
            add(
                RecordKinds.places.name,
                """{"id":"$mergedId","name":"Old corner","roomId":null,"mergedIntoId":"${roomIds[0]}","createdAt":"$created","updatedAt":"$deleted","deletedAt":"$deleted"}""",
            )
        }
        val allPlaceIds = roomIds + spotIds

        // 2. Pots, products, feeds, growLights, ownCareKinds
        val potCount = maxOf(4, spec.rooms)
        val potIds = (1..potCount).map { id(3, it) }
        for (i in 1..potCount) {
            val sw = if (i % 5 == 0) """"Wick"""" else "null"
            val ts = stamp(TODAY.minus(1000, DateTimeUnit.DAY))
            add(
                RecordKinds.pots.name,
                """{"id":"${potIds[i - 1]}","selfWatering":$sw,"createdAt":"$ts","updatedAt":"$ts","deletedAt":null}""",
            )
        }

        val productCount = maxOf(4, spec.rooms / 2)
        val productIds = (1..productCount).map { id(4, it) }
        for (i in 1..productCount) {
            val ts = stamp(TODAY.minus(1000, DateTimeUnit.DAY))
            add(
                RecordKinds.products.name,
                """{"id":"${productIds[i - 1]}","name":"Plant food $i","doseUnit":"ml/L","defaultDose":2.5,"createdAt":"$ts","updatedAt":"$ts","deletedAt":null}""",
            )
        }

        val feedCount = maxOf(2, spec.rooms / 3)
        val feedIds = (1..feedCount).map { id(5, it) }
        for (i in 1..feedCount) {
            val ts = stamp(TODAY.minus(900, DateTimeUnit.DAY))
            val prodId = productIds[(i - 1) % productIds.size]
            add(
                RecordKinds.feeds.name,
                """{"id":"${feedIds[i - 1]}","name":"Growth mix $i","products":[{"productId":"$prodId","amount":2.0,"unit":"ml/L"}],"createdAt":"$ts","updatedAt":"$ts","deletedAt":null}""",
            )
        }

        val lightCount = maxOf(1, spec.rooms / 4)
        for (i in 1..lightCount) {
            val ts = stamp(TODAY.minus(800, DateTimeUnit.DAY))
            val placeId = allPlaceIds[(i * 3) % allPlaceIds.size]
            add(
                RecordKinds.growLights.name,
                """{"id":"${id(6, i)}","name":"Grow light $i","placeId":"$placeId","createdAt":"$ts","updatedAt":"$ts","deletedAt":null}""",
            )
        }

        val ownCareKindId = id(7, 1)
        run {
            val ts = stamp(TODAY.minus(800, DateTimeUnit.DAY))
            add(
                RecordKinds.ownCareKinds.name,
                """{"id":"$ownCareKindId","name":"Mist leaves","countsAs":"Rotated","createdAt":"$ts","updatedAt":"$ts","deletedAt":null}""",
            )
        }

        // 3. Plants
        val plantIds = (1..spec.plants).map { id(10, it) }
        val photoIdsByPlant = HashMap<String, MutableList<String>>(spec.plants)
        val photoIdsByProp = HashMap<String, MutableList<String>>(spec.propagations)
        val photoIds = (1..spec.photos).map { id(40, it) }

        // Pre-assign photo IDs to plants and propagations so plants can reference coverPhotoId
        val propIds = (1..spec.propagations).map { id(11, it) }
        val plantPhotoCount = (spec.photos * 85) / 100
        for (i in 0 until spec.photos) {
            val photoId = photoIds[i]
            if (i < plantPhotoCount) {
                val pId = plantIds[i % spec.plants]
                photoIdsByPlant.getOrPut(pId) { mutableListOf() } += photoId
            } else {
                val prId = propIds[(i - plantPhotoCount) % spec.propagations]
                photoIdsByProp.getOrPut(prId) { mutableListOf() } += photoId
            }
        }

        for (i in 1..spec.plants) {
            val plantId = plantIds[i - 1]
            val genus = genera[(i - 1) % genera.size]
            val sp = species[(i * 3) % species.size]
            val cultivar = if (i % 4 == 0) """"${cultivars[i % cultivars.size]}"""" else "null"
            val nickname = if (i % 3 == 0) """"Plant #$i"""" else "null"
            val placeId = allPlaceIds[(i * 7) % allPlaceIds.size]
            val isDeleted = i % 60 == 0
            val status = when {
                isDeleted -> "Active"
                i % 15 == 0 -> "Died"
                i % 25 == 0 -> "GivenAway"
                i % 40 == 0 -> "Sold"
                else -> "Active"
            }
            val medium = when (i % 6) {
                0 -> "Leca"
                1 -> "Pon"
                2 -> "OrchidBark"
                else -> "Soil"
            }
            val dormant = if (status == "Active" && i % 20 == 1) """"${TODAY.minus(30, DateTimeUnit.DAY)}"""" else "null"
            val quarantine = if (status == "Active" && i % 90 == 2) """"${TODAY.minus(20, DateTimeUnit.DAY)}"""" else "null"
            val transition = if (status == "Active" && i % 65 == 3) """"${TODAY.minus(50, DateTimeUnit.DAY)}"""" else "null"
            val attention = if (status == "Active" && i % 55 == 4) {
                """{"reason":"Check lower leaves","since":"${TODAY.minus(4, DateTimeUnit.DAY)}"}"""
            } else "null"
            val growingSeason = if (i % 5 == 0) """"Summer"""" else "null"
            val innerPot = if (i % 3 == 0) """"${potIds[i % potIds.size]}"""" else "null"
            val outerPot = if (i % 4 == 0) """"${potIds[(i + 1) % potIds.size]}"""" else "null"
            val feedId = if (i % 5 == 0) """"${feedIds[i % feedIds.size]}"""" else "null"
            val feedEvery = if (i % 5 == 0) "3" else "null"
            val waterAt = if (i % 3 == 0) "3" else "null"
            val needsHand = if (i % 25 == 5) """["High up"]""" else "[]"
            val tagList = """["${tags[i % tags.size]}","${tags[(i + 3) % tags.size]}"]"""
            val coverId = photoIdsByPlant[plantId]?.firstOrNull()?.let { """"$it"""" } ?: "null"
            val fav = (i % 12 == 0)
            val createdDay = TODAY.minus(FIVE_YEARS_DAYS - (i % 400), DateTimeUnit.DAY)
            val created = stamp(createdDay)
            val updated = stamp(TODAY.minus(i % 90, DateTimeUnit.DAY))
            val deleted = if (isDeleted) """"${stamp(TODAY.minus(15, DateTimeUnit.DAY))}"""" else "null"
            val likesLight = if (i % 4 == 1) """"BrightIndirect"""" else """"Medium""""
            val goodMonths = if (i % 8 == 0) """{"Cuttings":[3,4,5,12],"Repotting":[3,4]}""" else "null"

            add(
                RecordKinds.plants.name,
                """{"id":"$plantId","nickname":$nickname,"genus":"$genus","species":"$sp","cultivar":$cultivar,""" +
                    """"placeId":"$placeId","status":"$status","medium":"$medium","dormantSince":$dormant,""" +
                    """"quarantinedSince":$quarantine,"transitionSince":$transition,"attention":$attention,""" +
                    """"growingSeason":$growingSeason,"innerPotId":$innerPot,"outerPotId":$outerPot,""" +
                    """"waterInOuterPot":false,"wateringReminder":true,"waterAt":$waterAt,""" +
                    """"wateringFeedId":$feedId,"wateringFeedEvery":$feedEvery,"tags":$tagList,""" +
                    """"needsAHand":$needsHand,"coverPhotoId":$coverId,"favourite":$fav,""" +
                    """"collectionNumber":"P-${i.toString().padStart(4, '0')}","notes":"Steady grower in slot $i.",""" +
                    """"source":"Local nursery","acquiredOn":"$createdDay","origin":"Purchased",""" +
                    """"likesLight":$likesLight,"goodMonths":$goodMonths,""" +
                    """"createdAt":"$created","updatedAt":"$updated","deletedAt":$deleted}""",
            )
        }

        // 4. Propagations
        val stages = listOf("Started", "Rooting", "Rooted", "Done", "Failed")
        val propTypes = listOf("Cutting", "Corm", "Seed", "Leaf", "Offset")
        val propMedia = listOf("Water", "Soil", "Sphagnum", "Perlite")
        for (i in 1..spec.propagations) {
            val propId = propIds[i - 1]
            val genus = genera[(i * 2) % genera.size]
            val sp = species[(i * 5) % species.size]
            val stage = stages[i % stages.size]
            val isActive = stage != "Done" && stage != "Failed"
            val startedDay = TODAY.minus(20 + (i * 11) % 500, DateTimeUnit.DAY)
            val finishedDay = if (!isActive) """"${TODAY.minus((i % 20), DateTimeUnit.DAY)}"""" else "null"
            val parentId = plantIds[(i * 3) % spec.plants]
            val placeId = allPlaceIds[(i * 5) % allPlaceIds.size]
            val medium = propMedia[i % propMedia.size]
            val waterChange = if (medium == "Water" && isActive) "7" else "null"
            val coverId = photoIdsByProp[propId]?.firstOrNull()?.let { """"$it"""" } ?: "null"
            val isDeleted = i % 50 == 0
            val created = stamp(startedDay)
            val updated = stamp(TODAY.minus(i % 30, DateTimeUnit.DAY))
            val deleted = if (isDeleted) """"${stamp(TODAY.minus(10, DateTimeUnit.DAY))}"""" else "null"
            val pottedUp = if (stage == "Done") 2 else 0
            val failedCount = if (stage == "Failed") 1 else 0
            add(
                RecordKinds.propagations.name,
                """{"id":"$propId","nickname":${if (i % 4 == 0) """"Batch $i"""" else "null"},""" +
                    """"genus":"$genus","species":"$sp","placeId":"$placeId","stage":"$stage",""" +
                    """"type":"${propTypes[i % propTypes.size]}","medium":"$medium","startedOn":"$startedDay",""" +
                    """"finishedOn":$finishedDay,"waterChangeDays":$waterChange,"parentPlantId":"$parentId",""" +
                    """"initialCount":3,"pottedUpCount":$pottedUp,"failedCount":$failedCount,"spareCount":1,""" +
                    """"collectionNumber":"B-${i.toString().padStart(3, '0')}","source":"Home mother plant",""" +
                    """"coverPhotoId":$coverId,"notes":"Cut from healthy node.",""" +
                    """"createdAt":"$created","updatedAt":"$updated","deletedAt":$deleted}""",
            )
        }

        // 5. Photos
        for (i in 0 until spec.photos) {
            val photoId = photoIds[i]
            val isPlant = i < plantPhotoCount
            val subjectType = if (isPlant) "Plant" else "Propagation"
            val subjectId = if (isPlant) plantIds[i % spec.plants] else propIds[(i - plantPhotoCount) % spec.propagations]
            val dayOffset = (i * 17) % FIVE_YEARS_DAYS
            val taken = stamp(TODAY.minus(dayOffset, DateTimeUnit.DAY), hour = 10 + (i % 8))
            val isRef = i % 25 == 0
            val isDeleted = i % 50 == 0
            val deleted = if (isDeleted) """"${stamp(TODAY.minus(5, DateTimeUnit.DAY))}"""" else "null"
            add(
                RecordKinds.photos.name,
                """{"id":"$photoId","subjectType":"$subjectType","subjectId":"$subjectId","takenAt":"$taken",""" +
                    """"width":1600,"height":1200,"isReference":$isRef,"description":"Growth check photo $i",""" +
                    """"createdAt":"$taken","updatedAt":"$taken","deletedAt":$deleted}""",
            )
        }

        // 6. Care logs over 5 years
        // Spread evenly across all plants so each plant has ~careLogs/plants logs (e.g. 66 logs over 5 years)
        // with realistic intervals (~7-14 days) and moisture readings on ~1/3 of plants.
        val logsPerPlant = maxOf(1, spec.careLogs / spec.plants)
        val extraLogs = spec.careLogs - logsPerPlant * spec.plants
        var logSeq = 0
        for (pIndex in 0 until spec.plants) {
            val plantId = plantIds[pIndex]
            val plantNum = pIndex + 1
            val isMeterPlant = plantNum % 3 == 0
            val isReservoir = plantNum % 6 == 0 || plantNum % 6 == 1
            val count = logsPerPlant + if (pIndex < extraLogs) 1 else 0
            val stepDays = maxOf(3, (FIVE_YEARS_DAYS - 20) / maxOf(count, 1))
            val latestOffset = (pIndex % 18) // spread across due now (8..17 days ago) and recent (0..7 days ago)
            for (j in 0 until count) {
                logSeq++
                val logId = id(20, logSeq)
                val daysAgo = latestOffset + (count - 1 - j) * stepDays + ((pIndex + j) % 3)
                val logDay = TODAY.minus(daysAgo, DateTimeUnit.DAY)
                val kind = when {
                    isMeterPlant && j % 3 == 1 -> "MoistureReading"
                    j % 9 == 0 -> "Fertilised"
                    j % 19 == 0 -> "Repotted"
                    j % 13 == 0 -> "Rotated"
                    j % 17 == 0 -> "LeavesCleaned"
                    isReservoir -> "ToppedUp"
                    else -> "Watered"
                }
                val moisture = if (kind == "MoistureReading") "${2 + ((pIndex + j) % 7)}" else "null"
                val feedJson = if (kind == "Fertilised") {
                    val fId = feedIds[pIndex % feedIds.size]
                    ""","feedId":"$fId","feedName":"Growth mix ${(pIndex % feedIds.size) + 1}""""
                } else ""
                val ts = stamp(logDay, hour = 8 + (j % 10))
                val emptied = if (kind == "Watered" && daysAgo > 1 && plantNum % 4 == 0) {
                    """"${stamp(logDay, hour = 19)}""""
                } else "null"
                val isDeleted = logSeq % 50 == 0
                val deleted = if (isDeleted) """"${stamp(TODAY.minus(3, DateTimeUnit.DAY))}"""" else "null"
                add(
                    RecordKinds.careLogs.name,
                    """{"id":"$logId","plantId":"$plantId","occurredOn":"$logDay","kind":"$kind","moisture":$moisture""" +
                        """$feedJson,"products":[],"outerPotEmptiedAt":$emptied,"notes":null,""" +
                        """"createdAt":"$ts","updatedAt":"$ts","deletedAt":$deleted}""",
                )
            }
        }

        // 7. Timeline entries over 5 years
        val events = listOf("LookedOver", "NewLeaf", "Measured", "Flowering", "MovedFromTo")
        for (i in 1..spec.timelineEntries) {
            val entryId = id(30, i)
            val isPlant = i % 7 != 0
            val subjectType = if (isPlant) "Plant" else "Propagation"
            val subjectId = if (isPlant) plantIds[(i - 1) % spec.plants] else propIds[(i - 1) % spec.propagations]
            val daysAgo = (i * 23) % FIVE_YEARS_DAYS
            val entryDay = TODAY.minus(daysAgo, DateTimeUnit.DAY)
            val occurred = stamp(entryDay, hour = 9 + (i % 10))
            val isDeleted = i % 50 == 0
            val deleted = if (isDeleted) """"${stamp(TODAY.minus(4, DateTimeUnit.DAY))}"""" else "null"
            val json = when {
                i <= spec.plants -> {
                    val pId = plantIds[i - 1]
                    """{"id":"$entryId","subjectType":"Plant","subjectId":"$pId","kind":"Created","text":"Added to collection","occurredAt":"$occurred","createdAt":"$occurred","updatedAt":"$occurred","deletedAt":null}"""
                }
                i % 5 == 0 -> {
                    val comesBack = if (i % 250 == 0) """"${TODAY.minus(2, DateTimeUnit.DAY)}"""" else "null"
                    """{"id":"$entryId","subjectType":"$subjectType","subjectId":"$subjectId","kind":"Note","text":"Looking healthy with steady new growth #$i.","comesBackOn":$comesBack,"cameBackDoneOn":null,"occurredAt":"$occurred","createdAt":"$occurred","updatedAt":"$occurred","deletedAt":$deleted}"""
                }
                i % 5 == 1 -> {
                    val pId = photoIds[(i - 1) % spec.photos]
                    """{"id":"$entryId","subjectType":"$subjectType","subjectId":"$subjectId","kind":"Photo","text":null,"photoIds":["$pId"],"occurredAt":"$occurred","createdAt":"$occurred","updatedAt":"$occurred","deletedAt":$deleted}"""
                }
                i % 5 == 2 -> {
                    """{"id":"$entryId","subjectType":"$subjectType","subjectId":"$subjectId","kind":"Change","event":"LookedOver","text":"Looked over","occurredAt":"$occurred","createdAt":"$occurred","updatedAt":"$occurred","deletedAt":$deleted}"""
                }
                i % 5 == 3 -> {
                    val text = if (i % 30 == 3) "Went dormant" else if (i % 30 == 18) "Woke up from dormancy" else "Moved to ${roomNames[i % roomNames.size]}"
                    """{"id":"$entryId","subjectType":"$subjectType","subjectId":"$subjectId","kind":"Change","event":"${events[i % events.size]}","text":"$text","occurredAt":"$occurred","createdAt":"$occurred","updatedAt":"$occurred","deletedAt":$deleted}"""
                }
                else -> {
                    """{"id":"$entryId","subjectType":"$subjectType","subjectId":"$subjectId","kind":"Change","event":"NewLeaf","text":"New leaf unfurling","occurredAt":"$occurred","createdAt":"$occurred","updatedAt":"$occurred","deletedAt":$deleted}"""
                }
            }
            add(RecordKinds.timeline.name, json)
        }

        // 8. Supporting records exercised by Today and Round
        val propCareCount = spec.propagations * 2
        for (i in 1..propCareCount) {
            val prId = propIds[(i - 1) % spec.propagations]
            val logDay = TODAY.minus((i * 5) % 90, DateTimeUnit.DAY)
            val kind = if (i % 2 == 0) "ChangedWater" else "Watered"
            val ts = stamp(logDay)
            add(
                RecordKinds.propagationCareLogs.name,
                """{"id":"${id(50, i)}","propagationId":"$prId","occurredOn":"$logDay","kind":"$kind","createdAt":"$ts","updatedAt":"$ts","deletedAt":null}""",
            )
        }

        val intervalTs = stamp(TODAY.minus(365, DateTimeUnit.DAY))
        add(
            RecordKinds.careIntervals.name,
            """{"id":"${id(51, 1)}","kind":"Fertilised","feedId":"${feedIds[0]}","every":3,"unit":"Weeks","scope":"Everywhere","startsOn":"${TODAY.minus(300, DateTimeUnit.DAY)}","createdAt":"$intervalTs","updatedAt":"$intervalTs","deletedAt":null}""",
        )
        add(
            RecordKinds.careIntervals.name,
            """{"id":"${id(51, 2)}","kind":"Flushed","every":1,"unit":"Months","scope":"Everywhere","onlySemiHydro":true,"startsOn":"${TODAY.minus(300, DateTimeUnit.DAY)}","createdAt":"$intervalTs","updatedAt":"$intervalTs","deletedAt":null}""",
        )
        add(
            RecordKinds.careIntervals.name,
            """{"id":"${id(51, 3)}","kind":"Rotated","ownKindId":"$ownCareKindId","every":2,"unit":"Weeks","scope":"Room","placeId":"${roomIds[0]}","startsOn":"${TODAY.minus(200, DateTimeUnit.DAY)}","createdAt":"$intervalTs","updatedAt":"$intervalTs","deletedAt":null}""",
        )
        add(
            RecordKinds.careIntervals.name,
            """{"id":"${id(51, 4)}","kind":"LeavesCleaned","every":6,"unit":"Weeks","scope":"Tag","tag":"big","startsOn":"${TODAY.minus(200, DateTimeUnit.DAY)}","createdAt":"$intervalTs","updatedAt":"$intervalTs","deletedAt":null}""",
        )

        val problemCount = maxOf(2, spec.plants / 30)
        for (i in 1..problemCount) {
            val probId = id(52, i)
            val pId = plantIds[(i * 7) % spec.plants]
            val start = TODAY.minus(30 + i, DateTimeUnit.DAY)
            val closed = if (i % 2 == 0) """"${TODAY.minus(5, DateTimeUnit.DAY)}"""" else "null"
            val lookAgain = if (i % 2 == 1) """"${TODAY.minus(1, DateTimeUnit.DAY)}"""" else "null"
            val ts = stamp(start)
            add(
                RecordKinds.problems.name,
                """{"id":"$probId","subjectId":"$pId","startedOn":"$start","lookAgainOn":$lookAgain,"closedOn":$closed,"signs":["YellowLeaves","BrownTips"],"createdAt":"$ts","updatedAt":"$ts","deletedAt":null}""",
            )
            val updDay = TODAY.minus(10, DateTimeUnit.DAY)
            val updTs = stamp(updDay)
            add(
                RecordKinds.problemUpdates.name,
                """{"id":"${id(53, i)}","problemId":"$probId","occurredOn":"$updDay","lookAgainOn":$lookAgain,"createdAt":"$updTs","updatedAt":"$updTs","deletedAt":null}""",
            )
        }

        // Pest cases + treatments
        for (i in 1..4) {
            val caseId = id(54, i)
            val status = when (i) {
                1 -> "Active"
                2 -> "Monitoring"
                else -> "Resolved"
            }
            val start = TODAY.minus(40 + i * 10, DateTimeUnit.DAY)
            val ts = stamp(start)
            val roomId = roomIds[(i - 1) % roomIds.size]
            add(
                RecordKinds.pestCases.name,
                """{"id":"$caseId","pest":"Thrips","startedOn":"$start","status":"$status","scope":"Room","placeId":"$roomId","intervalDays":4,"createdAt":"$ts","updatedAt":"$ts","deletedAt":null}""",
            )
            for (t in 1..5) {
                val tDay = TODAY.minus(35 - t * 6, DateTimeUnit.DAY)
                val tTs = stamp(tDay)
                val tKind = if (status == "Monitoring" && t == 5) "Checked" else "Treated"
                add(
                    RecordKinds.pestTreatments.name,
                    """{"id":"${id(55, (i - 1) * 5 + t)}","caseId":"$caseId","kind":"$tKind","occurredOn":"$tDay","createdAt":"$tTs","updatedAt":"$tTs","deletedAt":null}""",
                )
            }
        }

        // Past away stretches (not active on TODAY so Today shows normal full sections)
        for (i in 1..6) {
            val from = TODAY.minus(60 + i * 240, DateTimeUnit.DAY)
            val until = from.plus(10, DateTimeUnit.DAY)
            val ts = stamp(from)
            add(
                RecordKinds.awayStretches.name,
                """{"id":"${id(56, i)}","from":"$from","until":"$until","kind":"Away","createdAt":"$ts","updatedAt":"$ts","deletedAt":null}""",
            )
        }

        // Put-offs
        val putOffCount = maxOf(2, spec.plants / 30)
        for (i in 1..putOffCount) {
            val ts = stamp(TODAY.minus(2, DateTimeUnit.DAY))
            add(
                RecordKinds.putOffs.name,
                """{"id":"${id(57, i)}","key":"water:${plantIds[i % spec.plants]}:${TODAY.minus(12, DateTimeUnit.DAY)}","until":"${TODAY.plus(2, DateTimeUnit.DAY)}","createdAt":"$ts","updatedAt":"$ts","deletedAt":null}""",
            )
        }

        // Orders, orderItems, sellers
        val sellerIds = (1..4).map { id(58, it) }
        for (i in 1..4) {
            val ts = stamp(TODAY.minus(300, DateTimeUnit.DAY))
            add(
                RecordKinds.sellers.name,
                """{"id":"${sellerIds[i - 1]}","name":"Nursery $i","createdAt":"$ts","updatedAt":"$ts","deletedAt":null}""",
            )
        }
        for (i in 1..10) {
            val orderId = id(59, i)
            val ordered = TODAY.minus(i * 15, DateTimeUnit.DAY)
            val expected = if (i == 1) """"$TODAY"""" else """"${ordered.plus(7, DateTimeUnit.DAY)}""""
            val ts = stamp(ordered)
            add(
                RecordKinds.orders.name,
                """{"id":"$orderId","sellerId":"${sellerIds[i % sellerIds.size]}","orderedOn":"$ordered","expectedOn":$expected,"createdAt":"$ts","updatedAt":"$ts","deletedAt":null}""",
            )
            add(
                RecordKinds.orderItems.name,
                """{"id":"${id(60, i)}","orderId":"$orderId","plantId":${if (i == 1) "null" else """"${plantIds[i % spec.plants]}""""},"didNotCome":false,"createdAt":"$ts","updatedAt":"$ts","deletedAt":null}""",
            )
        }

        // Stocktake entries
        val stocktakeCount = maxOf(2, spec.plants / 6)
        for (i in 1..stocktakeCount) {
            val day = TODAY.minus(i % 25, DateTimeUnit.DAY)
            val ts = stamp(day)
            add(
                RecordKinds.stocktakeEntries.name,
                """{"id":"${id(61, i)}","plantId":"${plantIds[i % spec.plants]}","on":"$day","answer":"Here","createdAt":"$ts","updatedAt":"$ts","deletedAt":null}""",
            )
        }

        // Pollen, floweringMarks, crosses
        for (i in 1..4) {
            val day = TODAY.minus(40 + i * 10, DateTimeUnit.DAY)
            val ts = stamp(day)
            add(
                RecordKinds.pollen.name,
                """{"id":"${id(62, i)}","fromPlantId":"${plantIds[i % spec.plants]}","genus":"${genera[i % genera.size]}","collectedOn":"$day","keptIn":"Freezer","createdAt":"$ts","updatedAt":"$ts","deletedAt":null}""",
            )
        }
        val flowerCount = maxOf(4, spec.plants / 10)
        for (i in 1..flowerCount) {
            val day = TODAY.minus(i % 30, DateTimeUnit.DAY)
            val ts = stamp(day)
            add(
                RecordKinds.floweringMarks.name,
                """{"id":"${id(63, i)}","plantId":"${plantIds[(i * 5) % spec.plants]}","stage":"InFlower","on":"$day","createdAt":"$ts","updatedAt":"$ts","deletedAt":null}""",
            )
        }
        for (i in 1..3) {
            val day = TODAY.minus(15 + i * 5, DateTimeUnit.DAY)
            val ts = stamp(day)
            add(
                RecordKinds.crosses.name,
                """{"id":"${id(64, i)}","podParentPlantId":"${plantIds[i % spec.plants]}","pollinatedOn":"$day","createdAt":"$ts","updatedAt":"$ts","deletedAt":null}""",
            )
        }

        // Promises & SitterSheet
        val promiseCount = maxOf(2, spec.propagations / 15)
        for (i in 1..promiseCount) {
            val day = TODAY.minus(10 + i, DateTimeUnit.DAY)
            val ts = stamp(day)
            add(
                RecordKinds.promises.name,
                """{"id":"${id(65, i)}","of":"Propagation","subjectId":"${propIds[(i * 3) % spec.propagations]}","to":"Friend $i","state":"Reserved","madeOn":"$day","createdAt":"$ts","updatedAt":"$ts","deletedAt":null}""",
            )
        }
        run {
            val ts = stamp(TODAY.minus(100, DateTimeUnit.DAY))
            add(
                RecordKinds.sitterSheets.name,
                """{"id":"$SITTER_SHEET_ID","visits":"TwiceAWeek","createdAt":"$ts","updatedAt":"$ts","deletedAt":null}""",
            )
        }

        // 9. Settings in person space
        val settingsTs = stamp(TODAY.minus(10, DateTimeUnit.DAY))
        val settingsRecord = RawRecord.read(
            personSpace,
            RecordKinds.settings.name,
            """{"id":"$SETTINGS_ID","wateringReminder":true,"dailyRound":true,"roundDays":["Wednesday","Sunday"],""" +
                """"photoReminder":true,"stocktakeReminder":true,"goodMonthsLine":true,"latitude":55.6761,""" +
                """"emptyOuterPotMinutes":60,"promisesOnToday":true,"notifyAt":"08:00:00","notifyOn":"EveryDay",""" +
                """"createdAt":"$settingsTs","updatedAt":"$settingsTs","deletedAt":null}""",
        )

        return GeneratedCollection(
            collectionSpace = collectionSpace,
            personSpace = personSpace,
            today = TODAY,
            now = NOW,
            plantIds = plantIds,
            propagationIds = propIds,
            roomIds = roomIds,
            photoIds = photoIds,
            collectionRecords = records,
            personRecords = listOf(settingsRecord),
        )
    }

    private fun id(bucket: Int, seq: Int): String =
        "${bucket.toString().padStart(8, '0')}-0000-4000-8000-${seq.toString().padStart(12, '0')}"

    private fun stamp(day: LocalDate, hour: Int = 9): String =
        "${day}T${hour.toString().padStart(2, '0')}:00:00.0000000+00:00"
}
