using System.Globalization;
using System.Text.Json;
using Stikling.Core.Measurements;
using Stikling.Core.Models;

namespace Stikling.Core.Tests.GoldenVectors;

public partial class GoldenVectors
{
    [Fact]
    public Task Growth_curves_keep_web_entry_links_and_order_custom_names() => GrowthCurveReviewExamples.Run();

    private static class GrowthCurveReviewExamples
    {
        private static readonly Guid Plant = Id(101);

        public static async Task Run()
        {
            var cases = new List<Case>();
            var notes = Enumerable.Range(0, 3).Select(i =>
            {
                var fields = new Dictionary<string, object?>();
                // The effective id stays 201..203. The storage id differs only for the first note.
                if (i == 1) fields["Id"] = Id(902);
                fields["id"] = Id(i == 0 ? 901 : 201 + i);
                if (i == 0) fields["Id"] = Id(201);
                fields["subjectId"] = Plant;
                fields["occurredAt"] = Now.AddDays(i);
                return Json(fields);
            }).ToArray();
            var heights = Enumerable.Range(0, 3).Select(i =>
                Json(new { id = Id(301 + i), subjectId = Plant, entryId = Id(201 + i), kind = "Height",
                    measuredAt = Now.AddDays(i), value = 8 + i })).ToArray();
            var heightCurves = await Curves(notes, heights);
            var pointIds = Assert.Single(heightCurves).Points.Select(p => p.EntryId).ToArray();
            Assert.Equal(new[] { Id(201), Id(202), Id(203) }, pointIds);
            cases.Add(new("Link every point to the last spelling of its history id.",
                new { plant = Plant, timeline = notes, measurements = heights }, pointIds));

            // Three shared notes give every own kind a complete curve. Bind ids in input order so
            // reversing it also checks the stable order of culture-equivalent but distinct names.
            string[] names = ["Blad-bredde", "Bladbredde", "Blad bredde", "Blad.bredde", "Blad/bredde",
                "Æble", "Aeble", "Groß", "Gross", "Ål", "Aal", "aAl", "ÅL", "Øje", "Oje", "Œuf", "Oeuf"];
            var entries = Enumerable.Range(201, 3).Select(Id).ToArray();
            var normalNotes = entries.Select(id => Json(new { id, subjectId = Plant })).ToArray();
            foreach (var reverse in new[] { false, true })
            {
                var kinds = (reverse ? names.Reverse() : names).Select((name, j) => new
                {
                    name, kindId = Id(410 + j), readingIds = Enumerable.Range(1001 + 3 * j, 3).Select(Id).ToArray()
                }).ToArray();
                var measurements = kinds.SelectMany(k => entries.Select((entryId, i) =>
                    Json(new { id = k.readingIds[i], subjectId = Plant, entryId,
                        ownKindId = k.kindId, ownKindName = k.name, value = 1 }))).ToArray();
                var orders = new Dictionary<string, string[]>();
                foreach (var language in new[] { "en-GB", "da-DK" })
                {
                    CultureInfo.CurrentCulture = CultureInfo.CurrentUICulture = CultureInfo.GetCultureInfo(language);
                    var sorted = await Curves(normalNotes, measurements);
                    Assert.Equal(names.Length, sorted.Count);
                    orders[language] = sorted.Select(c => c.Name).ToArray();
                }
                cases.Add(new($"Order all custom curves with {(reverse ? "reversed" : "forward")} input.",
                    new { plant = Plant, entries, kinds }, orders));
            }
            Check("growth-curve-review.json", "History links and the display order of custom curves from MeasurementService.CurvesForAsync.", cases);
        }

        private static Task<IReadOnlyList<GrowthCurve>> Curves(JsonElement[] entries, JsonElement[] rows)
        {
            var history = new FakeTimelineRepository();
            history.Entries.AddRange(entries.Select(Read<TimelineEntry>));
            var readings = new FakeMeasurementRepository();
            foreach (var row in rows.Select(Read<Measurement>)) readings.Measurements.Add(row.Id, row);
            return new MeasurementService(readings, new FakeOwnMeasureKindRepository(), history, Time).CurvesForAsync(Plant);
        }
    }
}
