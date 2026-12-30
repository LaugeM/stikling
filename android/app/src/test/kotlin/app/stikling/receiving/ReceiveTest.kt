package app.stikling.receiving

import app.stikling.ActiveRecords
import app.stikling.account.Login
import app.stikling.core.receiving.ShareCopy
import app.stikling.core.storage.*
import app.stikling.core.sync.CollectionRole
import app.stikling.core.sync.PhotoSize
import app.stikling.storage.contract.MemoryMediaStore
import app.stikling.storage.contract.MemoryRecordStore
import java.io.File
import java.net.HttpURLConnection
import java.nio.file.Files
import kotlin.time.Clock
import kotlinx.coroutines.*
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class ReceiveTest {
    private val token = "a".repeat(20) + "-_"
    private val link = "https://stikling.app/received/$token"
    private val id = "abcdef00-1234-4567-89ab-000000000001"
    private val payload = """{"version":1,"subjectType":"Plant","subjectId":"$id","name":"Fern","notes":"private",
        "coverPhotoId":"$id","items":[{"kind":"Photos","day":"2025-01-01","photos":[
        {"id":"$id","takenAt":"2025-01-01T12:00:00+00:00","width":1,"height":1}]}]}"""
    private val copy = ShareCopy.read(payload)
    private val owner = ActiveRecords()
    private val store = MemoryRecordStore()
    private val media = MemoryMediaStore { Clock.System.now() }
    private var current: ActiveRecords? = owner
    private fun session(records: RecordStore = store, who: ActiveRecords = owner) =
        ReceiveSession(records, media, who, { current }, {})
    private val form = ReceiveForm("My fern", "Pat", "Hall / Shelf", 1)

    @Test fun onlyAppLinksAndCanonicalPhotoIdsCanMakeRequests() = runBlocking {
        for (good in listOf(link, "$link?fbclid=a%20b&x=/", "$link/", "$link/?x", "$link#x", link.replace("stikling.app", "Stikling.App")))
            assertEquals(good, token, receivedToken(good))
        for (bad in listOf("$link/more", "${link}A", "see $link", link.dropLast(1), link.replace("https:", "http:"),
            link.replace(".app/", ".app@other.example/"), link.replace("received", "auth/android-callback"))) {
            assertNull(receivedToken(bad))
        }
        val requests = mutableListOf<String>()
        var response = 200
        val api = SharedCopies { url ->
            requests += url.toString()
            object : HttpURLConnection(url) {
                override fun connect() {}
                override fun disconnect() {}
                override fun usingProxy() = false
                override fun getResponseCode(): Int {
                    assertFalse(instanceFollowRedirects)
                    return response
                }
                override fun getInputStream() = payload.byteInputStream()
            }
        }
        assertTrue(runCatching { api.copy("../$token") }.isFailure)
        assertTrue(runCatching { api.photo(token, "$id/..") }.isFailure)
        assertTrue(requests.isEmpty())
        assertEquals(copy.localId, api.copy(token).localId)
        for ((code, problem) in listOf(302 to LinkError.Offline, 404 to LinkError.NotFound, 410 to LinkError.Gone)) {
            response = code
            assertEquals(problem, (runCatching { api.photo(token, id) }.exceptionOrNull() as LinkFailure).problem)
        }
        assertEquals("https://api.stikling.app/s/$token/copy", requests.first())
        assertEquals("https://api.stikling.app/s/$token/photos/$id/full", requests.last())
    }

    @Test fun doubleTapPartialSaveAndRetryKeepOneCopyAndLaterEdits() = runBlocking {
        val session = session()
        val before = session.checkCopy(copy)
        val dir = Files.createTempDirectory("receive").toFile()
        try {
            val none = session.download(before, dir, { error("offline") }) { _, _ -> }
            session.commit(copy, before, form, dir, none)
            assertTrue(runCatching { session.commit(copy, before, form, dir, none) }.exceptionOrNull() is ChangedCopy)
            val here = session.checkCopy(copy)
            assertTrue(here.here)
            assertEquals(listOf(id), here.missing)
            assertEquals(2, store.list(owner.space, "places").size)
            val subject = checkNotNull(here.subject)
            assertEquals(JsonNull, subject.data["notes"])
            val edited = subject.editToSave(listOf("coverPhotoId" to id, "future" to "keep", "nickname" to "New").map {
                JsonEdit.Set(listOf(JsonStep.Field(it.first)), JsonPrimitive(it.second))
            })
            store.saveLocal(listOf(edited))
            dir.resolve(id).writeBytes(byteArrayOf(1))
            dir.resolve("$id.thumb").writeBytes(byteArrayOf(2))
            session.commit(copy, session.checkCopy(copy), form, dir, setOf(id))
            assertEquals(edited.json, store.list(owner.space, "plants").single().json)
            assertEquals(copy.historyId, store.list(owner.space, "receivedHistories").single().key.id)
            assertEquals(copy.arrivalId, store.list(owner.space, "timeline").single().key.id)
            assertTrue(session.checkCopy(copy).missing.isEmpty())
            assertEquals(copy.ids[id], media.photoUploads(owner.space, null, 10).single().id)
        } finally { dir.deleteRecursively() }
    }

    @Test fun receivingDoesNotRecreateARenamedRoomFromADifferentlySpelledLocation() = runBlocking {
        val session = session()
        val room = RawRecord.read(owner.space, "places", """{"id":"$id","name":"Hall"}""")
        val spot = RawRecord.read(owner.space, "places",
            """{"id":"abcdef00-1234-4567-89ab-000000000002","name":"Shelf","roomId":"$id"}""")
        store.saveLocal(listOf(room, spot))
        val before = session.checkCopy(copy)
        store.saveLocal(listOf(room.editToSave(listOf(JsonEdit.Set(listOf(JsonStep.Field("name")), JsonPrimitive("Kitchen"))))))

        val result = runCatching { session.commit(copy, before, form.copy(location = " hall/shelf "), File("."), emptySet()) }
        assertTrue("The changed room needs a fresh choice, not a second Hall", result.exceptionOrNull() is ChangedCopy)
        assertNull(sessionSubject())
        assertEquals(2, store.list(owner.space, "places").size)

        session.commit(copy, session.checkCopy(copy), form.copy(location = " kitchen/shelf "), File("."), emptySet())
        assertEquals(JsonPrimitive(spot.key.id), checkNotNull(sessionSubject()).data["placeId"])
        assertEquals(2, store.list(owner.space, "places").size)
    }

    @Test fun bringingBackADeletedCopyUsesTheOriginalKeysAndKeepsUnknownFields() = runBlocking {
        val session = session()
        session.commit(copy, session.checkCopy(copy), form, File("."), emptySet())
        val first = checkNotNull(session.checkCopy(copy).subject)
        val removed = first.editToSave(listOf(
            JsonEdit.Set(listOf(JsonStep.Field("deletedAt")), JsonPrimitive("2026-01-01T00:00:00Z")),
            JsonEdit.Set(listOf(JsonStep.Field("laterVersion")), JsonPrimitive("keep")),
        ))
        store.saveLocal(listOf(removed))
        val deleted = session.checkCopy(copy)
        assertFalse(deleted.here)
        session.commit(copy, deleted, form.copy(nickname = "Back"), File("."), emptySet())
        val restored = store.list(owner.space, "plants").single()
        assertEquals(first.key, restored.key)
        assertTrue(restored.isLiveForLinks())
        assertEquals(JsonPrimitive("Back"), restored.data["nickname"])
        assertEquals(JsonPrimitive("keep"), restored.data["laterVersion"])
        assertEquals(copy.arrivalId, store.list(owner.space, "timeline").single().key.id)
        assertEquals(copy.historyId, store.list(owner.space, "receivedHistories").single().key.id)
    }

    @Test fun aCopyFromANewerVersionIsNotAConnectionProblem() = runBlocking {
        for (body in listOf(payload.replace("\"Photos\"", "\"Video\""), payload.replace("\"version\":1", "\"version\":2"), "<html>")) {
            val api = SharedCopies { url ->
                object : HttpURLConnection(url) {
                    override fun connect() {}
                    override fun disconnect() {}
                    override fun usingProxy() = false
                    override fun getResponseCode() = 200
                    override fun getInputStream() = body.byteInputStream()
                }
            }
            assertEquals(LinkError.Unreadable, (runCatching { api.copy(token) }.exceptionOrNull() as LinkFailure).problem)
        }
    }

    @Test fun aDeletedCopyComesBackWithoutAPhotoThatCannotBeFetchedAndOffersItAgain() = runBlocking {
        val session = session()
        val dir = Files.createTempDirectory("receive").toFile()
        try {
            dir.resolve(id).writeBytes(byteArrayOf(1))
            dir.resolve("$id.thumb").writeBytes(byteArrayOf(2))
            session.commit(copy, session.checkCopy(copy), form, dir, setOf(id))
            store.saveLocal(listOf(checkNotNull(sessionSubject()).editToSave(listOf(
                JsonEdit.Set(listOf(JsonStep.Field("deletedAt")), JsonPrimitive("2026-01-01T00:00:00Z"))))))
            // The photo's record is still live, but its image has been freed.
            media.removePhoto(owner.space, copy.ids.getValue(id))
            val photo = store.list(owner.space, "photos").single().json

            session.commit(copy, session.checkCopy(copy), form, dir, emptySet())
            val here = session.checkCopy(copy)
            assertTrue(here.here)
            assertEquals(listOf(id), here.missing)
            assertEquals(photo, store.list(owner.space, "photos").single().json)

            session.commit(copy, here, form, dir, setOf(id))
            assertTrue(session.checkCopy(copy).missing.isEmpty())
            assertArrayEquals(byteArrayOf(1), media.photo(owner.space, copy.ids.getValue(id), PhotoSize.Full))
            assertEquals(photo, store.list(owner.space, "photos").single().json)
        } finally { dir.deleteRecursively() }
    }

    @Test fun abortedCommitLeavesNoRecordsOrImages() = runBlocking {
        val broken = object : RecordStore by store {
            override suspend fun saveRestore(records: List<RawRecord>, originals: Map<RecordKey, RawRecord?>,
                batch: RestoreBatch?, checkActive: () -> Unit) { error("stopped") }
        }
        val dir = Files.createTempDirectory("receive").toFile()
        try {
            dir.resolve(id).writeBytes(byteArrayOf(1))
            dir.resolve("$id.thumb").writeBytes(byteArrayOf(2))
            val session = session(broken)
            val before = session.checkCopy(copy)
            assertTrue(runCatching { session.commit(copy, before, form, dir, setOf(id)) }.isFailure)
            for (kind in listOf("plants", "timeline", "photos", "receivedHistories", "places"))
                assertTrue(store.list(owner.space, kind).isEmpty())
            assertNull(media.photo(owner.space, copy.ids.getValue(id), PhotoSize.Full))
            assertTrue(media.photoUploads(owner.space, null, 10).isEmpty())
        } finally { dir.deleteRecursively() }
    }

    @Test fun roleAndCollectionAreCheckedAgainBeforeWriting() = runBlocking {
        val before = session().checkCopy(copy)
        for (role in listOf(CollectionRole.Helper, CollectionRole.Viewer)) {
            val who = ActiveRecords(login = Login(null), role = role)
            current = who
            for (service in listOf(session(), session(who = who))) {
                assertTrue(runCatching { service.commit(copy, before, form, File("."), emptySet()) }.isFailure)
            }
        }
        assertNull(sessionSubject())
    }

    private suspend fun sessionSubject() = store.find(RecordKey(owner.space, "plants", copy.localId))
}
