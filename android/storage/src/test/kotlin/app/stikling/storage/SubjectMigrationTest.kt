package app.stikling.storage

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import app.stikling.core.storage.RecordKey
import app.stikling.core.storage.RecordOwner
import app.stikling.core.storage.RecordSpace
import app.stikling.storage.db.RecordDatabase
import java.io.File
import java.nio.file.Files
import java.sql.DriverManager
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking

class SubjectMigrationTest {
    private val space = RecordSpace(RecordOwner.Collection, "home")
    private fun id(n: Int) = "abcd1234-e29b-41d4-a716-" + n.toString().padStart(12, '0')

    @Test
    fun upgradingVersionOneIndexesOnlyTheLastSubjectSpellingAndPreservesTheWireRows() = runBlocking {
        val file = Files.createTempFile("stikling-upgrade", ".db").toFile()
        val url = "jdbc:sqlite:${file.absolutePath}"
        val subject = id(100)
        val other = id(200)
        val fields = mapOf(
            4 to """"SubjectId":"${subject.uppercase()}"""",
            3 to """"subjectId":"$subject"""",
            2 to """"subjectId":"$other","SUBJECTID":"$subject"""",
            1 to """"SubjectId":"$subject","subjectId":"$other"""",
            5 to """"subjectId":"$subject","SubjectId":null""",
            6 to """"nested":{"subjectId":"$subject"}""",
            7 to """"subjectId":null""",
            8 to """"subjectId":"invalid"""",
            9 to """"subjectId":42""",
            100 to """"plantId":"$subject"""",
        )
        val bodies = fields.mapValues { (n, field) -> """{ "id":"${id(n)}", $field, "future":1.50 }""" }
        try {
            File("src/main/sqldelight/databases/1.db").copyTo(file, overwrite = true)
            DriverManager.getConnection(url).use { db ->
                db.autoCommit = false
                db.prepareStatement("INSERT INTO raw_record VALUES ('collection', 'home', 'timeline', ?, ?)").use { put ->
                    fun insert(n: Int, json: String) {
                        put.setString(1, id(n))
                        put.setString(2, json)
                        put.executeUpdate()
                    }
                    bodies.forEach { (n, json) -> insert(n, json) }
                    insert(10, "{")
                    for (n in 201..500) insert(n, """{"id":"${id(n)}"}""")
                    insert(501, """{"id":"${id(501)}","subjectId":"$subject"}""")
                }
                db.createStatement().use {
                    it.execute("INSERT INTO record_change VALUES ('collection','home','timeline','${id(4)}','pending')")
                }
                db.commit()
            }
            JdbcSqliteDriver(url).use { driver ->
                RecordDatabase.Schema.migrate(driver, 1, 2, backfillSubjects)
            }
            JdbcSqliteDriver(url).use { driver ->
                val db = RecordDatabase(driver)
                val store = SqlRecordStore(db, Dispatchers.IO)
                val hits = store.forSubject(space, "timeline", subject.uppercase())
                assertEquals(listOf(2, 3, 4, 501).map(::id), hits.map { it.key.id })
                assertEquals(listOf(id(1)), store.forSubject(space, "timeline", other).map { it.key.id })
                assertTrue(store.forSubject(space, "photos", subject).isEmpty())
                for ((n, json) in bodies) assertEquals(json, store.find(RecordKey(space, "timeline", id(n)))?.json)
                assertEquals("{", db.rawRecordsQueries.selectRaw("collection", space.id, "timeline", id(10)).executeAsOne())
                assertEquals("pending", store.pending(space, setOf("timeline"), 10, null).single().mark)
            }
        } finally {
            file.delete()
        }
    }
}
