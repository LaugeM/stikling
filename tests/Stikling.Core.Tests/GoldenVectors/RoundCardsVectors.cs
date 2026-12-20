using Stikling.Core.Care;
using Stikling.Core.Models;
using Stikling.Core.Plants;
using Stikling.Core.Today;

namespace Stikling.Core.Tests.GoldenVectors;

public partial class GoldenVectors
{
    [Fact]
    public async Task RoundCards()
    {
        var cases = new List<Case>();
        foreach (var (name, ago, dismissed, watering) in new[]
        {
            ("back today", 0, false, true), ("last day, reminders off", 2, false, false),
            ("dismissed", 1, true, true), ("ended three days ago", 3, false, true), ("still away", -1, false, true)
        })
        {
            var back = Today.AddDays(-ago);
            var key = PutOffs.BackList(back);
            var collection = new Collection(
                Json(new { id = UserSettings.SettingsId, wateringReminder = watering }),
                [
                    Json(new { id = Id(1), nickname = "Fern", needsAHand = new[] { "High up", "Heavy", "heavy" } }),
                    Json(new { id = Id(2), nickname = "Fig", attention = new Attention("Leaves", Today.AddDays(-6)) })
                ],
                Weekly(1, 14),
                [Json(new { id = Id(9), from = back.AddDays(-4), until = back, kind = "Away" })],
                dismissed ? [Json(new { id = PutOff.IdFor(key), key, until = back.AddDays(3) })] : []);
            var cutting = Json(new { id = Id(3), nickname = "Mint", medium = "Water", startedOn = Today.AddDays(-20) });
            var data = await Load(collection, 1) with { Propagations = [Read<Propagation>(cutting)] };
            var sections = TodaySections.For(data, Today, Time);
            var cards = GoingRound.ForBack(sections.BackRows, data.Plants, data.CareLogs, data.PlantChanges,
                null, data.Lights, data.Places, data.Stretches, Hemisphere.Northern, Time, watering, data.PutOffs);
            cases.Add(new(name, new
            {
                now = Now,
                collection = new
                {
                    collection.Settings, collection.Plants, collection.CareLogs, collection.AwayStretches, collection.PutOffs,
                    propagations = new[] { cutting }
                }
            }, new
            {
                sections.Holding,
                cards = cards.Select(c => new
                {
                    c.Subject.Id, c.Name, c.Form, c.DueNow, c.Dormant,
                    hand = c.Subject is Plant plant ? NeedsAHand.Line(plant) : null
                }),
                queue = GoingRound.Queue(cards, false),
                queueWithoutHelp = GoingRound.Queue(cards, true),
                startsInQueueWithoutHelp = Enumerable.Range(0, cards.Count + 1)
                    .Select(startAt => GoingRound.PositionIn(GoingRound.Queue(cards, true), startAt))
            }));
        }
        Check("round-cards.json", "Welcome back on Today, the round cards and the order without plants needing help.", cases);
    }
}
