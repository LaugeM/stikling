using System.Text.Json;
using Stikling.Core.Care;
using Stikling.Core.Models;

namespace Stikling.Core.Tests.GoldenVectors;

public partial class GoldenVectors
{
    private static JsonElement Log(int n, int daysAgo, CareKind kind = CareKind.Watered,
        int? moisture = null, int plant = 1, bool deleted = false)
    {
        var at = Now.AddDays(-daysAgo).AddMinutes(-60 + n);
        return Json(new
        {
            id = Id(100 + n), plantId = Id(plant), occurredOn = Today.AddDays(-daysAgo), kind, moisture,
            createdAt = at, updatedAt = at, deletedAt = deleted ? Now : (DateTimeOffset?)null
        });
    }

    private static JsonElement[] Weekly(int plant = 1, int last = 7) =>
        [.. Enumerable.Range(0, 4).Select(i => Log(plant * 4 + i, last + 7 * i, plant: plant))];

    [Fact]
    public void Watering()
    {
        var cases = new List<Case>();
        var id = Id(1);

        void Guess(string name, JsonElement[] logs, object? fields = null, WateringForm form = WateringForm.TopWatered,
            bool lit = false, Hemisphere hemisphere = Hemisphere.Northern, double? seasonFactor = null,
            JsonElement[]? stretches = null)
        {
            var plant = Json(fields ?? new { id });
            stretches ??= [];
            var guess = WateringGuess.Of(Read<Plant>(plant), logs.Select(Read<CareLog>), [], form,
                lit, hemisphere, Today, seasonFactor, stretches.Select(Read<AwayStretch>).ToList(), Time);
            cases.Add(new(name, new { today = Today, plant, logs, form, lit, hemisphere, seasonFactor, stretches }, guess));
        }

        Guess("no history", []);
        Guess("future date clamps days since", [Log(1, -1)]);
        Guess("two gaps", [Log(1, 21), Log(2, 14), Log(3, 7)]);
        Guess("three gaps out of order", Weekly());
        Guess("same day counts once and unrelated entries drop out",
            [Log(1, 15), Log(2, 15, CareKind.Fertilised), Log(3, 12, CareKind.Pruned),
             Log(4, 10, deleted: true), Log(5, 8, plant: 2), Log(6, 5)]);
        Guess("kinds that add water", [Log(1, 28), Log(2, 21, CareKind.Fertilised),
            Log(3, 14, CareKind.Flushed), Log(4, 7, CareKind.ToppedUp)], form: WateringForm.Reservoir);
        Guess("restart on the second watering", Weekly(), new { id, wateringSince = Today.AddDays(-21) });
        Guess("dormant pace", Weekly(), new { id, dormantSince = Today.AddDays(-14) });
        Guess("missing history crosses one gap", Weekly(),
            new { id, notLogged = new[] { new { from = Today.AddDays(-21), to = Today.AddDays(-14) } } });
        Guess("away during a gap", Weekly(), stretches:
            [Json(new { id = Id(9), from = Today.AddDays(-20), until = Today.AddDays(-16), kind = "Away" })]);

        JsonElement[] uneven = [Log(1, 30), Log(2, 26), Log(3, 20), Log(4, 10)];
        Guess("shortening days", uneven);
        Guess("southern spring", uneven, hemisphere: Hemisphere.Southern);
        Guess("light overrides season", uneven, lit: true, seasonFactor: 2);
        Guess("collection factor rounds half up", uneven, seasonFactor: 1.25);
        Guess("factor cannot shorten the median", uneven, seasonFactor: 0.5);
        Guess("last autumn takes priority over factor", [Log(5, 390), Log(6, 378), Log(7, 366), .. uneven], seasonFactor: 2.5);
        Guess("history older than a year", [Log(1, 430), Log(2, 420), Log(3, 410), Log(4, 400)]);

        static JsonElement Meter(int n, int ago, int value) => Log(n, ago, CareKind.MoistureReading, value);
        JsonElement[] dry = [Log(1, 14), Meter(2, 8, 3), Log(3, 7)];
        Guess("one completed dry cycle", dry);
        Guess("wet reading postpones the check", [.. dry, Meter(4, 1, 6)]);
        Guess("falling readings", [.. dry, Meter(4, 4, 8), Meter(5, 1, 6)]);
        Guess("rising readings", [.. dry, Meter(4, 4, 6), Meter(5, 1, 8)]);
        Guess("latest reading on the same day wins", [.. dry, Meter(5, 1, 3), Meter(4, 1, 8)]);
        Guess("custom threshold", dry, new { id, waterAt = 2 });
        Guess("reservoir ignores dry cycles", dry, form: WateringForm.Reservoir);
        Guess("in water", Weekly(), form: WateringForm.InWater);
        Check("watering-guess.json", "WateringGuess.Of for one plant with an empty timeline.", cases);
    }

    [Fact]
    public void SeasonsAndRest()
    {
        var cases = new List<Case>();
        void Season(string name, string date, GrowingSeason? season, Hemisphere hemisphere = Hemisphere.Northern,
            JsonElement[]? timeline = null)
        {
            var today = DateOnly.ParseExact(date, "yyyy-MM-dd");
            var plant = Json(new { id = Id(1), growingSeason = season });
            timeline ??= [];
            var model = Read<Plant>(plant);
            var periods = DormantPeriods.Of(model, timeline.Select(Read<TimelineEntry>), Time);
            cases.Add(new(name, new { today, plant, hemisphere, timeline }, new
            {
                daysShortening = Seasons.DaysShortening(today, hemisphere),
                brighterHalf = Seasons.InBrighterHalf(today, hemisphere),
                windowStart = RestSeason.WindowStart(model, periods, hemisphere, today)
            }));
        }

        Season("unspecified", "2026-03-20", null);
        Season("no rest", "2026-03-21", GrowingSeason.NoRest);
        Season("before northern winter rest", "2026-10-31", GrowingSeason.Summer);
        Season("northern winter rest begins", "2026-11-01", GrowingSeason.Summer);
        Season("last day across new year", "2027-01-29", GrowingSeason.Summer);
        Season("ninety days elapsed", "2027-01-30", GrowingSeason.Summer);
        Season("northern summer rest begins", "2026-06-01", GrowingSeason.Winter);
        Season("southern winter rest begins", "2026-05-01", GrowingSeason.Summer, Hemisphere.Southern);
        Season("southern summer rest begins", "2026-12-01", GrowingSeason.Winter, Hemisphere.Southern);
        foreach (var date in new[] { "06-20", "06-21", "09-20", "09-21", "12-20", "12-21" })
            Season($"southern daylight on {date}", $"2026-{date}", GrowingSeason.NoRest, Hemisphere.Southern);

        static JsonElement Change(int n, int month, string text) => Json(new
        {
            id = Id(n), subjectId = Id(1), subjectType = "Plant", kind = "Change", text,
            occurredAt = new DateTimeOffset(2025, month, 20, 12, 0, 0, TimeSpan.Zero).AddTicks(1234567)
        });
        var start = Change(2, 10, "Went dormant");
        var end = Change(3, 12, "Woke up from dormancy");
        Season("day before learned window", "2026-10-05", GrowingSeason.Summer, timeline: [start, end]);
        Season("learned two weeks early", "2026-10-06", GrowingSeason.Summer, timeline: [end, start]);
        Season("unfinished dormancy ignored", "2026-10-06", GrowingSeason.Summer, timeline: [start]);
        Season("too early to learn", "2026-10-06", GrowingSeason.Summer, timeline: [Change(2, 8, "Went dormant"), end]);
        Check("growing-seasons.json", "Daylight and the start of the current rest window, if any.", cases);
    }
}
