package app.stikling.livesync

import app.stikling.core.storage.RecordKey
import app.stikling.core.storage.RecordSpace
import app.stikling.core.sync.SyncRecord
import app.stikling.core.sync.SyncRules
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import kotlinx.datetime.TimeZone

class ConflictTest : LiveTest() {
    /** Two devices of one person that both have the same plant. */
    private inner class Shared(val person: Person, val space: RecordSpace, val first: Device, val second: Device, val key: RecordKey)

    private suspend fun shared(): Shared {
        val person = person()
        val space = collectionSpace(person.ownCollection())
        val first = device(person)
        val key = first.create(space, "plants", plant(newId(), "Start"))
        first.sync()
        val second = device(person)
        second.sync()
        return Shared(person, space, first, second, key)
    }

    private suspend fun Shared.assertEverywhere(json: String) {
        assertEquals(json, first.json(key))
        assertEquals(json, second.json(key))
        assertContains(person.serverPage(space.id), """"data":$json,"createdBy":""")
        assertEquals(emptyList(), first.pendingIds(space))
        assertEquals(emptyList(), second.pendingIds(space))
    }

    @Test
    fun `the newer of two offline edits wins whichever device syncs first`() = runBlocking<Unit> {
        for (olderSyncsFirst in listOf(true, false)) {
            with(shared()) {
                first.edit(key, "nickname" to "Older", "updatedAt" to minute(10))
                val newer = second.edit(key, "nickname" to "Newer", "updatedAt" to minute(20))

                val order = if (olderSyncsFirst) listOf(first, second) else listOf(second, first)
                for (device in order + order.first()) device.sync()

                assertEverywhere(newer)
            }
        }
    }

    @Test
    fun `two edits from the same moment end the same on the server and both devices`() = runBlocking<Unit> {
        for (winnerSyncsFirst in listOf(true, false)) {
            with(shared()) {
                // Sorted as C# writes them, é is \u00E9 and sorts before z. By code unit it would not.
                val winner = first.edit(key, "nickname" to "zebra", "updatedAt" to minute(10))
                val loser = second.edit(key, "nickname" to "élan", "updatedAt" to minute(10))
                assertTrue(SyncRules.replaces(winner, loser, TimeZone.UTC))
                assertFalse(SyncRules.replaces(loser, winner, TimeZone.UTC))

                val order = if (winnerSyncsFirst) listOf(first, second) else listOf(second, first)
                for (device in order + order.first()) device.sync()

                assertEverywhere(winner)
                // The server's own decision, for a device that sends the other one without pulling.
                val answer = first.server.push(space.id, listOf(SyncRecord("plants", loser)))
                assertEquals(listOf(winner), answer.newer.map { it.data })
                assertEquals(emptyList(), answer.refused)
                assertContains(person.serverPage(space.id), """"data":$winner,"createdBy":""")
            }
        }
    }

    @Test
    fun `a deletion stays when another device has an older edit waiting`() = runBlocking<Unit> {
        for (deletionSyncsFirst in listOf(true, false)) {
            with(shared()) {
                second.edit(key, "nickname" to "Edited offline", "updatedAt" to minute(10))
                first.edit(key, "deletedAt" to minute(20), "updatedAt" to minute(20))

                val order = if (deletionSyncsFirst) listOf(first, second) else listOf(second, first)
                for (device in order + order.first()) device.sync()
                assertDeleted()

                // Another round brings nothing back.
                for (device in order + order) device.sync()
                assertDeleted()

                val third = device(person)
                third.sync()
                assertEquals(text(minute(20)), third.fields(key)["deletedAt"])
                assertEquals(null, third.fields(key)["nickname"])
            }
        }
    }

    private suspend fun Shared.assertDeleted() {
        for (device in listOf(first, second)) {
            assertEquals(text(minute(20)), device.fields(key)["deletedAt"])
            assertEquals(text(minute(20)), device.fields(key)["updatedAt"])
            assertEquals(emptyList(), device.pendingIds(space))
        }
        val kept = requireNotNull(person.serverRecord(space.id, "plants", key.id))
        assertEquals(setOf("id", "createdAt", "updatedAt", "deletedAt"), kept.keys)
        assertEquals(text(minute(20)), kept["deletedAt"])
    }
}
