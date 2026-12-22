using System.Globalization;
using System.Text.Json;
using Stikling.Core.Care;
using Stikling.Core.Models;
using Stikling.Core.Pests;
using Stikling.Core.Search;
using Stikling.Core.Timeline;

namespace Stikling.Core.Tests.GoldenVectors;

public partial class GoldenVectors
{
    private static string SearchLabel(Enum value, bool da) => value switch
    {
        GrowingMedium.Soil => da ? "Jord" : "Soil",
        GrowingMedium.OrchidBark => da ? "Orkidébark" : "Orchid bark",
        GrowingMedium.Leca => "LECA",
        GrowingMedium.Pon => "PON",
        GrowingMedium.Perlite => "Perlite",
        GrowingMedium.Sphagnum => da ? "Sphagnummos" : "Sphagnum moss",
        GrowingMedium.Water => da ? "Vand" : "Water",
        GrowingMedium.CormRiser => da ? "Knoldstativ" : "Corm riser",
        GrowingMedium.Other => da ? "Andet" : "Other",
        CareKind.Watered => da ? "Vandet" : "Watered",
        CareKind.Fertilised => da ? "Gødet" : "Fertilised",
        CareKind.ToppedUp => da ? "Fyldt op" : "Topped up",
        CareKind.Flushed => da ? "Skyllet igennem" : "Flushed",
        CareKind.Repotted => da ? "Ompottet" : "Repotted",
        CareKind.Pruned => da ? "Beskåret" : "Pruned",
        CareKind.Rotated => da ? "Drejet" : "Rotated",
        CareKind.LeavesCleaned => da ? "Blade renset" : "Leaves cleaned",
        CareKind.Harvested => da ? "Høstet" : "Harvested",
        CareKind.MoistureReading => da ? "Fugtmåling" : "Moisture reading",
        PropagationCareKind.Watered => da ? "Vandet" : "Watered",
        PropagationCareKind.ChangedWater => da ? "Skiftede vandet" : "Changed the water",
        PropagationCareKind.MoistureReading => da ? "Fugtmåling" : "Moisture reading",
        _ => value.ToString(),
    };

    private static object SearchItemJson(SearchItem item) => new
    {
        kind = item.Kind.ToString(),
        id = item.Id,
        title = item.Title,
        subtitle = item.Subtitle,
        meta = item.Meta,
        gone = item.Gone,
        note = item.Note is not { } note ? null : new
        {
            source = note.Source.ToString(),
            date = note.Date,
            ownerType = note.OwnerType?.ToString(),
            ownerId = note.OwnerId,
            ownerName = note.OwnerName,
            label = note.Label,
            snippet = note.Snippet,
            ranges = note.Ranges.Select(r => new { start = r.Start, length = r.Length }).ToList(),
        },
    };

    private static async Task<object> RunSearchCase(
        string language,
        JsonElement[] plantRecords,
        JsonElement[] propagationRecords,
        JsonElement[] placeRecords,
        JsonElement[] ownFieldRecords,
        JsonElement[] timelineRecords,
        JsonElement[] careLogRecords,
        JsonElement[] ownCareKindRecords,
        JsonElement[] propagationCareLogRecords,
        JsonElement[] problemRecords,
        string?[] queries)
    {
        var plants = new FakePlantRepository();
        var propagations = new FakePropagationRepository();
        var places = new FakePlaceRepository();
        var ownFields = new FakeOwnFieldRepository();
        var timeline = new FakeTimelineRepository();
        var careLogs = new FakeCareLogRepository();
        var ownCareKinds = new FakeOwnCareKindRepository();
        var propagationCareLogs = new FakePropagationCareLogRepository();
        var problems = new FakeProblemRepository();

        foreach (var item in plantRecords.Select(Read<Plant>))
            plants.Plants[item.Id] = item;
        foreach (var item in propagationRecords.Select(Read<Propagation>))
            propagations.Propagations[item.Id] = item;
        foreach (var item in placeRecords.Select(Read<Place>))
            places.Places[item.Id] = item;
        foreach (var item in ownFieldRecords.Select(Read<OwnField>))
            ownFields.Fields[item.Id] = item;
        foreach (var item in timelineRecords.Select(Read<TimelineEntry>))
            timeline.Entries.Add(item);
        foreach (var item in careLogRecords.Select(Read<CareLog>))
            careLogs.Logs.Add(item);
        foreach (var item in ownCareKindRecords.Select(Read<OwnCareKind>))
            ownCareKinds.Kinds[item.Id] = item;
        foreach (var item in propagationCareLogRecords.Select(Read<PropagationCareLog>))
            propagationCareLogs.Logs.Add(item);
        foreach (var item in problemRecords.Select(Read<Problem>))
            problems.Problems[item.Id] = item;

        var da = language == "da";
        var culture = CultureInfo.GetCultureInfo(da ? "da-DK" : "en-US");
        var previousCulture = CultureInfo.CurrentCulture;
        var previousUiCulture = CultureInfo.CurrentUICulture;
        CultureInfo.CurrentCulture = culture;
        CultureInfo.CurrentUICulture = culture;
        try
        {
            var service = new SearchService(
                plants, propagations, timeline, careLogs, propagationCareLogs, problems,
                new FakeProblemUpdateRepository(), new FakePestCaseRepository(), new FakePestTreatmentRepository(),
                new FakeTreatmentRecipeRepository(), new FakeWishRepository(), new FakePotRepository(),
                new FakeSoilMixRepository(), new FakeFeedRepository(), new FakeProductRepository(),
                places, ownCareKinds, ownFields, Time);

            var index = await service.LoadAsync(e => SearchLabel(e, da), e => SearchLabel(e, false));

            return queries.Select(query =>
            {
                var found = index.Find(query);
                var appNotes = found.Notes.Where(n => n.Note!.Source is
                    NoteSource.Timeline or NoteSource.PlantCare or NoteSource.PropagationCare).ToList();
                return new
                {
                    query,
                    places = found.Places.Select(SearchItemJson).ToList(),
                    plants = found.Plants.Select(SearchItemJson).ToList(),
                    propagations = found.Propagations.Select(SearchItemJson).ToList(),
                    notes = appNotes.Select(SearchItemJson).ToList(),
                };
            }).ToList();
        }
        finally
        {
            CultureInfo.CurrentCulture = previousCulture;
            CultureInfo.CurrentUICulture = previousUiCulture;
        }
    }

    [Fact]
    public async Task Search()
    {
        var cases = new List<Case>();

        // Case 1: Folding, ordering, badges, reasons, own fields, places and notes in English
        var cloneFieldId = Id(501);
        var featureFieldId = Id(502);
        var linkFieldId = Id(503);
        var heightFieldId = Id(504);
        var deletedFieldId = Id(505);
        var ownCareId = Id(510);
        var deletedOwnCareId = Id(511);

        var longBefore = string.Join(' ', Enumerable.Repeat("before", 30));
        var longAfter = string.Join(' ', Enumerable.Repeat("after", 40));

        JsonElement[] places1 =
        [
            PlaceRecord(1, "Aroid room"),
            PlaceRecord(2, "Aroid shelf", room: 1, created: 1),
            PlaceRecord(3, "Old room", mergedInto: 1, deleted: true, created: 2),
            PlaceRecord(4, "Moved spot", room: 3, created: 3),
            PlaceRecord(5, "Gone room", deleted: true, created: 4),
            PlaceRecord(6, "Orphan spot", room: 5, created: 5),
            PlaceRecord(7, "Deleted place", deleted: true, created: 6),
        ];

        JsonElement[] ownFields1 =
        [
            Record(("id", cloneFieldId), ("name", "Clone"), ("kind", "Text")),
            Record(("id", featureFieldId), ("name", "Features"), ("kind", "Choice"), ("severalPicks", true)),
            Record(("id", linkFieldId), ("name", "Shop"), ("kind", "Text"), ("isLink", true)),
            Record(("id", heightFieldId), ("name", "Height"), ("kind", "Number")),
            Record(("id", deletedFieldId), ("name", "Removed"), ("kind", "Text"), ("deletedAt", Now)),
        ];

        JsonElement[] ownCareKinds1 =
        [
            Record(("id", ownCareId), ("name", "Misted")),
            Record(("id", deletedOwnCareId), ("name", "Old mist"), ("deletedAt", Now)),
        ];

        JsonElement[] plants1 =
        [
            Record(("id", Id(10)), ("nickname", "Zed monstera"), ("genus", "Monstera"), ("species", "deliciosa"),
                ("tags", new[] { "Windowsill", "windowsill", "Rare" }), ("collectionNumber", "12"),
                ("notes", "Bought at the market")),
            Record(("id", Id(11)), ("nickname", "Big monstera"), ("genus", "Monstera"), ("species", "deliciosa")),
            Record(("id", Id(12)), ("nickname", "Monstera Thai"), ("genus", "Monstera"), ("species", "deliciosa"),
                ("cultivar", "Thai Constellation")),
            Record(("id", Id(13)), ("nickname", "Dead monstera"), ("status", "Died")),
            Record(("id", Id(14)), ("nickname", "Monstera Albo"), ("status", "Sold")),
            Record(("id", Id(15)), ("nickname", "Potted monstera"), ("pottedWithPlantId", Id(11))),
            Record(("id", Id(16)), ("nickname", "Grandma's fern"), ("livesElsewhere", true), ("livesWith", "Grandma")),
            Record(("id", Id(17)), ("nickname", "Friend's fern"), ("livesElsewhere", true)),
            Record(("id", Id(18)), ("nickname", "Rød begonia"), ("genus", "Begonia")),
            Record(("id", Id(19)), ("nickname", "Blåbær"), ("notes", "Crème brûlée")),
            Record(("id", Id(20)), ("nickname", "Æbletræ")),
            Record(("id", Id(21)), ("nickname", "Café plant")),
            Record(("id", Id(22)), ("nickname", "Hoya 🌱"), ("genus", "Hoya"),
                ("ownFields", new Dictionary<string, string>
                {
                    [cloneFieldId.ToString()] = "Mirage",
                    [featureFieldId.ToString()] = "Velvet\nSilver splash",
                    [linkFieldId.ToString()] = "https://www.shop.dk/hoya/",
                    [heightFieldId.ToString()] = "4521",
                    [deletedFieldId.ToString()] = "Secret",
                })),
            Record(("id", Id(23)), ("nickname", "Deleted monstera"), ("deletedAt", Now)),
        ];

        JsonElement[] propagations1 =
        [
            Record(("id", Id(30)), ("nickname", "Pothos cutting"), ("stage", "Done"), ("medium", "Water")),
            Record(("id", Id(31)), ("nickname", "Pothos new"), ("genus", "Epipremnum"), ("species", "aureum"),
                ("medium", "Leca"), ("collectionNumber", "12a"), ("source", "Swap meet"), ("notes", "Rooting fast")),
            Record(("id", Id(32)), ("nickname", "Failed fern"), ("stage", "Failed"), ("medium", "Sphagnum")),
            Record(("id", Id(33)), ("nickname", "Deleted cutting"), ("deletedAt", Now)),
        ];

        JsonElement[] timeline1 =
        [
            Record(("id", Id(100)), ("subjectType", "Plant"), ("subjectId", Id(12)), ("kind", "Note"),
                ("occurredAt", Now.AddDays(-10)), ("text", "Saw  Mealybugs\non the\tnew leaf")),
            Record(("id", Id(101)), ("subjectType", "Plant"), ("subjectId", Id(12)), ("kind", "Note"),
                ("occurredAt", Now.AddDays(-8)), ("text", $"{longBefore} Mealybugs {longAfter}")),
            Record(("id", Id(102)), ("subjectType", "Plant"), ("subjectId", Id(12)), ("kind", "Note"),
                ("occurredAt", Now.AddDays(-7)), ("text", "Ny blæst ved vinduet og Café Crème, creme too")),
            Record(("id", Id(103)), ("subjectType", "Plant"), ("subjectId", Id(12)), ("kind", "Note"),
                ("occurredAt", Now.AddDays(-6)), ("text", "Repotted into bark"),
                ("edits", new[] { new { text = "Repotted into pumice" } })),
            Record(("id", Id(104)), ("subjectType", "Plant"), ("subjectId", Id(12)), ("kind", "Change"),
                ("occurredAt", new DateTimeOffset(2026, 10, 20, 12, 0, 0, TimeSpan.Zero)),
                ("text", "Repotted: roots were crowded")),
            Record(("id", Id(105)), ("subjectType", "Plant"), ("subjectId", Id(12)), ("kind", "Change"),
                ("occurredAt", new DateTimeOffset(2026, 10, 18, 12, 0, 0, TimeSpan.Zero)),
                ("text", "Repotted: roots were crowded")),
            Record(("id", Id(106)), ("subjectType", "Plant"), ("subjectId", Id(12)), ("kind", "Change"),
                ("event", "Problem"), ("occurredAt", Now.AddDays(-5)), ("text", "Problem: brown edges")),
            Record(("id", Id(107)), ("subjectType", "Propagation"), ("subjectId", Id(31)), ("kind", "Change"),
                ("occurredAt", Now.AddDays(-2)), ("text", "Root rot started")),
            Record(("id", Id(108)), ("subjectType", "Plant"), ("subjectId", Id(23)), ("kind", "Note"),
                ("occurredAt", Now.AddDays(-1)), ("text", "mealybugs on deleted plant")),
            Record(("id", Id(109)), ("subjectType", "Plant"), ("subjectId", Id(12)), ("kind", "Note"),
                ("occurredAt", Now.AddDays(-1)), ("text", "mealybugs deleted"), ("deletedAt", Now)),
            Record(("id", Id(110)), ("subjectType", "Pot"), ("subjectId", Id(12)), ("kind", "Note"),
                ("occurredAt", Now.AddDays(-1)), ("text", "mealybugs on pot")),
        ];

        JsonElement[] careLogs1 =
        [
            Record(("id", Id(200)), ("plantId", Id(12)), ("kind", "Repotted"), ("occurredOn", new DateOnly(2026, 10, 20)),
                ("notes", "Roots were  crowded")),
            Record(("id", Id(201)), ("plantId", Id(12)), ("kind", "Watered"), ("occurredOn", new DateOnly(2026, 10, 25)),
                ("notes", "no root rot seen")),
            Record(("id", Id(202)), ("plantId", Id(12)), ("kind", "Rotated"), ("ownKindId", ownCareId),
                ("occurredOn", new DateOnly(2026, 10, 26)), ("notes", "fine spray mist")),
            Record(("id", Id(203)), ("plantId", Id(12)), ("kind", "Rotated"), ("ownKindId", deletedOwnCareId),
                ("ownKindName", "Foliar feed"), ("occurredOn", new DateOnly(2026, 10, 27)), ("notes", "fine spray foliar")),
            Record(("id", Id(204)), ("plantId", Id(12)), ("kind", "Rotated"), ("ownKindId", deletedOwnCareId),
                ("occurredOn", new DateOnly(2026, 10, 28)), ("notes", "fine spray fallback")),
            Record(("id", Id(205)), ("plantId", Id(12)), ("kind", "Rotated"), ("ownKindId", CareKinds.ReservoirReadingId),
                ("reservoirLevel", 50), ("occurredOn", new DateOnly(2026, 10, 29)), ("notes", "reservoir check")),
            Record(("id", Id(206)), ("plantId", Id(23)), ("kind", "Watered"), ("occurredOn", new DateOnly(2026, 10, 25)),
                ("notes", "root rot deleted plant")),
            Record(("id", Id(207)), ("plantId", Id(12)), ("kind", "Watered"), ("occurredOn", new DateOnly(2026, 10, 25)),
                ("notes", "root rot deleted log"), ("deletedAt", Now)),
        ];

        JsonElement[] propagationCareLogs1 =
        [
            Record(("id", Id(300)), ("propagationId", Id(31)), ("kind", "ChangedWater"),
                ("occurredOn", new DateOnly(2026, 10, 21)), ("notes", "root rot smell")),
            Record(("id", Id(301)), ("propagationId", Id(30)), ("kind", "ChangedWater"),
                ("occurredOn", new DateOnly(2026, 10, 22)), ("notes", "root rot on finished cutting")),
            Record(("id", Id(302)), ("propagationId", Id(31)), ("kind", "Watered"),
                ("occurredOn", new DateOnly(2026, 10, 22)), ("notes", "root rot deleted prop log"), ("deletedAt", Now)),
        ];

        JsonElement[] problems1 =
        [
            Record(("id", Id(400)), ("subjectType", "Plant"), ("subjectId", Id(12)),
                ("startedOn", new DateOnly(2026, 10, 20)), ("note", "brown edges")),
        ];

        string?[] queries1 =
        [
            null,
            "",
            "   ",
            "m",
            "monstera",
            "monstera thai",
            "windowsill",
            "monstera windowsill",
            "#12",
            "12a",
            "market",
            "m market",
            "fern",
            "pothos",
            "leca",
            "swap meet",
            "aroid",
            "moved spot",
            "orphan",
            "rod",
            "RØD",
            "blabaer",
            "blåbær",
            "aebletrae",
            "cafe",
            "CAFÉ",
            "🌱",
            "mirage",
            "velvet",
            "shop.dk",
            "4521",
            "secret",
            "mealybugs",
            "meal mealybugs",
            "mealybugs new",
            "blaest",
            "creme",
            "pumice",
            "crowded",
            "brown edges",
            "root rot",
            "fine spray",
            "reservoir check",
        ];

        cases.Add(new("english search across places, plants, propagations and notes", new
        {
            now = Now,
            language = "en",
            collection = new
            {
                places = places1,
                ownFields = ownFields1,
                ownCareKinds = ownCareKinds1,
                plants = plants1,
                propagations = propagations1,
                timeline = timeline1,
                careLogs = careLogs1,
                propagationCareLogs = propagationCareLogs1,
                problems = problems1,
            },
            queries = queries1,
        }, await RunSearchCase("en", plants1, propagations1, places1, ownFields1, timeline1, careLogs1, ownCareKinds1,
            propagationCareLogs1, problems1, queries1)));

        // Case 2: Danish labels, sorting and reasons
        JsonElement[] places2 =
        [
            PlaceRecord(50, "Stue"),
            PlaceRecord(51, "Vindueskarm", room: 50, created: 1),
            PlaceRecord(52, "Gammelt rum", deleted: true, created: 2),
            PlaceRecord(53, "Løs plads", room: 52, created: 3),
        ];

        JsonElement[] plants2 =
        [
            Record(("id", Id(60)), ("nickname", "Åkande"), ("tags", new[] { "Sjælden" }), ("collectionNumber", "7"),
                ("notes", "Står lyst")),
            Record(("id", Id(61)), ("nickname", "Anthurium"), ("livesElsewhere", true), ("livesWith", "Mormor")),
            Record(("id", Id(62)), ("nickname", "Ørkenrose"), ("livesElsewhere", true)),
        ];

        JsonElement[] propagations2 =
        [
            Record(("id", Id(70)), ("nickname", "Alocasia stikling"), ("medium", "Sphagnum"), ("collectionNumber", "7a")),
        ];

        JsonElement[] timeline2 =
        [
            Record(("id", Id(160)), ("subjectType", "Plant"), ("subjectId", Id(60)), ("kind", "Note"),
                ("occurredAt", Now.AddDays(-3)), ("text", "Gik i hvile ved vinduet")),
            Record(("id", Id(161)), ("subjectType", "Plant"), ("subjectId", Id(60)), ("kind", "Change"),
                ("occurredAt", Now.AddDays(-2)), ("text", "Stod i Stue")),
        ];

        JsonElement[] careLogs2 =
        [
            Record(("id", Id(260)), ("plantId", Id(60)), ("kind", "Watered"), ("occurredOn", new DateOnly(2026, 10, 29)),
                ("notes", "Godt gennemvandet")),
            Record(("id", Id(261)), ("plantId", Id(60)), ("kind", "Rotated"), ("ownKindId", CareKinds.ReservoirReadingId),
                ("reservoirLevel", 25), ("occurredOn", new DateOnly(2026, 10, 30)), ("notes", "Lav vandstand")),
        ];

        JsonElement[] propagationCareLogs2 =
        [
            Record(("id", Id(360)), ("propagationId", Id(70)), ("kind", "ChangedWater"),
                ("occurredOn", new DateOnly(2026, 10, 28)), ("notes", "Frisk vand")),
        ];

        string?[] queries2 =
        [
            "a",
            "sjaelden",
            "7",
            "lyst",
            "anthurium",
            "orkenrose",
            "sphagnummos",
            "stue",
            "vindueskarm",
            "los",
            "gik i hvile",
            "stod",
            "gennemvandet",
            "vandstand",
            "frisk vand",
        ];

        cases.Add(new("danish labels, reasons, sorting and folding", new
        {
            now = Now,
            language = "da",
            collection = new
            {
                places = places2,
                ownFields = Array.Empty<JsonElement>(),
                ownCareKinds = Array.Empty<JsonElement>(),
                plants = plants2,
                propagations = propagations2,
                timeline = timeline2,
                careLogs = careLogs2,
                propagationCareLogs = propagationCareLogs2,
                problems = Array.Empty<JsonElement>(),
            },
            queries = queries2,
        }, await RunSearchCase("da", plants2, propagations2, places2, [], timeline2, careLogs2, [],
            propagationCareLogs2, [], queries2)));

        Check("search.json", "SearchService and SearchIndex across places, plants, propagations and notes in English and Danish.", cases);
    }
}
