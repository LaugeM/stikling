package app.stikling.livesync

import app.stikling.core.care.SubjectType
import app.stikling.core.model.StocktakeAnswer
import app.stikling.core.moving.FileMetadataWrites
import app.stikling.core.moving.FileSubject
import app.stikling.core.moving.HouseholdMove
import app.stikling.core.moving.MovingWrites
import app.stikling.core.moving.Placement
import app.stikling.core.moving.PostMovePlacement
import app.stikling.core.moving.RoomMove
import app.stikling.core.moving.RoomPlan
import app.stikling.core.shelves.LeafWrites
import app.stikling.core.shelves.ShelfWrites
import app.stikling.core.shelves.Variegation
import app.stikling.core.storage.RecordKey
import app.stikling.core.storage.RecordSpace
import app.stikling.core.sync.CollectionRole
import app.stikling.core.today.RecordWrite
import app.stikling.core.today.WriteContext
import kotlinx.coroutines.runBlocking
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import kotlin.time.Clock
import kotlin.time.Duration.Companion.seconds

/**
 * The moving and file rules against the real API: the household move, placing after it, file
 * metadata, and what a helper may not use. What a rule writes on one device reaches a second
 * device unchanged, unknown fields survive a correction, and a deletion stays deleted.
 */
class MovingRoundTripTest : LiveTest() {

    /** The clock a rule writes with, a little in the past so the server never finds a time too far ahead. */
    private fun context(space: RecordSpace, personId: String?): WriteContext =
        WriteContext(space, Clock.System.now() - 30.seconds, TimeZone.UTC, personId) { newId() }

    private fun WriteContext.day(): LocalDate = now.toLocalDateTime(zone).date

    /** The keys a rule touched, in the order it wrote them. */
    private fun keys(writes: List<RecordWrite>): List<RecordKey> = writes.map {
        when (it) {
            is RecordWrite.New -> it.record.key
            is RecordWrite.Edit -> it.key
        }
    }

    /**
     * Both devices hold the same records and nothing waits to be sent. The server strips a deleted
     * record to its id and dates, so for one only the dates must agree.
     */
    private suspend fun assertAgree(first: Device, second: Device, keys: List<RecordKey>, vararg spaces: RecordSpace) {
        for (key in keys.distinct()) {
            val a = requireNotNull(first.json(key)) { "Missing $key on the first device" }
            val b = requireNotNull(second.json(key)) { "Missing $key on the second device" }
            if (parse(a)["deletedAt"]?.let { it != JsonNull } == true) {
                assertEquals(parse(a)["deletedAt"], parse(b)["deletedAt"], "$key deletedAt")
                assertEquals(parse(a)["updatedAt"], parse(b)["updatedAt"], "$key updatedAt")
            } else {
                assertEquals(a, b, "$key")
            }
        }
        for (space in spaces) {
            assertEquals(emptyList(), first.pendingIds(space), "pending on the first device")
            assertEquals(emptyList(), second.pendingIds(space), "pending on the second device")
        }
    }

    private suspend fun assertDeleted(device: Device, key: RecordKey) {
        assertTrue(parse(requireNotNull(device.json(key)))["deletedAt"]?.let { it != JsonNull } == true, "$key is not deleted")
    }

    /**
     * Adds a field from a newer version to each record, as a newer app would have left it. It leaves
     * updatedAt alone, so the field only reaches the server with a rule that changes the record.
     */
    private suspend fun markLater(device: Device, keys: List<RecordKey>) {
        for (key in keys.distinct()) {
            device.edit(key, "laterField" to "kept")
        }
    }

    /** The field from a newer version is still there after a rule changed the record. */
    private suspend fun assertLaterKept(device: Device, keys: List<RecordKey>) {
        for (key in keys.distinct()) {
            val json = requireNotNull(device.json(key)) { "Missing $key" }
            assertEquals(JsonPrimitive("kept"), parse(json)["laterField"], "$key laterField")
        }
    }

    /** A text field of a stored record, or null when it is empty. */
    private suspend fun field(device: Device, key: RecordKey, name: String): String? =
        (parse(requireNotNull(device.json(key)))[name] as? JsonPrimitive)?.contentOrNull

    /** A room that the moving rules can read. */
    private fun moveRoom(id: String, name: String, leftOn: String? = null) =
        """{"id":"$id","createdAt":"${minute(0)}","updatedAt":"${minute(0)}","deletedAt":null,"name":"$name","roomId":null,"mergedIntoId":null,"leftOn":${leftOn?.let { "\"$it\"" } ?: "null"},"outdoors":false,"frostFree":false}"""

    /** A plant in a room that the moving rules can move. */
    private fun movePlant(id: String, nickname: String, placeId: String) =
        """{"id":"$id","createdAt":"${minute(0)}","updatedAt":"${minute(0)}","deletedAt":null,"nickname":"$nickname","genus":"Monstera","species":"deliciosa","origin":"Purchased","status":"Active","placeId":"$placeId","livesElsewhere":false,"wateringSince":null}"""

    @Test
    fun `the household move reaches a second device and a room is reopened there`() = runBlocking<Unit> {
        val person = person()
        val space = collectionSpace(person.ownCollection())
        val first = device(person)
        val ctx = context(space, person.personId())
        val day = ctx.day()

        val kitchenId = newId()
        val livingId = newId()
        val bedroomId = newId()
        val kitchenKey = first.create(space, "places", moveRoom(kitchenId, "Kitchen"))
        val livingKey = first.create(space, "places", moveRoom(livingId, "Living room"))
        val bedroomKey = first.create(space, "places", moveRoom(bedroomId, "Bedroom"))

        val plantKeys = listOf(
            first.create(space, "plants", movePlant(newId(), "Plant 1", kitchenId)),
            first.create(space, "plants", movePlant(newId(), "Plant 2", kitchenId)),
            first.create(space, "plants", movePlant(newId(), "Plant 3", livingId)),
            first.create(space, "plants", movePlant(newId(), "Plant 4", livingId)),
            first.create(space, "plants", movePlant(newId(), "Plant 5", bedroomId)),
            first.create(space, "plants", movePlant(newId(), "Plant 6", bedroomId)),
        )

        val plan = listOf(
            RoomPlan(kitchenId, RoomMove.GoesTo, "New kitchen"),
            RoomPlan(livingId, RoomMove.CameAlong),
            RoomPlan(bedroomId, RoomMove.LeftBehind),
        )
        val moved = HouseholdMove(ctx, CollectionRole.Editor).move(day, plan,
            first.store.list(space, "places"),
            first.store.list(space, "plants"),
            first.store.list(space, "propagations"))
        first.write(moved.writes)
        val movedKeys = keys(moved.writes)

        first.sync()
        val second = device(person)
        second.sync()
        assertAgree(first, second, movedKeys + plantKeys + listOf(kitchenKey, livingKey, bedroomKey), space)

        // Two plants go to the new kitchen, two keep their room, and two wait to be placed.
        val newKitchen = second.store.list(space, "places").single { "\"New kitchen\"" in it.json }.key.id
        assertEquals(listOf(newKitchen, newKitchen, livingId, livingId, bedroomId, bedroomId), plantKeys.map { field(second, it, "placeId") })
        assertEquals(listOf(day.toString(), null, day.toString()), listOf(kitchenKey, livingKey, bedroomKey).map { field(second, it, "leftOn") })
        val history = second.store.list(space, "timeline").map { it.json }
        for (key in plantKeys) assertTrue(history.any { key.id in it && "\"MovedHouse\"" in it }, "$key has no line about the move")

        markLater(second, movedKeys)

        val reopened = MovingWrites(context(space, person.personId()), CollectionRole.Editor)
            .useAgain(second.store.list(space, "places"), kitchenId)
        second.write(reopened)
        second.sync()
        first.sync()
        assertAgree(first, second, movedKeys + keys(reopened) + plantKeys + listOf(kitchenKey, livingKey, bedroomKey), space)
        val changedAgain = keys(reopened).intersect(movedKeys.toSet()).toList()
        assertTrue(changedAgain.isNotEmpty(), "Reopening changes a room the move changed")
        assertLaterKept(first, changedAgain)
        assertLaterKept(second, changedAgain)
        assertEquals(null, field(first, kitchenKey, "leftOn"))
    }

    @Test
    fun `plants are placed after the move on one device and moved again on the other`() = runBlocking<Unit> {
        val person = person()
        val space = collectionSpace(person.ownCollection())
        val first = device(person)
        val ctx = context(space, person.personId())

        val oldRoomId = newId()
        val newRoomId = newId()
        val otherRoomId = newId()
        val oldRoomKey = first.create(space, "places", moveRoom(oldRoomId, "Old room", ctx.day().toString()))
        val newRoomKey = first.create(space, "places", moveRoom(newRoomId, "New room"))
        val otherRoomKey = first.create(space, "places", moveRoom(otherRoomId, "Other room"))

        val plantKeys = listOf(
            first.create(space, "plants", movePlant(newId(), "Plant 1", oldRoomId)),
            first.create(space, "plants", movePlant(newId(), "Plant 2", oldRoomId)),
            first.create(space, "plants", movePlant(newId(), "Plant 3", oldRoomId)),
        )

        val placed = PostMovePlacement(ctx, CollectionRole.Editor).place(
            plantKeys.map { Placement(SubjectType.Plant, it.id, newRoomId) },
            first.store.list(space, "places"),
            first.store.list(space, "plants"),
            first.store.list(space, "propagations"))
        first.write(placed.writes)
        val placedKeys = keys(placed.writes)

        first.sync()
        val second = device(person)
        second.sync()
        assertAgree(first, second, placedKeys + plantKeys + listOf(oldRoomKey, newRoomKey, otherRoomKey), space)
        for (key in plantKeys) assertEquals(newRoomId, field(second, key, "placeId"))

        markLater(second, placedKeys + plantKeys)

        val replaced = PostMovePlacement(context(space, person.personId()), CollectionRole.Editor).place(
            plantKeys.map { Placement(SubjectType.Plant, it.id, otherRoomId) },
            second.store.list(space, "places"),
            second.store.list(space, "plants"),
            second.store.list(space, "propagations"))
        second.write(replaced.writes)
        second.sync()
        first.sync()
        assertAgree(first, second, placedKeys + keys(replaced.writes) + plantKeys + listOf(oldRoomKey, newRoomKey, otherRoomKey), space)
        assertTrue(keys(replaced.writes).containsAll(plantKeys), "Placing again changes every plant")
        assertLaterKept(first, plantKeys)
        assertLaterKept(second, plantKeys)
        for (key in plantKeys) assertEquals(otherRoomId, field(first, key, "placeId"))
    }

    @Test
    fun `a file is added, renamed and deleted on both devices`() = runBlocking<Unit> {
        val person = person()
        val space = collectionSpace(person.ownCollection())
        val first = device(person)
        val ctx = context(space, person.personId())
        val plantKey = first.create(space, "plants", plant(newId(), "File plant"))

        val fileId = newId()
        val added = FileMetadataWrites(ctx, CollectionRole.Editor)
            .add(first.store.list(space, "files"), FileSubject.Plant, plantKey.id, fileId,
                "receipt.pdf", "application/pdf", 1024)
        first.write(added)
        val fileKey = RecordKey(space, "files", fileId)

        first.sync()
        val second = device(person)
        second.sync()
        assertAgree(first, second, keys(added) + plantKey, space)

        markLater(second, keys(added))

        val renamed = FileMetadataWrites(context(space, person.personId()), CollectionRole.Editor)
            .rename(second.store.list(space, "files"), fileId, "renamed.pdf")
        assertTrue(renamed.renamed)
        second.write(renamed.writes)
        second.sync()
        first.sync()
        assertAgree(first, second, keys(added) + keys(renamed.writes) + plantKey, space)
        assertLaterKept(first, keys(added))
        assertLaterKept(second, keys(added))
        assertEquals("renamed.pdf", field(first, fileKey, "name"))

        val deleted = FileMetadataWrites(context(space, person.personId()), CollectionRole.Editor)
            .delete(first.store.list(space, "files"), fileId)
        second.write(deleted)
        second.sync()
        first.sync()
        assertAgree(first, second, keys(added) + keys(renamed.writes) + keys(deleted) + plantKey, space)
        assertDeleted(first, fileKey)
        assertDeleted(second, fileKey)
    }

    @Test
    fun `a helper cannot use the shelf rules or the moving rules`() = runBlocking<Unit> {
        val owner = person()
        owner.setName("Owner")
        val space = collectionSpace(owner.ownCollection())
        val ownerDevice = device(owner)
        val roomKey = ownerDevice.create(space, "places", moveRoom(newId(), "Kitchen"))
        val plantKey = ownerDevice.create(space, "plants", plant(newId(), "Shared plant"))
        ownerDevice.sync()

        val helper = person()
        val helperId = helper.personId()
        helper.setName("Helper")
        helper.accept(owner.inviteHelper(space.id))
        val helperDevice = device(helper)
        helperDevice.sync()
        assertEquals(ownerDevice.json(plantKey), helperDevice.json(plantKey))

        val ctx = context(space, helperId)
        val day = ctx.day()
        val before = helperDevice.pendingIds(space)

        assertFailsWith<IllegalArgumentException> {
            ShelfWrites(ctx, CollectionRole.Helper).record(plantKey.id, StocktakeAnswer.Here, emptyList())
        }
        assertFailsWith<IllegalArgumentException> {
            LeafWrites(ctx, CollectionRole.Helper)
                .add(SubjectType.Plant, plantKey.id, Variegation.Medium, day, null, emptyList())
        }
        assertFailsWith<IllegalArgumentException> {
            MovingWrites(ctx, CollectionRole.Helper).useAgain(helperDevice.store.list(space, "places"), roomKey.id)
        }
        assertFailsWith<IllegalArgumentException> {
            HouseholdMove(ctx, CollectionRole.Helper).move(day,
                listOf(RoomPlan(roomKey.id, RoomMove.CameAlong)),
                helperDevice.store.list(space, "places"),
                helperDevice.store.list(space, "plants"),
                helperDevice.store.list(space, "propagations"))
        }
        assertFailsWith<IllegalArgumentException> {
            PostMovePlacement(ctx, CollectionRole.Helper).place(
                listOf(Placement(SubjectType.Plant, plantKey.id, roomKey.id)),
                helperDevice.store.list(space, "places"),
                helperDevice.store.list(space, "plants"),
                helperDevice.store.list(space, "propagations"))
        }
        assertFailsWith<IllegalArgumentException> {
            FileMetadataWrites(ctx, CollectionRole.Helper)
                .add(helperDevice.store.list(space, "files"), FileSubject.Plant, plantKey.id, newId(),
                    "note.pdf", "application/pdf", 10)
        }

        assertEquals(before, helperDevice.pendingIds(space))
        assertEquals(emptyList(), helperDevice.store.list(space, "stocktakeEntries"))
        assertEquals(emptyList(), helperDevice.store.list(space, "leaves"))
        assertEquals(emptyList(), helperDevice.store.list(space, "files"))

        helperDevice.sync()
        ownerDevice.sync()
        assertEquals(emptyList(), ownerDevice.store.list(space, "stocktakeEntries"))
        assertEquals(emptyList(), ownerDevice.store.list(space, "leaves"))
        assertEquals(emptyList(), ownerDevice.store.list(space, "files"))
    }
}
