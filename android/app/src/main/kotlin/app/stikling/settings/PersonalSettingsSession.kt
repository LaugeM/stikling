package app.stikling.settings

import androidx.compose.runtime.Immutable
import app.stikling.ActiveRecords
import app.stikling.SettingsUnavailableException
import app.stikling.core.settings.SettingsWrites
import app.stikling.core.settings.SyncedSettingsLoader
import app.stikling.core.settings.SyncedSettingsPage
import app.stikling.core.settings.saveSetting
import app.stikling.core.storage.RecordStore
import app.stikling.core.today.RecordWrite
import app.stikling.core.today.WriteContext
import kotlin.coroutines.cancellation.CancellationException
import kotlin.time.Clock
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.getAndUpdate
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime

internal enum class PersonalSetting {
    HighContrast, ReduceMotion, LargeButtons, Language, EverydayNames, Dates, Clock, RecentChangesDays,
    ThemeMode, TextSize, Lengths, Temperatures, PhotoReminder, GoodMonthsLine, StocktakeReminder, PromisesOnToday, WateringReminder, OuterPot,
    KeepScreenOn, DailyRound, RoundDays, Latitude, FirstFrost, LastFrost, PotWarning, CleanWeeks, QuarantineLength, QuarantineNewPlants, EasyDay,
}

/** A choice that wasn't saved. [typed] is the value that stood in a box, as it is stored, so it can be tried again. */
@Immutable
internal data class SettingTrouble(val needsSync: Boolean, val typed: String? = null)

@Immutable
internal data class PersonalSettingsUi(
    /** What is stored, and never a choice that is still being saved. Null until it is read. */
    val page: SyncedSettingsPage? = null,
    val unreadable: Boolean = false,
    val savingEasyDay: Boolean = false,
    /** Kept until the same setting is saved, whatever else is saved in the meantime. */
    val troubles: Map<PersonalSetting, SettingTrouble> = emptyMap(),
    /** Goes up each time a setting is saved, so its box knows that it can let go of what was typed. */
    val saves: Map<PersonalSetting, Int> = emptyMap(),
)

/**
 * The settings that follow the person. They belong to whoever is signed in and not to the collection, so a viewer and a
 * helper change their own too.
 */
internal class PersonalSettingsSession(
    private var active: ActiveRecords,
    private val openStore: suspend () -> RecordStore,
    private val recheck: suspend () -> Unit,
    private val isCurrent: () -> Boolean,
    private val saved: suspend (PersonalSetting) -> Unit,
    private val clock: Clock = Clock.System,
    private val zone: () -> TimeZone = { TimeZone.currentSystemDefault() },
    private val failed: (Exception) -> Unit = {},
) {
    private val mutableState = MutableStateFlow(PersonalSettingsUi())
    val state: StateFlow<PersonalSettingsUi> = mutableState.asStateFlow()

    // One at a time in the order they were made, so a slow save can't undo a later one
    private val changes = Mutex()

    /** Reads the settings, as the page is in the collection of [next]. It belongs to the same sign-in. */
    suspend fun load(next: ActiveRecords = active) = changes.withLock {
        active = next
        val page = read()
        mutableState.update { it.copy(page = page, unreadable = page == null) }
    }

    /** Saves what [change] picks. It gets the day of the tap. */
    suspend fun choose(setting: PersonalSetting, typed: String? = null, change: SettingsWrites.(LocalDate) -> RecordWrite) {
        if (setting != PersonalSetting.EasyDay) return save(setting, typed, change)
        // A second tap before Today changes must not queue another save.
        if (mutableState.getAndUpdate { it.copy(savingEasyDay = true) }.savingEasyDay) return
        try {
            save(setting, typed, change)
        } finally {
            mutableState.update { it.copy(savingEasyDay = false) }
        }
    }

    private suspend fun save(setting: PersonalSetting, typed: String?, change: SettingsWrites.(LocalDate) -> RecordWrite) {
        val context = context()
        val today = context.now.toLocalDateTime(context.zone).date
        changes.withLock {
            if (!isCurrent()) return
            val trouble = try {
                if (openStore().saveSetting(context, recheck) { change(today) }) saved(setting)
                null
            } catch (_: SettingsUnavailableException) {
                SettingTrouble(needsSync = true, typed)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                failed(e)
                SettingTrouble(needsSync = false, typed)
            }
            // All at once, so a box never lets go of what was typed while the page still has the old value
            val page = read()
            mutableState.update {
                it.copy(
                    page = page, unreadable = page == null,
                    troubles = if (trouble == null) it.troubles - setting else it.troubles + (setting to trouble),
                    saves = if (trouble == null) it.saves + (setting to (it.saves[setting] ?: 0) + 1) else it.saves,
                )
            }
        }
    }

    /** The person gave up a choice that wasn't saved, so the page is about what is stored again. */
    fun forget(setting: PersonalSetting) = mutableState.update { it.copy(troubles = it.troubles - setting) }

    private suspend fun read(): SyncedSettingsPage? = try {
        SyncedSettingsLoader(openStore(), active.space, context()).load()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        failed(e)
        null
    }

    private fun context() =
        WriteContext(active.person, clock.now(), zone(), active.personId) { error("The settings have an id already.") }
}
