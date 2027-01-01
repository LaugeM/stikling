package app.stikling.storage.perf

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import app.stikling.core.model.Plant
import app.stikling.core.plants.PlantQuery
import app.stikling.core.plants.PlantReader
import app.stikling.core.plants.page
import app.stikling.core.propagations.Progress
import app.stikling.core.propagations.PropagationLoader
import app.stikling.core.propagations.history
import app.stikling.core.search.SearchLoader
import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.ReadRecords
import app.stikling.core.storage.RecordChanges
import app.stikling.core.storage.RecordSpace
import app.stikling.core.storage.RecordStore
import app.stikling.core.storage.SelectiveStore
import app.stikling.core.storage.mentioning
import app.stikling.core.sync.CollectionRole
import app.stikling.core.sync.Me
import app.stikling.core.sync.Membership
import app.stikling.core.sync.PullResponse
import app.stikling.core.sync.PushResponse
import app.stikling.core.sync.RecordKinds
import app.stikling.core.sync.SyncEngine
import app.stikling.core.sync.SyncRecord
import app.stikling.core.sync.SyncRules
import app.stikling.core.sync.SyncServer
import app.stikling.core.today.GoingRound
import app.stikling.core.today.PlantCareEntry
import app.stikling.core.today.PlantCareWrites
import app.stikling.core.today.RecordWrite
import app.stikling.core.today.TodayLoader
import app.stikling.core.today.TodaySections
import app.stikling.core.today.WriteContext
import app.stikling.storage.SqlRecordStore
import app.stikling.storage.db.RecordDatabase
import com.sun.management.ThreadMXBean
import java.lang.management.ManagementFactory
import java.nio.file.Files
import java.nio.file.Path
import java.util.Locale
import kotlin.uuid.Uuid
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.datetime.TimeZone
import kotlinx.datetime.atStartOfDayIn

/** Measures what a person waits for with a large made-up collection. BENCHMARK.md says how to run and read it. */
fun main() = runBlocking {
    val folder = Files.createTempDirectory("stikling-benchmark")
    try {
        Benchmark(folder).run()
    } finally {
        folder.toFile().deleteRecursively()
    }
}

/** Counts the records that lists and lookups hand over. */
internal class CountingStore(
    private val store: SqlRecordStore,
    private val onSubjectRead: ((RawRecord) -> Unit)? = null,
) : RecordStore by store, SelectiveStore {
    var lists = 0
    var records = 0

    private fun count(found: List<RawRecord>) = found.also {
        lists++
        records += it.size
    }

    override suspend fun list(space: RecordSpace, kind: String) = count(store.list(space, kind))

    override suspend fun forSubject(space: RecordSpace, kind: String, id: String) = count(store.forSubject(space, kind, id))

    override suspend fun <T : Any> selectSubjects(
        space: RecordSpace, kind: String, subjects: Set<String>, read: (RawRecord) -> T?,
    ): List<T> {
        lists++
        return store.selectSubjects(space, kind, subjects) { records++; onSubjectRead?.invoke(it); read(it) }
    }

    override suspend fun findMany(space: RecordSpace, kind: String, ids: Collection<String>) =
        count(store.findMany(space, kind, ids))

    override suspend fun <T : Any> select(
        space: RecordSpace, kind: String, mentioning: String?, read: (RawRecord) -> T?,
    ): List<T> {
        lists++
        return store.select(space, kind, mentioning) { records++; read(it) }
    }

    override suspend fun <T : Any> changes(
        space: RecordSpace, kind: String, since: Long?, read: (RawRecord) -> T,
    ): RecordChanges<T> {
        lists++
        return store.changes(space, kind, since) { records++; read(it) }
    }

    override suspend fun countPending(space: RecordSpace, kinds: Set<String>) = store.countPending(space, kinds)
}

private class Benchmark(private val folder: Path) {
    private val zone = TimeZone.UTC
    private val made = LargeCollectionGenerator.generate(
        CollectionSpec(plants = 1_000, propagations = 300, careLogs = 15_000, timelineEntries = 15_000, photos = 5_000),
    )
    private val space = made.collectionSpace
    private val today = made.today
    // Everything runs on this one thread, so what it allocates can be counted.
    private val threads = ManagementFactory.getThreadMXBean() as ThreadMXBean
    private lateinit var store: CountingStore

    private fun open(name: String): Pair<JdbcSqliteDriver, SqlRecordStore> {
        val driver = JdbcSqliteDriver("jdbc:sqlite:${folder.resolve(name)}")
        RecordDatabase.Schema.create(driver)
        return driver to SqlRecordStore(RecordDatabase(driver), Dispatchers.Unconfined)
    }

    private suspend fun measure(name: String, warmups: Int = 3, runs: Int = 5, block: suspend () -> Unit) {
        repeat(warmups) { block() }
        val times = mutableListOf<Double>()
        var allocated = 0L
        repeat(runs) {
            store.lists = 0
            store.records = 0
            val before = threads.currentThreadAllocatedBytes
            val start = System.nanoTime()
            block()
            times += (System.nanoTime() - start) / 1e6
            allocated = threads.currentThreadAllocatedBytes - before
        }
        println(
            String.format(
                Locale.ROOT, "| %-34s | %5d | %7d | %6d | %7.0f |",
                name, store.lists, store.records, allocated / 1_000_000, times.sorted()[times.size / 2],
            ),
        )
    }

    suspend fun run() {
        val (driver, sql) = open("records.db")
        made.populate(sql)
        store = CountingStore(sql)
        println("${made.totalRecords} records")
        println("| What                               | Lists | Records | MB     | ms      |")
        println("|------------------------------------|-------|---------|--------|---------|")

        val loader = TodayLoader(store, made.personSpace, ReadRecords())
        measure("Open Today the first time") {
            TodaySections.forDay(TodayLoader(store, made.personSpace).load(space, today, zone), today, zone, made.now, "en")
        }
        measure("Open Today again") {
            TodaySections.forDay(loader.load(space, today, zone), today, zone, made.now, "en")
        }
        measure("Open the plant list") { PlantReader(store, space, zone).load("en").filter(PlantQuery()) }
        val plants = PlantReader(store, space, zone).load("en")
        measure("Search the plant list") { plants.filter(PlantQuery(search = "monstera")) }
        val plant = plants.filter(PlantQuery()).first().plant.id
        measure("Open a plant") { page(plant) }
        measure("Open the propagations") { PropagationLoader(store, space, zone).load(today, "en").filter(Progress.Active) }
        val batches = PropagationLoader(store, space, zone)
        val batch = batches.load(today, "en").filter(Progress.Active).first()
        measure("Open a propagation's history") { batches.history(batch) }
        measure("Open search") { SearchLoader(store, space, zone, { made.now }).load("en") }
        val catalog = SearchLoader(store, space, zone, { made.now }).load("en")
        measure("Search everything") { catalog.index.find("monstera") }

        // As RoundSession.load and RoundSession.act do.
        measure("Start a round from Today") {
            val data = loader.load(space, today, zone)
            val cards = GoingRound.forDue(data, today, zone, "en")
            val ids = cards.map { it.subject.id }.toSet()
            GoingRound.days(cards, data.careLogs, entries(loader, ids), today, zone)
        }
        val data = loader.load(space, today, zone)
        val cards = GoingRound.forDue(data, today, zone, "en")
        val ids = cards.map { it.subject.id }.toSet()
        measure("Answer one card in a round") {
            val card = cards.first().subject as Plant
            loader.currentSubject(space, card, zone)
            days(loader, cards, ids)
            loader.checkWatering(space, card, zone)
            loader.checkWait(space, card, zone)
            days(loader, cards, ids)
        }

        measure("Log care on a plant and read it") {
            val context = WriteContext(space, made.now, zone, null) { Uuid.random().toString() }
            val kinds = listOf(
                RecordKinds.plants, RecordKinds.feeds, RecordKinds.products, RecordKinds.ownCareKinds,
            )
            val stored = kinds.flatMap { store.list(space, it.name) } +
                store.mentioning(space, RecordKinds.careLogs.name, plant)
            val writes = PlantCareWrites(context, CollectionRole.Editor, stored).logMany(listOf(plant), PlantCareEntry(today, app.stikling.core.care.CareKind.Rotated)).writes
            store.saveLocal(writes.filterIsInstance<RecordWrite.New>().map { it.record })
            page(plant)
        }

        val kept = ReadRecords()
        val before = used()
        TodayLoader(store, made.personSpace, kept).load(space, today, zone)
        val keeps = (used() - before) / 1_000_000
        kept.clear()

        val server = PullServer(made.toSyncRecords(), made.personRecords.single().json)
        var number = 0
        val drivers = mutableListOf(driver)
        val opened = store
        measure("Receive a first sync", warmups = 1, runs = 3) {
            val (next, empty) = open("sync-${number++}.db")
            drivers += next
            store = CountingStore(empty)
            val engine = SyncEngine(store, server, zone, now = { made.now })
            do { val more = engine.syncAll().collections.values.single().more } while (more)
        }
        store = opened
        println("Today keeps $keeps MB of decoded records in memory.")
        drivers.forEach { it.close() }
    }

    private fun used(): Long {
        repeat(3) { System.gc() }
        return Runtime.getRuntime().run { totalMemory() - freeMemory() }
    }

    private suspend fun page(id: String) =
        checkNotNull(PlantReader(store, space, zone).page(id, "en", null, CollectionRole.Editor, today))

    private suspend fun entries(loader: TodayLoader, ids: Set<String>) =
        loader.timeline(space, zone).filter { it.subjectId in ids && it.occurredAt >= today.atStartOfDayIn(zone) }

    private suspend fun days(loader: TodayLoader, cards: List<app.stikling.core.today.RoundCard>, ids: Set<String>) {
        val logs = loader.careLogs(space, zone).filter { it.plantId in ids }
        GoingRound.days(cards, logs, entries(loader, ids), today, zone)
    }
}

private class PullServer(private val records: List<SyncRecord>, private val settings: String) : SyncServer {
    override suspend fun getMe() =
        Me(personId = "p1", collections = listOf(Membership("c1", "Home", CollectionRole.Editor, isOwner = true)))

    override suspend fun getSettings(): String = settings

    override suspend fun putSettings(settings: String, first: Boolean): String = settings

    override suspend fun pull(collectionId: String, after: Long): PullResponse {
        val to = minOf(records.size, after.toInt() + SyncRules.BATCH_SIZE)
        return PullResponse(records.subList(after.toInt(), to), next = to.toLong(), more = to < records.size)
    }

    override suspend fun push(collectionId: String, records: List<SyncRecord>) = PushResponse(emptyList(), emptyList())
}
