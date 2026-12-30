using Stikling.Core.Models;
using Stikling.Core.Plants;

namespace Stikling.Core.Tests.GoldenVectors;

public partial class GoldenVectors
{
    [Fact]
    public async Task Lost_watering_uses_only_the_chosen_field_and_never_logs_care()
    {
        var cases = new List<Case>();
        foreach (var mode in new[] { "SinceLastWatering", "FromDay", "StartOver" })
        {
            var plants = new FakePlantRepository();
            var history = new FakeTimelineRepository();
            var service = new PlantService(plants, history, Time);
            DateOnly Day(int ago) => Today.AddDays(-ago);
            var older = new NotLoggedStretch(Day(40), Day(35));
            var test = new Plant { Id = Id(1), Nickname = "Paper leaf", WateringSince = Day(20), NotLogged = [older] };
            var empty = new Plant { Id = Id(2), Nickname = "Seed" };
            await plants.SaveAsync(test);
            await plants.SaveAsync(empty);
            var logs = new[] {
                new CareLog { PlantId = test.Id, OccurredOn = Day(12), Kind = CareKind.Watered },
                new CareLog { PlantId = test.Id, OccurredOn = Day(8), Kind = CareKind.ToppedUp },
                new CareLog { PlantId = test.Id, OccurredOn = Day(3), Kind = CareKind.MoistureReading },
                new CareLog { PlantId = test.Id, OccurredOn = Day(1), Kind = CareKind.Watered, DeletedAt = Now },
            };
            var from = mode == "FromDay" ? Day(6) : (DateOnly?)null;
            Task<int> Save() => mode == "StartOver" ? service.LostTrackAsync([test, empty])
                : service.NotLoggedAsync([test, empty], logs, from);
            var count = await Save();
            var again = await Save();
            cases.Add(new Case(mode, new { today = Today, from, since = Day(20), older,
                ids = new[] { test.Id, empty.Id }, logs = logs.Select(l => new { l.PlantId, l.OccurredOn, l.Kind, l.DeletedAt }) },
                new { count, again, plants = new[] { test, empty }.Select(p => new { plants.Plants[p.Id].WateringSince,
                    plants.Plants[p.Id].NotLogged }), historyCount = history.Entries.Count }));
        }
        Check("lost-watering.json", "PlantService.NotLoggedAsync and LostTrackAsync: two plants and the same choice twice.", cases);
    }
}
