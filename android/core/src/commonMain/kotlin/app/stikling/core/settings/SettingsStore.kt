package app.stikling.core.settings

import app.stikling.core.storage.webField
import app.stikling.core.storage.JsonEdit
import app.stikling.core.storage.JsonStep
import app.stikling.core.storage.MainSpaces
import app.stikling.core.storage.RawRecord
import app.stikling.core.storage.RecordSpace
import app.stikling.core.storage.RecordStore
import app.stikling.core.sync.latestSettings
import app.stikling.core.sync.settingsReady
import app.stikling.core.today.RecordWrite
import app.stikling.core.today.WriteContext
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.JsonNull

/**
 * Gives [use] the settings as they are stored now, with no pull in between. While signed in it fails
 * until the first pull is done. When that pull found no settings, [recheck] asks the server again first,
 * since another device may have made some, and throws when it can't.
 */
internal suspend fun <T> RecordStore.withSettings(
    person: RecordSpace, zone: TimeZone, recheck: (suspend () -> Unit)?, use: suspend (RawRecord?) -> T,
): T {
    check(settingsReady(person))
    if (person != MainSpaces.person && latestSettings(person, zone) == null) checkNotNull(recheck).invoke()
    return withPullLock { use(latestSettings(person, zone)) }
}

/**
 * Saves one choice in the person's own settings. False when the same choice was stored already, and then
 * nothing is written. Picking a value that is also the default is saved the first time, since it is a choice.
 */
suspend fun RecordStore.saveSetting(
    context: WriteContext, recheck: (suspend () -> Unit)?, change: SettingsWrites.() -> RecordWrite,
): Boolean = withSettings(context.space, context.zone, recheck) { stored -> saveChange(context, stored, change) }

/**
 * Like [saveSetting] for a value the app sets by itself, so a choice the person has made in [field] is left
 * alone. While signed in [recheck] fetches the newest settings from the server first, and throws when it can't.
 * Otherwise a choice made on another device would be missed, or an old copy here would get a newer stamp than it.
 */
suspend fun RecordStore.saveSettingUnlessChosen(
    context: WriteContext, recheck: (suspend () -> Unit)?, field: String, change: SettingsWrites.() -> RecordWrite,
): Boolean {
    check(settingsReady(context.space))
    if (context.space != MainSpaces.person) checkNotNull(recheck).invoke()
    return withPullLock {
        val stored = latestSettings(context.space, context.zone)
        val live = stored?.data?.takeIf { (it.webField("deletedAt") ?: JsonNull) == JsonNull }
        if ((live?.webField(field) ?: JsonNull) != JsonNull) false else saveChange(context, stored, change)
    }
}

/** Patch an already-known personal row under the pull lock, never ask the server or create a missing
 * signed-in row. Null means the caller must keep its choice on this device for now. */
internal suspend fun RecordStore.saveCachedSetting(
    context: WriteContext, change: SettingsWrites.() -> RecordWrite,
): Boolean? = withPullLock {
    if (!settingsReady(context.space)) return@withPullLock null
    val stored = latestSettings(context.space, context.zone)
    if (stored == null && context.space != MainSpaces.person) null else saveChange(context, stored, change)
}

private suspend fun RecordStore.saveChange(
    context: WriteContext, stored: RawRecord?, change: SettingsWrites.() -> RecordWrite,
): Boolean = when (val write = SettingsWrites(context, stored).change()) {
    is RecordWrite.New -> {
        saveLocal(listOf(write.record))
        true
    }
    is RecordWrite.Edit -> {
        val changed = write.edits.any { it.field?.lowercase() !in stamps }
        if (changed) checkNotNull(edit(write.key, write.edits))
        changed
    }
}

private val stamps = setOf("createdat", "updatedat")

private val JsonEdit.field get() = (path.singleOrNull() as? JsonStep.Field)?.name
