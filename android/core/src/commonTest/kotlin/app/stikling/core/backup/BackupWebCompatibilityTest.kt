package app.stikling.core.backup

import app.stikling.core.sync.wireJson
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Instant
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject

class BackupWebCompatibilityTest {
    private val id = "a0000000-0000-0000-0000-000000000001"
    private val fileId = "b0000000-0000-0000-0000-000000000001"

    @Test
    fun theLastSpellingOfAListNameContainsTheRecordsToRestore() {
        val backup = BackupFile.read(
            """{"plants":[],"Plants":[{"id":"$id","nickname":"Fern"}],"futureList":[7]}""", TimeZone.UTC,
        )
        assertEquals(1, backup.records(BackupLists.plants).size)
        assertEquals(setOf("futureList"), backup.unknown.keys)
        assertEquals(backup.records(BackupLists.plants), BackupFile.read(backup.json(), TimeZone.UTC).records(BackupLists.plants))
    }

    @Test
    fun thePlanCountsTheQuotedSizeOfAFileBelongingToAnOrder() {
        val backup = BackupFile.read(
            """{"plants":[{"id":"$id"}],"files":[{"id":"$fileId","subjectType":"Order","subjectId":"$id","size":"150"}]}""",
            TimeZone.UTC,
        )
        val parts = BackupParts.plan(backup, maxBytes = 100).parts
        assertEquals(2, parts.size)
        assertEquals(setOf(fileId), parts.last().fileIds)
    }

    private fun read(list: String, record: String): JsonObject =
        BackupFile.read("""{"$list":[$record]}""", TimeZone.UTC).records(list).single()

    @Test
    fun aRecordWrittenWithFirstCapitalsIsTheSameAsTheOrdinaryOne() {
        // The keys of goodMonths and of a newer field are data, so both files hold them alike.
        assertEquals(
            read("plants", """{"id":"$id","updatedAt":"2026-11-01T12:00:00Z","nickname":"Fern","coverPhotoId":"$fileId",
                "tags":["Shelf"],"attention":{"reason":"Repot","since":"2026-11-01","futureNote":{"Key":1}},
                "notLogged":[{"from":"2026-10-01","to":"2026-10-08"}],"goodMonths":{"Repot":[3,4]},
                "ownFields":{"$fileId":"Yes"},"futureField":{"Key":{"Inner":1},"key":2}}""").toString(),
            read("plants", """{"Id":"$id","UpdatedAt":"2026-11-01T12:00:00Z","Nickname":"Fern","CoverPhotoId":"$fileId",
                "Tags":["Shelf"],"Attention":{"Reason":"Repot","Since":"2026-11-01","FutureNote":{"Key":1}},
                "NotLogged":[{"From":"2026-10-01","To":"2026-10-08"}],"GoodMonths":{"Repot":[3,4]},
                "OwnFields":{"$fileId":"Yes"},"FutureField":{"Key":{"Inner":1},"key":2}}""").toString(),
        )
        assertEquals(
            read("photos", """{"id":"$fileId","subjectType":"Plant","subjectId":"$id","width":400,"height":200,
                "frame":{"x":0.5,"y":0.5,"zoom":2.0},"isReference":false}""").toString(),
            read("photos", """{"Id":"$fileId","SubjectType":"Plant","SubjectId":"$id","Width":400,"Height":200,
                "Frame":{"X":0.5,"Y":0.5,"Zoom":2.0},"IsReference":false}""").toString(),
        )
        assertEquals(
            read("timeline", """{"id":"$id","lines":[{"key":"Moved","args":[{"text":"Shelf"}]}]}""").toString(),
            read("timeline", """{"Id":"$id","Lines":[{"Key":"Moved","Args":[{"Text":"Shelf"}]}]}""").toString(),
        )
    }

    @Test
    fun aRecordWithBothSpellingsOfANameKeepsBothValues() {
        val record = """{"id":"$id","nickname":"Fern","Nickname":"Moss","Attention":{"reason":"A","Reason":"B"},"attention":null}"""
        assertEquals(wireJson.parseToJsonElement(record).jsonObject.toString(), read("plants", record).toString())
    }

    @Test
    fun thePlanReadsAPhotosSidesAsTextAndItsSubjectInAnyCasing() {
        fun parts(photo: String) = BackupParts.plan(BackupFile(
            exportedAt = Instant.parse("2026-11-22T12:00:00Z"),
            lists = mapOf(
                "plants" to listOf(wireJson.parseToJsonElement("""{"id":"$id"}""").jsonObject),
                "propagations" to listOf(wireJson.parseToJsonElement("""{"id":"c0000000-0000-0000-0000-000000000001"}""").jsonObject),
                "photos" to listOf(wireJson.parseToJsonElement(photo).jsonObject),
            ),
        ), maxBytes = 50_000).parts

        val ordinary = parts("""{"id":"$fileId","subjectType":"Plant","subjectId":"$id","width":300,"height":300}""")
        assertEquals(listOf(setOf(fileId), emptySet()), ordinary.map { it.photoIds })
        assertEquals(ordinary, parts("""{"id":"$fileId","subjectType":"Plant","subjectId":"$id","width":"300","height":"300"}"""))
        assertEquals(ordinary, parts("""{"id":"$fileId","SubjectType":"Plant","SUBJECTID":"$id","Width":300,"Height":"300"}"""))
    }

    @Test
    fun aSizeLargerThanAnIntIsCountedForAnAttachedFile() {
        val backup = BackupFile.read(
            """{"plants":[{"id":"$id"}],"files":[{"id":"$fileId","subjectType":"Plant","subjectId":"$id","size":2147483648}],
                "propagations":[{"id":"c0000000-0000-0000-0000-000000000001"}]}""",
            TimeZone.UTC,
        )
        val parts = BackupParts.plan(backup).parts
        assertEquals(2, parts.size)
        assertEquals(setOf(fileId), parts.first().fileIds)
    }
}
