using System.Text.Json;
using Stikling.Core.Care;
using Stikling.Core.Lights;
using Stikling.Core.Models;
using Stikling.Core.Pests;
using Stikling.Core.Plants;
using Stikling.Core.Problems;

namespace Stikling.Core.Tests.GoldenVectors;

public partial class GoldenVectors
{
    [Fact]
    public void Causes_are_ranked_for_the_symptom_check()
    {
        // Every fact on its own, in the way the page can take one out again
        var facts = new (string Name, SymptomFacts Facts)[]
        {
            ("Arrived", new() { Changes = [new(RecentChangeKind.Arrived, Today)] }),
            ("Repotted", new() { Changes = [new(RecentChangeKind.Repotted, Today)] }),
            ("Moved", new() { Changes = [new(RecentChangeKind.Moved, Today)] }),
            ("DarkerThanItLikes", new() { Light = LightFit.Darker }),
            ("BrighterThanItLikes", new() { Light = LightFit.Brighter }),
            ("LikesDryOut", new() { LikesDryOut = true }),
            ("LikesHumidity", new() { LikesHighHumidity = true }),
            ("Meter:8:3", new() { Meter = new(8, Today, 0) }),
            ("Meter:5:3", new() { Meter = new(5, Today, 0) }),
            ("Meter:5:5", new() { Meter = new(5, Today, 0), DryAt = 5 }),
            ("WateredRecently", new() { WateredRecently = true }),
            ("LongerThanUsual", new() { LongerThanUsual = true }),
            ("FedLastMonth", new() { FedLastMonth = true }),
            ("Feedings:4", new() { FeedingsLast3Months = 4 }),
            ("Feedings:3", new() { FeedingsLast3Months = 3 }),
            ("Feedings:0", new() { FeedingsLast3Months = 0 }),
            ("NotRepotted", new() { NotRepottedInTwoYears = true }),
            ("PestCase", new() { OpenPestCase = true }),
            ("Resting", new() { Resting = true }),
            ("WaterCulture", new() { WaterCulture = true }),
            ("DarkerHalf", new() { DarkerHalf = true }),
            ("HeatingHalf", new() { HeatingHalf = true }),
        };
        (WhichLeaves Leaves, HowFast Speed, SoilNow Soil)[] answers =
        [
            .. Enum.GetValues<WhichLeaves>().Select(l => (l, HowFast.NotSure, SoilNow.NotSure)),
            .. Enum.GetValues<HowFast>().Skip(1).Select(f => (WhichLeaves.NotSure, f, SoilNow.NotSure)),
            .. Enum.GetValues<SoilNow>().Skip(1).Select(s => (WhichLeaves.NotSure, HowFast.NotSure, s)),
            (WhichLeaves.Older, HowFast.FewDays, SoilNow.Wet)
        ];
        ProblemSign[][] picked =
        [
            .. Enum.GetValues<ProblemSign>().Select(s => new[] { s }),
            [ProblemSign.YellowLeaves, ProblemSign.Drooping], [ProblemSign.Drooping, ProblemSign.LeafDrop],
            [ProblemSign.BrownTips, ProblemSign.Spots], [ProblemSign.PaleLeaves, ProblemSign.PaleNewGrowth],
            [ProblemSign.Sticky, ProblemSign.Curled, ProblemSign.YellowLeaves], Enum.GetValues<ProblemSign>()
        ];

        static string[] Listed(SymptomResult result) =>
            [.. result.Causes.Select(c => $"{c.Kind} {c.Points} [{string.Join(" ", c.Because)}] [{string.Join(" ", c.Sources)}]")];

        var cases = picked.Select(signs => new Case(string.Join(", ", signs),
            new { signs = signs.Select(s => s.ToString()).ToArray() },
            answers.Select(a => new
            {
                leaves = a.Leaves.ToString(), speed = a.Speed.ToString(), soil = a.Soil.ToString(), fact = (string?)null,
                causes = Listed(SymptomCheck.Rank(signs, a.Leaves, a.Speed, a.Soil, SymptomFacts.None))
            }).Concat(facts.Select(f => new
            {
                leaves = "Older", speed = "FewDays", soil = "NotSure", fact = (string?)f.Name,
                causes = Listed(SymptomCheck.Rank(signs, WhichLeaves.Older, HowFast.FewDays, SoilNow.NotSure, f.Facts))
            })).ToArray())).ToList();

        Check("symptom-check.json", "The likely causes the symptom check lists for the signs picked, for each answer and each fact.", cases);
    }

    [Fact]
    public Task Facts_are_gathered_for_the_symptom_check() => SymptomVectors.Run();

    private static class SymptomVectors
    {
        private static object Log(int id, string kind, DateOnly on, int? moisture = null, bool deleted = false, int plant = 1, int minute = 0) => new
        {
            id = Id(id), plantId = Id(plant), kind, occurredOn = on, moisture, createdAt = Now.AddDays(-1).AddMinutes(minute),
            updatedAt = Now.AddDays(-1), deletedAt = deleted ? Now : (DateTimeOffset?)null
        };

        private static object Line(int id, string text, DateTimeOffset at, bool deleted = false) => new
        {
            id = Id(id), subjectType = "Plant", subjectId = Id(1), kind = "Change", occurredAt = at, text, createdAt = at, updatedAt = at,
            deletedAt = deleted ? Now : (DateTimeOffset?)null
        };

        private static object Case(int id, string scope, string status = "Active", int? place = null, int[]? plants = null, bool deleted = false) => new
        {
            id = Id(id), pest = "Thrips", scope, status, placeId = place is { } p ? Id(p) : (Guid?)null,
            plantIds = (plants ?? []).Select(Id).ToArray(), startedOn = Today.AddDays(-5), createdAt = Now, updatedAt = Now,
            deletedAt = deleted ? Now : (DateTimeOffset?)null
        };

        public static async Task Run()
        {
            var cases = new List<GoldenVectors.Case>();

            async Task Example(string name, object plant, object[]? care = null, object[]? timeline = null, object[]? places = null,
                object[]? pots = null, object[]? pestCases = null, DateTimeOffset? at = null)
            {
                var now = at ?? Now;
                var collection = Json(new
                {
                    plants = new[] { plant }, careLogs = care ?? [], timeline = timeline ?? [], places = places ?? [],
                    pots = pots ?? [], pestCases = pestCases ?? []
                });
                T[] All<T>(string kind) => Read<T[]>(collection.GetProperty(kind));

                var plants = new FakePlantRepository();
                foreach (var p in All<Plant>("plants")) plants.Plants[p.Id] = p;
                var logs = new FakeCareLogRepository();
                logs.Logs.AddRange(All<CareLog>("careLogs"));
                var history = new FakeTimelineRepository();
                history.Entries.AddRange(All<TimelineEntry>("timeline"));
                var rooms = new FakePlaceRepository();
                foreach (var p in All<Place>("places")) rooms.Places[p.Id] = p;
                var potList = new FakePotRepository();
                foreach (var p in All<Pot>("pots")) potList.Pots[p.Id] = p;
                var pests = new FakePestCaseRepository();
                foreach (var c in All<PestCase>("pestCases")) pests.Cases[c.Id] = c;
                var service = new SymptomCheckService(plants, logs, history, potList, new FakeGrowLightRepository(), rooms,
                    new FakeAwayStretchRepository(), pests, new FixedTime(now));

                var found = await service.ForAsync(plants.Plants[Id(1)]);
                var f = found.Facts;
                cases.Add(new(name, new { now, plantId = Id(1), collection }, new
                {
                    changes = f.Changes.Select(c => $"{c.Kind} {c.Day:yyyy-MM-dd}").ToArray(),
                    meter = f.Meter is { } m ? $"{m.Value} {m.On:yyyy-MM-dd} {m.DaysAgo}" : null,
                    dryAt = f.DryAt, feedings = f.FeedingsLast3Months,
                    facts = Enum.GetValues<SymptomFactKind>().Where(f.Has).Select(k => k.ToString()).ToArray(),
                    lines = found.Lines.Select(l => new { kind = l.Kind.ToString(), text = l.Text }).ToArray(),
                    soil = found.SoilFromMeter?.ToString(), meterDay = found.MeterDay
                }));
            }

            object Plant(object? extra = null)
            {
                var record = JsonSerializer.SerializeToNode(new
                {
                    id = Id(1), nickname = "Hoya", acquiredOn = "2020-05", createdAt = Now.AddYears(-1), updatedAt = Now.AddYears(-1)
                }, JsonSerializerOptions.Web)!.AsObject();
                if (extra is not null)
                    foreach (var (key, value) in JsonSerializer.SerializeToNode(extra, JsonSerializerOptions.Web)!.AsObject())
                        record[key] = value?.DeepClone();
                return record;
            }

            DateOnly Ago(int days) => Today.AddDays(-days);
            var summer = new DateTimeOffset(2026, 6, 15, 12, 0, 0, TimeSpan.Zero);

            await Example("nothing known in the darker half", Plant());
            await Example("nothing known in the brighter half", Plant(), at: summer);
            await Example("never repotted and got lately", Plant(new { acquiredOn = "2025-03" }));
            await Example("no day it was got", Plant(new { acquiredOn = (string?)null }));
            await Example("got exactly two years ago", Plant(new { acquiredOn = "2024-11-01" }));
            await Example("got two years and a day ago", Plant(new { acquiredOn = "2024-10-31" }));
            await Example("arrived, repotted and moved", Plant(new { acquiredOn = Ago(12).ToString("yyyy-MM-dd"), placeId = Id(30) }),
                care: [Log(10, "Repotted", Ago(8)), Log(11, "Repotted", Ago(200)), Log(12, "Repotted", Ago(1), deleted: true)],
                timeline: [Line(20, "Moved from Kitchen to Hall", Now.AddDays(-5)), Line(21, "Light: Low light\nMoved to Kitchen", Now.AddDays(-9)),
                    Line(22, "Moved to Bath", Now.AddDays(-1), deleted: true)],
                places: [new { id = Id(30), name = "Hall", createdAt = Now, updatedAt = Now }]);
            await Example("a move with no place any more", Plant(), timeline: [Line(20, "Moved to Kitchen", Now.AddDays(-5))]);
            await Example("changes on the edge of four weeks", Plant(new { acquiredOn = Ago(29).ToString("yyyy-MM-dd") }), care: [Log(10, "Repotted", Ago(28))]);
            await Example("a repot dated to come", Plant(), care: [Log(10, "Repotted", Ago(-2))]);
            await Example("arrived in a month that is known", Plant(new { acquiredOn = "2026-10" }));
            await Example("stands darker than it likes", Plant(new { light = "Low", likesLight = "BrightIndirect" }));
            await Example("stands brighter than it likes", Plant(new { light = "DirectSun", likesLight = "Medium" }));
            await Example("stands as it likes", Plant(new { light = "Medium", likesLight = "Medium", likesWater = "EvenlyMoist", likesHumidity = "Medium" }));
            await Example("likes to dry out and high humidity", Plant(new { light = "Low", likesWater = "DryOut", likesHumidity = "High" }));
            await Example("stored numeric care preferences count in the symptom check", Plant(new { light = 0, likesLight = "DirectSun", likesWater = 0, likesHumidity = "2" }));
            await Example("a reading fills in the soil", Plant(), care: [Log(10, "MoistureReading", Ago(2), 8), Log(11, "MoistureReading", Ago(5), 1)]);
            await Example("two readings on a day", Plant(), care: [Log(10, "MoistureReading", Ago(1), 8, minute: 1), Log(11, "MoistureReading", Ago(1), 4, minute: 2)]);
            await Example("a reading that is too old for the soil", Plant(), care: [Log(10, "MoistureReading", Ago(3), 2)]);
            await Example("a reading that is a week old", Plant(), care: [Log(10, "MoistureReading", Ago(7), 2)]);
            await Example("a reading that is too old", Plant(), care: [Log(10, "MoistureReading", Ago(8), 2)]);
            await Example("a reading at its own watering level", Plant(new { waterAt = 5 }), care: [Log(10, "MoistureReading", Ago(0), 5)]);
            await Example("a reading before it was last watered", Plant(), care: [Log(10, "MoistureReading", Ago(2), 1), Log(11, "Watered", Ago(2))]);
            await Example("a reading after it was last watered", Plant(), care: [Log(10, "MoistureReading", Ago(1), 6), Log(11, "Watered", Ago(3))]);
            await Example("a reading before the count began", Plant(new { wateringSince = Ago(1) }), care: [Log(10, "MoistureReading", Ago(2), 6)]);
            await Example("watered today", Plant(), care: [Log(10, "Watered", Ago(0))]);
            await Example("longer than its usual gap", Plant(), care: [.. Enumerable.Range(0, 6).Select(i => Log(10 + i, "Watered", Ago(12 + i * 7)))]);
            await Example("within its usual gap", Plant(), care: [.. Enumerable.Range(0, 6).Select(i => Log(10 + i, "Watered", Ago(5 + i * 7)))]);
            await Example("fed often", Plant(), care: [Log(10, "Fertilised", Ago(30)), Log(11, "Fertilised", Ago(40)), Log(12, "Fertilised", Ago(50)),
                Log(13, "Fertilised", Ago(90)), Log(14, "Fertilised", Ago(40))]);
            await Example("fed on the edges", Plant(), care: [Log(10, "Fertilised", Ago(31)), Log(11, "Fertilised", Ago(91)), Log(12, "Fertilised", Ago(-1))]);
            await Example("in its rest time", Plant(new { growingSeason = "Summer" }));
            await Example("outside its rest time", Plant(new { growingSeason = "Summer" }), at: summer);
            await Example("marked as dormant", Plant(new { dormantSince = Ago(3) }), care: [Log(10, "Fertilised", Ago(60))]);
            await Example("in water", Plant(new { medium = "Water" }));
            await Example("in a self-watering pot", Plant(new { innerPotId = Id(40) }),
                pots: [new { id = Id(40), name = "Wick", selfWatering = "Wick", createdAt = Now, updatedAt = Now }]);
            await Example("an open case everywhere", Plant(), pestCases: [Case(50, "Everywhere")]);
            await Example("an open case in its room", Plant(new { placeId = Id(31) }), pestCases: [Case(50, "Room", "Monitoring", place: 30)],
                places: [new { id = Id(30), name = "Hall", createdAt = Now, updatedAt = Now },
                    new { id = Id(31), name = "Shelf", roomId = Id(30), createdAt = Now, updatedAt = Now }]);
            await Example("cases that aren't on it", Plant(), pestCases: [Case(50, "PickedPlants", plants: [2]), Case(51, "Everywhere", "Resolved"),
                Case(52, "Everywhere", deleted: true)]);

            Check("symptom-facts.json", "What the symptom check gathers about a plant, with the lines that show it in English.", cases);
        }
    }
}
