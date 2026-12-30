using System.Globalization;
using Stikling.Core.Models;
using Stikling.Core.Timeline;
using Stikling.Core.Today;

namespace Stikling.Core.Tests.GoldenVectors;

public partial class GoldenVectors
{
    [Fact]
    public void TodayPhotoMemoriesAnniversariesAndSeason()
    {
        var cases = new List<Case>();
        object PlantRow(int id, string name, string? when, string status = "Active", bool elsewhere = false) =>
            new { id = Id(id), nickname = name, acquiredOn = when, status, livesElsewhere = elsewhere };
        object Pic(int id, int subject, string when, bool reference = false, string type = "Plant", bool deleted = false) =>
            new { id = Id(id), subjectId = Id(subject), subjectType = type, takenAt = when, isReference = reference,
                deletedAt = deleted ? Now : (DateTimeOffset?)null };
        void Add(string name, string today, object[] plants, object[] photos, int offset = 0,
            object[]? putOffs = null, int? hidden = null, string lang = "en")
        {
            CultureInfo.CurrentCulture = CultureInfo.CurrentUICulture = CultureInfo.GetCultureInfo(lang);
            var day = DateOnly.Parse(today, CultureInfo.InvariantCulture);
            DateOnly Local(DateTimeOffset t) => DateOnly.FromDateTime(t.ToOffset(TimeSpan.FromHours(offset)).DateTime);
            var ps = plants.Select(v => Read<Plant>(Json(v))).ToList();
            var pics = photos.Select(v => Read<Photo>(Json(v))).ToList();
            var pp = putOffs ?? [];
            var memory = Memories.Pick(ps, pics, day, Local);
            var anniversaries = Anniversaries.For(ps, day, PutOffs.From(pp.Select(v => Read<PutOff>(Json(v))), day));
            var settings = new { id = Id(80), yearHiddenFor = hidden };
            cases.Add(new(name, new { today, offset, lang, collection = new { plants, photos, putOffs = pp, settings } }, new
            {
                memory = memory is null ? null : new { plant = memory.Plant.Id, old = memory.Old.Id, newest = memory.Newest.Id,
                    memory.Months, oldAge = PhotoDayCount.PlantAge(memory.Plant, Local(memory.Old.TakenAt)),
                    newestAge = PhotoDayCount.PlantAge(memory.Plant, Local(memory.Newest.TakenAt)) },
                anniversaries = anniversaries.Select(a => new { plant = a.Plant.Id, a.Years,
                    key = PutOffs.Anniversary(a.Plant.Id, a.WindowYear), backOn = a.ShowUntil.AddDays(1) }).ToArray(),
                season = YearSeason.For(day, hidden)
            }));
        }
        object[] winter = [PlantRow(1, "Fern", "2022-12-29"), PlantRow(2, "Ficus", "2023-01"), PlantRow(3, "Year", "2021"),
            PlantRow(4, "Gone", "2020-12-30", "Died"), PlantRow(5, "Elsewhere", "2019-01", elsewhere: true)];
        object[] history = [Pic(11, 1, "2024-01-01T22:35:00Z"), Pic(12, 1, "2024-01-01T22:30:00Z"),
            Pic(13, 1, "2025-07-02T10:00:00Z"), Pic(14, 1, "2025-12-20T14:00:00Z"),
            Pic(15, 1, "2023-01-01T22:45:00Z", reference: true), Pic(16, 1, "2022-01-02T12:00:00Z", deleted: true),
            Pic(17, 1, "2022-01-02T12:00:00Z", type: "Propagation")];
        Add("local January day, earliest photo, longest anniversary and December window", "2026-01-02", winter, history, 2);
        Add("the same photos one local day earlier", "2026-01-02", winter, history, -2);
        var key = PutOffs.Anniversary(Id(1), 2025);
        Add("stored shared dismissal, hidden personal season", "2026-01-04", winter, [], putOffs:
            [new { id = PutOff.IdFor(key), key, until = "2026-01-05" }], hidden: 2025);
        Add("a December dismissal does not carry into the next window", "2026-12-29", winter, [], putOffs:
            [new { id = PutOff.IdFor(key), key, until = "2026-01-05" }], hidden: 2025);
        Add("February 29 reaches February 28 in years without a leap day", "2028-02-29",
            [PlantRow(1, "Fern", "2024-02-29")], [Pic(11, 1, "2027-02-28T07:00:00Z"), Pic(12, 1, "2028-02-28T10:00:00Z")]);
        Add("February 29 anniversary in a common year", "2026-02-28", [PlantRow(1, "Fern", "2024-02-29")], []);
        Add("six months and thirty days apart, dates just after arrival", "2026-08-31", [PlantRow(1, "Fern", "2026-02-28")],
            [Pic(11, 1, "2026-02-28T23:00:00Z"), Pic(12, 1, "2026-03-30T00:00:00Z")]);
        Add("twenty-nine days apart is not enough", "2026-08-31", [PlantRow(1, "Fern", "2026-02")],
            [Pic(11, 1, "2026-02-28T07:00:00Z"), Pic(12, 1, "2026-03-29T10:00:00Z")]);
        Add("more photos before local name and id", "2026-06-07", [PlantRow(3, "Ål", "2025-06"), PlantRow(2, "Ål", "2025-06"),
            PlantRow(1, "Bregne", "2025-06"), PlantRow(4, "Æble", "2025-06")],
            new[] { 1, 2, 3, 4 }.SelectMany(i => i == 1
                ? new[] { Pic(i * 10, i, "2025-06-07T08:00:00Z"), Pic(i * 10 + 2, i, "2026-06-06T09:00:00Z") }
                : new[] { Pic(i * 10, i, "2025-06-07T08:00:00Z"), Pic(i * 10 + 1, i, "2025-10-01T08:00:00Z"),
                    Pic(i * 10 + 2, i, "2026-06-06T09:00:00Z") }).ToArray(), lang: "da");
        foreach (var date in new[] { "2026-11-30", "2026-12-01", "2027-01-15", "2027-01-16" })
            Add("season boundary " + date, date, [], []);
        Check("today-memories.json", "Old photos with their ages, anniversaries with the shared key and exclusive return day, and the per-person year promotion.", cases);
    }
}
