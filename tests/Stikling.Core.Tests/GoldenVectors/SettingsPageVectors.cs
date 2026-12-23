using System.Globalization;
using System.Text.Json;
using System.Text.Json.Nodes;
using Stikling.Core.Care;
using Stikling.Core.Models;
using Stikling.Core.Pests;
using Stikling.Core.Pots;
using Stikling.Core.Settings;
using Stikling.Core.Text;
using Stikling.Core.Today;

namespace Stikling.Core.Tests.GoldenVectors;

public partial class GoldenVectors
{
    [Fact]
    public void Settings_page_shows_what_is_stored() =>
        Check("settings-page.json", "Read the settings the way the Settings page and Water plants show them. Refused is true when Core can't read a record.", SettingsPageExamples.Read());

    [Fact]
    public async Task Round_days_are_picked_one_at_a_time() =>
        Check("settings-round-days.json", "Tap one round day on the Settings page and compare the days saved.", await SettingsPageExamples.Taps());

    [Fact]
    public async Task Pot_warning_is_shown_and_typed_in_the_persons_unit() =>
        Check("settings-pot-warning.json", "Show the pot warning in its box and leave the box with other text in it. Saved is null when nothing is saved.", await SettingsPageExamples.PotWarnings());

    private static class SettingsPageExamples
    {
        private static JsonObject Settings(string fields) =>
            JsonNode.Parse($$"""{"id":"{{UserSettings.SettingsId}}"{{(fields.Length == 0 ? "" : ",")}}{{fields}}}""")!.AsObject();

        private static JsonObject Row(int id, string fields) => JsonNode.Parse($$"""{"id":"{{Id(id)}}",{{fields}}}""")!.AsObject();

        public static List<Case> Read()
        {
            const string gone = "\"deletedAt\":\"2026-10-31T12:00:00+00:00\"";
            var cases = new List<Case>();

            void Example(string name, string? fields, string[]? logs = null, string[]? promises = null, bool refused = false)
            {
                var stored = fields is null ? null : Settings(fields);
                var logRows = (logs ?? []).Select((l, i) => Row(100 + i, l)).ToList();
                var promiseRows = (promises ?? []).Select((p, i) => Row(200 + i, p)).ToList();
                object? page = null;
                var failed = false;
                try
                {
                    var read = stored is null ? null : Read<UserSettings>(Json(stored));
                    var settings = read is null || read.IsDeleted ? new UserSettings() : read;
                    var care = logRows.Select(l => Read<CareLog>(Json(l))).ToList();
                    var promised = promiseRows.Select(p => Read<Promise>(Json(p))).Any(p => !p.IsDeleted);
                    var check = WaterChecks.Effective(settings.WaterCheck, care);
                    page = new
                    {
                        lengths = (settings.Lengths ?? LengthUnit.Centimetres).ToString(),
                        temperatures = (settings.Temperatures ?? TemperatureUnit.Celsius).ToString(),
                        settings.PhotoReminder,
                        settings.GoodMonthsLine,
                        settings.StocktakeReminder,
                        promisesOnToday = settings.PromisesOnToday ?? (promised ? false : null),
                        settings.WateringReminder,
                        outerPotMinutes = OuterPotReminders.WaitMinutes(settings),
                        settings.DailyRound,
                        // The page has a chip for each named day, so another number is kept but not shown
                        roundDays = Enum.GetValues<Weekday>().Where(d => settings.RoundDays?.Contains(d) == true).Select(d => d.ToString()),
                        potWarningCm = PotSizeChange.WarnLimit(settings).ToString(CultureInfo.InvariantCulture),
                        cleanWeeks = settings.CleanWeeks ?? PestService.DefaultCleanWeeks,
                        quarantineDays = settings.QuarantineDays ?? Plant.DefaultQuarantineDays,
                        settings.QuarantineNewPlants,
                        // Null when neither button is the picked one
                        waterCheck = Enum.IsDefined(check) ? check.ToString() : null
                    };
                }
                catch (JsonException)
                {
                    failed = true;
                }

                Assert.True(failed == refused, name);
                cases.Add(new Case(name, new { settings = stored, careLogs = logRows, promises = promiseRows }, new { refused = failed, page }));
            }

            Example("nothing stored", null);
            Example("only an id", "");
            Example("deleted settings read as none", $"\"dailyRound\":true,\"lengths\":\"Inches\",{gone}");
            Example("everything set", """
                "lengths":"Inches","temperatures":"Fahrenheit","photoReminder":true,"goodMonthsLine":true,"stocktakeReminder":true,
                "promisesOnToday":true,"wateringReminder":true,"emptyOuterPotMinutes":120,"dailyRound":true,"roundDays":["Monday","Friday"],
                "potUpWarnCm":7.5,"cleanWeeks":6,"quarantineDays":21,"quarantineNewPlants":true,"waterCheck":"Meter"
                """);
            Example("the outer pot reminder off", "\"emptyOuterPotMinutes\":0");
            Example("a negative outer pot wait is off", "\"emptyOuterPotMinutes\":-5");
            Example("numbers as text", "\"cleanWeeks\":\"06\",\"quarantineDays\":\"21\",\"potUpWarnCm\":\"3.175\"");
            Example("round days as numbers and out of order", "\"roundDays\":[4,\"monday\"]");
            Example("no round days", "\"roundDays\":[]");
            Example("round days with a number that has no name", "\"roundDays\":[0,7]");
            Example("round days with a negative number", "\"roundDays\":[-1,2]");
            Example("round days with an unknown name", "\"roundDays\":[\"Someday\"]", refused: true);
            Example("a length unit from a newer version", "\"lengths\":\"Furlongs\"");
            Example("a length unit as a number", "\"lengths\":1");
            Example("a length unit as a number in text", "\"lengths\":\"1\"");
            Example("a length unit in lower case", "\"lengths\":\"inches\"");
            Example("a temperature unit from a newer version", "\"temperatures\":\"Kelvin\"");
            Example("clean weeks that are not a number", "\"cleanWeeks\":\"bad\"", refused: true);

            Example("promises wait for the first one", "", promises: []);
            Example("a promise shows the switch, turned off", "", promises: ["\"count\":1"]);
            Example("a deleted promise doesn't", "", promises: [gone]);
            Example("an answered switch stays without promises", "\"promisesOnToday\":false");

            Example("a meter reading makes the meter the way to check", "", logs: ["\"kind\":\"Watered\"", "\"kind\":\"MoistureReading\""]);
            Example("other care doesn't", "", logs: ["\"kind\":\"Watered\""]);
            Example("a deleted meter reading doesn't", "", logs: [$"\"kind\":\"MoistureReading\",{gone}"]);
            Example("care of a number that has no name isn't a meter reading", "", logs: ["\"kind\":99"]);
            Example("and doesn't hide a real one", "", logs: ["\"kind\":99", "\"kind\":\"MoistureReading\""]);
            Example("care of an unknown name can't be read", "", logs: ["\"kind\":\"Serenaded\""], refused: true);
            Example("the picked way wins over the readings", "\"waterCheck\":\"Soil\"", logs: ["\"kind\":\"MoistureReading\""]);
            Example("a picked way with no name picks neither button", "\"waterCheck\":42", logs: ["\"kind\":\"MoistureReading\""]);
            Example("a picked way with an unknown name can't be read", "\"waterCheck\":\"Weigh\"", refused: true);
            return cases;
        }

        public static async Task<List<Case>> Taps()
        {
            var cases = new List<Case>();
            async Task Example(string name, string fields, Weekday day)
            {
                var stored = Settings(fields);
                var fake = new FakeSettingsRepository();
                var settings = Read<UserSettings>(Json(stored));
                fake.Settings[UserSettings.SettingsId] = settings;
                // ToggleRoundDayAsync on the Settings page
                List<Weekday> days = [.. settings.RoundDays ?? []];
                var picked = !days.Remove(day);
                if (picked)
                    days.Add(day);
                await new SettingsService(fake).SetRoundDaysAsync(days);
                var saved = Json(fake.Settings[UserSettings.SettingsId]).GetProperty("roundDays");
                cases.Add(new Case(name, new { settings = stored, day = day.ToString(), picked }, saved));
            }

            await Example("the first day", "", Weekday.Wednesday);
            await Example("another day goes in weekday order", "\"roundDays\":[\"Friday\"]", Weekday.Monday);
            await Example("a day is taken away", "\"roundDays\":[\"Monday\",\"Friday\"]", Weekday.Monday);
            await Example("the last day leaves none", "\"roundDays\":[\"Monday\"]", Weekday.Monday);
            await Example("a number that has no name stays when a day is added", "\"roundDays\":[0,7]", Weekday.Tuesday);
            await Example("a number that has no name stays when a day is taken away", "\"roundDays\":[0,7]", Weekday.Monday);
            await Example("a negative number goes first", "\"roundDays\":[7,0,-1,7]", Weekday.Sunday);
            return cases;
        }

        public static async Task<List<Case>> PotWarnings()
        {
            var cases = new List<Case>();
            async Task Example(string name, LengthUnit unit, string? stored, string typed)
            {
                using var _ = Lengths.Scope(unit);
                var settings = Settings(stored is null ? "" : $"\"potUpWarnCm\":{stored}");
                var fake = new FakeSettingsRepository();
                var read = Read<UserSettings>(Json(settings));
                fake.Settings[UserSettings.SettingsId] = read;
                // LengthInput.ChangedAsync, and SetPotUpWarnCmAsync on the Settings page
                var shown = Lengths.CmToInput(PotSizeChange.WarnLimit(read)).ToString("0.####", CultureInfo.InvariantCulture);
                var text = typed.Trim();
                if (text != shown && decimal.TryParse(text, NumberStyles.Float, CultureInfo.InvariantCulture, out var number))
                    await new SettingsService(fake).SetPotUpWarnCmAsync(Lengths.CmFromInput(number));
                var saved = fake.Saves == 0 ? (JsonElement?)null : Json(fake.Settings[UserSettings.SettingsId]).GetProperty("potUpWarnCm");
                cases.Add(new Case(name, new { unit = unit.ToString(), settings, typed }, new { shown, saved }));
            }

            await Example("cm untouched", LengthUnit.Centimetres, null, "5");
            await Example("cm typed", LengthUnit.Centimetres, null, "7.5");
            await Example("cm left empty", LengthUnit.Centimetres, "4", " ");
            await Example("cm that isn't a number", LengthUnit.Centimetres, "4", "4 cm");
            await Example("cm under the least", LengthUnit.Centimetres, null, "0.2");
            await Example("cm over the most", LengthUnit.Centimetres, null, "55");
            await Example("cm below zero", LengthUnit.Centimetres, null, "-3");
            await Example("more decimals than the box shows", LengthUnit.Centimetres, "3.17548", "3.1755");
            await Example("inches untouched", LengthUnit.Inches, "5", "1.97");
            await Example("inches typed", LengthUnit.Inches, null, "1.5");
            await Example("inches with spaces around", LengthUnit.Inches, null, " 2 ");
            await Example("inches over the most", LengthUnit.Inches, null, "80");
            await Example("inches halfway go to the even one", LengthUnit.Inches, "2.5527", "1");
            await Example("inches halfway up", LengthUnit.Inches, "2.5781", "1.02");
            return cases;
        }
    }
}
