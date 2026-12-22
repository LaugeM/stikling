package app.stikling.livesync

import app.stikling.core.storage.JsonEdit
import app.stikling.core.storage.JsonStep
import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.RecordKey
import app.stikling.core.sync.PhotoSize
import app.stikling.core.sync.UploadOutcome
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonPrimitive

class MediaTest : LiveTest() {
    @Test
    fun `a photo reaches a second device, the full size when it is opened`() = runBlocking<Unit> {
        val person = person()
        val first = device(person)
        val space = collectionSpace(person.ownCollection())
        val plantId = newId()
        val id = newId()
        val full = jpeg(300_000)
        val thumbnail = jpeg(9_000)
        first.create(space, "plants", plant(plantId, "Big Monstera"))
        first.create(space, "photos", photo(id, plantId, person.personId()))
        first.files.putPhoto(space, id, full, thumbnail)

        assertEquals(1, first.sync().collections.getValue(space.id).media?.photos?.uploaded)
        assertEquals(emptyList(), first.files.photoUploads(space, null, 10))

        val second = device(person)
        assertEquals(1, second.sync().collections.getValue(space.id).media?.photos?.downloaded)
        assertContentEquals(thumbnail, second.files.photo(space, id, PhotoSize.Thumbnail))
        assertNull(second.files.photo(space, id, PhotoSize.Full))

        assertTrue(second.media.fetchPhoto(space.id, id, PhotoSize.Full))
        assertContentEquals(full, second.files.photo(space, id, PhotoSize.Full))
        // What was fetched is not sent back.
        assertEquals(emptyList(), second.files.photoUploads(space, null, 10))
    }

    @Test
    fun `a file reaches a second device when it is opened`() = runBlocking<Unit> {
        val person = person()
        val first = device(person)
        val space = collectionSpace(person.ownCollection())
        val plantId = newId()
        val id = newId()
        val bytes = pdf(200_000)
        first.create(space, "plants", plant(plantId, "Big Monstera"))
        first.create(space, "files", attachedFile(id, plantId, bytes.size))
        first.files.putFile(space, id, bytes)

        assertEquals(1, first.sync().collections.getValue(space.id).media?.files?.uploaded)
        assertEquals(emptyList(), first.files.fileUploads(space, null, 10))

        val second = device(person)
        second.sync()
        assertFalse(second.files.hasFile(space, id))
        assertTrue(second.media.fetchFile(space.id, id))
        assertContentEquals(bytes, second.files.file(space, id))
        assertEquals(emptyList(), second.files.fileUploads(space, null, 10))
    }

    @Test
    fun `what the server won't take stays on the device and in the list`() = runBlocking<Unit> {
        val person = person()
        val device = device(person)
        val space = collectionSpace(person.ownCollection())
        val plantId = newId()
        val fileId = newId()
        val photoId = newId()
        val bytes = "neither an image nor a PDF".encodeToByteArray()
        device.create(space, "plants", plant(plantId, "Big Monstera"))
        device.create(space, "files", attachedFile(fileId, plantId, bytes.size))
        device.create(space, "photos", photo(photoId, plantId, person.personId()))
        device.files.putFile(space, fileId, bytes)
        device.files.putPhoto(space, photoId, bytes, bytes)

        repeat(2) {
            val media = device.sync().collections.getValue(space.id).media
            assertEquals(1, media?.files?.refused)
            assertEquals(1, media?.photos?.refused)
        }
        assertEquals(listOf(fileId), device.files.fileUploads(space, null, 10).map { it.id })
        assertEquals(listOf(photoId), device.files.photoUploads(space, null, 10).map { it.id })
        assertContentEquals(bytes, device.files.file(space, fileId))
    }

    @Test
    fun `a helper sends the images of their own photos and no others`() = runBlocking<Unit> {
        val owner = person()
        owner.setName("Owner")
        val space = collectionSpace(owner.ownCollection())
        val ownerDevice = device(owner)
        val plantId = newId()
        val owners = newId()
        ownerDevice.create(space, "plants", plant(plantId, "Shared plant"))
        ownerDevice.create(space, "photos", photo(owners, plantId, owner.personId()))
        ownerDevice.sync()

        val helper = person()
        helper.setName("Helper")
        helper.accept(owner.inviteHelper(space.id))
        val helperDevice = device(helper)
        helperDevice.sync()
        val mine = newId()
        val full = jpeg(50_000)
        val thumbnail = jpeg(5_000)
        helperDevice.create(space, "photos", photo(mine, plantId, helper.personId()))
        helperDevice.files.putPhoto(space, mine, full, thumbnail)
        helperDevice.files.putPhoto(space, owners, jpeg(100), jpeg(100))

        val sent = helperDevice.sync().collections.getValue(space.id)
        assertEquals(1, sent.media?.photos?.uploaded)
        assertEquals(emptyList(), helperDevice.files.photoUploads(space, null, 10))
        // The app doesn't send the owner's photo, and the server would turn it away.
        assertEquals(UploadOutcome.Forbidden, helperDevice.server.uploadPhoto(space.id, owners, PhotoSize.Full, jpeg(100)))

        ownerDevice.sync()
        assertContentEquals(thumbnail, ownerDevice.files.photo(space, mine, PhotoSize.Thumbnail))
        assertTrue(ownerDevice.media.fetchPhoto(space.id, mine, PhotoSize.Full))
        assertContentEquals(full, ownerDevice.files.photo(space, mine, PhotoSize.Full))
        assertFalse(ownerDevice.media.fetchPhoto(space.id, owners, PhotoSize.Full))
        assertNull(ownerDevice.files.photo(space, owners, PhotoSize.Thumbnail))
    }

    @Test
    fun `two devices that both start without settings keep both sets of choices`() = runBlocking<Unit> {
        val person = person()
        val space = personSpace(person.personId())
        val first = device(person)
        val second = device(person)
        // Both hear that there are no settings yet. Then each makes a choice of its own.
        first.sync()
        second.sync()
        val key = RecordKey(space, "settings", "5e7a1c40-3b2d-4f86-9a17-6d0c8e2b4f51")
        suspend fun Device.choose(field: String, value: String, at: Int) {
            val start = RawRecord.read(space, "settings", """{"id":"${key.id}","createdAt":"${minute(at)}","updatedAt":"${minute(at)}"}""")
            store.edit(start, listOf(JsonEdit.Set(listOf(JsonStep.Field(field)), JsonPrimitive(value))))
        }
        first.choose("theme", "Dark", 10)
        second.choose("notifyAt", "09:30:00", 5)

        first.sync()
        second.sync()
        first.sync()

        for (device in listOf(first, second)) {
            assertEquals("Dark", device.fields(key)["theme"]?.jsonPrimitive?.content)
            assertEquals("09:30:00", device.fields(key)["notifyAt"]?.jsonPrimitive?.content)
            assertEquals(emptyList(), device.pendingIds(space))
        }
        assertEquals(first.fields(key), second.fields(key))
    }
}
