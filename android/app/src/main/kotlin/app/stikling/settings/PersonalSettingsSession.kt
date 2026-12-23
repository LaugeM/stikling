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
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime

internal enum class PersonalSetting {
    Lengths, Temperatures, PhotoReminder, GoodMonthsLine, StocktakeReminder, PromisesOnToday, WateringReminder, OuterPot,
    DailyRound, RoundDays, PotWarning, CleanWeeks, QuarantineLength, QuarantineNewPlants, EasyDay,
}

/** The last choice that wasn't saved. [typed] is what stood in the box, so it can be tried again. */
@Immutable
internal data class SettingTrouble(val setting: PersonalSetting, val needsSync: Boolean, val typed: String? = null)

@Immutable
internal data class PersonalSettingsUi(
    /** What is stored, and never a choice that is still being saved. Null until it is read. */
    val page: SyncedSettingsPage? = null,
    val unreadable: Boolean = false,
    val trouble: SettingTrouble? = null,
    /** Goes up each time the pot warning is saved, so the box knows that it can let go of what was typed. */
    val potSaves: Int = 0,
)

/**
 * The settings that follow the person. They belong to whoever is signed in and not to the collection, so a viewer and a
 * helper change their own too.
 */
internal class PersonalSettingsSession(
    private val active: ActiveRecords,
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

    suspend fun load() = changes.withLock {
        val page = read()
        mutableState.update { it.copy(page = page, unreadable = page == null) }
    }

    /** Saves what [change] picks. It gets the day of the tap. */
    suspend fun choose(setting: PersonalSetting, typed: String? = null, change: SettingsWrites.(LocalDate) -> RecordWrite) {
        val context = context()
        val today = context.now.toLocalDateTime(context.zone).date
        changes.withLock {
            if (!isCurrent()) return
            val trouble = try {
                if (openStore().saveSetting(context, recheck) { change(today) }) saved(setting)
                null
            } catch (_: SettingsUnavailableException) {
                SettingTrouble(setting, needsSync = true, typed)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                failed(e)
                SettingTrouble(setting, needsSync = false, typed)
            }
            // All at once, so a box never lets go of what was typed while the page still has the old value
            val page = read()
            mutableState.update {
                it.copy(
                    page = page, unreadable = page == null, trouble = trouble,
                    potSaves = if (trouble == null && setting == PersonalSetting.PotWarning) it.potSaves + 1 else it.potSaves,
                )
            }
        }
    }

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
