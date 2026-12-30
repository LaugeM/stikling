package app.stikling.core.photos

import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.RecordOwner
import app.stikling.core.storage.RecordSpace
import app.stikling.core.sync.CollectionRole
import app.stikling.core.today.RecordWrite
import app.stikling.core.today.WriteContext
import app.stikling.core.wishes.WishWrites
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import kotlin.time.Instant
import kotlinx.datetime.LocalDate
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

class PhotoWritesTest {
    private val space = RecordSpace(RecordOwner.Collection, "synthetic-collection")

    private fun context(input: JsonObject): WriteContext {
        val ids = input.getValue("ids").jsonArray.map { it.jsonPrimitive.content }.iterator()
        return WriteContext(space, Instant.parse(input.str("now")!!), vectorZone, input.str("person")) { ids.next() }
    }

    private fun subject(input: JsonObject, where: RecordSpace = space) = RawRecord.read(
        where, if (input.str("type") == "Plant") "plants" else "propagations", input.obj("subject").toString())

    private fun files(input: JsonObject) = input.getValue("files").jsonArray.map { it.jsonObject }.map {
        StoredPhoto(it.str("id")!!, it.getValue("width").jsonPrimitive.int, it.getValue("height").jsonPrimitive.int,
            it.str("cameraDate"), it.str("fileName"), Instant.parse(it.str("fileDate")!!))
    }

    private fun case(name: String) = photoCases("photo-writes").single { it.str("name") == name }.obj("input")

    @Test
    fun aPhotosDateMatchesTheOneTheWebPicks() {
        checkPhotoDates(named = null)
    }

    @Test
    fun theRecordsMatchTheOnesTheWebSaves() {
        val cases = photoCases("photo-writes")
        assertEquals(26, cases.size)
        for (case in cases) {
            val label = case.str("name")!!
            val input = case.obj("input")
            val expected = case.obj("expected")
            val stored = subject(input)
            val day = input.str("day")?.let(LocalDate::parse)
            val add = {
                PhotoWrites(context(input), CollectionRole.valueOf(input.str("role")!!)).add(stored, files(input), input.str("note"), day)
            }
            if (expected.getValue("refused").jsonPrimitive.boolean) {
                assertFailsWith<IllegalArgumentException>(label) { add() }
                continue
            }
            val added = add()
            assertEquals(expected.getValue("undated").jsonPrimitive.int,
                files(input).count { it.taken(context(input).now, vectorZone).second != PhotoDateSource.Camera }, label)
            val created = added.filterIsInstance<RecordWrite.New>().map { it.record }
            for (kind in listOf("photos", "timeline")) {
                val want = expected.getValue(kind).jsonArray.map { it.jsonObject }.map {
                    // The web saves a photo and then its picked day, which moves updatedAt a tick. Here it is one write.
                    if (kind == "photos" && day != null) JsonObject(it + ("updatedAt" to it.getValue("createdAt"))) else it
                }
                val got = created.filter { it.key.kind == kind }.map { it.data }
                assertEquals(want, got, label)
                assertEquals(want.map { it.keys.toList() }, got.map { it.keys.toList() }, label)
            }
            val edits = added.filterIsInstance<RecordWrite.Edit>()
            assertEquals(expected.getValue("subject"), JsonArray(edits.map { stored.edit(it.edits).data }), label)
            assertEquals(created.size + edits.size, added.size, label)
        }
    }

    @Test
    fun addingPhotosCannotBringBackASubjectDeletedForSync() {
        val input = case("One photo of a plant becomes its cover.")
        val plant = RawRecord.read(space, "plants",
            """{"id":"${subject(input).key.id}","deletedAt":"2026-01-01T10:00:00Z","DeletedAt":null}""")
        val wish = RawRecord.read(space, "wishes", """{"id":"abcdef00-1234-4567-89ab-000000000002"}""")
        for (role in listOf(CollectionRole.Editor, CollectionRole.Helper)) {
            val write = PhotoWrites(context(input), role)
            assertNull(write.fromInbox(plant, files(input)))
            assertNull(write.fromInbox(wish, files(input), became = plant))
            assertEquals(PhotoWrites(context(input), role).add(subject(input), files(input)),
                write.fromInbox(subject(input), files(input)))
        }
    }

    @Test
    fun aDayToComeAnotherCollectionAndAnotherKindOfRecordAreRefused() {
        val input = case("One photo of a plant becomes its cover.")
        val writes = PhotoWrites(context(input), CollectionRole.Editor)
        assertFailsWith<IllegalArgumentException> { writes.add(subject(input), files(input), day = LocalDate(2026, 12, 19)) }
        assertFailsWith<IllegalArgumentException> {
            writes.add(subject(input, RecordSpace(RecordOwner.Collection, "other")), files(input))
        }
        assertFailsWith<IllegalArgumentException> {
            writes.add(RawRecord.read(space, "shoppingItems", input.obj("subject").toString()), files(input))
        }
    }

    @Test
    fun aHelperWithNoIdCantAddPhotos() {
        val input = case("Nobody signed in leaves no name on the photo of a plant.")
        assertFailsWith<IllegalArgumentException> {
            PhotoWrites(context(input), CollectionRole.Helper).add(subject(input), files(input))
        }
    }

    @Test
    fun theCoverEditNamesOnlyTheCoverAndItsStamp() {
        val input = case("One photo of a propagation becomes its cover.")
        val edit = PhotoWrites(context(input), CollectionRole.Editor).add(subject(input), files(input)).last() as RecordWrite.Edit
        assertEquals(2, edit.edits.size)
        assertTrue(subject(input).edit(edit.edits).data["futureField"] == input.obj("subject")["futureField"])
    }

    @Test
    fun wordsAreFoldedAsOnTheWeb() {
        assertEquals("aeblerod cafe a", folded("ÆBLERØD Café Å"))
    }

    @Test
    fun potPhotosAreForEditorsAndHaveNoHistoryOrAutomaticCover() {
        val input = case("One photo of a plant becomes its cover.")
        val pot = RawRecord.read(space, "pots", """{"id":"abcdef00-1234-4567-89ab-000000000001"}""")
        val write = PhotoWrites(context(input), CollectionRole.Editor).add(pot, files(input)).single() as RecordWrite.New
        assertEquals("Pot", write.record.data["subjectType"]?.jsonPrimitive?.content)
        assertEquals(pot.key.id, write.record.data["subjectId"]?.jsonPrimitive?.content)
        for (role in listOf(CollectionRole.Helper, CollectionRole.Viewer)) {
            kotlin.test.assertFailsWith<IllegalArgumentException> { PhotoWrites(context(input), role).add(pot, files(input)) }
        }
    }

    @Test
    fun aWishGetsOnlyPhotoRecordsNoHistoryAndNoCover() {
        val wish = RawRecord.read(space, "wishes", """{"id":"abcdef00-1234-4567-89ab-000000000001","genus":"Monstera","deletedAt":null}""")
        val context = WriteContext(space, Instant.parse("2026-12-17T12:00:00Z"), vectorZone, null) { "abcdef00-1234-4567-89ab-000000000099" }
        val photos = listOf(
            StoredPhoto("abcdef00-1234-4567-89ab-000000000010", 400, 200, null, null, Instant.parse("2026-12-17T10:00:00Z")),
        )
        val writes = PhotoWrites(context, CollectionRole.Editor).add(wish, photos)
        // Only the photo record, no timeline entry and no cover edit
        assertEquals(1, writes.size)
        val record = (writes.single() as RecordWrite.New).record
        assertEquals("photos", record.key.kind)
        assertEquals("Wish", record.data["subjectType"]?.jsonPrimitive?.content)
        assertEquals("abcdef00-1234-4567-89ab-000000000001", record.data["subjectId"]?.jsonPrimitive?.content)
    }

    @Test
    fun aPhotoOfAGotWishIsAReferencePhotoOfWhatItBecame() {
        val wish = RawRecord.read(space, "wishes",
            """{"id":"abcdef00-1234-4567-89ab-000000000001","gotOn":"2026-12-16","plantId":"abcdef00-1234-4567-89ab-000000000002"}""")
        val plant = RawRecord.read(space, "plants", """{"id":"abcdef00-1234-4567-89ab-000000000002"}""")
        assertEquals(plant.key, WishWrites.became(wish))
        val context = WriteContext(space, Instant.parse("2026-12-17T12:00:00Z"), vectorZone, null) { "abcdef00-1234-4567-89ab-000000000099" }
        val photos = listOf(
            StoredPhoto("abcdef00-1234-4567-89ab-000000000010", 400, 200, null, null, Instant.parse("2026-12-17T10:00:00Z")),
        )
        val record = (PhotoWrites(context, CollectionRole.Editor).add(wish, photos, became = plant).single() as RecordWrite.New).record
        assertEquals("Plant", record.data["subjectType"]?.jsonPrimitive?.content)
        assertEquals(plant.key.id, record.data["subjectId"]?.jsonPrimitive?.content)
        assertEquals(true, record.data["isReference"]?.jsonPrimitive?.boolean)
    }
}
