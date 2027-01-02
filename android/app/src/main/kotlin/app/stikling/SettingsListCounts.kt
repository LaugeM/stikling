package app.stikling

import androidx.annotation.StringRes
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import app.stikling.core.model.Place
import app.stikling.core.model.RecordReader
import app.stikling.core.storage.RecordStore
import app.stikling.core.storage.isDeleted
import app.stikling.core.tags.TagsPageLoader
import app.stikling.core.today.Places
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.datetime.TimeZone

internal data class SettingsListCounts(val rooms: Int? = null, val tags: Int? = null,
    val care: Int? = null, val measure: Int? = null, val intervals: Int? = null, val fields: Int? = null)

/** A broken list does not invent a zero or hide the links to the other lists. Nothing is written. */
internal suspend fun settingsListCounts(store: RecordStore, view: CollectionView, language: String, zone: TimeZone): SettingsListCounts {
    suspend fun count(read: suspend () -> Int): Int? = try { read() }
        catch (e: CancellationException) { throw e } catch (_: Exception) { null }
    suspend fun live(kind: String) = count { store.list(view.space, kind).count { !it.isDeleted() } }
    val reader = RecordReader(zone)
    val rooms = count { Places(store.list(view.space, "places").mapNotNull { reader.decode<Place>(it.data, keepMerges = true) }).currentRooms.size }
    val tags = count { TagsPageLoader.read(store.list(view.space, "plants"), zone, language).tags.size }
    return SettingsListCounts(rooms, tags, live("ownCareKinds"), live("ownMeasureKinds"), live("careIntervals"), live("ownFields"))
}

@Composable
internal fun rememberSettingsCounts(view: CollectionView, active: ActiveRecords?): SettingsListCounts {
    val app = LocalContext.current.applicationContext as StiklingApplication
    val language = stringResource(R.string.today_language)
    return key(view, active, language) {
        val counts by produceState(SettingsListCounts(), view, active, language) {
            if (active?.canEdit == true && view.space == active.space) {
                value = withContext(Dispatchers.IO) {
                    try { settingsListCounts(app.records.open(), view, language, TimeZone.currentSystemDefault()) }
                    catch (e: CancellationException) { throw e } catch (_: Exception) { SettingsListCounts() }
                }
            }
        }
        counts
    }
}

internal enum class SettingCountLabel(@StringRes val one: Int, @StringRes val other: Int, @StringRes val none: Int? = null) {
    Room(R.string.settings_count_room_one, R.string.settings_count_room_other),
    Tag(R.string.settings_count_tag_one, R.string.settings_count_tag_other),
    OwnCare(R.string.settings_count_care, R.string.settings_count_care, R.string.settings_count_care_none),
    OwnMeasure(R.string.settings_count_measure, R.string.settings_count_measure, R.string.settings_count_measure_none),
    Interval(R.string.settings_count_interval_one, R.string.settings_count_interval_other, R.string.settings_count_interval_none),
    Field(R.string.settings_count_field_one, R.string.settings_count_field_other, R.string.settings_count_field_none),
}

@Composable
internal fun countDetail(count: Int?, label: SettingCountLabel): String? {
    if (count == null) return null
    if (count == 0 && label.none != null) return stringResource(label.none)
    return stringResource(if (count == 1) label.one else label.other, count)
}
