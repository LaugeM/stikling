package app.stikling.core.today

import app.stikling.core.settings.saveCachedSetting
import app.stikling.core.settings.saveSetting
import app.stikling.core.storage.RecordSpace
import app.stikling.core.storage.RecordStore
import app.stikling.core.sync.settingsReady
import kotlinx.datetime.toLocalDateTime

/** A device-only receipt belongs to a person across collections. It is not a pending sync record. */
interface LocalYearChoices {
    fun read(person: RecordSpace): Int?
    fun keep(person: RecordSpace, year: Int)
}

enum class YearChoiceWrite { None, Device, Settings }

private fun WriteContext.isSeason(year: Int) = TodayMemories.season(now.toLocalDateTime(zone).date, null) == year

/** No request on Hide. A missing personal row is not permission to invent one in a signed-in account. */
suspend fun RecordStore.hideSeason(context: WriteContext, year: Int, local: LocalYearChoices,
    current: () -> Boolean): YearChoiceWrite {
    if (!context.isSeason(year)) return YearChoiceWrite.None
    check(current())
    val changed = saveCachedSetting(context) { check(current()); hideYear(year) }
    if (changed != null) return if (changed) YearChoiceWrite.Settings else YearChoiceWrite.None
    return withPullLock {
        check(current())
        if (local.read(context.space) == year) YearChoiceWrite.None
        else {
            local.keep(context.space, year)
            YearChoiceWrite.Device
        }
    }
}

/** Retry a device-only choice on a visit/pull, using the normal protected personal settings write.
 * Null: keep the receipt. False: the current personal record already contained this season. Never
 * manufacture a record just because a previous pull was empty, or publish another person's or season's choice. */
suspend fun RecordStore.publishHiddenSeason(context: WriteContext, year: Int, local: LocalYearChoices,
    current: () -> Boolean, canRecheck: Boolean, recheck: suspend () -> Unit): Boolean? {
    fun stillOffered() = current() && local.read(context.space) == year
    if (!context.isSeason(year) || !stillOffered()) return null
    val known = saveCachedSetting(context) { check(stillOffered()); hideYear(year) }
    if (known != null) return known
    if (!canRecheck || !settingsReady(context.space)) return null
    return saveSetting(context, { check(stillOffered() && canRecheck); recheck() }) {
        check(stillOffered())
        hideYear(year)
    }
}
