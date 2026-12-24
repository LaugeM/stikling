using System.Globalization;
using System.Text.Json;
using Stikling.Core.Flowering;
using Stikling.Core.Models;
using Stikling.Core.Today;

namespace Stikling.Core.Tests.GoldenVectors;

public partial class GoldenVectors
{
    [Fact]
    public void Week_and_flowering_screen_rows_match_the_services() =>
        Check("week-flowering-screen.json", "Read the flowering calendar and the sparse week ahead before the page chooses its columns.",
            WeekFlowering.Cases());

    [Fact]
    public void Week_and_flowering_screen_review_matches_the_services() =>
        Check("week-flowering-review.json", "Compare which plants the week shows and the explicitly chosen cover for each visible plant.",
            WeekFlowering.ReviewCases());

    private static class WeekFlowering
    {
        public static List<Case> ReviewCases()
        {
            var day = new DateOnly(2026, 4, 20);
            var clock = new FixedTime(new DateTimeOffset(2026, 4, 20, 12, 0, 0, TimeSpan.Zero));
            var settings = Json(new { id = Id(99), wateringReminder = true });
            var logs = Enumerable.Range(1, 4).Select(n => Json(new { id = Id(300 + n), plantId = Id(1),
                kind = "Watered", occurredOn = day.AddDays(-7 * n) })).ToArray();
            var intervals = new[] { Json(new { id = Id(30), kind = "Rotated", every = 1, unit = "Days",
                startsOn = day.AddDays(-1) }) };
            var cases = new List<Case>();
            void Row(string name, string first, object last, Guid? cover, bool reference = false,
                bool deleted = false, string subject = "Plant", bool newerOverrides = false, bool nullableCover = false)
            {
                var fields = new Dictionary<string, object?> { ["id"] = Id(1), ["nickname"] = "Fern",
                    ["createdAt"] = day.AddYears(-2).ToString("yyyy-MM-dd", CultureInfo.InvariantCulture) + "T12:00:00Z",
                    ["status"] = first, ["STATUS"] = last, ["futureDescription"] = "Preserve this on disk" };
                if (newerOverrides) fields["coverPhotoId"] = Id(20);
                if (cover is not null || nullableCover) fields["CoverPhotoID"] = cover;
                var rawPlant = Json(fields);
                var plant = Read<Plant>(rawPlant);
                var photos = new[] { Json(new { id = Id(10), subjectType = subject, subjectId = Id(1),
                    takenAt = "2023-01-01T12:00:00Z", isReference = reference, deletedAt = deleted ? Now : (DateTimeOffset?)null }),
                    Json(new { id = Id(20), subjectType = "Plant", subjectId = Id(1), takenAt = "2024-01-01T12:00:00Z" }) };
                var hidden = photos.Select(Read<Photo>).Where(p => p.IsDeleted ||
                    (p.IsReference && p.SubjectType is SubjectType.Plant or SubjectType.Propagation)).Select(p => p.Id).ToHashSet();
                var data = new TodayData { Settings = Read<UserSettings>(settings), Plants = [plant],
                    CareLogs = logs.Select(Read<CareLog>).ToList(), CareIntervals = intervals.Select(Read<CareInterval>).ToList() };
                var row = WeekAhead.For(data, day, clock).FirstOrDefault(d => d.Day == day);
                var water = row?.Water.Select(w => w.Plant.Id).ToArray() ?? [];
                var care = row?.Care.SelectMany(g => g.Items).Select(i => i.Plant.Id).ToArray() ?? [];
                var shown = water.Length + care.Length > 0 ? Stikling.Core.Timeline.PhotoKinds.Shown(plant.CoverPhotoId, hidden) : null;
                cases.Add(new Case(name, new { day, language = "en", plantId = Id(1),
                    collection = new { plants = new[] { rawPlant }, settings, careLogs = logs, careIntervals = intervals, photos } },
                    new { water, care, cover = shown }));
            }
            Row("A sold plant is absent from both kinds of weekly row", "Active", "Sold", Id(10));
            Row("The last spelling can bring a plant back", "Sold", "Active", Id(10));
            Row("A numeric zero also brings the plant back", "Sold", 0, Id(10));
            Row("The last cover spelling chooses the older photo", "Active", "Active", Id(10), newerOverrides: true);
            Row("No choice shows the sprout even with two photos", "Active", "Active", null);
            Row("An explicit null clears the earlier cover choice", "Active", "Active", null, newerOverrides: true, nullableCover: true);
            Row("A chosen plant reference is hidden", "Active", "Active", Id(10), reference: true);
            Row("A chosen propagation reference is hidden", "Active", "Active", Id(10), reference: true, subject: "Propagation");
            Row("A deleted chosen photo is hidden", "Active", "Active", Id(10), deleted: true);
            Row("A cover that has not synced still has its chosen id", "Active", "Active", Id(90));
            Row("A reference on an unrelated subject kind is not in the hidden set", "Active", "Active", Id(10),
                reference: true, subject: "Wish");
            return cases;
        }

        public static List<Case> Cases()
        {
            var cases = new List<Case>();
            var plants = new[] {
                Json(new { id = Id(1), nickname = "Zulu" }), Json(new { id = Id(2), nickname = "Ål" }),
                Json(new { id = Id(3), nickname = "Æble" }), Json(new { id = Id(4), nickname = "Left", status = "Sold" }),
                Json(new { id = Id(5), nickname = "Deleted", deletedAt = Now })
            };
            var marks = new List<JsonElement>();
            void Mark(int plant, string stage, string on, bool deleted = false) => marks.Add(Json(new
            {
                id = Id(100 + marks.Count), plantId = Id(plant), stage, on, createdAt = Now.AddMinutes(marks.Count),
                deletedAt = deleted ? Now : (DateTimeOffset?)null
            }));
            void Calendar(string name, string dayText, string language = "en")
            {
                var old = CultureInfo.CurrentCulture;
                try
                {
                    CultureInfo.CurrentCulture = CultureInfo.GetCultureInfo(language);
                    var day = DateOnly.ParseExact(dayText, "yyyy-MM-dd", CultureInfo.InvariantCulture);
                    var calendar = FloweringCalendar.Build(plants.Select(Read<Plant>), marks.Select(Read<FloweringMark>), day);
                    static object Current(FloweringPlant p) => new { plantId = p.Plant.Id, since = p.Since.ToString() };
                    static object Past(CalendarPlant p) => new { plantId = p.Plant.Id, years = p.Years };
                    var collection = new { plants, floweringMarks = marks.ToArray() };
                    cases.Add(new Case(name, new { page = "calendar", day, language, collection },
                        new { inFlower = calendar.InFlowerNow.Select(Current), buds = calendar.BudsNow.Select(Current),
                            calendar.NextMonth, usually = calendar.UsuallyNextMonth.Select(Past),
                            months = calendar.Months.Select(m => m.Plants.Select(Past)) }));
                }
                finally { CultureInfo.CurrentCulture = old; }
            }
            Calendar("Empty calendar", "2024-01-03");
            Mark(1, "Buds", "2024");
            Calendar("Year only is current without a known month", "2024-02-01");
            Mark(1, "InFlower", "2024-02"); Mark(1, "InFlower", "2024-03-01"); Mark(1, "Done", "2024-04-02");
            Mark(2, "Buds", "2024-01-30"); Mark(2, "Done", "2024-03-02"); Mark(3, "InFlower", "2024-01"); Mark(3, "Done", "2024");
            Mark(4, "Buds", "2024-04-01"); Mark(5, "InFlower", "2024-05-01");
            Mark(1, "OlderAppUnknown", "2024-05-01"); Mark(1, "Buds", "2024-05-01", deleted: true);
            Calendar("Leap day and a year-only end", "2024-05-01");
            Calendar("Earlier calendar years and Danish plant order", "2024-12-29", "da");
            Mark(1, "InFlower", "2025-01-01"); Mark(2, "Buds", "2025-01-01"); Mark(3, "InFlower", "2025-01-01");
            Calendar("Open flowers exclude next-month suggestions", "2025-01-01", "da");
            Calendar("Still current at 120 days", "2025-05-01");
            Calendar("Stale after 120 days only covers the last mark", "2025-05-02");
            Calendar("Forgotten flowerings remain in their old months", "2026-02-01");
            Mark(1, "Buds", "2026-01-25"); Mark(1, "Buds", "2026-02-02"); Mark(1, "InFlower", "2026-02-14");
            Mark(1, "Buds", "2026-02-26"); Mark(2, "Done", "2026-02-25");
            Calendar("Overlapping periods count each plant year only once", "2026-03-08");

            var starts = new DateOnly(2026, 4, 20);
            var active = plants.Take(1).ToArray();
            foreach (var offset in new[] { -3, 0, 3, 6, 7, 8 })
            {
                var logs = Enumerable.Range(0, 4).Select(n => Json(new { id = Id(300 + n), plantId = Id(1),
                    kind = "Watered", occurredOn = starts.AddDays(offset - 7 - n * 7) })).ToArray();
                var away = new[] { Json(new { id = Id(320), from = starts.AddDays(2), until = starts.AddDays(4), kind = "Away" }) };
                var settings = Json(new { id = Id(99), wateringReminder = true });
                var data = new TodayData { Settings = Read<UserSettings>(settings), Plants = active.Select(Read<Plant>).ToList(),
                    CareLogs = logs.Select(Read<CareLog>).ToList(), Stretches = away.Select(Read<AwayStretch>).ToList() };
                var dayClock = new FixedTime(new DateTimeOffset(2026, 4, 20, 12, 0, 0, TimeSpan.Zero));
                var days = WeekAhead.For(data, starts, dayClock);
                cases.Add(new Case($"Due day {offset} with an away stretch",
                    new { page = "week", day = starts, language = "en", collection = new { plants = active, settings, careLogs = logs, awayStretches = away } },
                    days.Select(d => new { d.Day, d.Away, plants = d.Water.Select(w => w.Plant.Id) })));
            }
            return cases;
        }
    }
}
