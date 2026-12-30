package app.stikling.core.backup

import app.stikling.core.storage.*
import app.stikling.core.sync.CollectionDirectory
import app.stikling.core.sync.RecordKinds
import app.stikling.core.sync.SyncState
import app.stikling.core.sync.RecordOwner as KindOwner
import java.nio.file.Files
import java.nio.file.Path
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.*
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Instant

/** A real data.json file is written in the task build directory. No device, account or media bytes are involved. */
class AllKindsBackupRoundTripTest {
    private val savedAt = "2026-10-10T12:00:00.1234567+00:00"
    private val now = Instant.parse("2026-11-01T10:00:00Z")

    @Test
    fun everyKindKeepsItsEntireJsonAcrossExportDiskReadAndRestore() = runTest {
        val collection = RecordSpace(RecordOwner.Collection, "synthetic-collection")
        val person = RecordSpace(RecordOwner.Person, "synthetic-person")
        // Read the kind catalogue, not the exporter, so a missing export or a wrong owner cannot mask itself.
        val expected = RecordKinds.all.flatMapIndexed { index, kind ->
            val owner = if (kind.owner == KindOwner.Person) person else collection
            listOf(false, true).map { deleted ->
                val n = 2 * index + if (deleted) 2 else 1
                val id = "ad000000-0000-4000-8000-" + n.toString().padStart(12, '0')
                val marker = kind.name + ":" + id
                val leaf = buildJsonObject { put("source", marker); put("maybeNull", JsonNull); put("count", n) }
                val sequence = buildJsonArray {
                    add(JsonNull); add(leaf); add(buildJsonArray { add(JsonPrimitive("løv")); add(leaf) })
                }
                val raw = buildJsonObject {
                    put("id", id); put("createdAt", savedAt); put("updatedAt", savedAt)
                    put("deletedAt", if (deleted) JsonPrimitive(savedAt) else JsonNull)
                    put("futureTop", marker)
                    // The web writes extension-data keys verbatim, not with its model's camel-case policy.
                    put("Future_API", marker)
                    put("VendorID", buildJsonObject { put("Count", 3) })
                    put("futureObject", buildJsonObject { put("list", sequence); put("empty", buildJsonObject {}) })
                    put("futureList", sequence)
                    // Also place newer fields inside existing shapes that older typed models might rebuild.
                    when (kind.name) {
                        "careLogs" -> put("products", buildJsonArray { add(buildJsonObject { put("name", "Sample"); put("futureDose", leaf) }) })
                        "photos" -> put("frame", buildJsonObject { put("x", 0.5); put("y", 0.5); put("zoom", 1.0); put("futureFrame", sequence); put("LensVendor", leaf) })
                        "timeline" -> put("lines", buildJsonArray { add(buildJsonObject {
                            put("key", "TextLine")
                            put("args", buildJsonArray { add(buildJsonObject { put("text", "Sample"); put("futureArgument", leaf) }) })
                        }) })
                    }
                }
                RawRecord.read(owner, kind.name, raw.toString())
            }
        }
        // Keep the oracle independent of both the serialized backup and the destination store.
        val oracle = expected.associate { it.key to it.data }
        val source = Rows(expected)
        val target = Rows(emptyList())
        val exported = BackupExport.export(source, collection, person, now)
        val parent = Files.createDirectories(Path.of("build", "backup-roundtrip-fixtures"))
        val file = Files.createTempFile(parent, "synthetic-", ".json")
        try {
            Files.writeString(file, exported.json(), Charsets.UTF_8)
            val read = BackupFile.read(Files.readString(file, Charsets.UTF_8), TimeZone.UTC)
            assertEquals(now, read.exportedAt)
            for (list in BackupLists.all) {
                val expectedList = expected.filter { it.key.kind == list.kind.name }.map { it.data }
                assertEquals(expectedList, read.records(list), "On disk: " + list.property)
            }
            val result = BackupRestore.restore(target, read, collection, person, now, TimeZone.UTC)
            assertEquals(MergeCounts(oracle.size, 0, 0, 0), result.counts)
            assertEquals(oracle.keys, target.records.keys)
            for ((key, original) in oracle) assertEquals(original, target.records.getValue(key).data, "Restored: " + key)
        } finally {
            Files.deleteIfExists(file)
        }
    }

    @Test
    fun theLastWebHeaderSpellingSuppliesTheDateAndIsNotAnUnknownField() {
        val file = BackupFile.read(
            """{"Version":1,"App":"Stikling","exportedAt":"2025-01-02T03:04:05Z","ExportedAt":"2026-01-02T03:04:05Z","NewFlag":true}""",
            TimeZone.UTC,
        )
        assertEquals(Instant.parse("2026-01-02T03:04:05Z"), file.exportedAt)
        assertEquals(mapOf("NewFlag" to JsonPrimitive(true)), file.unknown)
        assertEquals(file.exportedAt, BackupFile.read(file.json(), TimeZone.UTC).exportedAt)
    }

    @Test
    fun aPlantWithWebStampNamesCanBeRestoredAndExportedWithItsExtensions() = runTest {
        val id = "a0000000-0000-0000-0000-000000000001"
        val older = "2024-01-01T10:00:00Z"
        val newer = "2026-01-02T03:04:05Z"
        val file = BackupFile.read(
            """{"Plants":[{"Id":"$id","CreatedAt":"$older","updatedAt":"$older","UpdatedAt":"$newer",
                "DeletedAt":null,"Nickname":"Fern","FutureData":{"Id":"not a record"}}]}""",
            TimeZone.UTC,
        )
        val target = Rows(emptyList())
        val collection = RecordSpace(RecordOwner.Collection, "synthetic-collection")
        val person = RecordSpace(RecordOwner.Person, "synthetic-person")
        assertEquals(1, BackupRestore.restore(target, file, collection, person, now, TimeZone.UTC).counts.added)
        val saved = BackupFile.read(BackupExport.export(target, collection, person, now).json(), TimeZone.UTC)
        val plant = saved.records(BackupLists.plants).single()
        assertEquals(id, plant.getValue("id").jsonPrimitive.content)
        assertEquals(newer, plant.getValue("updatedAt").jsonPrimitive.content)
        assertEquals(older, plant.getValue("createdAt").jsonPrimitive.content)
        assertEquals(JsonNull, plant.getValue("deletedAt"))
        assertEquals(JsonPrimitive("Fern"), plant.getValue("nickname"))
        assertEquals(JsonPrimitive("not a record"), plant.getValue("futureData").jsonObject.getValue("Id"))
        assertEquals(1, plant.keys.count { it.equals("updatedAt", ignoreCase = true) })
    }

    @Test
    fun twoSpellingsOfTheRecordIdRestoreOnlyTheLastId() = runTest {
        val first = "a0000000-0000-0000-0000-000000000001"
        val last = "b0000000-0000-0000-0000-000000000002"
        val file = BackupFile.read("""{"plants":[{"id":"$first","Id":"$last"}]}""", TimeZone.UTC)
        val rows = Rows(emptyList())
        val collection = RecordSpace(RecordOwner.Collection, "synthetic-collection")
        val person = RecordSpace(RecordOwner.Person, "synthetic-person")
        BackupRestore.restore(rows, file, collection, person, now, TimeZone.UTC)
        assertEquals(last, rows.list(collection, "plants").single().key.id)
        val output = BackupExport.export(rows, collection, person, now).records(BackupLists.plants).single()
        assertEquals(last, output.getValue("id").jsonPrimitive.content)
        assertEquals(1, output.keys.count { it.equals("id", ignoreCase = true) })
    }

    /** Only the store boundary is faked. Export, parsing, merge planning and restore commit are production code. */
    private class Rows(seed: List<RawRecord>) : RecordStore {
        val records = seed.associateBy { it.key }.toMutableMap()
        override suspend fun list(space: RecordSpace, kind: String) =
            records.values.filter { it.key.space == space && it.key.kind == kind }.sortedBy { it.key.id }
        override suspend fun saveRestore(records: List<RawRecord>, originals: Map<RecordKey, RawRecord?>,
            batch: RestoreBatch?, checkActive: () -> Unit) {
            checkActive()
            originals.forEach { (key, old) -> check(this.records[key] == old) }
            records.forEach { this.records[it.key] = it }
        }
        private fun unused(): Nothing = error("This call is not part of a backup round trip.")
        override suspend fun find(key: RecordKey): RawRecord? = unused()
        override suspend fun findMany(space: RecordSpace, kind: String, ids: Collection<String>): List<RawRecord> = unused()
        override suspend fun edit(key: RecordKey, edits: List<JsonEdit>): RawRecord? = unused()
        override suspend fun saveLocal(records: List<RawRecord>): Unit = unused()
        override suspend fun <T> withPullLock(block: suspend () -> T): T = unused()
        override suspend fun saveFromServer(copies: List<ServerCopy>): Set<RecordKey> = unused()
        override suspend fun pending(space: RecordSpace, kinds: Set<String>, max: Int, after: RecordKey?): List<PendingChange> = unused()
        override suspend fun isPending(key: RecordKey): Boolean = unused()
        override suspend fun markSent(sent: List<PendingChange>): Unit = unused()
        override suspend fun queueAll(space: RecordSpace): Unit = unused()
        override suspend fun syncState(space: RecordSpace): SyncState? = unused()
        override suspend fun saveSyncState(space: RecordSpace, state: SyncState): Unit = unused()
        override suspend fun directory(personId: String): CollectionDirectory? = unused()
        override suspend fun saveDirectory(directory: CollectionDirectory): Unit = unused()
    }
}
