package app.stikling.livesync

import app.stikling.core.model.Weekday
import app.stikling.core.settings.Frost
import app.stikling.core.settings.saveSetting
import app.stikling.core.storage.MainSpaces
import app.stikling.core.storage.RecordKey
import app.stikling.core.storage.RecordSpace
import app.stikling.core.storage.adoptSettings
import app.stikling.core.sync.SyncEngine
import app.stikling.core.today.WriteContext
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Clock
import kotlinx.coroutines.runBlocking
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonPrimitive

class RoundTripTest : LiveTest() {
    @Test
    fun `records of several kinds reach a second device as they were written`() = runBlocking<Unit> {
        val person = person()
        val first = device(person)
        val space = collectionSpace(person.ownCollection())
        val plantId = newId()
        val written: Map<RecordKey, String> = listOf(
            "plants" to plant(plantId, "Big Monstera"),
            "propagations" to propagation(newId(), plantId),
            "places" to room(newId()),
            "careLogs" to careLog(newId(), plantId, person.personId()),
            "timeline" to note(newId(), plantId, person.personId()),
        ).associate { (kind, json) -> first.create(space, kind, json) to json }

        val sent = first.sync().collections.getValue(space.id)
        val second = device(person)
        val received = second.sync().collections.getValue(space.id)

        assertEquals(written.size, sent.sent)
        assertEquals(written.size, received.received)
        for ((key, json) in written) {
            assertEquals(json, second.json(key), key.kind)
            assertEquals(json, first.json(key), key.kind)
        }
        assertEquals(emptyList(), first.pendingIds(space))
        assertEquals(emptyList(), second.pendingIds(space))
    }

    @Test
    fun `a record the app has no screen for keeps its exact text`() = runBlocking<Unit> {
        val person = person()
        val first = device(person)
        val space = collectionSpace(person.ownCollection())
        // Unknown fields at both levels, keys out of order, numbers that a Double would change,
        // escapes that JSON needs, and letters outside ASCII.
        val order = """{"updatedAt":"${minute(0)}","zFromANewerVersion":{"b":[1,2.50,{"y":null,"x":"nested"}],""" +
            """"a":1.50},"id":"${newId()}","createdAt":"${minute(0)}","deletedAt":null,"sellerName":"Æblehaven",""" +
            """"orderedOn":"2026-12-01","shipping":1.50,"big":123456789012345678901234567890,"tiny":1E-7,""" +
            """"minus":-0.0,"notes":"Linje et\nLinje to\t\"citat\" \\ <&> 'ø' ✓ 日本"}"""
        val key = first.create(space, "orders", order)

        first.sync()
        val second = device(person)
        second.sync()

        assertEquals(order, second.json(key))
        assertEquals(order, first.json(key))
        assertContains(person.serverPage(space.id), """{"kind":"orders","data":$order,"createdBy":""")
    }

    // The API keeps the text it was sent and answers a pull with that same text (PulledPage), so spacing,
    // needless escapes and emoji come back as they were written.
    private fun otherForms(id: String) =
        """{"id":"$id","createdAt":"${minute(0)}","updatedAt":"${minute(0)}", "escaped":"a\u00e9 \/ \u0041","emoji":"🌱"}"""

    @Test
    fun `a record written in other JSON forms arrives as it was written`() = runBlocking<Unit> {
        val person = person()
        val first = device(person)
        val space = collectionSpace(person.ownCollection())
        val order = otherForms(newId())
        val key = first.create(space, "orders", order)

        first.sync()
        val second = device(person)
        second.sync()
        first.sync()

        assertEquals(parse(order), second.fields(key))
        assertEquals(order, second.json(key))
        assertEquals(order, first.json(key))
    }

    @Test
    fun `settings go to a second device and an edit there comes back`() = runBlocking<Unit> {
        val person = person()
        val first = device(person)
        val space = personSpace(person.personId())
        val settings = """{"id":"5e7a1c40-3b2d-4f86-9a17-6d0c8e2b4f51","createdAt":"${minute(0)}",""" +
            """"updatedAt":"${minute(0)}","deletedAt":null,"theme":"System","language":"da","photoReminder":true,""" +
            """"fromANewerVersion":"a\u00e9 🌱"}"""
        val key = first.create(space, "settings", settings)
        first.sync()

        val second = device(person)
        second.sync()
        assertEquals(settings, second.json(key))

        val edited = second.edit(key, "theme" to "Dark", "updatedAt" to minute(10))
        second.sync()
        first.sync()

        assertEquals("Dark", first.fields(key)["theme"]?.jsonPrimitive?.content)
        assertEquals(parse(edited), first.fields(key))
        assertEquals(emptyList(), first.pendingIds(space))
        assertEquals(emptyList(), second.pendingIds(space))
    }

    @Test
    fun `an easy day goes to another device and can be cleared there without losing other settings`() = runBlocking<Unit> {
        val person = person()
        val space = personSpace(person.personId())
        val first = device(person)
        val second = device(person)
        val key = first.create(space, "settings", """{"id":"5e7a1c40-3b2d-4f86-9a17-6d0c8e2b4f51","createdAt":"${minute(0)}",
            "updatedAt":"${minute(0)}","deletedAt":null,"theme":"Dark","future":{"keep":true}}""")
        first.sync()
        second.sync()
        val original = first.fields(key) - "updatedAt"
        fun context() = WriteContext(space, Clock.System.now(), TimeZone.UTC, space.id) { error("Settings have an id already.") }
        val day = LocalDate(2026, 12, 17)
        assertTrue(first.store.saveSetting(context(), null) { setEasyDay(day) })
        first.sync()
        second.sync()
        assertEquals(original + ("easyDay" to JsonPrimitive(day.toString())), second.fields(key) - "updatedAt")

        assertTrue(second.store.saveSetting(context(), null) { setEasyDay(null) })
        second.sync()
        first.sync()
        assertEquals(original + ("easyDay" to JsonNull), first.fields(key) - "updatedAt")
        for (device in listOf(first, second)) assertEquals(emptyList(), device.pendingIds(space))
    }

    @Test
    fun `a default picked signed out stays at sign-in and a setting picked signed in reaches the other device`() = runBlocking<Unit> {
        val person = person()
        val space = personSpace(person.personId())
        val first = device(person)
        val key = first.create(space, "settings", """{"id":"5e7a1c40-3b2d-4f86-9a17-6d0c8e2b4f51","createdAt":"${minute(0)}",""" +
            """"updatedAt":"${minute(0)}","deletedAt":null,"dailyRound":true,"cleanWeeks":8,"roundDays":["Monday",7]}""")
        first.sync()

        val second = device(person)
        fun context(space: RecordSpace, personId: String?) =
            WriteContext(space, Clock.System.now(), TimeZone.UTC, personId) { error("Settings have an id already.") }
        assertTrue(second.store.saveSetting(context(MainSpaces.person, null), null) { setDailyRound(false) })
        // What a sign-in does before the first sync
        val engine = SyncEngine(second.store, second.server, TimeZone.UTC, now = { Clock.System.now() })
        assertEquals(1, engine.pullSettings(space))
        assertEquals(0, second.store.adoptSettings(space, TimeZone.UTC, Clock.System.now()))
        second.sync()
        first.sync()
        for (device in listOf(first, second)) {
            assertEquals(JsonPrimitive(false), device.fields(key)["dailyRound"])
            assertEquals(JsonPrimitive(8), device.fields(key)["cleanWeeks"])
        }

        assertTrue(first.store.saveSetting(context(space, space.id), { error("There are settings.") }) { setRoundDay(Weekday.Friday, true) })
        assertTrue(first.store.saveSetting(context(space, space.id), { error("There are settings.") }) { setLatitude(-33.87) })
        assertTrue(first.store.saveSetting(context(space, space.id), { error("There are settings.") }) { setFrostMonth(Frost.First, 10) })
        first.sync()
        second.sync()
        for (device in listOf(first, second)) {
            assertEquals(listOf(JsonPrimitive("Monday"), JsonPrimitive("Friday"), JsonPrimitive(7)), device.fields(key)["roundDays"]?.jsonArray?.toList())
            assertEquals(JsonPrimitive(-33.87), device.fields(key)["latitude"])
            assertEquals(JsonPrimitive("10-01"), device.fields(key)["firstFrost"])
            assertEquals(emptyList(), device.pendingIds(space))
        }
    }
}
