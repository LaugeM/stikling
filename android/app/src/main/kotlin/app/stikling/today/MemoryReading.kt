package app.stikling.today

import android.content.res.Resources
import android.util.Log
import androidx.compose.runtime.Immutable
import app.stikling.ActiveRecords
import app.stikling.R
import app.stikling.core.model.Photo
import app.stikling.core.stats.PlantStatsLoader
import app.stikling.core.stats.YearCardFormat
import app.stikling.core.stats.YearCardWords
import app.stikling.core.stats.YearPhoto
import app.stikling.core.stats.titleWords
import app.stikling.core.stats.yearPhotoFrame
import kotlinx.serialization.json.JsonObject
import app.stikling.core.storage.RecordStore
import app.stikling.core.today.AnniversaryWindow
import app.stikling.core.today.MemoryAge
import app.stikling.core.today.TodayData
import app.stikling.core.today.TodayMemories
import app.stikling.core.today.TodaySections
import app.stikling.core.today.photoAge
import app.stikling.core.today.memoryDay
import app.stikling.numbers.AndroidYearWords
import app.stikling.numbers.YearArtwork
import app.stikling.plants.DiaryText
import app.stikling.week.WeekDateKind
import app.stikling.week.weekDate
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.datetime.TimeZone

@Immutable
data class MemoryPicture(val id: String, val date: String, val caption: String, val alt: String, val frame: YearPhoto)
@Immutable
data class MemoryPair(val plantId: String, val name: String, val heading: String, val before: MemoryPicture, val after: MemoryPicture)
@Immutable
data class AnniversaryName(val window: AnniversaryWindow, val name: String, val years: String)
@Immutable
data class YearPromotion(val season: Int, val title: YearCardWords, val photo: YearPhoto?)
@Immutable
data class TodayLookBack(
    val memory: MemoryPair?, val anniversaries: List<AnniversaryName>, val year: YearPromotion?,
)

internal fun YearPromotion.artwork() = YearArtwork(title, listOfNotNull(photo), YearCardFormat.Story)

internal fun MemoryPair.artwork() = YearArtwork(
    YearCardWords("before-after", name, null, emptyList(), heading, heading = heading, before = before.caption, after = after.caption),
    listOf(before.frame, after.frame), YearCardFormat.Square,
)

private fun Resources.age(age: MemoryAge): String {
    val days = age.days
    if (days == 0) return getString(R.string.memory_first_day)
    if (days != null) return getQuantityString(R.plurals.memory_age_days, days, days)
    val years = age.months / 12
    val months = age.months % 12
    return when {
        years == 0 -> getString(R.string.memory_months, months)
        months == 0 -> getString(R.string.memory_age_years, years)
        else -> getString(R.string.memory_years_months, years, months)
    }
}

/** Reuse the year screen's deck, picked photos and title. Do not query it outside the season. */
internal suspend fun readLookBack(
    store: RecordStore, owner: ActiveRecords, data: TodayData, sections: TodaySections, resources: Resources, language: String, zone: TimeZone,
): TodayLookBack? {
    if (sections.isEasyDay) return null
    val today = sections.day
    val names = SubjectNames(resources)
    val memory = TodayMemories.pick(data.plants, data.photos, today, zone, language)?.let { pick ->
        val name = names.plant(pick.plant).text
        fun picture(photo: Photo): MemoryPicture {
            val day = photo.memoryDay(zone)
            val date = weekDate(day, WeekDateKind.DayYear, data.settings.dateStyle, resources.getString(R.string.today_format_date), language)
            val age = photoAge(pick.plant.acquiredOn, day)?.let { resources.age(it) }
            return MemoryPicture(photo.id, date, listOfNotNull(date, age).joinToString(" · "),
                photo.description?.takeIf { it.isNotBlank() } ?: resources.getString(R.string.memory_alt, name, date),
                yearPhotoFrame(photo.id, photo.frame as? JsonObject))
        }
        val heading = when (pick.months) {
            6 -> resources.getString(R.string.memory_half_year)
            12 -> resources.getString(R.string.memory_year)
            else -> resources.getString(R.string.memory_years, pick.months / 12)
        }
        MemoryPair(pick.plant.id, name, heading, picture(pick.old), picture(pick.newest))
    }
    val anniversaries = if (sections.away) emptyList() else
        TodayMemories.anniversaries(data.plants, today, data.putOffs, language).map {
            AnniversaryName(AnniversaryWindow(it.plant.id, it.first), names.plant(it.plant).text,
                resources.getQuantityString(R.plurals.memory_years_with, it.years, it.years))
        }
    val year = TodayMemories.season(today, data.settings.yearHiddenFor)?.let { season ->
        try {
            PlantStatsLoader(store, owner.space, zone).yearPreview(season, today, language)?.let { page ->
                YearPromotion(season, page.titleWords(AndroidYearWords(resources, language, DiaryText(resources, language))), page.media.title)
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (invalid: IllegalArgumentException) {
            // A newer stats record may be unreadable. Its own page reports that; the rest of Today still works.
            Log.w("Today", "Year preview unavailable: ${invalid.javaClass.simpleName}")
            null
        } catch (invalid: IllegalStateException) {
            Log.w("Today", "Year preview unavailable: ${invalid.javaClass.simpleName}")
            null
        }
    }
    return TodayLookBack(memory, anniversaries, year)
}
