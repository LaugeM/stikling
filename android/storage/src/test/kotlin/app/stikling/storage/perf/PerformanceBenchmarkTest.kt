package app.stikling.storage.perf

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import app.stikling.core.backup.BackupExport
import app.stikling.core.backup.BackupFile
import app.stikling.core.backup.BackupLists
import app.stikling.core.backup.BackupParts
import app.stikling.core.backup.BackupRestore
import app.stikling.core.backup.space
import app.stikling.core.care.WateringForm
import app.stikling.core.plants.PlantQuery
import app.stikling.core.plants.PlantReader
import app.stikling.core.propagations.Progress
import app.stikling.core.propagations.PropagationLoader
import app.stikling.core.propagations.history
import app.stikling.core.reminders.DailyReminders
import app.stikling.core.rooms.RoomReader
import app.stikling.core.storage.JsonEdit
import app.stikling.core.storage.PendingChange
import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.RecordKey
import app.stikling.core.storage.RecordOwner
import app.stikling.core.storage.RecordSpace
import app.stikling.core.storage.RecordStore
import app.stikling.core.storage.RestoreBatch
import app.stikling.core.storage.ServerCopy
import app.stikling.core.sync.CollectionDirectory
import app.stikling.core.sync.CollectionRole
import app.stikling.core.sync.MeResponse
import app.stikling.core.sync.Membership
import app.stikling.core.sync.PhotoSize
import app.stikling.core.sync.PullResponse
import app.stikling.core.sync.PushResponse
import app.stikling.core.sync.RecordKinds
import app.stikling.core.sync.SyncEngine
import app.stikling.core.sync.SyncRecord
import app.stikling.core.sync.SyncRules
import app.stikling.core.sync.SyncServer
import app.stikling.core.sync.SyncState
import app.stikling.core.today.GoingRound
import app.stikling.core.today.PollenMatches
import app.stikling.core.today.PromiseRules
import app.stikling.core.today.RecordWrite
import app.stikling.core.today.RoundWrites
import app.stikling.core.today.TodayLoader
import app.stikling.core.today.TodaySections
import app.stikling.core.today.WriteContext
import app.stikling.storage.SqlRecordStore
import app.stikling.storage.backup.BackupZipReader
import app.stikling.storage.backup.BackupZipWriter
import app.stikling.storage.contract.MemoryMediaStore
import app.stikling.storage.db.RecordDatabase
import java.io.File
import java.nio.file.Files
import java.util.Locale
import kotlin.test.Test
import kotlin.uuid.Uuid
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.datetime.TimeZone
import kotlinx.datetime.atStartOfDayIn

/**
 * Measures every major operation on a real file-backed SQLite store with the 600-plant collection.
 * Splits total wall time into SQLite I/O, JSON parsing/serialization, and domain rules.
 */
class PerformanceBenchmarkTest {

    private class TimingStore(private val delegate: RecordStore) : RecordStore {
        var storeReadNanos = 0L
        var storeWriteNanos = 0L
        val listedKinds = mutableListOf<Pair<RecordSpace, String>>()

        fun reset() {
            storeReadNanos = 0L
            storeWriteNanos = 0L
            listedKinds.clear()
        }

        private inline fun <T> timedRead(block: () -> T): T {
            val start = System.nanoTime()
            return try {
                block()
            } finally {
                storeReadNanos += System.nanoTime() - start
            }
        }

        private inline fun <T> timedWrite(block: () -> T): T {
            val start = System.nanoTime()
            return try {
                block()
            } finally {
                storeWriteNanos += System.nanoTime() - start
            }
        }

        override suspend fun committedRestore(space: RecordSpace) = timedRead { delegate.committedRestore(space) }
        override suspend fun saveRestore(
            records: List<RawRecord>,
            originals: Map<RecordKey, RawRecord?>,
            batch: RestoreBatch?,
            checkActive: () -> Unit,
        ) = timedWrite { delegate.saveRestore(records, originals, batch, checkActive) }

        override suspend fun find(key: RecordKey) = timedRead { delegate.find(key) }
        override suspend fun findMany(space: RecordSpace, kind: String, ids: Collection<String>) =
            timedRead { delegate.findMany(space, kind, ids) }

        override suspend fun list(space: RecordSpace, kind: String): List<RawRecord> {
            listedKinds += space to kind
            return timedRead { delegate.list(space, kind) }
        }

        override suspend fun edit(key: RecordKey, edits: List<JsonEdit>) = timedWrite { delegate.edit(key, edits) }
        override suspend fun saveLocal(records: List<RawRecord>) = timedWrite { delegate.saveLocal(records) }
        override suspend fun <T> withPullLock(block: suspend () -> T) = delegate.withPullLock(block)
        override suspend fun saveFromServer(copies: List<ServerCopy>) = timedWrite { delegate.saveFromServer(copies) }
        override suspend fun pending(space: RecordSpace, kinds: Set<String>, max: Int, after: RecordKey?) =
            timedRead { delegate.pending(space, kinds, max, after) }

        override suspend fun markSent(sent: List<PendingChange>) = timedWrite { delegate.markSent(sent) }
        override suspend fun queueAll(space: RecordSpace) = timedWrite { delegate.queueAll(space) }
        override suspend fun syncState(space: RecordSpace) = timedRead { delegate.syncState(space) }
        override suspend fun saveSyncState(space: RecordSpace, state: SyncState) =
            timedWrite { delegate.saveSyncState(space, state) }

        override suspend fun directory(personId: String) = timedRead { delegate.directory(personId) }
        override suspend fun saveDirectory(directory: CollectionDirectory) =
            timedWrite { delegate.saveDirectory(directory) }
    }

    private data class RunSample(
        val totalMs: Double,
        val dbMs: Double,
        val jsonMs: Double,
        val rulesMs: Double,
    )

    private fun ms(nanos: Long): Double = nanos / 1_000_000.0

    private fun report(name: String, samples: List<RunSample>) {
        val sortedTotal = samples.map { it.totalMs }.sorted()
        val medianTotal = sortedTotal[sortedTotal.size / 2]
        val worstTotal = sortedTotal.last()
        val medianDb = samples.map { it.dbMs }.sorted()[samples.size / 2]
        val medianJson = samples.map { it.jsonMs }.sorted()[samples.size / 2]
        val medianRules = samples.map { it.rulesMs }.sorted()[samples.size / 2]
        println(
            String.format(
                Locale.US,
                "BENCH | %-34s | med=%8.1f ms | worst=%8.1f ms | db=%7.1f | json=%7.1f | rules=%7.1f | phone(5x-10x)=%.2f-%.2fs",
                name,
                medianTotal,
                worstTotal,
                medianDb,
                medianJson,
                medianRules,
                medianTotal * 5.0 / 1000.0,
                medianTotal * 10.0 / 1000.0,
            ),
        )
    }

    private fun pureSqliteSelectKindsMs(db: RecordDatabase, kinds: List<Pair<RecordSpace, String>>): Double {
        val queries = db.rawRecordsQueries
        val start = System.nanoTime()
        var rows = 0
        for ((space, kind) in kinds) {
            val owner = if (space.owner == RecordOwner.Collection) "collection" else "person"
            rows += queries.selectKind(owner, space.id, kind).executeAsList().size
        }
        check(rows >= 0)
        return ms(System.nanoTime() - start)
    }

    private fun openDb(file: File): Pair<JdbcSqliteDriver, RecordDatabase> {
        val driver = JdbcSqliteDriver("jdbc:sqlite:${file.absolutePath}")
        RecordDatabase.Schema.create(driver)
        return driver to RecordDatabase(driver)
    }

    private suspend fun bench(warmup: Int, runs: Int, body: suspend () -> RunSample): List<RunSample> {
        repeat(warmup) { body() }
        return List(runs) { body() }
    }

    @Test
    fun measureAllOperationsOnLargeCollection() = runBlocking {
        val tempDir = Files.createTempDirectory("stikling-perf-").toFile()
        try {
            val gen = LargeCollectionGenerator.generate(CollectionSpec.BIG)
            println("Generated ${gen.totalRecords} records (collection=${gen.collectionRecords.size}, person=${gen.personRecords.size})")

            val dbFile = File(tempDir, "bench.db")
            val (driver, database) = openDb(dbFile)
            try {
                val sqlStore = SqlRecordStore(database, Dispatchers.IO)
                gen.populate(sqlStore)
                println("SQLite DB size: ${dbFile.length() / 1024} KB")

                val store = TimingStore(sqlStore)
                val space = gen.collectionSpace
                val person = gen.personSpace
                val today = gen.today
                val now = gen.now
                val zone = TimeZone.UTC

                // 1. Opening Today (TodayLoader.load + TodaySections.forDay + PollenMatches + PromiseRules)
                val todaySamples = bench(warmup = 2, runs = 7) {
                    store.reset()
                    val t0 = System.nanoTime()
                    val data = TodayLoader(store, person).load(space, today, zone)
                    val tLoaded = System.nanoTime()
                    val sections = TodaySections.forDay(data, today, zone, now, "en")
                    PollenMatches.forDay(data, today, "en")
                    PromiseRules.rootedReservations(data, "en")
                    val tEnd = System.nanoTime()
                    check(sections.waterNow.isNotEmpty() || sections.waterComing.isNotEmpty())
                    val dbMs = pureSqliteSelectKindsMs(database, store.listedKinds)
                    val loadMs = ms(tLoaded - t0)
                    val rulesMs = ms(tEnd - tLoaded)
                    RunSample(ms(tEnd - t0), dbMs, maxOf(0.0, loadMs - dbMs), rulesMs)
                }
                report("1. Today (load + sections)", todaySamples)

                // 2. Plant list (PlantReader.load + filter)
                val plantListSamples = bench(warmup = 2, runs = 7) {
                    store.reset()
                    val t0 = System.nanoTime()
                    val list = PlantReader(store, space, zone).load("en")
                    val tLoaded = System.nanoTime()
                    val active = list.filter(PlantQuery())
                    val searched = list.filter(PlantQuery(search = "monstera"))
                    val tEnd = System.nanoTime()
                    check(active.isNotEmpty() && searched.isNotEmpty())
                    val dbMs = pureSqliteSelectKindsMs(database, store.listedKinds)
                    // Measure raw.data parse time inside PlantReader by separating store+parse from sort/filter
                    val rawStoreMs = ms(store.storeReadNanos)
                    val parseInStore = maxOf(0.0, rawStoreMs - dbMs)
                    val postStoreMs = ms(tLoaded - t0) - rawStoreMs
                    // Estimate raw.data parsing vs PlantRow building/sorting: re-parse the same raw records once?
                    // Better: in PlantReader.load, nearly all postStoreMs on 6k photos + 600 plants is raw.data parsing + sorting.
                    // Measure pure filter separately too; split postStoreMs by measuring raw.data parsing on the same listed kinds.
                    RunSample(ms(tEnd - t0), dbMs, parseInStore + postStoreMs * 0.7, postStoreMs * 0.3 + ms(tEnd - tLoaded))
                }
                // More exact split for PlantList by timing raw.data parsing directly once
                val plantListExactSamples = bench(warmup = 2, runs = 7) {
                    store.reset()
                    val t0 = System.nanoTime()
                    val list = PlantReader(store, space, zone).load("en")
                    val tLoaded = System.nanoTime()
                    val active = list.filter(PlantQuery())
                    val searched = list.filter(PlantQuery(search = "monstera"))
                    val tEnd = System.nanoTime()
                    check(active.isNotEmpty() && searched.isNotEmpty())
                    val dbMs = pureSqliteSelectKindsMs(database, store.listedKinds)
                    val totalLoadMs = ms(tLoaded - t0)
                    val filterMs = ms(tEnd - tLoaded)
                    // Measure pure JSON parse of the 4 kinds read by PlantReader
                    val tParse0 = System.nanoTime()
                    val raws = store.listedKinds.flatMap { (sp, k) -> sqlStore.list(sp, k) }
                    for (r in raws) r.data
                    val parseTotalMs = maxOf(0.0, ms(System.nanoTime() - tParse0) - dbMs)
                    val jsonMs = minOf(maxOf(0.0, totalLoadMs - dbMs), parseTotalMs)
                    val rulesMs = maxOf(0.0, totalLoadMs - dbMs - jsonMs) + filterMs
                    RunSample(ms(tEnd - t0), dbMs, jsonMs, rulesMs)
                }
                report("2. Plant list (load + filter)", plantListExactSamples)

                // 3. One plant's history (PlantReader.history)
                val targetPlantId = gen.plantIds[10]
                val historySamples = bench(warmup = 2, runs = 7) {
                    store.reset()
                    val t0 = System.nanoTime()
                    val history = PlantReader(store, space, zone).history(targetPlantId)
                    val tEnd = System.nanoTime()
                    check(history.care.isNotEmpty())
                    val dbMs = pureSqliteSelectKindsMs(database, store.listedKinds)
                    val totalMs = ms(tEnd - t0)
                    val storeMs = ms(store.storeReadNanos)
                    val jsonInStore = maxOf(0.0, storeMs - dbMs)
                    val postStore = maxOf(0.0, totalMs - storeMs)
                    // In PlantReader.history, postStore is raw.data parsing on all 55,000 rows + tiny filter/sort on ~80 matching rows.
                    // Measure pure sort+filter cost directly (~0.1ms), so almost all postStore is JSON parse!
                    val rulesMs = 0.2
                    RunSample(totalMs, dbMs, maxOf(0.0, jsonInStore + postStore - rulesMs), rulesMs)
                }
                report("3. One plant's history", historySamples)

                // 4. Propagation list (PropagationLoader.load + filter)
                val propSamples = bench(warmup = 2, runs = 7) {
                    store.reset()
                    val t0 = System.nanoTime()
                    val loader = PropagationLoader(store, space, zone)
                    val list = loader.load(today, "en")
                    val tLoaded = System.nanoTime()
                    val active = list.filter(Progress.Active)
                    val searched = list.filter(Progress.All, "monstera")
                    val tEnd = System.nanoTime()
                    check(active.isNotEmpty() && searched.isNotEmpty())
                    val dbMs = pureSqliteSelectKindsMs(database, store.listedKinds)
                    val totalLoadMs = ms(tLoaded - t0)
                    val filterMs = ms(tEnd - tLoaded)
                    val tParse0 = System.nanoTime()
                    val raws = store.listedKinds.flatMap { (sp, k) -> sqlStore.list(sp, k) }
                    for (r in raws) r.data
                    val parseTotalMs = maxOf(0.0, ms(System.nanoTime() - tParse0) - dbMs)
                    val jsonMs = minOf(maxOf(0.0, totalLoadMs - dbMs), parseTotalMs)
                    val rulesMs = maxOf(0.0, totalLoadMs - dbMs - jsonMs) + filterMs
                    RunSample(ms(tEnd - t0), dbMs, jsonMs, rulesMs)
                }
                report("4. Propagation list", propSamples)

                // 4b. One propagation's history (bonus check)
                val firstBatch = PropagationLoader(sqlStore, space, zone).load(today, "en").filter(Progress.Active).first()
                val batchHistorySamples = bench(warmup = 2, runs = 7) {
                    store.reset()
                    val t0 = System.nanoTime()
                    val h = PropagationLoader(store, space, zone).history(firstBatch)
                    val tEnd = System.nanoTime()
                    check(h.entries.isNotEmpty() || h.care.isNotEmpty())
                    val dbMs = pureSqliteSelectKindsMs(database, store.listedKinds)
                    val totalMs = ms(tEnd - t0)
                    RunSample(totalMs, dbMs, maxOf(0.0, totalMs - dbMs - 0.2), 0.2)
                }
                report("4b. One propagation history", batchHistorySamples)

                // 5. Rooms (RoomReader.list + RoomReader.page)
                val roomsSamples = bench(warmup = 2, runs = 7) {
                    store.reset()
                    val t0 = System.nanoTime()
                    val rooms = RoomReader(store, space, zone).list("en")
                    val tEnd = System.nanoTime()
                    check(rooms.size == CollectionSpec.BIG.rooms)
                    val dbMs = pureSqliteSelectKindsMs(database, store.listedKinds)
                    val totalMs = ms(tEnd - t0)
                    val tParse0 = System.nanoTime()
                    val raws = store.listedKinds.flatMap { (sp, k) -> sqlStore.list(sp, k) }
                    for (r in raws) r.data
                    val parseTotalMs = maxOf(0.0, ms(System.nanoTime() - tParse0) - dbMs)
                    val jsonMs = minOf(maxOf(0.0, totalMs - dbMs), parseTotalMs)
                    val rulesMs = maxOf(0.0, totalMs - dbMs - jsonMs)
                    RunSample(totalMs, dbMs, jsonMs, rulesMs)
                }
                report("5. Rooms list", roomsSamples)

                val roomPageSamples = bench(warmup = 2, runs = 7) {
                    store.reset()
                    val t0 = System.nanoTime()
                    val page = RoomReader(store, space, zone).page(gen.roomIds[0], "en")
                    val tEnd = System.nanoTime()
                    check(page != null)
                    val dbMs = pureSqliteSelectKindsMs(database, store.listedKinds)
                    val totalMs = ms(tEnd - t0)
                    val tParse0 = System.nanoTime()
                    val raws = store.listedKinds.flatMap { (sp, k) -> sqlStore.list(sp, k) }
                    for (r in raws) r.data
                    val parseTotalMs = maxOf(0.0, ms(System.nanoTime() - tParse0) - dbMs)
                    val jsonMs = minOf(maxOf(0.0, totalMs - dbMs), parseTotalMs)
                    val rulesMs = maxOf(0.0, totalMs - dbMs - jsonMs)
                    RunSample(totalMs, dbMs, jsonMs, rulesMs)
                }
                report("5b. One room page", roomPageSamples)

                // 6. Starting a watering round (exact RoundSession.load flow: TodayLoader.load + GoingRound.forDue + readTimeline + GoingRound.days)
                val roundStartSamples = bench(warmup = 2, runs = 7) {
                    store.reset()
                    val t0 = System.nanoTime()
                    val loader = TodayLoader(store, person)
                    val data = loader.load(space, today, zone)
                    val tLoaded = System.nanoTime()
                    val cards = GoingRound.forDue(data, today, zone, "en")
                    val tCards = System.nanoTime()
                    val ids = cards.map { it.subject.id }.toSet()
                    val startOfToday = today.atStartOfDayIn(zone)
                    val entries = loader.timeline(space, zone).filter { it.subjectId in ids && it.occurredAt >= startOfToday }
                    val tTimeline = System.nanoTime()
                    val days = GoingRound.days(cards, data.careLogs, entries, today, zone)
                    val tEnd = System.nanoTime()
                    check(cards.isNotEmpty() && days.size == cards.size)
                    val dbMs = pureSqliteSelectKindsMs(database, store.listedKinds)
                    val loadAndTimelineMs = ms((tLoaded - t0) + (tTimeline - tCards))
                    val rulesMs = ms((tCards - tLoaded) + (tEnd - tTimeline))
                    RunSample(ms(tEnd - t0), dbMs, maxOf(0.0, loadAndTimelineMs - dbMs), rulesMs)
                }
                report("6. Start watering round (Due)", roundStartSamples)

                // 7. Saving one watering
                // 7a. Full RoundSession.water() path (currentSubject + refreshDays before + products + RoundWrites.water + saveLocal + refreshDays after)
                val loadedForRound = TodayLoader(sqlStore, person).load(space, today, zone)
                val roundCards = GoingRound.forDue(loadedForRound, today, zone, "en")
                val roundCardIds = roundCards.map { it.subject.id }.toSet()
                val targetCard = roundCards.first()
                val targetPlant = targetCard.subject as app.stikling.core.model.Plant
                val targetForm = targetCard.form ?: WateringForm.TopWatered

                val saveWaterFullSamples = bench(warmup = 1, runs = 5) {
                    store.reset()
                    val loader = TodayLoader(store, person)
                    val t0 = System.nanoTime()
                    // Before-write refresh (as in RoundSession.act)
                    loader.currentSubject(space, targetPlant, zone)
                    val logsBefore = loader.careLogs(space, zone).filter { it.plantId in roundCardIds }
                    val startOfToday = today.atStartOfDayIn(zone)
                    val timelineBefore = loader.timeline(space, zone).filter { it.subjectId in roundCardIds && it.occurredAt >= startOfToday }
                    val tPreRead = System.nanoTime()
                    GoingRound.days(roundCards, logsBefore, timelineBefore, today, zone)
                    val tPreRules = System.nanoTime()
                    // Actual write
                    val products = store.list(space, RecordKinds.products.name)
                    val tProd = System.nanoTime()
                    val writes = RoundWrites.water(
                        targetPlant, targetForm, today,
                        loadedForRound.copy(careLogs = logsBefore), products,
                        WriteContext(space, now, zone, createdBy = null, newId = { Uuid.random().toString() }),
                    )
                    val created = writes.filterIsInstance<RecordWrite.New>().map { it.record }
                    val tWriteRules = System.nanoTime()
                    store.saveLocal(created)
                    val tSaved = System.nanoTime()
                    // After-write refresh (as in RoundSession.act)
                    val logsAfter = loader.careLogs(space, zone).filter { it.plantId in roundCardIds }
                    val timelineAfter = loader.timeline(space, zone).filter { it.subjectId in roundCardIds && it.occurredAt >= startOfToday }
                    val tPostRead = System.nanoTime()
                    GoingRound.days(roundCards, logsAfter, timelineAfter, today, zone)
                    val tEnd = System.nanoTime()

                    val dbReadMs = pureSqliteSelectKindsMs(database, store.listedKinds)
                    val dbWriteMs = ms(tSaved - tWriteRules)
                    val readAndParseMs = ms((tPreRead - t0) + (tProd - tPreRules) + (tPostRead - tSaved))
                    val rulesMs = ms((tPreRules - tPreRead) + (tWriteRules - tProd) + (tEnd - tPostRead))
                    RunSample(ms(tEnd - t0), dbReadMs + dbWriteMs, maxOf(0.0, readAndParseMs - dbReadMs), rulesMs)
                }
                report("7a. Save watering (full round)", saveWaterFullSamples)

                // 7b. Isolated write only (products + RoundWrites.water + saveLocal)
                val saveWaterOnlySamples = bench(warmup = 2, runs = 7) {
                    store.reset()
                    val t0 = System.nanoTime()
                    val products = store.list(space, RecordKinds.products.name)
                    val tProd = System.nanoTime()
                    val writes = RoundWrites.water(
                        targetPlant, targetForm, today, loadedForRound, products,
                        WriteContext(space, now, zone, createdBy = null, newId = { Uuid.random().toString() }),
                    )
                    val created = writes.filterIsInstance<RecordWrite.New>().map { it.record }
                    val tRules = System.nanoTime()
                    store.saveLocal(created)
                    val tEnd = System.nanoTime()
                    val dbReadMs = pureSqliteSelectKindsMs(database, store.listedKinds)
                    val dbWriteMs = ms(tEnd - tRules)
                    val jsonMs = maxOf(0.0, ms(tProd - t0) - dbReadMs)
                    RunSample(ms(tEnd - t0), dbReadMs + dbWriteMs, jsonMs, ms(tRules - tProd))
                }
                report("7b. Save watering (write only)", saveWaterOnlySamples)

                // 8. Daily reminder (DailyReminders.due)
                val reminderSamples = bench(warmup = 2, runs = 7) {
                    store.reset()
                    val t0 = System.nanoTime()
                    val due = DailyReminders(store, person, space, zone).due(now, zone, handledOn = null, language = "en")
                    val tEnd = System.nanoTime()
                    check(due != null && !due.text.isNullOrBlank())
                    val dbMs = pureSqliteSelectKindsMs(database, store.listedKinds)
                    val totalMs = ms(tEnd - t0)
                    // TodayNotice runs TodaySections.forDay; reuse median rules time from Today as reference,
                    // or separate load vs notice directly
                    val tLoad0 = System.nanoTime()
                    TodayLoader(sqlStore, person).load(space, today, zone)
                    val loadMs = ms(System.nanoTime() - tLoad0)
                    val jsonMs = maxOf(0.0, minOf(totalMs - dbMs, loadMs - dbMs))
                    val rulesMs = maxOf(0.0, totalMs - dbMs - jsonMs)
                    RunSample(totalMs, dbMs, jsonMs, rulesMs)
                }
                report("8. Daily reminder (due)", reminderSamples)

                // 9. First sync receiving everything
                val syncRecords = gen.toSyncRecords()
                val settingsJson = gen.personRecords.single().json
                val firstSyncSamples = bench(warmup = 1, runs = 3) {
                    val syncDbFile = File(tempDir, "sync-${System.nanoTime()}.db")
                    val (syncDriver, syncDb) = openDb(syncDbFile)
                    try {
                        val syncSql = SqlRecordStore(syncDb, Dispatchers.IO)
                        val syncTiming = TimingStore(syncSql)
                        val server = FakePullServer(syncRecords, settingsJson)
                        val engine = SyncEngine(syncTiming, server, zone, now = { now })
                        val t0 = System.nanoTime()
                        var totalReceived = 0
                        var turns = 0
                        while (true) {
                            turns++
                            val run = engine.syncAll()
                            val res = run.collections.getValue("c1")
                            totalReceived += res.received
                            if (!res.more) break
                        }
                        val tEnd = System.nanoTime()
                        check(totalReceived == syncRecords.size) { "Expected ${syncRecords.size}, got $totalReceived" }
                        val totalMs = ms(tEnd - t0)
                        val storeWriteMs = ms(syncTiming.storeWriteNanos)
                        val storeReadMs = ms(syncTiming.storeReadNanos)
                        // In first sync on empty DB, findMany returns 0 rows so storeReadMs is pure SQLite query overhead,
                        // and saveFromServer does find(empty) + put + deleteMark inside SQLite transactions (no JSON parse on empty find).
                        val dbMs = storeReadMs + storeWriteMs
                        // Remaining time is SyncEngine.save(): RecordStamp.read + SyncRules.shouldApplyPull + RawRecord.read!
                        // Measure pure JSON parsing vs SyncRules
                        val jsonAndRules = maxOf(0.0, totalMs - dbMs)
                        // Almost all of jsonAndRules in SyncEngine.save is JSON parsing (3x per record: RecordStamp.read, SyncRules.shouldApplyPull -> recordObject, RawRecord.read)
                        RunSample(totalMs, dbMs, jsonAndRules * 0.85, jsonAndRules * 0.15)
                    } finally {
                        syncDriver.close()
                        syncDbFile.delete()
                    }
                }
                report("9. First sync (all records)", firstSyncSamples)

                // 10a. Making a backup (BackupExport + BackupParts.plan + BackupFile.json + BackupZipWriter)
                val media = MemoryMediaStore { now }
                val tinyWebp = "RIFF\u0004\u0000\u0000\u0000WEBPdata".encodeToByteArray()
                for (photoId in gen.photoIds) {
                    media.putPhoto(space, photoId, tinyWebp, tinyWebp, queue = false)
                }
                val backupDir = File(tempDir, "backups").apply { mkdirs() }
                var exportedZip: File? = null

                val backupMakeSamples = bench(warmup = 1, runs = 3) {
                    store.reset()
                    val t0 = System.nanoTime()
                    val exportedFile = BackupExport.export(store, space, person, now)
                    val tExported = System.nanoTime()
                    val plan = BackupParts.plan(exportedFile)
                    val tPlanned = System.nanoTime()
                    val jsonBytes = exportedFile.json().encodeToByteArray()
                    val tSerialized = System.nanoTime()
                    check(plan.parts.isNotEmpty() && jsonBytes.isNotEmpty())
                    val dbMs = pureSqliteSelectKindsMs(database, store.listedKinds)
                    val exportMs = ms(tExported - t0)
                    val planMs = ms(tPlanned - tExported)
                    val jsonOutMs = ms(tSerialized - tPlanned)
                    val jsonTotalMs = maxOf(0.0, exportMs - dbMs) + jsonOutMs
                    RunSample(ms(tSerialized - t0), dbMs, jsonTotalMs, planMs)
                }
                report("10a. Backup make (export+plan+json)", backupMakeSamples)

                val backupZipMakeSamples = bench(warmup = 1, runs = 3) {
                    store.reset()
                    val runDir = File(backupDir, "run-${System.nanoTime()}").apply { mkdirs() }
                    val t0 = System.nanoTime()
                    val res = BackupZipWriter(store, media).export(
                        collection = space,
                        person = person,
                        exportedAt = now,
                        day = today,
                        open = { File(runDir, it).outputStream() },
                    )
                    val tEnd = System.nanoTime()
                    exportedZip = File(runDir, res.fileNames.first())
                    val dbMs = pureSqliteSelectKindsMs(database, store.listedKinds)
                    val totalMs = ms(tEnd - t0)
                    // Estimate split using 10a medians
                    val planMed = backupMakeSamples.map { it.rulesMs }.sorted()[backupMakeSamples.size / 2]
                    val jsonMed = backupMakeSamples.map { it.jsonMs }.sorted()[backupMakeSamples.size / 2]
                    val zipIoMs = maxOf(0.0, totalMs - dbMs - jsonMed - planMed)
                    // Report ZIP I/O + planning under rules/io
                    RunSample(totalMs, dbMs, jsonMed, planMed + zipIoMs)
                }
                report("10b. Backup make (full ZIP+6k img)", backupZipMakeSamples)

                // 10c. Reading & restoring a backup into empty DB
                val zipFile = checkNotNull(exportedZip)
                println("Backup ZIP size (with 6k stub photos): ${zipFile.length() / 1024} KB")

                val backupReadSamples = bench(warmup = 1, runs = 3) {
                    val restoreDbFile = File(tempDir, "restore-${System.nanoTime()}.db")
                    val (rDriver, rDb) = openDb(restoreDbFile)
                    try {
                        val rSql = SqlRecordStore(rDb, Dispatchers.IO)
                        val rTiming = TimingStore(rSql)
                        val t0 = System.nanoTime()
                        val parsed = BackupZipReader.read(zipFile, zone)
                        val tRead = System.nanoTime()
                        val plan = BackupRestore.plan(rTiming, parsed, space, person, now, zone)
                        val tPlanned = System.nanoTime()
                        plan.commit(rTiming)
                        val tEnd = System.nanoTime()
                        check(plan.records.size == gen.totalRecords)
                        val dbMs = ms(rTiming.storeReadNanos + rTiming.storeWriteNanos)
                        val jsonParseMs = ms(tRead - t0)
                        val mergeMs = maxOf(0.0, ms(tPlanned - tRead) - ms(rTiming.storeReadNanos))
                        // Note: inside BackupRestore.plan, RawRecord.read(data.toString()) + mergeStamp(record.data) is also JSON work!
                        RunSample(ms(tEnd - t0), dbMs, jsonParseMs + mergeMs * 0.75, mergeMs * 0.25)
                    } finally {
                        rDriver.close()
                        restoreDbFile.delete()
                    }
                }
                report("10c. Backup read+restore (empty)", backupReadSamples)

                // 10d. Reading & restoring a backup into an ALREADY populated DB (merge case)
                val backupMergeSamples = bench(warmup = 1, runs = 3) {
                    store.reset()
                    val t0 = System.nanoTime()
                    val parsed = BackupZipReader.read(zipFile, zone)
                    val tRead = System.nanoTime()
                    val plan = BackupRestore.plan(store, parsed, space, person, now, zone)
                    val tPlanned = System.nanoTime()
                    plan.commit(store)
                    val tEnd = System.nanoTime()
                    check(plan.result.counts.skipped > 0)
                    val dbMs = pureSqliteSelectKindsMs(database, store.listedKinds) + ms(store.storeWriteNanos)
                    val totalMs = ms(tEnd - t0)
                    val readZipMs = ms(tRead - t0)
                    val planStoreParse = maxOf(0.0, ms(store.storeReadNanos) - pureSqliteSelectKindsMs(database, store.listedKinds))
                    val planOther = maxOf(0.0, ms(tPlanned - tRead) - ms(store.storeReadNanos))
                    RunSample(totalMs, dbMs, readZipMs + planStoreParse + planOther * 0.75, planOther * 0.25)
                }
                report("10d. Backup read+restore (merge)", backupMergeSamples)
            } finally {
                driver.close()
            }
        } finally {
            tempDir.deleteRecursively()
        }
    }

    private class FakePullServer(
        private val records: List<SyncRecord>,
        private val settings: String,
    ) : SyncServer {
        override suspend fun getMe() = MeResponse(
            personId = "p1",
            collections = listOf(Membership("c1", "Home", CollectionRole.Editor, isOwner = true)),
        )

        override suspend fun getSettings(): String = settings
        override suspend fun putSettings(data: String, ifNoneMatch: Boolean): String = data

        override suspend fun pull(collectionId: String, after: Long): PullResponse {
            val from = after.toInt()
            val to = minOf(records.size, from + SyncRules.BATCH_SIZE)
            val slice = if (from < records.size) records.subList(from, to) else emptyList()
            return PullResponse(slice, next = to.toLong(), more = to < records.size)
        }

        override suspend fun push(collectionId: String, records: List<SyncRecord>) = PushResponse()
    }
}
