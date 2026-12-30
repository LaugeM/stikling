package app.stikling.watering

import app.stikling.ActiveRecords
import app.stikling.core.settings.WaterCheck
import app.stikling.core.settings.saveSetting
import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.ReadRecords
import app.stikling.core.storage.RecordStore
import app.stikling.core.sync.CollectionRole
import app.stikling.core.today.RecordWrite
import app.stikling.core.today.WriteContext
import app.stikling.core.watering.WaterBook
import app.stikling.core.watering.WaterCard
import app.stikling.core.watering.WaterPassRecords
import app.stikling.core.watering.WaterTap
import app.stikling.core.watering.WaterVisit
import app.stikling.storage.saveWrites
import kotlin.time.Clock
import kotlinx.datetime.TimeZone

internal class WaterRecords(
    private val store: RecordStore, private val owner: ActiveRecords, kept: ReadRecords, language: String,
    private val current: () -> Boolean, private val saved: () -> Unit, private val recheck: suspend () -> Unit,
) {
    private val records = WaterPassRecords(store, owner.space, owner.person, owner.personId,
        owner.role ?: CollectionRole.Editor, kept, language)
    private fun allowed() = owner.canLog && current()
    fun day() = records.day()
    fun mayEdit(raw: RawRecord?) = records.mayEdit(raw)
    suspend fun read() = store.withPullLock { check(allowed()); records.read() }

    suspend fun chooseCheck(method: WaterCheck) {
        val ctx = WriteContext(owner.person, Clock.System.now(), TimeZone.currentSystemDefault(), owner.personId) { error("Settings have a fixed id") }
        if (store.saveSetting(ctx, recheck) { check(allowed()); setWaterCheck(method) }) saved()
    }

    suspend fun tap(book: WaterBook, card: WaterCard, visit: WaterVisit, tap: WaterTap) =
        store.saveWrites(::allowed, saved) { records.plan(book, card, visit, tap) }

    suspend fun after(book: WaterBook, writes: List<RecordWrite>) = store.withPullLock { check(allowed()); records.after(book, writes) }
}
