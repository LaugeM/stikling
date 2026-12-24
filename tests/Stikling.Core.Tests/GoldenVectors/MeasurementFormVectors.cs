using System.Globalization;
using Stikling.Core.Measurements;
using Stikling.Core.Models;
using Stikling.Core.Text;
using Stikling.Core.Timeline;

namespace Stikling.Core.Tests.GoldenVectors;

public partial class GoldenVectors
{
    [Fact]
    public async Task MeasurementFormsMatchTheNumbersAndRecordsOfTheWeb()
    {
        var cases = new List<Case>();
        static string Shown(decimal value) => value.ToString("0.#", CultureInfo.InvariantCulture);

        foreach (var inches in new[] { false, true })
        {
            using var unit = Lengths.Scope(inches ? LengthUnit.Inches : LengthUnit.Centimetres);
            var name = inches ? "inches" : "cm";
            foreach (var cm in new[] { 0m, 0.1m, 1m, 1.2m, 2.5m, 2.54m, 12.5m, 30m, 34.5m, 34.55m, 100m, 999.9m, 123456.7m })
                cases.Add(new Case($"{cm.ToString(CultureInfo.InvariantCulture)} cm in a box in {name}",
                    new { action = "shown", inches, value = cm }, Shown(MeasureText.ToInput(cm))));
            foreach (var typed in new[] { 0m, 0.05m, 0.25m, 1m, 4.85m, 5m, 12.5m, 13.6m, 39.37m, 1000m })
                cases.Add(new Case($"{typed.ToString(CultureInfo.InvariantCulture)} typed in {name}",
                    new { action = "typed", inches, text = typed.ToString(CultureInfo.InvariantCulture) },
                    MeasureText.FromInput(typed)));
        }

        var written = RoundNow.AddDays(-3);
        async Task Emptied(string name, int days)
        {
            var entry = new Dictionary<string, object?>
            {
                ["id"] = Id(40), ["createdBy"] = RoundPerson, ["subjectType"] = "Plant", ["subjectId"] = Id(1),
                ["occurredAt"] = written.ToOffset(RoundOffset), ["kind"] = "Note", ["text"] = "Measured it.",
                ["comesBackOn"] = RoundDay.AddDays(4), ["futureField"] = new { kept = true },
                ["createdAt"] = written, ["updatedAt"] = written
            };
            var world = new RoundWorld(RoundPerson, [], Json(new { timeline = new[] { entry } }));
            var stored = world.Timeline.Stored[Id(40)];
            var day = RoundDay.AddDays(days);
            var input = new { action = "emptied", day, now = RoundNow, person = RoundPerson, entry = Json(stored) };
            var service = new TimelineService(world.Timeline, new RoundPhotos(world), new RoundMeasurements(world), world.Time);
            await service.CorrectAsync(stored, " ", day, keepsMeasurements: true);
            cases.Add(new Case(name, input, world.Timeline.Written.ToList()));
        }

        await Emptied("A note emptied of its text stays as an entry of its measurements.", -3);
        await Emptied("The same when it moves to another day.", -5);

        Check("measurement-forms.json", "The numbers in the measurement boxes, and a note that becomes an entry of measurements.", cases);
    }
}
