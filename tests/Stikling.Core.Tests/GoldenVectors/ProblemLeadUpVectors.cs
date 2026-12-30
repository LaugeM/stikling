using System.Text.Json;
using Stikling.Core.Care;
using Stikling.Core.Models;
using Stikling.Core.Problems;
using Stikling.Core.Rooms;
using Stikling.Core.Timeline;

namespace Stikling.Core.Tests.GoldenVectors;

public partial class GoldenVectors
{
    /// <summary>Plant 1 has problem 90, which started on 20 October. Each case is what its page lists from before that.</summary>
    [Fact]
    public void What_happened_before_a_problem_started_is_listed()
    {
        var started = Today.AddDays(-12);
        DateOnly Ago(int days) => started.AddDays(-days);
        DateTimeOffset At(int days, int hour = 12) => new(Ago(days).ToDateTime(new(hour, 0)), TimeSpan.Zero);

        object Line(int id, int ago, string kind, string? @event = null, int hour = 12, int plant = 1, bool deleted = false,
            int? treatment = null, string subject = "Plant", string? text = null) => new
        {
            id = Id(id), subjectType = subject, subjectId = Id(plant), kind, @event, occurredAt = At(ago, hour), text = text ?? $"Line {id}",
            pestTreatmentId = treatment is { } t ? Id(t) : (Guid?)null, createdAt = Now, updatedAt = Now,
            deletedAt = deleted ? Now : (DateTimeOffset?)null
        };
        object Care(int id, int ago, string kind, object[]? products = null, int plant = 1, bool deleted = false, string? feed = null,
            decimal? litres = null, decimal? ec = null, decimal? ph = null, string? notes = null, int? own = null, string? ownName = null, int minute = 0) => new
        {
            id = Id(id), plantId = Id(plant), kind, occurredOn = Ago(ago), products = products ?? [], feedId = feed is null ? (Guid?)null : Id(60),
            feedName = feed, waterLitres = litres, ec, ph, notes, ownKindId = own is { } o ? Id(o) : (Guid?)null, ownKindName = ownName,
            createdAt = Now.AddMinutes(minute), updatedAt = Now, deletedAt = deleted ? Now : (DateTimeOffset?)null
        };
        object Case(int id, int ago, int[] foundOn, int[]? covers = null, int? resolved = null, bool deleted = false) => new
        {
            id = Id(id), pest = "Thrips", scope = "PickedPlants", status = resolved is null ? "Active" : "Resolved", startedOn = Ago(ago),
            resolvedOn = resolved is { } r ? Ago(r) : (DateOnly?)null, foundOnPlantIds = foundOn.Select(Id).ToArray(),
            plantIds = (covers ?? []).Select(Id).ToArray(), createdAt = Now, updatedAt = Now, deletedAt = deleted ? Now : (DateTimeOffset?)null
        };
        object Reading(int id, int ago, int place, int? lux = 1200, decimal? temperature = null, int? humidity = null, bool deleted = false) => new
        {
            id = Id(id), placeId = Id(place), day = Ago(ago), lux, temperatureC = temperature, humidityPercent = humidity,
            createdAt = Now, updatedAt = Now, deletedAt = deleted ? Now : (DateTimeOffset?)null
        };
        object Plant(int id, int? place, bool deleted = false) => new
        {
            id = Id(id), nickname = $"Plant {id}", placeId = place is { } p ? Id(p) : (Guid?)null, createdAt = Now.AddYears(-1), updatedAt = Now,
            deletedAt = deleted ? Now : (DateTimeOffset?)null
        };
        object[] places =
        [
            new { id = Id(30), name = "Living room", createdAt = Now, updatedAt = Now },
            new { id = Id(31), name = "Window", roomId = Id(30), createdAt = Now, updatedAt = Now },
            new { id = Id(32), name = "Kitchen", createdAt = Now, updatedAt = Now },
            new { id = Id(33), name = "Lounge", mergedIntoId = Id(30), createdAt = Now, updatedAt = Now, deletedAt = Now }
        ];
        object[] neighbours = [Plant(2, 30), Plant(3, 31), Plant(4, 32), Plant(5, 30, deleted: true)];
        object Dose(string name, decimal? amount = null) => new { name, amount, unit = "Millilitres", per = 1m, perUnit = "Litres" };

        var cases = new List<Case>();
        void Example(string name, int? place = 30, object[]? timeline = null, object[]? care = null, object[]? pests = null,
            object[]? readings = null, object[]? kinds = null)
        {
            var collection = Json(new
            {
                plants = neighbours.Prepend(Plant(1, place)).ToArray(), places,
                problems = new[] { new { id = Id(90), subjectType = "Plant", subjectId = Id(1), startedOn = started, signs = new[] { "YellowLeaves" }, createdAt = Now, updatedAt = Now } },
                timeline = timeline ?? [], careLogs = care ?? [], pestCases = pests ?? [], placeReadings = readings ?? [], ownCareKinds = kinds ?? []
            });
            T[] All<T>(string kind) => Read<T[]>(collection.GetProperty(kind));

            var plants = All<Plant>("plants");
            var known = new Places(All<Place>("places"));
            var names = CareLabels.Names(All<OwnCareKind>("ownCareKinds"));
            var items = ProblemLeadUp.Of(All<Problem>("problems")[0], plants[0], All<TimelineEntry>("timeline"), All<CareLog>("careLogs"),
                All<PestCase>("pestCases"), plants, known, All<PlaceReading>("placeReadings"), at => DateOnly.FromDateTime(at.UtcDateTime));
            cases.Add(new(name, new { problemId = Id(90), collection }, items.Select(i => new
            {
                day = i.Day, kind = i.Kind.ToString(), id = i.Entry?.Id ?? i.Care?.Id ?? i.PestCase?.Id ?? i.Reading!.Id,
                line = i.Care is { } log
                    ? HistoryText.CareLine(log, CareLabels.OwnName(log, names), log.Products.Count == 0 ? null : string.Join(" + ", log.Products))
                    : null,
                plantId = i.NearbyPlant?.Id,
                place = i.Reading is { } r ? known.NameOf(r.PlaceId) : null
            }).ToArray()));
        }

        Example("nothing logged");
        Example("the window's edges", timeline: [Line(10, 31, "Change"), Line(11, 30, "Change"), Line(12, 0, "Change", hour: 23), Line(13, -1, "Change", hour: 0)],
            care: [Care(20, 31, "Fertilised"), Care(21, 30, "Fertilised"), Care(22, 0, "Fertilised"), Care(23, -1, "Fertilised")],
            readings: [Reading(40, 31, 30), Reading(41, 30, 30), Reading(42, 0, 30), Reading(43, -1, 30)]);
        Example("deleted records", timeline: [Line(10, 2, "Change", deleted: true)], care: [Care(20, 2, "Fertilised", deleted: true)],
            pests: [Case(50, 2, [2], deleted: true), Case(51, 2, [5])], readings: [Reading(40, 2, 30, deleted: true)]);
        Example("which history lines count", timeline:
        [
            Line(10, 9, "Created"), Line(11, 8, "Change"), Line(12, 7, "Change", "MovedHouse"), Line(13, 6, "Change", "Pest"),
            Line(14, 6, "Change", "Pest", treatment: 70), Line(15, 5, "Change", "Problem"), Line(16, 5, "Change", "LookedOver"),
            Line(17, 5, "Change", "Measured"), Line(18, 5, "Note"), Line(19, 5, "Photo"), Line(24, 4, "Change", "Arrived"),
            Line(25, 4, "Created", "Arrived"), Line(26, 4, "Propagated"), Line(27, 3, "Change", plant: 2), Line(28, 3, "Change", subject: "Propagation")
        ]);
        Example("which care counts", care:
        [
            Care(20, 6, "Fertilised", [Dose("Hydro feed", 2.5m), Dose("Silica")], feed: "Spring", litres: 0.5m, ec: 1.2m, ph: 6m, notes: " Weak "),
            Care(21, 5, "Fertilised"), Care(22, 4, "ToppedUp", [Dose("Hydro feed")]), Care(23, 4, "ToppedUp"),
            Care(24, 3, "Watered", [Dose("Hydro feed")]), Care(25, 3, "Repotted"), Care(26, 2, "Fertilised", plant: 2)
        ]);
        Example("own kinds that count as feeding", care:
            [
                Care(20, 6, "Fertilised", own: 80, ownName: "Old name"), Care(21, 5, "Fertilised", own: 81, ownName: "Old name"),
                Care(22, 4, "Fertilised", own: 82, ownName: "Name on the entry")
            ],
            kinds:
            [
                new { id = Id(80), name = "Foliar feed", countsAs = "Fertilised", createdAt = Now, updatedAt = Now, deletedAt = (DateTimeOffset?)null },
                new { id = Id(81), name = "Removed feed", countsAs = "Fertilised", createdAt = Now, updatedAt = Now, deletedAt = (DateTimeOffset?)Now }
            ]);
        Example("pests on plants in the room", pests:
        [
            Case(50, 6, [2]), Case(51, 5, [3]), Case(52, 4, [4]), Case(53, 4, [1]), Case(54, 3, [4], covers: [1, 3, 2]), Case(55, 2, [2, 3])
        ]);
        Example("when a case overlaps the window", pests:
            [Case(50, 40, [2], resolved: 31), Case(51, 40, [2], resolved: 30), Case(52, 10, [2], resolved: 5), Case(53, -1, [2]), Case(54, 0, [2])]);
        Example("the spot's own readings", place: 31, readings: [Reading(40, 6, 31), Reading(41, 40, 31), Reading(42, 3, 30)]);
        Example("a spot whose readings are older", place: 31, readings: [Reading(41, 40, 31), Reading(42, 3, 30)]);
        Example("a spot without readings", place: 31, readings: [Reading(42, 3, 30, null, 21.5m, 40), Reading(43, 2, 33), Reading(44, 2, 32)]);
        Example("a plant without a place", place: null, pests: [Case(50, 2, [2])], readings: [Reading(40, 2, 30)]);
        Example("the order on a day", timeline: [Line(10, 5, "Change"), Line(11, 2, "Change", hour: 15), Line(12, 2, "Change", hour: 9)],
            care: [Care(20, 2, "Fertilised", minute: 2), Care(21, 2, "Fertilised", minute: 1)], pests: [Case(50, 2, [2])], readings: [Reading(40, 2, 30)]);

        Check("problem-lead-up.json", "What the page of an open problem lists from the 30 days before it started.", cases);
    }
}
