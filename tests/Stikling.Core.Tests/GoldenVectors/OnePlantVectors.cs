using System.Text.Json;
using Stikling.Core.Models;
using Stikling.Core.Timeline;
using Stikling.Core.Today;

namespace Stikling.Core.Tests.GoldenVectors;

public partial class GoldenVectors
{
    [Fact]
    public void JustOnePlant()
    {
        var flag = new Attention("Drooping", Today.AddDays(-9));
        var newer = new Attention("Yellow leaves", Today.AddDays(-2));
        var later = new Attention("Check roots", Today.AddDays(-20));
        var away = Json(new { id = Id(90), from = Today.AddDays(-1), until = Today.AddDays(3), kind = "Away" });

        static object Entry(int n, int plant, DateTimeOffset at, string kind = "Note", string? @event = null) => new
        {
            id = Id(100 + n), subjectType = "Plant", subjectId = Id(plant), occurredAt = at, kind, @event,
            createdAt = at, updatedAt = at
        };

        var cases = new List<Case>();
        void Add(string name, object[] plants, object[] timeline, JsonElement[]? stretches = null)
        {
            var collection = new
            {
                plants = plants.Select(p => Json(p)).ToArray(),
                timeline = timeline.Select(e => Json(e)).ToArray(),
                awayStretches = stretches ?? []
            };
            var all = collection.plants.Select(Read<Plant>).ToList();
            var last = TimelineActivity.LastBefore(collection.timeline.Select(Read<TimelineEntry>), Now.AddDays(1));
            var seen = new HashSet<Guid>();
            var sequence = new List<Guid>();
            while (OnePlant.Pick(all, last, collection.awayStretches.Select(Read<AwayStretch>).ToList(), Today, Time, seen) is { } plant)
            {
                seen.Add(plant.Id);
                sequence.Add(plant.Id);
            }
            cases.Add(new(name, new { now = Now, collection }, new { sequence }));
        }

        Add("flagged first, oldest flag before the rest, then the name",
        [
            new { id = Id(1), nickname = "Zebra plant" },
            new { id = Id(2), nickname = "Aloe", attention = newer },
            new { id = Id(3), nickname = "Monstera", attention = flag },
            new { id = Id(4), nickname = "Basil", attention = flag }
        ], []);

        Add("a flag that starts later is not first",
        [
            new { id = Id(1), nickname = "Fern" },
            new
            {
                id = Id(2), nickname = "Fig", attention = later,
                attentionLater = new { flagSince = later.Since, from = Today.AddDays(5).ToString("yyyy-MM-dd") }
            },
            new
            {
                id = Id(3), nickname = "Ivy", attention = newer,
                attentionLater = new { flagSince = Today.AddDays(-99).ToString("yyyy-MM-dd"), from = Today.AddDays(5).ToString("yyyy-MM-dd") }
            }
        ], []);

        Add("longest since a look, a plant never looked at counts as longest, today's looks are left out",
        [
            new { id = Id(1), nickname = "Recent" },
            new { id = Id(2), nickname = "Old" },
            new { id = Id(3), nickname = "Never" },
            new { id = Id(4), nickname = "Today" },
            new { id = Id(5), nickname = "Measured" }
        ],
        [
            Entry(1, 1, Now.AddDays(-1)),
            Entry(2, 2, Now.AddDays(-20), "Photo"),
            Entry(3, 4, Now.AddHours(-1), "Change", "LookedOver"),
            Entry(4, 5, Now.AddDays(-8), "Change", "Measured"),
            Entry(5, 3, Now.AddDays(-30), "Change")
        ]);

        Add("dormant plants, plants that have left and deleted plants are left out",
        [
            new { id = Id(1), nickname = "Asleep", dormantSince = Today.AddDays(-30), attention = flag },
            new { id = Id(2), nickname = "Gone", status = "Died" },
            new { id = Id(3), nickname = "Deleted", deletedAt = Now },
            new { id = Id(4), nickname = "Potted in", pottedWithPlantId = Id(5) },
            new { id = Id(5), nickname = "Here" }
        ], []);

        Add("nothing in away time", [new { id = Id(1), nickname = "Fern", attention = flag }], [], [away]);
        Add("no plants", [], []);

        Check("one-plant.json", "Just one plant: the plants Today offers one after another, until there is none.", cases);
    }
}
