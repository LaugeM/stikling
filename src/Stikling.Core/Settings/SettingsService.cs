using Stikling.Core.Models;

namespace Stikling.Core.Settings;

public interface ISettingsRepository
{
    Task<UserSettings?> GetAsync(Guid id);

    Task SaveAsync(UserSettings settings);
}

/// <summary>The person's settings, kept as one record.</summary>
public sealed class SettingsService(ISettingsRepository settings)
{
    /// <summary>The saved settings, or an unsaved default when nothing has been changed yet.</summary>
    public async Task<UserSettings> GetAsync() =>
        await GetSavedAsync() ?? new UserSettings();

    /// <summary>The saved settings, or null when none have been saved on this device yet.</summary>
    public Task<UserSettings?> GetSavedAsync() => settings.GetAsync(UserSettings.SettingsId);

    public async Task SetThemeAsync(ThemeMode theme)
    {
        var current = await GetAsync();
        current.Theme = theme;
        await settings.SaveAsync(current);
    }

    public async Task SetLengthsAsync(LengthUnit unit)
    {
        var current = await GetAsync();
        current.Lengths = unit;
        await settings.SaveAsync(current);
    }

    public async Task SetTemperaturesAsync(TemperatureUnit unit)
    {
        var current = await GetAsync();
        current.Temperatures = unit;
        await settings.SaveAsync(current);
    }

    public async Task SetDatesAsync(DateStyle style)
    {
        var current = await GetAsync();
        current.Dates = style;
        await settings.SaveAsync(current);
    }

    public async Task SetClockAsync(ClockStyle clock)
    {
        var current = await GetAsync();
        current.Clock = clock;
        await settings.SaveAsync(current);
    }

    public async Task SetTextSizeAsync(TextSize value)
    {
        var current = await GetAsync();
        current.TextSize = value;
        await settings.SaveAsync(current);
    }

    public async Task SetHighContrastAsync(bool value)
    {
        var current = await GetAsync();
        current.HighContrast = value;
        await settings.SaveAsync(current);
    }

    public async Task SetReduceMotionAsync(bool value)
    {
        var current = await GetAsync();
        current.ReduceMotion = value;
        await settings.SaveAsync(current);
    }

    public async Task SetLargeButtonsAsync(bool value)
    {
        var current = await GetAsync();
        current.LargeButtons = value;
        await settings.SaveAsync(current);
    }

    public async Task SetKeepScreenOnAsync(bool value)
    {
        var current = await GetAsync();
        current.KeepScreenOn = value;
        await settings.SaveAsync(current);
    }

    public async Task SetPhotoReminderAsync(bool on)
    {
        var current = await GetAsync();
        current.PhotoReminder = on;
        await settings.SaveAsync(current);
    }

    public async Task SetStocktakeReminderAsync(bool on)
    {
        var current = await GetAsync();
        current.StocktakeReminder = on;
        await settings.SaveAsync(current);
    }

    /// <summary>Sets whether the promises line shows on Today. Null until a promise is made.</summary>
    public async Task SetPromisesOnTodayAsync(bool on)
    {
        var current = await GetAsync();
        current.PromisesOnToday = on;
        await settings.SaveAsync(current);
    }

    public async Task SetGoodMonthsLineAsync(bool on)
    {
        var current = await GetAsync();
        current.GoodMonthsLine = on;
        await settings.SaveAsync(current);
    }

    public async Task SetFirstFrostAsync(string? date)
    {
        var current = await GetAsync();
        current.FirstFrost = date;
        await settings.SaveAsync(current);
    }

    public async Task SetLastFrostAsync(string? date)
    {
        var current = await GetAsync();
        current.LastFrost = date;
        await settings.SaveAsync(current);
    }

    public async Task SetGooglePhotosAsync(bool on)
    {
        var current = await GetAsync();
        current.GooglePhotos = on;
        await settings.SaveAsync(current);
    }

    public async Task SetDailyRoundAsync(bool on)
    {
        var current = await GetAsync();
        current.DailyRound = on;
        await settings.SaveAsync(current);
    }

    public async Task SetRoundDaysAsync(IEnumerable<Weekday> days)
    {
        var current = await GetAsync();
        var chosen = days.Distinct().Order().ToList();
        current.RoundDays = chosen.Count == 0 ? null : chosen;
        await settings.SaveAsync(current);
    }

    /// <summary>Sets the time of day for the daily notification. It is kept on a quarter hour.</summary>
    public async Task SetNotifyAtAsync(TimeOnly time)
    {
        var current = await GetAsync();
        current.NotifyAt = new TimeOnly(time.Hour, time.Minute / 15 * 15);
        await settings.SaveAsync(current);
    }

    /// <summary>Sets the time for the daily notification when none has been picked yet. Returns the time it has.</summary>
    public async Task<TimeOnly> EnsureNotifyAtAsync()
    {
        var current = await GetAsync();
        if (current.NotifyAt is { } time)
            return time;

        current.NotifyAt = new TimeOnly(8, 0);
        await settings.SaveAsync(current);
        return current.NotifyAt.Value;
    }

    public async Task SetNotifyOnAsync(NotifyDays days)
    {
        var current = await GetAsync();
        current.NotifyOn = days;
        await settings.SaveAsync(current);
    }

    public async Task SetNotifyWeekdaysAsync(IEnumerable<Weekday> days)
    {
        var current = await GetAsync();
        var chosen = days.Distinct().Order().ToList();
        current.NotifyWeekdays = chosen.Count == 0 ? null : chosen;
        await settings.SaveAsync(current);
    }

    public async Task SetWateringReminderAsync(bool on)
    {
        var current = await GetAsync();
        current.WateringReminder = on;
        await settings.SaveAsync(current);
    }

    public async Task SetRecentChangesDaysAsync(int days)
    {
        var current = await GetAsync();
        current.RecentChangesDays = Math.Max(0, days);
        await settings.SaveAsync(current);
    }

    /// <summary>Sets the clean weeks a case being watched needs before it can be resolved.</summary>
    public async Task SetCleanWeeksAsync(int weeks)
    {
        var current = await GetAsync();
        current.CleanWeeks = Math.Clamp(weeks, 1, 52);
        await settings.SaveAsync(current);
    }

    /// <summary>Sets how many days a plant is kept apart when it goes into quarantine.</summary>
    public async Task SetQuarantineDaysAsync(int days)
    {
        var current = await GetAsync();
        current.QuarantineDays = Math.Clamp(days, 1, 365);
        await settings.SaveAsync(current);
    }

    /// <summary>Sets how many cm wider a new pot can be before Pot up says so.</summary>
    public async Task SetPotUpWarnCmAsync(decimal cm)
    {
        var current = await GetAsync();
        current.PotUpWarnCm = Math.Clamp(cm, 1, 20);
        await settings.SaveAsync(current);
    }

    /// <summary>Sets the latitude daylight hours are worked out for, clamped to -90..90 and kept to 2 decimals. Null clears it.</summary>
    public async Task SetLatitudeAsync(double? latitude)
    {
        var current = await GetAsync();
        current.Latitude = latitude is { } value && !double.IsNaN(value)
            ? Math.Round(Math.Clamp(value, -90, 90), 2, MidpointRounding.AwayFromZero)
            : null;
        await settings.SaveAsync(current);
    }

    /// <summary>Sets how long after watering Today reminds you to empty the outer pot. 0 turns it off.</summary>
    public async Task SetEmptyOuterPotMinutesAsync(int minutes)
    {
        var current = await GetAsync();
        current.EmptyOuterPotMinutes = Math.Clamp(minutes, 0, 24 * 60);
        await settings.SaveAsync(current);
    }

    /// <summary>Sets whether bought, swapped and gifted plants start in quarantine when they're added.</summary>
    public async Task SetQuarantineNewPlantsAsync(bool on)
    {
        var current = await GetAsync();
        current.QuarantineNewPlants = on;
        await settings.SaveAsync(current);
    }

    /// <summary>Sets whether the person has a calendar link on, so their signed-in devices upload the days.</summary>
    public async Task SetCalendarFeedAsync(bool on)
    {
        var current = await GetAsync();
        current.CalendarFeed = on;
        await settings.SaveAsync(current);
    }

    /// <summary>
    /// Sets whether one kind of thing (a key in <c>CalendarParts</c>) shows in the calendar link. Keys
    /// this version doesn't know are kept as they are.
    /// </summary>
    public async Task SetCalendarPartShownAsync(string key, bool shown)
    {
        var current = await GetAsync();
        var left = (current.CalendarLeaveOut ?? []).Where(k => k != key).ToList();
        if (!shown)
            left.Add(key);
        current.CalendarLeaveOut = left.Count == 0 ? null : left;
        await settings.SaveAsync(current);
    }

    /// <summary>Sets how many rows the list on the day back shows: 3, 5, 10, or 0 for all of them.</summary>
    public async Task SetBackListLengthAsync(int length)
    {
        if (length is not (0 or 3 or 5 or 10))
            throw new ArgumentOutOfRangeException(nameof(length), "The list shows 3, 5, 10 or all of them.");

        var current = await GetAsync();
        current.BackListLength = length;
        await settings.SaveAsync(current);
    }

    /// <summary>Sets how strongly the camera shows the earlier photo, in percent, within what the slider offers.</summary>
    public async Task SetGhostOpacityAsync(int percent)
    {
        var current = await GetAsync();
        current.GhostOpacity = Math.Clamp(percent, 10, 70);
        await settings.SaveAsync(current);
    }

    /// <summary>Sets how the Water plants screen asks about each plant.</summary>
    public async Task SetWaterCheckAsync(WaterCheck check)
    {
        var current = await GetAsync();
        current.WaterCheck = check;
        await settings.SaveAsync(current);
    }

    public async Task SetEverydayNamesAsync(EverydayNameLanguage language)
    {
        var current = await GetAsync();
        current.EverydayNames = language;
        await settings.SaveAsync(current);
    }

    /// <summary>Saves the language of the app, a code like "da".</summary>
    public async Task SetLanguageAsync(string code)
    {
        var current = await GetAsync();
        current.Language = code;
        await settings.SaveAsync(current);
    }

    /// <summary>Hides the year section on Today for the rest of that year's season.</summary>
    public async Task HideYearAsync(int year)
    {
        var current = await GetAsync();
        current.YearHiddenFor = year;
        await settings.SaveAsync(current);
    }

    /// <summary>Turns Easy day on for the day, or off with null. Nothing else is stored about it.</summary>
    public async Task SetEasyDayAsync(DateOnly? day)
    {
        var current = await GetAsync();
        current.EasyDay = day;
        await settings.SaveAsync(current);
    }
}
