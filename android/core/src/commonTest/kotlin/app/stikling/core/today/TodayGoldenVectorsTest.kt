package app.stikling.core.today

import app.stikling.core.respelledRows
import app.stikling.core.care.TimelineActivity
import app.stikling.core.goldenVectors
import app.stikling.core.model.Plant
import app.stikling.core.model.PromiseOf
import app.stikling.core.storage.*
import app.stikling.core.sync.CollectionDirectory
import app.stikling.core.sync.SyncState
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.*
import kotlin.test.*
import kotlin.time.Duration.Companion.days
import kotlin.time.Instant

internal class TodayStore(private val collection: JsonObject) : RecordStore {
    override suspend fun <T> withPullLock(block: suspend () -> T): T = block()

    val space = RecordSpace(RecordOwner.Collection, "collection")
    val person = RecordSpace(RecordOwner.Person, "person")
    val reads = mutableSetOf<String>()

    override suspend fun list(space: RecordSpace, kind: String): List<RawRecord> {
        assertTrue(reads.add(kind), "Read $kind twice")
        assertEquals(if (kind == "settings") person else this.space, space)
        val rows = collection[kind] ?: return emptyList()
        return (if (kind == "settings") listOf(rows) else rows.jsonArray)
            .map { RawRecord.read(space, kind, it.toString()) }.sortedBy { it.key.id }
    }

    // Looking one record up is not a read of its whole kind, so it isn't counted
    override suspend fun find(key: RecordKey): RawRecord? =
        (if (key.kind == "settings") null else collection[key.kind])?.jsonArray
            ?.map { RawRecord.read(key.space, key.kind, it.toString()) }?.firstOrNull { it.key == key }
    override suspend fun edit(key: RecordKey, edits: List<JsonEdit>): Nothing = error("Unexpected edit")
    override suspend fun saveLocal(records: List<RawRecord>): Nothing = error("Unexpected save")
    override suspend fun saveFromServer(copies: List<ServerCopy>): Nothing = error("Unexpected save")
    override suspend fun pending(space: RecordSpace, kinds: Set<String>, max: Int, after: RecordKey?): Nothing =
        error("Unexpected pending")
    override suspend fun isPending(key: RecordKey): Nothing = error("Unexpected isPending")
    override suspend fun markSent(sent: List<PendingChange>): Nothing = error("Unexpected markSent")
    override suspend fun findMany(space: RecordSpace, kind: String, ids: Collection<String>): Nothing =
        error("Unexpected findMany")
    override suspend fun queueAll(space: RecordSpace): Nothing = error("Unexpected queueAll")
    override suspend fun syncState(space: RecordSpace): Nothing = error("Unexpected syncState")
    override suspend fun saveSyncState(space: RecordSpace, state: SyncState): Nothing = error("Unexpected saveSyncState")
    override suspend fun directory(personId: String): Nothing = error("Unexpected directory")
    override suspend fun saveDirectory(directory: CollectionDirectory): Nothing = error("Unexpected saveDirectory")
}

open class TodayGoldenVectorsTest {
    protected open fun spell(rows: JsonObject) = rows

    private val zone = TimeZone.UTC

    private suspend fun cases(file: String, result: (TodayData, Instant, Int, JsonObject) -> JsonObject) {
        val cases = Json.parseToJsonElement(goldenVectors(file)).jsonObject.getValue("cases").jsonArray
        assertTrue(cases.isNotEmpty())
        for (case in cases.map { it.jsonObject }) {
            val input = case.getValue("input").jsonObject
            val now = Instant.parse(input.getValue("now").jsonPrimitive.content)
            val days = input["days"]?.jsonPrimitive?.int ?: 1
            val store = TodayStore(spell(input.getValue("collection").jsonObject))
            val data = TodayLoader(store, store.person).load(store.space, now.day(zone), zone, days)
            assertEquals(case.getValue("expected"), result(data, now, days, input), case.getValue("name").toString())
        }
    }

    @Test
    fun welcomeBackRound() = runTest {
        cases("round-cards") { data, now, _, _ ->
            val day = now.day(zone)
            val sections = TodaySections.forDay(data, day, zone, now)
            val cards = GoingRound.forBack(sections.backRows, data, day, zone)
            buildJsonObject {
                put("holding", sections.holding)
                putJsonArray("cards") {
                    for (card in cards) addJsonObject {
                        put("id", card.subject.id)
                        put("name", card.name)
                        put("form", card.form?.name)
                        put("dueNow", card.dueNow)
                        put("dormant", card.dormant)
                        put("hand", (card.subject as? Plant)?.let { NeedsAHand.line(it, "en") })
                    }
                }
                putJsonArray("queue") { GoingRound.queue(cards, leaveOutHand = false).forEach { add(it) } }
                putJsonArray("queueWithoutHelp") { GoingRound.queue(cards, leaveOutHand = true).forEach { add(it) } }
                putJsonArray("startsInQueueWithoutHelp") {
                    val queue = GoingRound.queue(cards, leaveOutHand = true)
                    for (startAt in 0..cards.size) add(GoingRound.positionIn(queue, startAt))
                }
            }
        }
    }

    @Test
    fun justOnePlant() = runTest {
        val cases = Json.parseToJsonElement(goldenVectors("one-plant")).jsonObject.getValue("cases").jsonArray
        assertTrue(cases.isNotEmpty())
        for (case in cases.map { it.jsonObject }) {
            val input = case.getValue("input").jsonObject
            val now = Instant.parse(input.getValue("now").jsonPrimitive.content)
            val collection = input.getValue("collection").jsonObject
            val day = now.day(zone)
            // One store for each read of the history, as the store counts the reads
            val data = TodayStore(spell(collection)).let { TodayLoader(it, it.person).load(it.space, day, zone) }
            val entries = TodayStore(spell(collection)).let { TodayLoader(it, it.person).timeline(it.space, zone) }
            val lastLooked = TimelineActivity.lastBefore(entries, now + 1.days)
            val seen = mutableSetOf<String>()
            val sequence = buildJsonArray {
                while (true) {
                    val plant = OnePlant.pick(data.plants, lastLooked, data.stretches, day, zone, "en", seen) ?: break
                    seen += plant.id
                    add(plant.id)
                }
            }
            assertEquals(
                case.getValue("expected").jsonObject.getValue("sequence"), sequence, case.getValue("name").toString(),
            )
        }
    }

    @Test
    fun sections() = runTest {
        cases("today") { data, now, _, _ ->
            val s = TodaySections.forDay(data, now.day(zone), zone, now)
            buildJsonObject {
                put("day", s.day.toString())
                put("away", s.away)
                put("holding", s.holding)
                put("dueCount", s.dueCount)
                putJsonArray("flagged") { s.flaggedNow.forEach { add(it.subject.id) } }
                putJsonArray("quarantine") { s.quarantineNow.forEach { add(it.id) } }
                putJsonArray("transition") { s.transitionNow.forEach { add(it.id) } }
                putJsonArray("rest") { s.restNow.forEach { add(it.plant.id) } }
                putJsonArray("waterNow") { s.waterNow.forEach { add(it.plant.id) } }
                putJsonArray("waterComing") { s.waterComing.forEach { add(it.plant.id) } }
                putJsonArray("photos") { s.photosDue.forEach { add(it.subject.id) } }
            }
        }
    }

    @Test
    fun notices() = runTest {
        cases("today-notice") { data, now, days, _ ->
            buildJsonObject {
                for (language in listOf("en", "da")) putJsonArray(language) {
                    TodayNotice.days(data, now, zone, days, language).forEach {
                        addJsonObject {
                            put("day", it.day.toString())
                            put("text", it.text)
                        }
                    }
                }
            }
        }
    }

    @Test
    fun extras() = runTest {
        cases("today-extras") { data, now, _, input ->
            val day = now.day(zone)
            buildJsonObject {
                putJsonArray("problems") {
                    data.problems.forEach { problem ->
                        addJsonObject {
                            put("id", problem.id)
                            putJsonObject("signs") {
                                for (language in listOf("en", "da"))
                                    put(language, ProblemText.signs(problem.knownSigns, language))
                            }
                            put("daysLasted", ProblemText.daysLasted(problem, day))
                        }
                    }
                }
                putJsonArray("flowerMatches") {
                    val danish = PollenMatches.forDay(data, day, "da").associateBy { it.plant.id }
                    PollenMatches.forDay(data, day, "en").forEach { match ->
                        val da = danish.getValue(match.plant.id)
                        addJsonObject {
                            put("plant", match.plant.id)
                            put("stage", match.stage.name)
                            put("since", match.since.toString())
                            putJsonArray("pollen") { match.pollen.forEach { add(it.pollen.id) } }
                            putJsonObject("titles") {
                                putJsonArray("en") { match.pollen.forEach { add(it.title) } }
                                putJsonArray("da") { da.pollen.forEach { add(it.title) } }
                            }
                            putJsonObject("lines") {
                                putJsonArray("en") { match.pollen.forEach { add(PollenText.line(it.pollen, day, "en")) } }
                                putJsonArray("da") { da.pollen.forEach { add(PollenText.line(it.pollen, day, "da")) } }
                            }
                        }
                    }
                }
                put("upcoming", TodayReminders.upcomingAway(data, day)?.let {
                    buildJsonObject {
                        put("from", it.from.toString())
                        put("until", it.until.toString())
                    }
                } ?: JsonNull)
                input["backupInputs"]?.let { inputs ->
                    putJsonArray("backup") {
                        inputs.jsonArray.forEach {
                            val last = it.jsonObject["lastBackup"]?.jsonPrimitive?.contentOrNull?.let(LocalDate::parse)
                            when (val due = TodayReminders.backup(data, last, it.jsonObject.getValue("signedIn").jsonPrimitive.boolean, day)) {
                                null -> add(JsonNull)
                                BackupDue.Never -> add("never")
                                is BackupDue.DaysAgo -> add(due.days)
                            }
                        }
                    }
                }
                putJsonArray("visits") { SitterVisits.forDay(data, day).forEach { add(it.toString()) } }
                putJsonArray("pestCases") {
                    data.pestCases.forEach {
                        addJsonObject {
                            put("id", it.id)
                            put("planName", it.planName)
                        }
                    }
                }
                putJsonArray("propagations") {
                    data.propagations.forEach {
                        addJsonObject {
                            put("id", it.id)
                            put("startedCount", it.startedCount)
                            put("remainingCount", it.remainingCount)
                        }
                    }
                }
                putJsonArray("promised") {
                    PromiseRules.rootedReservations(data, "en").forEach { item ->
                        addJsonObject {
                            put("propagation", item.propagation.id)
                            putJsonArray("promises") { item.promises.forEach { add(it.id) } }
                            putJsonArray("names") {
                                PromiseRules.reservedNames(item.promises, PromiseOf.Propagation, item.propagation.id).forEach { add(it) }
                            }
                        }
                    }
                }
                putJsonArray("hands") {
                    data.plants.forEach { plant ->
                        addJsonObject {
                            put("id", plant.id)
                            put("en", NeedsAHand.line(plant, "en"))
                            put("da", NeedsAHand.line(plant, "da"))
                        }
                    }
                }
            }
        }
    }
}

/** The same vectors with every field name spelled another way, so a read by an exact name shows. */
class RespelledTodayGoldenVectorsTest : TodayGoldenVectorsTest() {
    override fun spell(rows: JsonObject) = rows.respelledRows()
}
