package app.stikling.livesync

import app.stikling.core.care.SubjectType
import app.stikling.core.feeds.FeedCatalogue
import app.stikling.core.feeds.FeedWrites
import app.stikling.core.lights.GrowLampWrites
import app.stikling.core.lights.LitCollection
import app.stikling.core.lights.PlaceMeterWrites
import app.stikling.core.model.StocktakeAnswer
import app.stikling.core.names.CurrentNames
import app.stikling.core.names.NameWrites
import app.stikling.core.names.NoteLevel
import app.stikling.core.names.SavedViewWrites
import app.stikling.core.names.TidyWrites
import app.stikling.core.names.ViewFilters
import app.stikling.core.names.ViewStatus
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
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Clock
import kotlin.time.Duration.Companion.seconds

/**
 * The later write rules against the real API: feeds, grow lamps, place meters, shelves, leaves,
 * names, saved views and tidying. What a rule writes on one device reaches a second device
 * unchanged, unknown fields survive a correction, and a deletion stays deleted.
 */
class MoreWritesRoundTripTest : LiveTest() {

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

    /** Adds a field from a newer version to each record, as a newer app would have left it. */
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

    /** A room with a name of its own, for the rules that need a place. */
    private fun namedRoom(id: String, name: String) =
        """{"id":"$id","createdAt":"${minute(0)}","updatedAt":"${minute(0)}","deletedAt":null,"name":"$name","outdoors":false,"frostFree":true}"""

    /** A plant that has left the collection, so a tidy rule may change its tags. */
    private fun taggedPlant(id: String, nickname: String, tags: String) =
        """{"id":"$id","createdAt":"${minute(0)}","updatedAt":"${minute(0)}","deletedAt":null,"nickname":"$nickname","genus":"Monstera","species":"deliciosa","origin":"Purchased","livesElsewhere":true,"tags":$tags}"""

    /** One of the records holds this piece of JSON on both devices, so the rule did what it was asked. */
    private suspend fun assertSaved(first: Device, second: Device, keys: List<RecordKey>, json: String) {
        for (device in listOf(first, second)) {
            assertTrue(keys.any { json in requireNotNull(device.json(it)) }, "$json was not saved")
        }
    }

    private fun tags(vararg names: String) = JsonArray(names.map(::JsonPrimitive))

    @Test
    fun `a feed product is saved, corrected and deleted on both devices`() = runBlocking<Unit> {
        val person = person()
        val space = collectionSpace(person.ownCollection())
        val first = device(person)
        val ctx = context(space, person.personId())

        val saved = FeedWrites(ctx, CollectionRole.Editor)
            .save(FeedCatalogue.Product, buildJsonObject { put("name", "Fern food") })
        first.write(listOf(saved))
        val productKey = keys(listOf(saved)).single()

        first.sync()
        val second = device(person)
        second.sync()
        assertAgree(first, second, listOf(productKey), space)

        markLater(second, listOf(productKey))

        val corrected = FeedWrites(context(space, person.personId()), CollectionRole.Editor)
            .save(FeedCatalogue.Product, buildJsonObject { put("notes", "Half left") },
                second.store.find(productKey))
        second.write(listOf(corrected))
        second.sync()
        first.sync()
        assertAgree(first, second, listOf(productKey), space)
        assertLaterKept(first, listOf(productKey))
        assertLaterKept(second, listOf(productKey))
        assertSaved(first, second, listOf(productKey), "\"notes\":\"Half left\"")

        val deleted = FeedWrites(context(space, person.personId()), CollectionRole.Editor)
            .delete(FeedCatalogue.Product, second.store.find(productKey))
        second.write(deleted)
        second.sync()
        first.sync()
        assertAgree(first, second, listOf(productKey), space)
        assertDeleted(first, productKey)
        assertDeleted(second, productKey)
    }

    @Test
    fun `a grow lamp is saved, corrected and deleted on both devices`() = runBlocking<Unit> {
        val person = person()
        val space = collectionSpace(person.ownCollection())
        val first = device(person)
        val ctx = context(space, person.personId())
        val roomKey = first.create(space, "places", namedRoom(newId(), "Kitchen"))

        val lampId = newId()
        val saved = GrowLampWrites(ctx, CollectionRole.Editor)
            .save(lampId, buildJsonObject {
                put("name", "Bar light")
                put("placeId", roomKey.id)
                put("watts", 20)
            }, emptyList(), LitCollection(
                places = first.store.list(space, "places"),
                plants = first.store.list(space, "plants"),
                propagations = first.store.list(space, "propagations")))
        first.write(saved)
        val lampKey = RecordKey(space, "growLights", lampId)

        first.sync()
        val second = device(person)
        second.sync()
        assertAgree(first, second, keys(saved) + roomKey, space)

        markLater(second, keys(saved))

        val corrected = GrowLampWrites(context(space, person.personId()), CollectionRole.Editor)
            .save(lampId, buildJsonObject { put("watts", 40) },
                second.store.list(space, "growLights"), LitCollection(
                    places = second.store.list(space, "places"),
                    plants = second.store.list(space, "plants"),
                    propagations = second.store.list(space, "propagations")))
        second.write(corrected)
        second.sync()
        first.sync()
        assertAgree(first, second, keys(saved) + keys(corrected) + roomKey, space)
        assertLaterKept(first, keys(saved))
        assertLaterKept(second, keys(saved))
        assertSaved(first, second, keys(saved), """"watts":40""")

        val deleted = GrowLampWrites(context(space, person.personId()), CollectionRole.Editor)
            .delete(lampId, first.store.list(space, "growLights"), LitCollection(
                places = first.store.list(space, "places"),
                plants = first.store.list(space, "plants"),
                propagations = first.store.list(space, "propagations")))
        second.write(deleted)
        second.sync()
        first.sync()
        assertAgree(first, second, keys(saved) + keys(corrected) + keys(deleted) + roomKey, space)
        assertDeleted(first, lampKey)
        assertDeleted(second, lampKey)
    }

    @Test
    fun `a place reading is saved, corrected and deleted on both devices`() = runBlocking<Unit> {
        val person = person()
        val space = collectionSpace(person.ownCollection())
        val first = device(person)
        val ctx = context(space, person.personId())
        val roomKey = first.create(space, "places", namedRoom(newId(), "Kitchen"))

        val readingId = newId()
        val saved = PlaceMeterWrites(ctx, CollectionRole.Editor)
            .save(readingId, buildJsonObject {
                put("placeId", roomKey.id)
                put("day", ctx.day().toString())
                put("lux", 5000)
            }, emptyList())
        first.write(saved)
        val readingKey = RecordKey(space, "placeReadings", readingId)

        first.sync()
        val second = device(person)
        second.sync()
        assertAgree(first, second, keys(saved) + roomKey, space)

        markLater(second, keys(saved))

        val corrected = PlaceMeterWrites(context(space, person.personId()), CollectionRole.Editor)
            .save(readingId, buildJsonObject { put("lux", 8000) },
                second.store.list(space, "placeReadings"))
        second.write(corrected)
        second.sync()
        first.sync()
        assertAgree(first, second, keys(saved) + keys(corrected) + roomKey, space)
        assertLaterKept(first, keys(saved))
        assertLaterKept(second, keys(saved))
        assertSaved(first, second, keys(saved), """"lux":8000""")

        val deleted = PlaceMeterWrites(context(space, person.personId()), CollectionRole.Editor)
            .delete(readingId, first.store.list(space, "placeReadings"))
        second.write(deleted)
        second.sync()
        first.sync()
        assertAgree(first, second, keys(saved) + keys(corrected) + keys(deleted) + roomKey, space)
        assertDeleted(first, readingKey)
        assertDeleted(second, readingKey)
    }

    @Test
    fun `a stocktake answer is recorded, changed and cleared on both devices`() = runBlocking<Unit> {
        val person = person()
        val space = collectionSpace(person.ownCollection())
        val first = device(person)
        val ctx = context(space, person.personId())
        val plantKey = first.create(space, "plants", plant(newId(), "Shelf plant"))

        val recorded = ShelfWrites(ctx, CollectionRole.Editor)
            .record(plantKey.id, StocktakeAnswer.Here, emptyList())
        first.write(listOf(recorded))
        val entryKey = keys(listOf(recorded)).single()

        first.sync()
        val second = device(person)
        second.sync()
        assertAgree(first, second, listOf(entryKey) + plantKey, space)

        markLater(second, listOf(entryKey))

        val changed = ShelfWrites(context(space, person.personId()), CollectionRole.Editor)
            .record(plantKey.id, StocktakeAnswer.NotFound, second.store.list(space, "stocktakeEntries"))
        second.write(listOf(changed))
        second.sync()
        first.sync()
        assertAgree(first, second, listOf(entryKey) + plantKey, space)
        assertLaterKept(first, listOf(entryKey))
        assertLaterKept(second, listOf(entryKey))
        assertSaved(first, second, listOf(entryKey), "\"answer\":\"NotFound\"")

        val cleared = ShelfWrites(context(space, person.personId()), CollectionRole.Editor)
            .clearToday(plantKey.id, first.store.list(space, "stocktakeEntries"))
        second.write(cleared)
        second.sync()
        first.sync()
        assertAgree(first, second, listOf(entryKey) + keys(cleared) + plantKey, space)
        assertDeleted(first, entryKey)
        assertDeleted(second, entryKey)
    }

    @Test
    fun `a leaf is added, corrected and removed on both devices`() = runBlocking<Unit> {
        val person = person()
        val space = collectionSpace(person.ownCollection())
        val first = device(person)
        val ctx = context(space, person.personId())
        val plantKey = first.create(space, "plants", plant(newId(), "Leaf plant"))

        val added = LeafWrites(ctx, CollectionRole.Editor)
            .add(SubjectType.Plant, plantKey.id, Variegation.Medium, ctx.day(), "New leaf", emptyList())
        first.write(added)
        val leafKey = keys(added).last()

        first.sync()
        val second = device(person)
        second.sync()
        assertAgree(first, second, keys(added) + plantKey, space)

        markLater(second, keys(added))

        val corrected = LeafWrites(context(space, person.personId()), CollectionRole.Editor)
            .editLeaf(second.store.find(leafKey)!!, second.store.list(space, "timeline"),
                ctx.day(), Variegation.High, "Corrected note")
        second.write(corrected)
        second.sync()
        first.sync()
        assertAgree(first, second, keys(added) + keys(corrected) + plantKey, space)
        assertLaterKept(first, keys(added))
        assertLaterKept(second, keys(added))
        assertSaved(first, second, listOf(leafKey), "\"note\":\"Corrected note\"")

        val removed = LeafWrites(context(space, person.personId()), CollectionRole.Editor)
            .removeLeaf(first.store.find(leafKey), first.store.list(space, "timeline"))
        second.write(removed)
        second.sync()
        first.sync()
        assertAgree(first, second, keys(added) + keys(corrected) + keys(removed) + plantKey, space)
        assertDeleted(first, leafKey)
        assertDeleted(second, leafKey)
    }

    @Test
    fun `a name note is saved, corrected and deleted on both devices`() = runBlocking<Unit> {
        val person = person()
        val space = collectionSpace(person.ownCollection())
        val first = device(person)
        val ctx = context(space, person.personId())

        val saved = NameWrites.saveNote(emptyList(), CurrentNames(), NoteLevel.Genus,
            "Hoya", null, null, "Easy care", ctx, CollectionRole.Editor)
        first.write(saved)
        val noteKey = keys(saved).single()

        first.sync()
        val second = device(person)
        second.sync()
        assertAgree(first, second, keys(saved), space)

        markLater(second, keys(saved))

        val corrected = NameWrites.saveNote(second.store.list(space, "nameNotes"), CurrentNames(),
            NoteLevel.Genus, "Hoya", null, null, "Very easy care",
            context(space, person.personId()), CollectionRole.Editor)
        second.write(corrected)
        second.sync()
        first.sync()
        assertAgree(first, second, keys(saved) + keys(corrected), space)
        assertLaterKept(first, keys(saved))
        assertLaterKept(second, keys(saved))
        assertSaved(first, second, keys(saved), "Very easy care")

        val deleted = NameWrites.saveNote(first.store.list(space, "nameNotes"), CurrentNames(),
            NoteLevel.Genus, "Hoya", null, null, "",
            context(space, person.personId()), CollectionRole.Editor)
        second.write(deleted)
        second.sync()
        first.sync()
        assertAgree(first, second, keys(saved) + keys(corrected) + keys(deleted), space)
        assertDeleted(first, noteKey)
        assertDeleted(second, noteKey)
    }

    @Test
    fun `a saved view is saved, corrected and deleted on both devices`() = runBlocking<Unit> {
        val person = person()
        val space = collectionSpace(person.ownCollection())
        val first = device(person)
        val ctx = context(space, person.personId())

        val saved = SavedViewWrites.save(emptyList(), "Frost sensitive",
            ViewFilters(status = ViewStatus.Active), null, "Grid", null, null, false,
            ctx, CollectionRole.Editor)
        first.write(listOf(saved))
        val viewKey = keys(listOf(saved)).single()

        first.sync()
        val second = device(person)
        second.sync()
        assertAgree(first, second, listOf(viewKey), space)

        markLater(second, listOf(viewKey))

        val corrected = SavedViewWrites.save(second.store.list(space, "savedViews"), "Frost sensitive",
            ViewFilters(search = "Hoya"), null, "Table", null, null, false,
            context(space, person.personId()), CollectionRole.Editor)
        second.write(listOf(corrected))
        second.sync()
        first.sync()
        assertAgree(first, second, listOf(viewKey), space)
        assertLaterKept(first, listOf(viewKey))
        assertLaterKept(second, listOf(viewKey))
        assertSaved(first, second, listOf(viewKey), "Hoya")

        val deleted = SavedViewWrites.delete(first.store.list(space, "savedViews"), viewKey.id,
            context(space, person.personId()), CollectionRole.Editor)
        second.write(deleted)
        second.sync()
        first.sync()
        assertAgree(first, second, listOf(viewKey) + keys(deleted), space)
        assertDeleted(first, viewKey)
        assertDeleted(second, viewKey)
    }

    @Test
    fun `a tag is tidied from twelve plants on one device and a second tag on the other`() = runBlocking<Unit> {
        val person = person()
        val space = collectionSpace(person.ownCollection())
        val first = device(person)
        val ctx = context(space, person.personId())

        val plantKeys = (1..12).map { i ->
            first.create(space, "plants", taggedPlant(newId(), "Plant $i", """["Rare","Blue"]"""))
        }

        val tidied = TidyWrites.removeTag(first.store.list(space, "plants"),
            first.store.list(space, "savedViews"), first.store.list(space, "careIntervals"), "Rare",
            ctx, CollectionRole.Editor)
        assertTrue(tidied.removed)
        assertEquals(12, tidied.writes.size)
        first.write(tidied.writes)

        first.sync()
        val second = device(person)
        second.sync()
        assertAgree(first, second, plantKeys, space)
        for (key in plantKeys) assertEquals(tags("Blue"), parse(requireNotNull(second.json(key)))["tags"])

        markLater(second, plantKeys)

        val tidiedAgain = TidyWrites.removeTag(second.store.list(space, "plants"),
            second.store.list(space, "savedViews"), second.store.list(space, "careIntervals"), "Blue",
            context(space, person.personId()), CollectionRole.Editor)
        assertTrue(tidiedAgain.removed)
        assertEquals(12, tidiedAgain.writes.size)
        second.write(tidiedAgain.writes)
        second.sync()
        first.sync()
        assertAgree(first, second, plantKeys, space)
        assertLaterKept(first, plantKeys)
        assertLaterKept(second, plantKeys)
        for (key in plantKeys) assertEquals(tags(), parse(requireNotNull(first.json(key)))["tags"])
    }
}
