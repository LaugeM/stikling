package app.stikling.livesync

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import app.stikling.core.storage.JsonEdit
import app.stikling.core.storage.JsonStep
import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.RecordKey
import app.stikling.core.storage.RecordOwner
import app.stikling.core.storage.RecordSpace
import app.stikling.core.sync.HttpSyncServer
import app.stikling.core.sync.MediaSync
import app.stikling.core.sync.SyncEngine
import app.stikling.core.sync.SyncKinds
import app.stikling.core.sync.SyncRun
import app.stikling.core.today.RecordWrite
import app.stikling.storage.FileMediaStore
import app.stikling.storage.SqlRecordStore
import app.stikling.storage.db.RecordDatabase
import java.nio.file.Files
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.UUID
import kotlin.random.Random
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.assertEquals
import kotlin.time.Clock
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject

/** One phone: its own database in memory and media in a folder of its own, syncing with the real API. */
internal class Device(private val person: Person) : AutoCloseable {
    private val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY).also { RecordDatabase.Schema.create(it) }
    val store = SqlRecordStore(RecordDatabase(driver), Dispatchers.IO)
    val server = HttpSyncServer(person.client, LiveApi.baseUrl) { person.token() }
    private val folder = Files.createTempDirectory("stikling-live-")
    val files = FileMediaStore(folder, Dispatchers.IO)
    val media = MediaSync(store, files, server, TimeZone.UTC) { Clock.System.now() }
    private val engine = SyncEngine(store, server, TimeZone.UTC, media) { Clock.System.now() }

    override fun close() {
        driver.close()
        folder.toFile().deleteRecursively()
    }

    /** A sync where every request worked and the server kept everything sent. */
    suspend fun sync(): SyncRun {
        val run = engine.syncAll()
        assertEquals(emptyMap(), run.failed)
        assertEquals(0, run.settings.refused)
        assertEquals(emptyList(), run.collections.values.filter { it.refused != 0 })
        assertEquals(emptyList(), run.collections.values.filter { it.media.let { m -> m == null || m.photos.failed || m.files.failed } })
        return run
    }

    /** A new record, saved as the app would save it. */
    suspend fun create(space: RecordSpace, kind: String, json: String): RecordKey {
        val record = RawRecord.read(space, kind, json)
        store.saveLocal(listOf(record))
        return record.key
    }

    suspend fun edit(key: RecordKey, vararg fields: Pair<String, String>): String {
        val edits = fields.map { (name, value) -> JsonEdit.Set(listOf(JsonStep.Field(name)), JsonPrimitive(value)) }
        return requireNotNull(store.edit(key, edits)).json
    }

    /** What a write rule returned, saved in one write per space, as the app's sessions save it. */
    suspend fun write(writes: List<RecordWrite>) {
        val records = writes.map {
            when (it) {
                is RecordWrite.New -> it.record
                is RecordWrite.Edit -> requireNotNull(store.find(it.key)) { "Missing ${it.key}" }.edit(it.edits)
            }
        }
        records.groupBy { it.key.space }.values.forEach { store.saveLocal(it) }
    }

    suspend fun json(key: RecordKey): String? = store.find(key)?.json

    suspend fun fields(key: RecordKey): JsonObject = parse(requireNotNull(json(key)) { "Missing $key" })

    suspend fun pendingIds(space: RecordSpace): List<String> =
        store.pending(space, SyncKinds.all.toSet(), 100, null).map { it.key.id }
}

/** Closes what a test opened, and checks there is an API before it starts. */
abstract class LiveTest {
    private val opened = mutableListOf<AutoCloseable>()

    @BeforeTest
    fun requireApi() = runBlocking { LiveApi.requireRunning() }

    @AfterTest
    fun closeAll() {
        opened.asReversed().forEach { it.close() }
        opened.clear()
    }

    internal fun person() = Person().also { opened += it }

    internal fun device(person: Person) = Device(person).also { opened += it }
}

internal fun collectionSpace(id: String) = RecordSpace(RecordOwner.Collection, id)

internal fun personSpace(id: String) = RecordSpace(RecordOwner.Person, id)

internal fun parse(json: String): JsonObject = Json.parseToJsonElement(json).jsonObject

internal fun text(value: String): JsonElement = JsonPrimitive(value)

internal fun newId(): String = UUID.randomUUID().toString()

// Times as the web app writes them: seven decimals and an offset. All of them are a little in the
// past, so the server never finds one too far ahead.
private val start = Instant.now().minusSeconds(3600)
private val format = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss.SSSSSSSxxx").withZone(ZoneOffset.UTC)

internal fun minute(number: Int): String = format.format(start.plusSeconds(number * 60L))

private fun head(id: String) = """"id":"$id","createdAt":"${minute(0)}","updatedAt":"${minute(0)}","deletedAt":null"""

internal fun plant(id: String, nickname: String) =
    """{${head(id)},"nickname":"$nickname","genus":"Monstera","species":"deliciosa","origin":"Purchased"}"""

internal fun propagation(id: String, parent: String) =
    """{${head(id)},"parentPlantId":"$parent","type":"Cutting","medium":"Water","startedOn":"2026-12-01","initialCount":3,"stage":"Started"}"""

internal fun room(id: String) = """{${head(id)},"name":"Køkkenet","outdoors":false,"frostFree":true}"""

internal fun photo(id: String, plantId: String, createdBy: String) =
    """{${head(id)},"createdBy":"$createdBy","subjectType":"Plant","subjectId":"$plantId","takenAt":"${minute(0)}","width":1600,"height":1200}"""

internal fun attachedFile(id: String, plantId: String, size: Int) =
    """{${head(id)},"subjectType":"Plant","subjectId":"$plantId","name":"kvittering.pdf","contentType":"application/pdf","size":$size,"addedAt":"${minute(0)}"}"""

/** Bytes that start like a JPEG, which is all the API looks at, and are different every time. */
internal fun jpeg(size: Int): ByteArray =
    byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte()) + Random.nextBytes(size)

internal fun pdf(size: Int): ByteArray = "%PDF-1.7\n".encodeToByteArray() + Random.nextBytes(size)

internal fun careLog(id: String, plantId: String, createdBy: String) =
    """{${head(id)},"createdBy":"$createdBy","plantId":"$plantId","occurredOn":"2026-12-16","kind":"Watered","products":[]}"""

internal fun note(id: String, plantId: String, createdBy: String) =
    """{${head(id)},"createdBy":"$createdBy","subjectType":"Plant","subjectId":"$plantId","occurredAt":"${minute(0)}","kind":"Note","text":"Nyt blad på vej","photoIds":[],"edits":[]}"""
