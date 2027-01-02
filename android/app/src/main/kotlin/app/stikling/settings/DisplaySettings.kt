package app.stikling.settings

import androidx.compose.runtime.Composable
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import app.stikling.R
import app.stikling.core.settings.ClockStyle
import app.stikling.core.settings.DateStyle
import app.stikling.core.settings.EverydayNameLanguage
import app.stikling.core.settings.SyncedSettingsPage
import app.stikling.story.StoryDates
import kotlinx.datetime.LocalDate

@Composable
internal fun DisplaySettings(settings: PersonalSettings, page: SyncedSettingsPage) {
    settings.Flag(PersonalSetting.HighContrast, R.string.display_contrast, R.string.display_contrast_hint,
        page.highContrast) { setHighContrast(it) }
    settings.Flag(PersonalSetting.ReduceMotion, R.string.display_motion, R.string.display_motion_hint,
        page.reduceMotion) { setReduceMotion(it) }
    settings.Flag(PersonalSetting.LargeButtons, R.string.display_buttons, R.string.display_buttons_hint,
        page.largeButtons) { setLargeButtons(it) }
    val language = stringResource(R.string.today_language)
    val english = stringResource(R.string.display_english)
    val danish = stringResource(R.string.display_danish)
    settings.Control(PersonalSetting.Language) {
        OneOf(stringResource(R.string.display_language), listOf("en" to english, "da" to danish),
            page.language ?: language) { choice -> settings.choose(PersonalSetting.Language) { setLanguage(choice) } }
    }
    settings.Control(PersonalSetting.Dates) {
        OneOf(stringResource(R.string.display_dates), DateStyle.entries.map {
            it to StoryDates(language, it).day(LocalDate(2026, 11, 23))
        }, page.dates) { choice -> settings.choose(PersonalSetting.Dates) { setDates(choice) } }
    }
    settings.Control(PersonalSetting.Clock) {
        OneOf(stringResource(R.string.display_clock), listOf(
            ClockStyle.TwentyFourHour to stringResource(R.string.display_clock24),
            ClockStyle.TwelveHour to stringResource(R.string.display_clock12),
        ), page.clock) { choice -> settings.choose(PersonalSetting.Clock) { setClock(choice) } }
    }
}

@Composable
internal fun PlantDisplaySettings(settings: PersonalSettings, page: SyncedSettingsPage) {
    val language = stringResource(R.string.today_language)
    val english = stringResource(R.string.display_english)
    val danish = stringResource(R.string.display_danish)
    settings.Control(PersonalSetting.EverydayNames) {
        val fallback = if (language == "da") EverydayNameLanguage.Danish else EverydayNameLanguage.English
        OneOf(stringResource(R.string.display_names),
            listOf(EverydayNameLanguage.English to english, EverydayNameLanguage.Danish to danish),
            page.everydayNames ?: fallback) { choice ->
            settings.choose(PersonalSetting.EverydayNames) { setEverydayNames(choice) }
        }
    }
    settings.Control(PersonalSetting.RecentChangesDays) {
        val days = (listOf(0, 7, 14, 28) + page.recentChangesDays).distinct().sorted()
        OneOf(stringResource(R.string.display_changes), days.map { count ->
            count to when {
                count == 0 -> stringResource(R.string.display_off)
                count % 7 == 0 -> pluralStringResource(R.plurals.today_weeks, count / 7, count / 7)
                else -> pluralStringResource(R.plurals.display_days, count, count)
            }
        }, page.recentChangesDays) { choice ->
            settings.choose(PersonalSetting.RecentChangesDays) { setRecentChangesDays(choice) }
        }
    }
}
