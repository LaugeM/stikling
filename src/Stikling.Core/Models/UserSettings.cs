using System.Text.Json.Serialization;

using Stikling.Core.Models.Json;

namespace Stikling.Core.Models;

/// <summary>
/// The person's own settings, the ones they would expect on every device. There is only ever one,
/// under a fixed id, so two devices hold the same record and the newest one wins.
/// </summary>
public sealed class UserSettings : Entity
{
    /// <summary>The id of the one settings record. Fixed, so no device makes a copy of its own.</summary>
    public static readonly Guid SettingsId = new("5e7a1c40-3b2d-4f86-9a17-6d0c8e2b4f51");

    public UserSettings() => Id = SettingsId;

    public ThemeMode Theme { get; set; } = ThemeMode.System;

    /// <summary>
    /// The language of the app, chosen in Settings, as a code like "da". Null until it's chosen, then the
    /// app follows the browser. Stored as a code, not an enum, so a language added by translators needs no
    /// code change. Older settings without it read as null.
    /// </summary>
    public string? Language { get; set; }

    /// <summary>
    /// The day Easy day was turned on from Today. It only counts on that day, so it ends by itself at
    /// midnight and nothing needs clearing. Null reads as off. Older settings without it read as null.
    /// </summary>
    public DateOnly? EasyDay { get; set; }

    /// <summary>The monthly photo reminder on Today. Off until turned on in Settings.</summary>
    public bool PhotoReminder { get; set; }

    /// <summary>
    /// The line on Today on the first of the month with what the month is good for. Off until turned on in
    /// Settings. Older settings without it read as off.
    /// </summary>
    public bool GoodMonthsLine { get; set; }

    /// <summary>
    /// The stocktake reminder on Today in March and September. Off until turned on in Settings.
    /// Older settings without it read as off.
    /// </summary>
    public bool StocktakeReminder { get; set; }

    /// <summary>
    /// The line on Today when a reserved cutting has rooted. Null until a promise is made, which reads
    /// as off; the first promise turns it on, and after that the switch in Settings decides. Older
    /// settings without it read as null.
    /// </summary>
    public bool? PromisesOnToday { get; set; }

    /// <summary>
    /// The usual date of the first frost, as month and day like "10-15". Today lists the plants to bring in
    /// around it. Null until it's typed in Settings. Older settings without it read as null.
    /// </summary>
    public string? FirstFrost { get; set; }

    /// <summary>
    /// The usual date of the last frost, as month and day like "05-10". Today lists the plants to put out
    /// after it. Null until it's typed in Settings. Older settings without it read as null.
    /// </summary>
    public string? LastFrost { get; set; }

    /// <summary>Picking photos from Google Photos. Off until turned on in Settings.</summary>
    public bool GooglePhotos { get; set; }

    /// <summary>
    /// The switch for error reports, which the app no longer sends. Kept so settings saved by older
    /// versions read the same and keep the person's choice when they pass through this version, since an
    /// older version still installed on another device reads it. Nothing in this version uses it.
    /// </summary>
    public bool ErrorReportsOff { get; set; }

    /// <summary>The daily round on Today. Off until turned on in Settings.</summary>
    public bool DailyRound { get; set; }

    /// <summary>The watering reminder on Today. Off until turned on in Settings.</summary>
    public bool WateringReminder { get; set; }

    /// <summary>
    /// The language of the everyday names shown next to botanical names. Null until it's chosen in
    /// Settings, and then it's Danish on a device whose browser lists Danish and English elsewhere.
    /// </summary>
    public EverydayNameLanguage? EverydayNames { get; set; }

    /// <summary>
    /// How many days a plant's page keeps saying what happened to it lately, like a repot or a move.
    /// Null means the default of 14 days, and 0 means off. Older settings without it read as null.
    /// </summary>
    public int? RecentChangesDays { get; set; }

    /// <summary>
    /// The year whose section on Today was hidden for its season ("Hide for this season"), so it
    /// stays hidden on every device. Null when none was. Older settings without it read as null.
    /// </summary>
    public int? YearHiddenFor { get; set; }

    /// <summary>
    /// How many rows "Look at these first" shows on the day back. Null means 5, 0 means all of
    /// them, and 3 and 10 are the other choices. Older settings without it read as null.
    /// </summary>
    public int? BackListLength { get; set; }

    /// <summary>
    /// How the Water plants screen asks about each plant: with the meter or by feeling the soil. Null
    /// until it's chosen there, and then it follows whether any meter reading has been logged.
    /// Older settings without it read as null.
    /// </summary>
    public WaterCheck? WaterCheck { get; set; }

    /// <summary>
    /// The weekdays the person goes round their plants. Checks come up on the round day before
    /// they're due. Null or empty means off. Older settings without it read as null.
    /// </summary>
    public List<Weekday>? RoundDays { get; set; }

    /// <summary>
    /// How many clean weeks a case being watched needs before it's ready to be resolved. Null
    /// means 4. Older settings without it read as null.
    /// </summary>
    public int? CleanWeeks { get; set; }

    /// <summary>
    /// The person's latitude in degrees, north positive, for daylight hours. Null means not set and
    /// everything works as before. Older settings without it read as null.
    /// </summary>
    public double? Latitude { get; set; }

    /// <summary>
    /// How many days a plant is kept apart when it goes into quarantine. Null means
    /// <see cref="Plant.DefaultQuarantineDays"/>. Older settings without it read as null.
    /// </summary>
    public int? QuarantineDays { get; set; }

    /// <summary>
    /// How many cm wider across the top a new pot can be before Pot up says so. Null means 5.
    /// Older settings without it read as null.
    /// </summary>
    public decimal? PotUpWarnCm { get; set; }

    /// <summary>
    /// How long after watering Today reminds you to empty the outer pot. Null means 60. 0 means the
    /// reminder is off. Older settings without it read as null.
    /// </summary>
    public int? EmptyOuterPotMinutes { get; set; }

    /// <summary>
    /// Whether a plant that is added as bought, swapped or a gift starts in quarantine. Off unless
    /// it's turned on. Older settings without it read as off.
    /// </summary>
    public bool QuarantineNewPlants { get; set; }

    /// <summary>
    /// Whether the person has a calendar link on, so each of their signed-in devices uploads the
    /// days. Older settings without it read as off.
    /// </summary>
    public bool CalendarFeed { get; set; }

    /// <summary>
    /// The kinds of things left out of the calendar link, as the keys in <c>CalendarParts</c>. Null
    /// or empty shows everything, and a key this version doesn't know is ignored. Older settings
    /// without it read as null.
    /// </summary>
    public List<string>? CalendarLeaveOut { get; set; }

    /// <summary>
    /// The time of day the daily notification is sent, on a quarter hour. Null until notifications
    /// are turned on on a device, which sets it to 08:00. Older settings without it read as null.
    /// </summary>
    public TimeOnly? NotifyAt { get; set; }

    /// <summary>
    /// Which days the notification is sent on. Older settings without it read as every day.
    /// </summary>
    public NotifyDays NotifyOn { get; set; } = NotifyDays.EveryDay;

    /// <summary>
    /// The weekdays picked when <see cref="NotifyOn"/> is <see cref="NotifyDays.Picked"/>. With none
    /// picked nothing is sent. Null or empty means none. Older settings without it read as null.
    /// </summary>
    public List<Weekday>? NotifyWeekdays { get; set; }

    /// <summary>The ghost opacity the camera starts with when none is chosen, in percent.</summary>
    public const int DefaultGhostOpacity = 35;

    /// <summary>
    /// How strongly the earlier photo shows over the live picture in Stikling's own camera, in
    /// percent. Null means <see cref="DefaultGhostOpacity"/>. Older settings without it read as null.
    /// </summary>
    public int? GhostOpacity { get; set; }

    /// <summary>
    /// The unit lengths are shown and typed in. Sizes stay stored in cm and mm. Null means centimetres.
    /// Older settings without it read as null.
    /// </summary>
    [JsonConverter(typeof(TolerantNullableEnumConverter<LengthUnit>))]
    public LengthUnit? Lengths { get; set; }

    /// <summary>
    /// The unit temperatures are shown and typed in. Readings stay stored in °C. Null means Celsius.
    /// Older settings without it read as null.
    /// </summary>
    [JsonConverter(typeof(TolerantNullableEnumConverter<TemperatureUnit>))]
    public TemperatureUnit? Temperatures { get; set; }

    /// <summary>
    /// The order dates are written in. Null means <see cref="DateStyle.DayFirst"/>, the language's own
    /// pattern. Older settings without it read as null.
    /// </summary>
    [JsonConverter(typeof(TolerantNullableEnumConverter<DateStyle>))]
    public DateStyle? Dates { get; set; }

    /// <summary>
    /// The clock times are shown on. Null means 24-hour. Older settings without it read as null.
    /// </summary>
    [JsonConverter(typeof(TolerantNullableEnumConverter<ClockStyle>))]
    public ClockStyle? Clock { get; set; }

    /// <summary>
    /// How big the text is, on top of the text size set on the phone or in the browser. Null means
    /// <see cref="Models.TextSize.Normal"/>. Older settings without it read as null.
    /// </summary>
    [JsonConverter(typeof(TolerantNullableEnumConverter<TextSize>))]
    public TextSize? TextSize { get; set; }

    /// <summary>
    /// Higher contrast, always. Off follows the phone, which can ask for more contrast itself. Older
    /// settings without it read as off.
    /// </summary>
    public bool HighContrast { get; set; }

    /// <summary>
    /// Less motion, always. Off follows the phone, which can ask for less motion itself. Older
    /// settings without it read as off.
    /// </summary>
    public bool ReduceMotion { get; set; }

    /// <summary>
    /// Bigger buttons with more room between them in Go round and Water plants. Older settings
    /// without it read as off.
    /// </summary>
    public bool LargeButtons { get; set; }

    /// <summary>
    /// Whether the screen is kept on while Water plants, Go round and the like are open. Null and true
    /// mean on, false means off. Older settings without it read as null.
    /// </summary>
    public bool? KeepScreenOn { get; set; }
}
