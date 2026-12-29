package app.stikling.livesync

import app.stikling.core.storage.RecordKey
import app.stikling.core.storage.RecordSpace
import app.stikling.core.sync.CollectionRole
import app.stikling.core.sync.HelperSync
import app.stikling.core.sync.SyncRecord
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking

class SharingTest : LiveTest() {
    /** An owner with one plant and a helper who has joined and synced. */
    private inner class Shared(
        val owner: Person,
        val helper: Person,
        val helperId: String,
        val space: RecordSpace,
        val ownerDevice: Device,
        val helperDevice: Device,
        val plantKey: RecordKey,
        val plantJson: String,
    )

    private suspend fun shared(): Shared {
        val owner = person()
        owner.setName("Owner")
        val space = collectionSpace(owner.ownCollection())
        val ownerDevice = device(owner)
        val plantJson = plant(newId(), "Shared plant")
        val plantKey = ownerDevice.create(space, "plants", plantJson)
        ownerDevice.sync()

        val helper = person()
        val helperId = helper.personId()
        helper.setName("Helper")
        helper.accept(owner.inviteHelper(space.id))
        val helperDevice = device(helper)
        helperDevice.sync()
        assertEquals(plantJson, helperDevice.json(plantKey))
        return Shared(owner, helper, helperId, space, ownerDevice, helperDevice, plantKey, plantJson)
    }

    @Test
    fun `a helper sends what they may and the rest is refused`() = runBlocking<Unit> {
        with(shared()) {
            val log = careLog(newId(), plantKey.id, helperId)
            val logKey = helperDevice.create(space, "careLogs", log)
            val edited = helperDevice.edit(plantKey, "nickname" to "Renamed by the helper", "updatedAt" to minute(10))

            val result = helperDevice.sync().collections.getValue(space.id)

            assertEquals(1, result.sent)
            assertEquals(1, result.blocked)
            assertEquals(listOf(plantKey.id), helperDevice.pendingIds(space))
            // The device keeps what was typed, but the server and the owner don't get it.
            assertEquals(edited, helperDevice.json(plantKey))
            assertContains(owner.serverPage(space.id), """"data":$plantJson,"createdBy":""")
            ownerDevice.sync()
            assertEquals(plantJson, ownerDevice.json(plantKey))
            assertEquals(log, ownerDevice.json(logKey))

            val answer = helperDevice.server.push(space.id, listOf(SyncRecord("plants", edited)))
            val refused = answer.refused.single()
            assertEquals(0, refused.index)
            assertTrue(HelperSync.isHelperReason(refused.reason), refused.reason)
            assertContains(owner.serverPage(space.id), """"data":$plantJson,"createdBy":""")
        }
    }

    @Test
    fun `a collection the helper is removed from stays on the device and nothing more is sent`() = runBlocking<Unit> {
        with(shared()) {
            val logKey = helperDevice.create(space, "careLogs", careLog(newId(), plantKey.id, helperId))
            owner.removeMember(space.id, helperId)

            repeat(2) {
                helper.requests.clear()
                val run = helperDevice.sync()

                assertNull(run.collections[space.id])
                assertFalse(helper.requests.any { space.id in it }, helper.requests.toString())
                val kept = helperDevice.store.directory(helperId)!!.collections.single { it.id == space.id }
                assertTrue(kept.gone)
                assertEquals(CollectionRole.Viewer, kept.role)
                assertEquals(plantJson, helperDevice.json(plantKey))
                assertNotNull(helperDevice.json(logKey))
                assertEquals(listOf(logKey.id), helperDevice.pendingIds(space))
            }
            assertNull(owner.serverRecord(space.id, "careLogs", logKey.id))
        }
    }
}
