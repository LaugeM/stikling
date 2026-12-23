package app.stikling.livesync

import app.stikling.core.care.AwayKind
import app.stikling.core.care.AwayWrites
import app.stikling.core.care.CareKind
import app.stikling.core.model.Pest
import app.stikling.core.model.PestCaseStatus
import app.stikling.core.model.PestScope
import app.stikling.core.storage.RecordKey
import app.stikling.core.storage.RecordSpace
import app.stikling.core.sync.CollectionRole
import app.stikling.core.today.CaseForm
import app.stikling.core.today.CaseWrites
import app.stikling.core.today.PlantCareEntry
import app.stikling.core.today.PlantCareWrites
import app.stikling.core.today.PlantLogWrites
import app.stikling.core.today.RecordWrite
import app.stikling.core.today.WriteContext
import kotlinx.coroutines.runBlocking
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.time.Clock
import kotlin.time.Duration.Companion.seconds

/** The app's write rules used by a helper in someone else's collection. */
class HelperWritesTest : LiveTest() {

    /** An owner with one plant and a helper who has joined and synced. */
    private inner class Shared(
        val owner: Person,
        val helper: Person,
        val helperId: String,
        val space: RecordSpace,
        val ownerDevice: Device,
        val helperDevice: Device,
        val plantKey: RecordKey,
    )

    private suspend fun shared(): Shared {
        val owner = person()
        owner.setName("Owner")
        val space = collectionSpace(owner.ownCollection())
        val ownerDevice = device(owner)
        val plantKey = ownerDevice.create(space, "plants", plant(newId(), "Shared plant"))
        ownerDevice.sync()

        val helper = person()
        val helperId = helper.personId()
        helper.setName("Helper")
        helper.accept(owner.inviteHelper(space.id))
        val helperDevice = device(helper)
        helperDevice.sync()
        assertEquals(ownerDevice.json(plantKey), helperDevice.json(plantKey))
        return Shared(owner, helper, helperId, space, ownerDevice, helperDevice, plantKey)
    }

    private fun context(space: RecordSpace, personId: String): WriteContext =
        WriteContext(space, Clock.System.now() - 30.seconds, TimeZone.UTC, personId) { newId() }

    private fun keys(writes: List<RecordWrite>): List<RecordKey> = writes.map {
        when (it) {
            is RecordWrite.New -> it.record.key
            is RecordWrite.Edit -> it.key
        }
    }

    @Test
    fun `a helper logs care and writes a note with the app's rules and both reach the owner`() = runBlocking<Unit> {
        with(shared()) {
            val ctx = context(space, helperId)
            val day = ctx.now.toLocalDateTime(ctx.zone).date
            val care = PlantCareWrites(ctx, CollectionRole.Helper, listOf(helperDevice.store.find(plantKey)!!))
                .log(plantKey.id, PlantCareEntry(day, CareKind.Watered))
            val note = PlantLogWrites(ctx, CollectionRole.Helper).addNote(listOf(plantKey.id), "A note from the helper")
            helperDevice.write(care + note)

            helperDevice.sync()
            ownerDevice.sync()

            for (key in keys(care + note)) {
                assertEquals(helperDevice.json(key), ownerDevice.json(key), "$key")
            }
            assertEquals(emptyList(), helperDevice.pendingIds(space))
            assertEquals(emptyList(), ownerDevice.pendingIds(space))
        }
    }

    @Test
    fun `rules a helper may not use throw before anything is saved`() = runBlocking<Unit> {
        with(shared()) {
            val ctx = context(space, helperId)
            val day = ctx.now.toLocalDateTime(ctx.zone).date
            val before = helperDevice.pendingIds(space)

            assertFailsWith<IllegalArgumentException> {
                AwayWrites.create(day, LocalDate.fromEpochDays(day.toEpochDays() + 4), AwayKind.Away, ctx, CollectionRole.Helper)
            }
            assertFailsWith<IllegalArgumentException> {
                CaseWrites.openCase(ctx, CollectionRole.Helper,
                    CaseForm(Pest.SpiderMites, day, PestCaseStatus.Active, null, PestScope.Everywhere, null,
                        emptyList(), listOf(plantKey.id), 4, null),
                    setOf(plantKey.id))
            }

            assertEquals(before, helperDevice.pendingIds(space))
            assertEquals(emptyList(), helperDevice.store.list(space, "awayStretches"))
            assertEquals(emptyList(), helperDevice.store.list(space, "pestCases"))

            helperDevice.sync()
            ownerDevice.sync()
            assertEquals(emptyList(), ownerDevice.store.list(space, "awayStretches"))
            assertEquals(emptyList(), ownerDevice.store.list(space, "pestCases"))
        }
    }
}
