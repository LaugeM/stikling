using System.Globalization;
using System.Text.Json;
using Stikling.Core.Care;
using Stikling.Core.Models;
using Stikling.Core.Names;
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
        Pest.SpiderMites => da ? "Spindemider" : "Spider mites",
        Pest.Thrips => da ? "Trips" : "Thrips",
        Pest.FungusGnats => da ? "Sørgemyg" : "Fungus gnats",
        Pest.Mealybugs => da ? "Uldlus" : "Mealybugs",
        Pest.Scale => da ? "Skjoldlus" : "Scale",
        Pest.Aphids => da ? "Bladlus" : "Aphids",
        Pest.Whitefly => da ? "Hvide fluer" : "Whitefly",
        Pest.Other => da ? "Andet" : "Other",
        _ => value.ToString(),
    };

    private static object SearchItemJson(SearchItem item) => new
    {
        kind = item.Kind.ToString(),
        // A tag is no record, so its name is all that tells it from the next one
        id = item.Kind == SearchKind.Tag ? item.Title : (object)item.Id,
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
        string?[] queries,
        JsonElement[]? wishRecords = null,
        JsonElement[]? problemUpdateRecords = null,
        JsonElement[]? pestCaseRecords = null,
        JsonElement[]? pestTreatmentRecords = null,
        JsonElement[]? potRecords = null,
        JsonElement[]? everydayFiles = null,
        JsonElement[]? measurementRecords = null,
        JsonElement[]? ownMeasureKindRecords = null)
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
        var problemUpdates = new FakeProblemUpdateRepository();
        var pestCases = new FakePestCaseRepository();
        var pestTreatments = new FakePestTreatmentRepository();
        var wishes = new FakeWishRepository();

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
        foreach (var item in (problemUpdateRecords ?? []).Select(Read<ProblemUpdate>))
            problemUpdates.Updates[item.Id] = item;
        foreach (var item in (pestCaseRecords ?? []).Select(Read<PestCase>))
            pestCases.Cases[item.Id] = item;
        foreach (var item in (pestTreatmentRecords ?? []).Select(Read<PestTreatment>))
            pestTreatments.Treatments[item.Id] = item;
        foreach (var item in (wishRecords ?? []).Select(Read<Wish>))
            wishes.Wishes[item.Id] = item;

        var pots = new FakePotRepository();
        foreach (var item in (potRecords ?? []).Select(Read<Pot>))
            pots.Pots[item.Id] = item;

        var measurements = new FakeMeasurementRepository();
        foreach (var item in (measurementRecords ?? []).Select(Read<Measurement>))
            measurements.Measurements[item.Id] = item;
        var ownMeasureKinds = new FakeOwnMeasureKindRepository();
        foreach (var item in (ownMeasureKindRecords ?? []).Select(Read<OwnMeasureKind>))
            ownMeasureKinds.Kinds[item.Id] = item;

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
                problemUpdates, pestCases, pestTreatments,
                new FakeTreatmentRecipeRepository(), wishes, pots,
                new FakeSoilMixRepository(), new FakeFeedRepository(), new FakeProductRepository(),
                places, ownCareKinds, ownFields, measurements, ownMeasureKinds, Time);

            var everyday = new EverydayNameBook((everydayFiles ?? []).Select(Read<EverydayNameData>), language);
            var index = await service.LoadAsync(e => SearchLabel(e, da), e => SearchLabel(e, false), everyday.For);

            return queries.Select(query =>
            {
                var found = index.Find(query);
                return new
                {
                    query,
                    places = found.Places.Select(SearchItemJson).ToList(),
                    plants = found.Plants.Select(SearchItemJson).ToList(),
                    propagations = found.Propagations.Select(SearchItemJson).ToList(),
                    notes = found.Notes.Select(SearchItemJson).ToList(),
                    wishes = found.Of(SearchKind.Wish).Select(SearchItemJson).ToList(),
                    pots = found.Of(SearchKind.Pot).Select(SearchItemJson).ToList(),
                    tags = found.Of(SearchKind.Tag).Select(SearchItemJson).ToList(),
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
            // The app wrote the first, so its number is found with a point too. The second is a person's own words.
            Record(("id", Id(162)), ("subjectType", "Plant"), ("subjectId", Id(60)), ("kind", "Change"),
                ("occurredAt", Now.AddDays(-4)), ("text", "Kom i en potte på 7,5 cm")),
            Record(("id", Id(163)), ("subjectType", "Plant"), ("subjectId", Id(60)), ("kind", "Note"),
                ("occurredAt", Now.AddDays(-5)), ("text", "Kostede 8,5 kr")),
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
            "7,5",
            "potte 7.5",
            "8,5",
            "8.5",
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

        // Cases 3 and 4: wishes, and the notes of problems and pests, in both languages
        JsonElement[] plants3 =
        [
            Record(("id", Id(80)), ("nickname", "Velvet one"), ("genus", "Anthurium")),
            Record(("id", Id(81)), ("nickname", "Second one")),
            Record(("id", Id(82)), ("nickname", "Removed one"), ("deletedAt", Now)),
        ];

        JsonElement[] propagations3 =
        [
            Record(("id", Id(90)), ("nickname", "Hoya cutting"), ("medium", "Water")),
        ];

        JsonElement[] wishes3 =
        [
            Record(("id", Id(600)), ("genus", "monstera"), ("species", "Obliqua"), ("foundAt", "Plant market"),
                ("notes", "Peru form")),
            Record(("id", Id(601)), ("name", "  Holey one  "), ("notes", "Ask at the market")),
            Record(("id", Id(602)), ("genus", "Hoya"), ("species", "carnosa"), ("nameQualifier", "Cf"),
                ("cultivar", "Krimson Queen"), ("nameNote", "EPC 123"), ("gotOn", new DateOnly(2026, 10, 1))),
            Record(("id", Id(603)), ("nameQualifier", "Unknown"), ("notes", "Seen at the market")),
            Record(("id", Id(604)), ("notes", "No name at all, market")),
            Record(("id", Id(605)), ("name", "Deleted wish market"), ("deletedAt", Now)),
        ];

        JsonElement[] problems3 =
        [
            Record(("id", Id(700)), ("subjectType", "Plant"), ("subjectId", Id(80)),
                ("startedOn", new DateOnly(2026, 10, 10)), ("note", "crispy  edges\non top")),
            Record(("id", Id(701)), ("subjectType", "Propagation"), ("subjectId", Id(90)),
                ("startedOn", new DateOnly(2026, 10, 11)), ("note", "crispy stem")),
            Record(("id", Id(702)), ("subjectType", "Plant"), ("subjectId", Id(82)),
                ("startedOn", new DateOnly(2026, 10, 12)), ("note", "crispy on a removed plant")),
            Record(("id", Id(703)), ("subjectType", "Plant"), ("subjectId", Id(80)),
                ("startedOn", new DateOnly(2026, 10, 13)), ("note", "crispy and deleted"), ("deletedAt", Now)),
        ];

        JsonElement[] problemUpdates3 =
        [
            Record(("id", Id(710)), ("problemId", Id(700)), ("occurredOn", new DateOnly(2026, 10, 14)), ("note", "less crispy now")),
            Record(("id", Id(711)), ("problemId", Id(703)), ("occurredOn", new DateOnly(2026, 10, 15)), ("note", "crispy, deleted problem")),
            Record(("id", Id(712)), ("problemId", Id(700)), ("occurredOn", new DateOnly(2026, 10, 16)), ("note", "crispy, deleted update"),
                ("deletedAt", Now)),
        ];

        JsonElement[] pestCases3 =
        [
            Record(("id", Id(800)), ("pest", "Thrips"), ("startedOn", new DateOnly(2026, 10, 20)),
                ("plantIds", new[] { Id(80) }), ("notes", "silver streaks")),
            Record(("id", Id(801)), ("pest", "Mealybugs"), ("startedOn", new DateOnly(2026, 10, 21)),
                ("plantIds", new[] { Id(80), Id(81) }), ("notes", "white fluff, streaks")),
            Record(("id", Id(802)), ("pest", "FungusGnats"), ("startedOn", new DateOnly(2026, 10, 22)),
                ("notes", "streaks in the soil")),
            Record(("id", Id(803)), ("pest", "Scale"), ("startedOn", new DateOnly(2026, 10, 23)),
                ("plantIds", new[] { Id(82) }), ("notes", "streaks on a removed plant")),
            Record(("id", Id(804)), ("pest", "Aphids"), ("startedOn", new DateOnly(2026, 10, 24)),
                ("plantIds", new[] { Id(81) }), ("notes", "streaks, deleted case"), ("deletedAt", Now)),
        ];

        JsonElement[] pestTreatments3 =
        [
            Record(("id", Id(810)), ("caseId", Id(800)), ("occurredOn", new DateOnly(2026, 10, 25)),
                ("what", "Predatory mites"), ("method", "Sprinkled"), ("notes", "streaks fading")),
            Record(("id", Id(811)), ("caseId", Id(801)), ("occurredOn", new DateOnly(2026, 10, 26)), ("what", "Soap spray")),
            Record(("id", Id(812)), ("caseId", Id(803)), ("occurredOn", new DateOnly(2026, 10, 27)), ("what", "Soap spray, removed plant")),
            Record(("id", Id(813)), ("caseId", Id(804)), ("occurredOn", new DateOnly(2026, 10, 28)), ("what", "Soap spray, deleted case")),
        ];

        // A pot with no name is called after what it is, and history on a pot is not searched
        JsonElement[] pots3 =
        [
            Record(("id", Id(900)), ("name", "  Market pot "), ("topCm", 12.5m), ("notes", "Chip on the rim, from the market")),
            Record(("id", Id(901)), ("group", "Outer"), ("material", "Ceramic"), ("colour", "Green"), ("topCm", 19m)),
            Record(("id", Id(902)), ("forPropagation", true), ("group", "Standalone"), ("name", "Holey box")),
            Record(("id", Id(903)), ("name", "Deleted market pot"), ("deletedAt", Now)),
        ];

        JsonElement[] timeline3 =
        [
            Record(("id", Id(910)), ("subjectType", "Pot"), ("subjectId", Id(900)), ("kind", "Note"),
                ("occurredAt", Now), ("text", "crispy label on the pot")),
        ];

        string?[] queries3 =
        [
            "pot",
            "potte",
            "chip",
            "12.5",
            "12,5",
            "19 cm",
            "green",
            "groen",
            "monstera",
            "obliqua",
            "holey",
            "market",
            "plant market",
            "peru",
            "hoya",
            "cf",
            "epc 123",
            "unnamed",
            "unknown",
            "uden navn",
            "ukendt",
            "crispy",
            "crispy edges",
            "streaks",
            "streaks thrips",
            "streaks trips",
            "fluff mealybugs",
            "fluff uldlus",
            "soil gnats",
            "mites",
            "sprinkled",
            "soap",
        ];

        foreach (var (language, name) in new[] { ("en", "english"), ("da", "danish") })
        {
            cases.Add(new($"{name} wishes and the notes of problems and pests", new
            {
                now = Now,
                language,
                collection = new
                {
                    plants = plants3,
                    propagations = propagations3,
                    wishes = wishes3,
                    problems = problems3,
                    problemUpdates = problemUpdates3,
                    pestCases = pestCases3,
                    pestTreatments = pestTreatments3,
                    pots = pots3,
                    timeline = timeline3,
                },
                queries = queries3,
            }, await RunSearchCase(language, plants3, propagations3, [], [], timeline3, [], [], [], problems3, queries3,
                wishes3, problemUpdates3, pestCases3, pestTreatments3, pots3)));
        }

        // Tags, also one only a gone or a lent plant has, and the everyday names that find a plant and a propagation
        JsonElement[] plants4 =
        [
            Record(("id", Id(1001)), ("nickname", "Kitchen one"), ("genus", "Dracaena"), ("species", "trifasciata"),
                ("tags", new[] { "Gift  from mum", "Østvindue" })),
            Record(("id", Id(1002)), ("genus", "Hoya"), ("species", "carnosa"), ("status", "Died"),
                ("tags", new[] { "gift from mum", "GIFT FROM MUM", "Rare|old" })),
            Record(("id", Id(1003)), ("genus", "Hoya"), ("species", "carnosa"), ("nameQualifier", "Sp")),
            Record(("id", Id(1004)), ("nickname", "Lent"), ("livesElsewhere", true), ("livesWith", "Grandma"),
                ("tags", new[] { "Lent out" })),
            Record(("id", Id(1005)), ("nickname", "Deleted"), ("tags", new[] { "Vanished" }), ("deletedAt", Now)),
            Record(("id", Id(1006)), ("genus", "Epipremnum"), ("species", "aureum"), ("cultivar", "Neon")),
        ];

        JsonElement[] propagations4 =
        [
            Record(("id", Id(1010)), ("genus", "Dracaena"), ("species", "trifasciata")),
            Record(("id", Id(1011)), ("genus", "Hoya"), ("species", "carnosa"), ("nameQualifier", "Unknown")),
        ];

        JsonElement[] everyday4 =
        [
            Record(("language", "en"), ("plants", new object[]
            {
                new { genus = "Dracaena", species = "trifasciata", names = new[] { "Snake plant" } },
                new { genus = "Hoya", species = "carnosa", names = new[] { "Porcelain flower" } },
                new { genus = "Hoya", names = new[] { "Wax plant" } },
                new { genus = "Epipremnum", species = "aureum", names = new[] { "Golden pothos" } },
                new { genus = "Epipremnum", cultivar = "Neon", names = new[] { "Neon pothos" } },
            })),
            Record(("language", "da"), ("plants", new object[]
            {
                new { genus = "Dracaena", species = "trifasciata", names = new[] { "Svigermors skarpe tunge" } },
                new { genus = "Hoya", species = "carnosa", names = new[] { "Porcelænsblomst" } },
            })),
        ];

        string?[] queries4 =
        [
            "gift", "from mum", "rare", "lent", "vanished", "østvindue", "oestvindue", "vindue", "o",
            "snake", "snake plant", "svigermors", "porcelain", "porcelæn", "wax", "golden", "neon pothos",
        ];

        foreach (var (language, name) in new[] { ("en", "english"), ("da", "danish") })
        {
            cases.Add(new($"{name} tags and everyday names", new
            {
                now = Now,
                language,
                collection = new { plants = plants4, propagations = propagations4 },
                everyday = everyday4,
                queries = queries4,
            }, await RunSearchCase(language, plants4, propagations4, [], [], [], [], [], [], [], queries4,
                everydayFiles: everyday4)));
        }

        // Entries of measurements after their kinds were renamed or removed: found and shown by the name
        // the history shows, which the entry's own line doesn't keep up with
        JsonElement[] plants5 = [Record(("id", Id(1100)), ("nickname", "Measured one"))];

        object MeasuredLine(params (string? Name, string? Kind, decimal Value, bool Length)[] values) => new[]
        {
            new
            {
                key = "Measured",
                args = values.SelectMany(v => new object[]
                {
                    new { text = v.Name, @enum = v.Kind is null ? null : "MeasureKind." + v.Kind },
                    new { number = v.Value },
                    new { @enum = v.Length ? "MeasureUnit.Length" : "MeasureUnit.Count" },
                }).ToArray(),
            },
        };

        JsonElement Measured(int n, int days, string text, object lines) =>
            Record(("id", Id(n)), ("subjectType", "Plant"), ("subjectId", Id(1100)), ("kind", "Change"), ("event", "Measured"),
                ("occurredAt", Now.AddDays(-days)), ("text", text), ("lines", lines));

        JsonElement Value(int n, int entry, int? own, string? ownName, decimal value, string? kind = null, bool length = false) =>
            Record(("id", Id(n)), ("entryId", Id(entry)), ("subjectType", "Plant"), ("subjectId", Id(1100)), ("kind", kind),
                ("ownKindId", own is { } o ? Id(o) : null), ("ownKindName", ownName), ("value", value), ("isLength", length),
                ("measuredAt", Now.AddDays(-1)), ("updatedAt", Now.AddDays(n == 1131 ? -2 : -1)));

        JsonElement[] ownMeasureKinds5 =
        [
            Record(("id", Id(1110)), ("name", "Joints"), ("isLength", false)),
            Record(("id", Id(1111)), ("name", "Spread"), ("isLength", true), ("deletedAt", Now)),
            Record(("id", Id(1112)), ("name", ""), ("isLength", false), ("deletedAt", Now)),
        ];

        JsonElement[] timeline5 =
        [
            Measured(1120, 1, "Measured: 34.5 cm tall, Nodes 3",
                MeasuredLine((null, "Height", 34.5m, true), ("Nodes", null, 3, false))),
            Measured(1121, 2, "Measured: Reach 12 cm", MeasuredLine(("Reach", null, 12, true))),
            Measured(1122, 3, "Measured: Lostname 2", MeasuredLine(("Lostname", null, 2, false))),
            Measured(1123, 4, "Measured: Nodes 8", MeasuredLine(("Nodes", null, 8, false))),
            Record(("id", Id(1124)), ("subjectType", "Plant"), ("subjectId", Id(1100)), ("kind", "Note"),
                ("occurredAt", Now.AddDays(-5)), ("text", "Counted the nodes")),
        ];

        JsonElement[] measurements5 =
        [
            Value(1130, 1120, null, null, 34.5m, "Height", length: true),
            Value(1131, 1120, 1110, "Nodes", 9),
            Value(1132, 1120, 1110, "Nodes", 3),
            Value(1133, 1121, 1111, "Reach", 12, length: true),
            Value(1134, 1122, 1112, "Lostname", 2),
            Value(1135, 1124, 1110, "Nodes", 5),
        ];

        string?[] queries5 = ["nodes", "joints", "reach", "spread", "lostname", "tall", "measured"];

        // In English only, since the Android tests read history lines as they were saved
        cases.Add(new("measurements of renamed and removed kinds", new
        {
            now = Now,
            language = "en",
            collection = new
            {
                plants = plants5,
                timeline = timeline5,
                measurements = measurements5,
                ownMeasureKinds = ownMeasureKinds5,
            },
            queries = queries5,
        }, await RunSearchCase("en", plants5, [], [], [], timeline5, [], [], [], [], queries5,
            measurementRecords: measurements5, ownMeasureKindRecords: ownMeasureKinds5)));

        Check("search.json", "SearchService and SearchIndex across places, plants, propagations, wishes, pots, tags and notes in English and Danish.", cases);
    }
}
