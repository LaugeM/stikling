package app.stikling.core.storage

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import app.stikling.core.storage.db.RecordDatabase
import java.nio.file.Files
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull

class SqlRecordTransactionsTest {
    private val collection = RecordSpace(RecordOwner.Collection, "local")
    private val secondCollection = RecordSpace(RecordOwner.Collection, "second")
    private val person = RecordSpace(RecordOwner.Person, "local")
    private val id = "550e8400-e29b-41d4-a716-446655440000"

    private fun record(space: RecordSpace, kind: String, extra: String = "") = RawRecord.read(
        space,
        kind,
        """{ "id": "$id", "future": {"data": [null, {"tag": 123456789012345678901234567890}]}$extra }""",
    )

    private suspend fun withStore(
        url: String,
        create: Boolean = true,
        check: suspend (RawRecordStore) -> Unit,
    ) {
        val driver = JdbcSqliteDriver(url)
        try {
            if (create) RecordDatabase.Schema.create(driver)
            check(RawRecordStore(SqlRecordTransactions(RecordDatabase(driver), Dispatchers.IO)))
        } finally {
            driver.close()
        }
    }

    @Test
    fun preservesExactPayloadsScopesAndUnknownKindsAcrossClosingAndReopening() = runBlocking {
        val folder = Files.createTempDirectory("stikling-record-store-").toFile()
        val url = "jdbc:sqlite:${folder.resolve("records.db").absolutePath}"
        val normal = record(collection, "plants")
        val gone = record(secondCollection, "plants", """, "deletedAt": "2026-03-16T18:24:09Z"""")
        val personal = record(person, "settings", """, "futureLanguage": "something-new"""")
        val unknown = record(collection, "futureKind")
        try {
            withStore(url) { it.putAll(listOf(normal, gone, personal, unknown)) }
            withStore(url, create = false) { store ->
                for (expect in listOf(normal, gone, personal, unknown)) {
                    assertEquals(expect.json, store.find(expect.key)?.json)
                }
                assertEquals(listOf(normal.json), store.list(collection, "plants").map { it.json })
                assertEquals(listOf(gone.json), store.list(secondCollection, "plants").map { it.json })
                assertEquals(listOf(personal.json), store.list(person, "settings").map { it.json })
                assertEquals(listOf(unknown.json), store.list(collection, "futureKind").map { it.json })
                assertNull(store.find(unknown.key.copy(kind = "FutureKind")))
                assertEquals(emptyList(), store.list(person, "plants"))
            }
        } finally {
            check(folder.deleteRecursively())
        }
    }

    @Test
    fun editsUseTheCurrentRecordAndAWriteFailureRollsBackItsWholeBatch() = runBlocking {
        withStore(JdbcSqliteDriver.IN_MEMORY) { store ->
            val start = record(collection, "plants")
            store.put(start)

            assertFailsWith<IllegalStateException> {
                store.putAll(
                    sequence {
                        yield(record(collection, "plants", """, "name": "lost""""))
                        yield(record(secondCollection, "plants"))
                        throw IllegalStateException("Synthetic write failure")
                    }.asIterable(),
                )
            }
            assertEquals(start.json, store.find(start.key)?.json)
            assertEquals(emptyList(), store.list(secondCollection, "plants"))

            listOf(
                async(Dispatchers.Default) {
                    store.edit(start.key, listOf(JsonEdit.Set(listOf(JsonStep.Field("nickname")), JsonPrimitive("Fern"))))
                },
                async(Dispatchers.Default) {
                    store.edit(start.key, listOf(JsonEdit.Set(listOf(JsonStep.Field("other")), JsonNull)))
                },
            ).awaitAll()

            val saved = store.find(start.key)!!.data
            assertEquals(JsonPrimitive("Fern"), saved["nickname"])
            assertEquals(JsonNull, saved["other"])
            assertEquals(start.data["future"]?.jsonObject, saved["future"]?.jsonObject)
        }
    }
}
