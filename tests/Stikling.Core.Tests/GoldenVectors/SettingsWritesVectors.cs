using System.Globalization;
using System.Text.Json;
using System.Text.Json.Nodes;
using Stikling.Core.Models;
using Stikling.Core.Settings;
using Stikling.Core.Sync;

namespace Stikling.Core.Tests.GoldenVectors;

public partial class GoldenVectors
{
    [Fact]
    public async Task Settings_writes_match_the_persons_settings_service() =>
        Check("settings-writes.json", "Apply one SettingsService setter. A change to a saved record only patches its own field and the repository timestamps. All rows are personal.", await PersonalSettingExamples.Run());

    private static class PersonalSettingExamples
    {
        private static readonly DateTimeOffset Old = Now.AddDays(-1);

        private static Task Set(SettingsService s, string field, JsonElement v) => field switch
        {
            "theme" => s.SetThemeAsync(Enum.Parse<ThemeMode>(v.GetString()!)),
            "lengths" => s.SetLengthsAsync(Enum.Parse<LengthUnit>(v.GetString()!)),
            "temperatures" => s.SetTemperaturesAsync(Enum.Parse<TemperatureUnit>(v.GetString()!)),
            "dates" => s.SetDatesAsync(Enum.Parse<DateStyle>(v.GetString()!)),
            "clock" => s.SetClockAsync(Enum.Parse<ClockStyle>(v.GetString()!)),
            "textSize" => s.SetTextSizeAsync(Enum.Parse<TextSize>(v.GetString()!)),
            "highContrast" => s.SetHighContrastAsync(v.GetBoolean()),
            "reduceMotion" => s.SetReduceMotionAsync(v.GetBoolean()),
            "largeButtons" => s.SetLargeButtonsAsync(v.GetBoolean()),
            "keepScreenOn" => s.SetKeepScreenOnAsync(v.GetBoolean()),
            "photoReminder" => s.SetPhotoReminderAsync(v.GetBoolean()),
            "stocktakeReminder" => s.SetStocktakeReminderAsync(v.GetBoolean()),
            "promisesOnToday" => s.SetPromisesOnTodayAsync(v.GetBoolean()),
            "goodMonthsLine" => s.SetGoodMonthsLineAsync(v.GetBoolean()),
            "googlePhotos" => s.SetGooglePhotosAsync(v.GetBoolean()),
            "dailyRound" => s.SetDailyRoundAsync(v.GetBoolean()),
            "wateringReminder" => s.SetWateringReminderAsync(v.GetBoolean()),
            "quarantineNewPlants" => s.SetQuarantineNewPlantsAsync(v.GetBoolean()),
            "calendarFeed" => s.SetCalendarFeedAsync(v.GetBoolean()),
            "firstFrost" => s.SetFirstFrostAsync(v.GetString()),
            "lastFrost" => s.SetLastFrostAsync(v.GetString()),
            "roundDays" => s.SetRoundDaysAsync(v.EnumerateArray().Select(e => Enum.Parse<Weekday>(e.GetString()!))),
            "notifyAt" => s.SetNotifyAtAsync(TimeOnly.Parse(v.GetString()!, CultureInfo.InvariantCulture)),
            "notifyOn" => s.SetNotifyOnAsync(Enum.Parse<NotifyDays>(v.GetString()!)),
            "notifyWeekdays" => s.SetNotifyWeekdaysAsync(v.EnumerateArray().Select(e => Enum.Parse<Weekday>(e.GetString()!))),
            "recentChangesDays" => s.SetRecentChangesDaysAsync(v.GetInt32()),
            "cleanWeeks" => s.SetCleanWeeksAsync(v.GetInt32()),
            "quarantineDays" => s.SetQuarantineDaysAsync(v.GetInt32()),
            "potUpWarnCm" => s.SetPotUpWarnCmAsync(decimal.Parse(v.GetString()!, CultureInfo.InvariantCulture)),
            "latitude" => s.SetLatitudeAsync(v.ValueKind == JsonValueKind.Null ? null : double.Parse(v.GetString()!, CultureInfo.InvariantCulture)),
            "emptyOuterPotMinutes" => s.SetEmptyOuterPotMinutesAsync(v.GetInt32()),
            "calendarLeaveOut" => s.SetCalendarPartShownAsync(v.GetProperty("key").GetString()!, v.GetProperty("shown").GetBoolean()),
            "backListLength" => s.SetBackListLengthAsync(v.GetInt32()),
            "ghostOpacity" => s.SetGhostOpacityAsync(v.GetInt32()),
            "waterCheck" => s.SetWaterCheckAsync(Enum.Parse<WaterCheck>(v.GetString()!)),
            "everydayNames" => s.SetEverydayNamesAsync(Enum.Parse<EverydayNameLanguage>(v.GetString()!)),
            "language" => s.SetLanguageAsync(v.GetString()!),
            "yearHiddenFor" => s.HideYearAsync(v.GetInt32()),
            "easyDay" => s.SetEasyDayAsync(v.ValueKind == JsonValueKind.Null ? null : DateOnly.ParseExact(v.GetString()!, "yyyy-MM-dd", CultureInfo.InvariantCulture)),
            _ => throw new ArgumentOutOfRangeException(nameof(field))
        };

        private static JsonObject Sparse() => new()
        {
            ["id"] = UserSettings.SettingsId.ToString().ToUpperInvariant(),
            ["createdAt"] = JsonValue.Create(Old),
            ["updatedAt"] = JsonValue.Create(Old),
            ["future"] = new JsonObject { ["keep"] = new JsonArray(1, null, "x") },
            ["lengths"] = "FutureUnit",
            ["recentChangesDays"] = "0014",
            ["errorReportsOff"] = true
        };

        public static async Task<List<Case>> Run()
        {
            var cases = new List<Case>();
            async Task Example(string name, string field, object? argument, JsonObject? old, bool refuse = false)
            {
                var fake = new FakeSettingsRepository();
                var input = old?.DeepClone();
                JsonObject? expected = null;
                var rejected = false;
                try
                {
                    if (old is not null)
                        fake.Settings[UserSettings.SettingsId] = Read<UserSettings>(Json(old));
                    var service = new SettingsService(fake);
                    var current = await service.GetSavedAsync();
                    JsonElement? before = current is null ? null : Json(current);
                    await Set(service, field, Json(argument));
                    Assert.Equal(1, fake.Saves);
                    var result = fake.Settings[UserSettings.SettingsId];
                    if (result.CreatedAt == default) result.CreatedAt = Now;
                    result.TouchUpdatedAt(Now);
                    var saved = Json(result);
                    if (before is null)
                    {
                        expected = JsonNode.Parse(saved.GetRawText())!.AsObject();
                        // Android's first record holds only the changed field. It has to read the same here.
                        var sparse = new JsonObject();
                        foreach (var key in new[] { "id", field, "createdAt", "updatedAt" }) sparse[key] = expected[key]?.DeepClone();
                        Assert.True(JsonElement.DeepEquals(saved, Json(Read<UserSettings>(Json(sparse)))), name);
                    }
                    else
                    {
                        expected = old!.DeepClone().AsObject();
                        void Patch(string key)
                        {
                            var last = expected.LastOrDefault(x => x.Key.Equals(key, StringComparison.OrdinalIgnoreCase)).Key;
                            if (last == null || !JsonElement.DeepEquals(saved.GetProperty(key), before.Value.GetProperty(key)))
                                expected[last ?? key] = JsonNode.Parse(saved.GetProperty(key).GetRawText());
                        }
                        Patch(field);
                        if (before.Value.GetProperty("createdAt").GetDateTimeOffset() == default) Patch("createdAt");
                        // SettingsService serializes updatedAt with its wire spelling. Keeping an older
                        // alias on Android must not hide that timestamp from the C# sync reader.
                        foreach (var key in expected.Select(p => p.Key)
                                     .Where(k => k.Equals("updatedAt", StringComparison.OrdinalIgnoreCase)).ToList())
                            expected[key] = JsonNode.Parse(saved.GetProperty("updatedAt").GetRawText());
                        expected["updatedAt"] = JsonNode.Parse(saved.GetProperty("updatedAt").GetRawText());
                        Assert.True(RecordStamp.TryRead(Json(expected), out var stamp), name);
                        Assert.Equal(result.UpdatedAt, stamp.UpdatedAt);
                    }
                }
                catch (Exception e) when (e is ArgumentException or JsonException or FormatException)
                {
                    Assert.Equal(0, fake.Saves);
                    rejected = true;
                }
                Assert.True(rejected == refuse, name);
                cases.Add(new Case(name, new { field, argument, stored = input, now = Now }, new { rejected, row = expected }));
            }

            var edits = new Dictionary<string, object?>
            {
                ["theme"] = "Dark",
                ["lengths"] = "Inches",
                ["temperatures"] = "Fahrenheit",
                ["dates"] = "YearFirst",
                ["clock"] = "TwelveHour",
                ["textSize"] = "Largest",
                ["highContrast"] = true,
                ["reduceMotion"] = true,
                ["largeButtons"] = true,
                ["keepScreenOn"] = true,
                ["photoReminder"] = true,
                ["stocktakeReminder"] = true,
                ["promisesOnToday"] = true,
                ["goodMonthsLine"] = true,
                ["googlePhotos"] = true,
                ["dailyRound"] = true,
                ["wateringReminder"] = true,
                ["quarantineNewPlants"] = true,
                ["calendarFeed"] = true,
                ["firstFrost"] = "10-15",
                ["lastFrost"] = "05-10",
                ["roundDays"] = new[] { "Friday", "Monday", "Friday" },
                ["notifyAt"] = "23:59:58.9000000",
                ["notifyOn"] = "Picked",
                ["notifyWeekdays"] = new[] { "Sunday", "Tuesday", "Tuesday" },
                ["recentChangesDays"] = 14,
                ["cleanWeeks"] = 3,
                ["quarantineDays"] = 28,
                ["potUpWarnCm"] = "1.250",
                ["latitude"] = "-2.125",
                ["emptyOuterPotMinutes"] = 75,
                ["calendarLeaveOut"] = new { key = "new.part", shown = false },
                ["backListLength"] = 10,
                ["ghostOpacity"] = 30,
                ["waterCheck"] = "Soil",
                ["everydayNames"] = "Danish",
                ["language"] = "da",
                ["yearHiddenFor"] = 2026,
                ["easyDay"] = "2028-02-29",
            };
            foreach (var (field, value) in edits)
            {
                await Example($"The first {field} change creates all settings in wire order.", field, value, null);
                await Example($"Changing {field} keeps other values and future settings.", field, value, Sparse());
            }
            foreach (var (field, min, max) in new[] {
                ("recentChangesDays", -7, int.MaxValue), ("cleanWeeks", 0, 53), ("quarantineDays", 0, 366),
                ("emptyOuterPotMinutes", -1, 1500), ("ghostOpacity", 9, 71) })
            {
                await Example($"{field} at the lower boundary.", field, min, Sparse());
                await Example($"{field} at the upper boundary.", field, max, Sparse());
            }
            await Example("The back list cannot contain one row.", "backListLength", 1, Sparse(), true);
            foreach (var d in new[] { 0, 3, 5, 10 }) await Example($"The back list supports {d} rows.", "backListLength", d, Sparse());
            foreach (var (f, values) in new[] {
                ("latitude", new[] { "90.1", "-90.1", "1.005", "-1.005", "0", "NaN", "Infinity", "-Infinity" }),
                ("potUpWarnCm", new[] { "0.99999999999999999999999", "20.00000000000000000000001", "19.99999999999999999999999" }) })
                foreach (var x in values) await Example($"{f} handles {x}.", f, x, Sparse());
            foreach (var f in new[] { "firstFrost", "lastFrost", "easyDay", "latitude" })
                await Example($"A person can clear {f}.", f, null, Sparse());
            foreach (var f in new[] { "roundDays", "notifyWeekdays" })
                await Example($"No {f} selection is stored as null.", f, Array.Empty<string>(), Sparse());
            foreach (var shown in new[] { false, true })
            {
                var old = Sparse();
                old["CalendarLeaveOut"] = new JsonArray("new.part", "future", "New.Part", "new.part", "future");
                await Example($"Calendar part shown {shown} keeps all unrelated keys.", "calendarLeaveOut", new { key = "new.part", shown }, old);
            }
            var lastPart = Sparse();
            lastPart["calendarLeaveOut"] = new JsonArray("only");
            await Example("Showing the only remaining part clears exclusions.", "calendarLeaveOut", new { key = "only", shown = true }, lastPart);
            var casing = Sparse();
            casing["THEME"] = "Light";
            casing["Theme"] = "light";
            casing.Remove("updatedAt");
            casing["UpdatedAt"] = JsonValue.Create(Now.ToOffset(TimeSpan.FromHours(2)).AddTicks(3));
            await Example("A mixed-case row uses the last matching field and advances by one tick.", "theme", "Dark", casing);
            var twoStamps = Sparse();
            twoStamps["UpdatedAt"] = JsonValue.Create(Now.AddTicks(3));
            await Example("A changed personal setting can be read by sync when two timestamp spellings are stored.",
                "language", "da", twoStamps);
            var deleted = Sparse();
            deleted["deletedAt"] = JsonValue.Create(Old);
            await Example("A deleted settings row starts again from defaults.", "language", "en", deleted);
            foreach (var (key, bad) in new (string, JsonNode?)[] { ("cleanWeeks", "not a number"), ("potUpWarnCm", "not decimal"),
                ("dailyRound", "false"), ("theme", "unknown"), ("roundDays", new JsonArray("invalid")),
                ("notifyAt", "25:00:00"), ("easyDay", "2026-02-29"), ("calendarLeaveOut", new JsonArray(3)),
                ("updatedAt", "bad"), ("language", 2) })
            {
                var broken = Sparse();
                broken[key] = bad;
                await Example($"An unreadable {key} prevents writes.", "language", "da", broken, true);
            }
            // Reading an unrelated preference must neither reject a valid spelling nor normalize it.
            foreach (var time in new[] { "08:00", "8:00:00", "08:00:00", "08:00:00.0012000" })
            {
                var old = Sparse();
                old["notifyAt"] = time;
                await Example($"Reading the saved time {time} preserves its spelling.", "language", "da", old);
                await Example($"The quarter-hour rule is applied to saved time {time}.", "notifyAt",
                    TimeOnly.Parse(time, CultureInfo.InvariantCulture).ToString("HH:mm:ss.fffffff", CultureInfo.InvariantCulture), old);
            }
            foreach (var (field, raw, refuse) in new[] {
                ("notifyAt", "08:60:00", true), ("notifyAt", "08:01:00.12345678", true),
                ("latitude", "0x1.0p0", true), ("latitude", "2f", true), ("latitude", " 2 ", true),
                ("latitude", "+2", false), ("latitude", "2.5e+1", false),
                ("recentChangesDays", "١٤", true), ("recentChangesDays", "+14", false),
                ("recentChangesDays", "0014", false), ("recentChangesDays", "14.0", true) })
            {
                var old = Sparse();
                old[field] = raw;
                await Example($"The web reader checks the saved {field} spelling '{raw}'.", "language", "da", old, refuse);
            }
            // Capture the platform reader's less familiar numeric and clock forms, not guesses about them.
            foreach (var (field, samples) in new[] {
                ("notifyAt", new[] { "8:3", "08:3:4", "8", "000", "008:03:00", "00008:003:0004", "0.08:03:00",
                    "8:03.5", "23:59:59.9999999", "8:03:00.", " 8:03", "8:03 " }),
                ("latitude", new[] { ".5", "5.", "+.5", "2e-2", "1_0", "nan", "+Infinity" })
            })
            {
                foreach (var sample in samples)
                {
                    var old = Sparse();
                    old[field] = sample;
                    var refused = false;
                    try { _ = Read<UserSettings>(Json(old)); }
                    catch (JsonException) { refused = true; }
                    // If the latitude is non-finite, serializing the typed snapshot is outside this oracle.
                    if (!refused && field == "latitude" && !double.IsFinite(Read<UserSettings>(Json(old)).Latitude!.Value)) continue;
                    await Example($"Loading the {field} spelling '{sample}' before changing language.", "language", "da", old, refused);
                }
            }
            foreach (var value in new[] { "Centimetres, Inches", " Inches, Inches ", "centimetres, Inches",
                "Centimetres, FutureUnit", "FutureUnit", "1", "1, 0" })
            {
                var old = Sparse();
                old["lengths"] = value;
                await Example($"The existing length preference '{value}' is read before saving Inches.", "lengths", "Inches", old);
            }
            return cases;
        }
    }
}
