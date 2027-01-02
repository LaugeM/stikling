using System.Globalization;
using System.Text.Json;
using Stikling.Core.Backup;
using Stikling.Core.Models;
using Stikling.Core.Rooms;

namespace Stikling.Core.Tests.GoldenVectors;

public partial class GoldenVectors
{
    [Fact]
    public void Csv_export_matches_the_files_the_web_saves() =>
        Check("csv-export.json", "Save the plants and the propagations as CSV in `language`, with each plant's day added read at `offsetMinutes` from UTC. The input holds deleted records too, which the web leaves out before Core sees them. Compare the text of both files after the byte order mark.", CsvExportExamples.Cases());

    private static class CsvExportExamples
    {
        private const string Created = "2026-04-04T12:00:00.0000000+00:00";
        private const string Deleted = "2026-05-05T12:00:00.0000000+00:00";

        private sealed record Collection(
            string Name, JsonElement[] Plants, JsonElement[] Propagations, JsonElement[]? Places = null,
            JsonElement[]? OwnFields = null, int OffsetMinutes = 0);

        public static List<Case> Cases()
        {
            var midnight = AroundMidnight();
            List<Collection> collections =
            [
                new("an empty collection", [], []),
                Sorting(),
                Names(),
                .. TextThatNeedsQuotingOrGuarding(),
                OriginsAndHowRaised(),
                DatesPricesAndCounts(),
                PottedWithAndTags(),
                OwnFieldColumns(),
                RoomsStatusesAndWhatIsLeftOut(),
                PropagationStagesMediumsAndParents(),
            ];
            foreach (var offset in new[] { 0, 120, -300, 330 })
                collections.Add(new($"days added near midnight at {offset} minutes", midnight, [], OffsetMinutes: offset));

            var cases = new List<Case>();
            foreach (var language in new[] { "en", "da" })
            {
                CultureInfo.CurrentCulture = CultureInfo.CurrentUICulture = CultureInfo.GetCultureInfo(language);
                foreach (var c in collections)
                    cases.Add(Run(c, language));
            }
            return cases;
        }

        private static Case Run(Collection c, string language)
        {
            var places = c.Places ?? [];
            var ownFields = c.OwnFields ?? [];
            var time = new FixedTime(Now, TimeSpan.FromMinutes(c.OffsetMinutes));

            // The page gets only what isn't deleted, and the own fields by name, as OwnFieldService gives them
            var plants = c.Plants.Select(Read<Plant>).Where(p => !p.IsDeleted).ToList();
            var propagations = c.Propagations.Select(Read<Propagation>).Where(p => !p.IsDeleted).ToList();
            var fields = ownFields.Select(Read<OwnField>).Where(f => !f.IsDeleted)
                .OrderBy(f => f.Name, StringComparer.CurrentCultureIgnoreCase).ToList();
            var rooms = new Places(places.Select(Read<Place>));

            return new Case($"{c.Name} {language}",
                new { language, offsetMinutes = c.OffsetMinutes, plants = c.Plants, propagations = c.Propagations, places, ownFields },
                new
                {
                    plants = CsvExport.Plants(plants, rooms, fields, time),
                    propagations = CsvExport.Propagations(propagations, plants, rooms),
                });
        }

        private static JsonElement Nicknamed(int n, string name) =>
            Json(new { id = Id(n), createdAt = Created, nickname = name });

        private static Collection Sorting()
        {
            string[] names =
            [
                "Zamia", "Æble", "Øland", "Åkander", "Aalborg", "Aloe", "aloe", "ALOE", "Étoile", "Echeveria", "ecke", "Eg",
                "Ørn", "ørken", "Ångstrøm", "Anis", "AARON", "Aaron", "aAron", "Baaring", "Bzz", "Bå", "Bø", "Bæ", "Böhmeria",
                "Oxalis", "Öxalis", "Øxalis", "Hoya-ting", "Hoya ting", "Hoyating", "Plant 2", "Plant 10", "Plant (1)",
                "Crème", "Creme", "Crême", "Straße", "Strasse", "Œil", "Oeil", "Ýr", "Yr", "Ür", "Ur",
            ];
            return new("sorting with æ, ø, å, aa, accents and mixed case",
                names.Select((name, i) => Nicknamed(i + 1, name)).ToArray(),
                names.Select((name, i) => Json(new { id = Id(200 + i), createdAt = Created, nickname = name, startedOn = "2026-01-01" })).ToArray(),
                OwnFields: new[] { "Zone", "Ønske", "Aarstal", "Å-nummer", "alder", "Æra", "Klon" }
                    .Select((name, i) => Json(new { id = Id(400 + i), createdAt = Created, name, kind = "Text" })).ToArray());
        }

        private static Collection Names()
        {
            object[] names =
            [
                new { nickname = "Big Bertha" },
                new { nickname = "  padded nickname  " },
                new { nickname = "Nicked", genus = "Monstera", species = "deliciosa" },
                new { nickname = "   ", genus = "Hoya" },
                new { genus = "monstera", species = "DELICIOSA" },
                new { genus = "  philodendron ", species = "  Micans " },
                new { genus = "Hoya" },
                new { species = "carnosa" },
                new { cultivar = "Thai Constellation" },
                new { genus = "Hoya", species = "carnosa", cultivar = "'Krimson Queen'" },
                new { genus = "Hoya", cultivar = "\"Gold\"" },
                new { genus = "Hoya", species = "carnosa", nameQualifier = "Cf" },
                new { genus = "Hoya", nameQualifier = "Cf" },
                new { genus = "Hoya", species = "carnosa", nameQualifier = "Aff", cultivar = "Pink" },
                new { genus = "Hoya", species = "carnosa", nameQualifier = "Sp", nameNote = "Sumatra EPC 123" },
                new { species = "carnosa", nameQualifier = "Sp" },
                new { genus = "Hoya", species = "carnosa", nameQualifier = "Unknown" },
                new { nameQualifier = "Unknown" },
                new { nameNote = "  GPS 12  " },
                new { collectionNumber = "7A" },
                new { },
                new { genus = "İRİS", species = "ΟΔΟΣ" },
                new { genus = "Yucca", species = "SıRA" },
                new { genus = "ærø", species = "ØSTERS", cultivar = "Ålborg" },
            ];
            return new("every kind of name",
                names.Select((name, i) => With(name, 1 + i)).ToArray(),
                names.Select((name, i) => With(name, 200 + i, ("startedOn", "2026-01-01"), ("parentPlantId", Id(1 + i)))).ToArray());
        }

        /// <summary>One plant for each text, so the order of the rows doesn't depend on how symbols sort.</summary>
        private static IEnumerable<Collection> TextThatNeedsQuotingOrGuarding()
        {
            string[] texts =
            [
                "Big, green", "She said \"hi\"", "first\nsecond", "first\r\nsecond", "first\rsecond", "=HYPERLINK(\"http://x\")",
                "+1+2", "-2+3", "@SUM(A1)", "- water weekly", "\tindent", "\rline", "Plain", "a=b", " =spaced", "-5", "+5",
                "-2.5", "-2,5", "12", "-5\n", "-5\n\n", "-5 ", "-", "+", "-5.", "-.5", "-1.2.3", "-1,000.5", "-１", "=1,2",
                "'=already guarded", "æøå; semicolon",
            ];
            var plants = texts.Select((text, i) => Json(new
            {
                id = Id(1 + i), createdAt = Created, nickname = text, collectionNumber = text, genus = text, species = text,
                cultivar = text, nameNote = text, source = text, notes = text, tags = new[] { text, "other" },
                ownFields = new Dictionary<Guid, string> { [Id(400)] = text, [Id(401)] = text },
            })).ToArray();
            var propagations = texts.Select((text, i) => Json(new
            {
                id = Id(200 + i), createdAt = Created, nickname = text, collectionNumber = text, notes = text,
                startedOn = "2026-01-01", parentPlantId = Id(1 + i), placeId = Id(500),
            })).ToArray();
            JsonElement[] places = [Json(new { id = Id(500), createdAt = Created, name = "=Shelf, \"top\"" })];
            JsonElement[] ownFields =
            [
                Json(new { id = Id(400), createdAt = Created, name = "=Field", kind = "Text" }),
                Json(new { id = Id(401), createdAt = Created, name = "Comma, \"field\"", kind = "Text" }),
            ];
            return texts.Select((_, i) => new Collection(
                $"commas, quotes, line breaks and formulas, text {i + 1}", [plants[i]], [propagations[i]], places, ownFields));
        }

        private static Collection OriginsAndHowRaised()
        {
            var plants = new List<JsonElement>();
            var n = 1;
            foreach (var origin in Enum.GetNames<PlantOrigin>())
            {
                plants.Add(Json(new { id = Id(n), createdAt = Created, nickname = $"{n:00} {origin}", origin }));
                n++;
                foreach (var raisedAs in Enum.GetNames<RaisedAs>())
                {
                    plants.Add(Json(new { id = Id(n), createdAt = Created, nickname = $"{n:00} {origin} {raisedAs}", origin, raisedAs }));
                    n++;
                }
            }
            plants.Add(Json(new { id = Id(n), createdAt = Created, nickname = $"{n:00} no origin", raisedAs = "TissueCulture" }));
            return new("each origin with and without how it was raised", plants.ToArray(), []);
        }

        private static Collection DatesPricesAndCounts()
        {
            var plants = new List<JsonElement>
            {
                Nicknamed(1, "01 nothing"),
                Json(new { id = Id(2), createdAt = Created, nickname = "02 a year", acquiredOn = "2024" }),
                Json(new { id = Id(3), createdAt = Created, nickname = "03 a month", acquiredOn = "2024-06" }),
                Json(new { id = Id(4), createdAt = Created, nickname = "04 a day", acquiredOn = "2024-06-12" }),
                Json(new { id = Id(5), createdAt = Created, nickname = "05 a leap day", acquiredOn = "2024-02-29" }),
            };
            decimal[] prices =
            [
                0m, 150m, 150.00m, 79.5m, 79.50m, 12.25m, 5.005m, 5.015m, 2.675m, 0.001m, 0.005m, 0.995m, 99.999m,
                1234567.895m, 123456789012.34m, 99999999999999.999m, 7.1250000000000000000001m,
            ];
            for (var i = 0; i < prices.Length; i++)
                plants.Add(Json(new { id = Id(10 + i), createdAt = Created, nickname = $"{10 + i} price", pricePaid = prices[i] }));
            int[] counts = [2, 12, 1000];
            for (var i = 0; i < counts.Length; i++)
                plants.Add(Json(new { id = Id(40 + i), createdAt = Created, nickname = $"{40 + i} count", count = counts[i] }));
            return new("loose dates, prices and counts", plants.ToArray(), []);
        }

        private static Collection PottedWithAndTags()
        {
            JsonElement[] plants =
            [
                Json(new { id = Id(1), createdAt = Created, nickname = "Live host" }),
                Json(new { id = Id(2), createdAt = Created, nickname = "In a live plant's pot", pottedWithPlantId = Id(1) }),
                Json(new { id = Id(3), createdAt = Created, nickname = "Deleted host", deletedAt = Deleted }),
                Json(new { id = Id(4), createdAt = Created, nickname = "In a deleted plant's pot", pottedWithPlantId = Id(3) }),
                Json(new { id = Id(5), createdAt = Created, nickname = "In a missing plant's pot", pottedWithPlantId = Id(99) }),
                Json(new { id = Id(6), createdAt = Created, nickname = "In its own pot", pottedWithPlantId = Id(6) }),
                Json(new { id = Id(7), createdAt = Created, genus = "Hoya", species = "carnosa", livesElsewhere = true }),
                Json(new { id = Id(8), createdAt = Created, nickname = "With one that lives elsewhere", pottedWithPlantId = Id(7) }),
                Json(new { id = Id(9), createdAt = Created }),
                Json(new { id = Id(10), createdAt = Created, nickname = "With one without a name", pottedWithPlantId = Id(9) }),
                Json(new { id = Id(11), createdAt = Created, nickname = "=Formula host" }),
                Json(new { id = Id(12), createdAt = Created, nickname = "With a formula", pottedWithPlantId = Id(11) }),
                Json(new { id = Id(13), createdAt = Created, nickname = "Tagged", tags = new[] { "rare", "for swap", "a, b" } }),
                Json(new { id = Id(14), createdAt = Created, nickname = "One tag", tags = new[] { "variegated" } }),
                Json(new { id = Id(15), createdAt = Created, nickname = "Empty tags", tags = Array.Empty<string>() }),
            ];
            return new("potted with and tags", plants, []);
        }

        private static Collection OwnFieldColumns() => new("own fields",
            [
                Json(new { id = Id(1), createdAt = Created, nickname = "All", ownFields = new Dictionary<Guid, string>
                    { [Id(400)] = "Zebra", [Id(401)] = "-5", [Id(402)] = "yes", [Id(403)] = "gone", [Id(499)] = "unknown field" } }),
                Json(new { id = Id(2), createdAt = Created, nickname = "Some", ownFields = new Dictionary<Guid, string>
                    { [Id(401)] = "https://example.com/a,b" } }),
                Json(new { id = Id(3), createdAt = Created, nickname = "None", ownFields = new Dictionary<Guid, string>() }),
                Nicknamed(4, "Without the property"),
            ],
            [],
            OwnFields:
            [
                Json(new { id = Id(400), createdAt = Created, name = "stripes", kind = "Text" }),
                Json(new { id = Id(401), createdAt = Created, name = "Clone name", kind = "Text" }),
                Json(new { id = Id(402), createdAt = Created, name = "Øko", kind = "Text" }),
                Json(new { id = Id(403), createdAt = Created, name = "Old field", kind = "Text", deletedAt = Deleted }),
                Json(new { id = Id(404), createdAt = Created, name = "Aa field", kind = "Text" }),
            ]);

        private static Collection RoomsStatusesAndWhatIsLeftOut()
        {
            JsonElement[] places =
            [
                Json(new { id = Id(500), createdAt = Created, name = "Living room" }),
                Json(new { id = Id(501), createdAt = Created, name = "On top of the PC", roomId = Id(500) }),
                Json(new { id = Id(502), createdAt = Created, name = "Lounge", mergedIntoId = Id(500), deletedAt = Deleted }),
                Json(new { id = Id(503), createdAt = Created, name = "Removed room", deletedAt = Deleted }),
                Json(new { id = Id(504), createdAt = Created, name = "Orphaned spot", roomId = Id(503) }),
                Json(new { id = Id(505), createdAt = Created, name = "Spot in the merged room", roomId = Id(502) }),
                Json(new { id = Id(506), createdAt = Created, name = "Twice merged", mergedIntoId = Id(502), deletedAt = Deleted }),
                Json(new { id = Id(507), createdAt = Created, name = "Merged spot", roomId = Id(500), mergedIntoId = Id(501), deletedAt = Deleted }),
                Json(new { id = Id(508), createdAt = Created, name = "Kitchen, upstairs" }),
                Json(new { id = Id(509), createdAt = Created, name = " Window / left ", roomId = Id(508) }),
            ];
            var plants = new List<JsonElement>();
            var n = 1;
            foreach (var place in new[] { 500, 501, 502, 503, 504, 505, 506, 507, 508, 509, 599 })
                plants.Add(Json(new { id = Id(n), createdAt = Created, nickname = $"{n++:00} in {place}", placeId = Id(place) }));
            foreach (var status in Enum.GetNames<PlantStatus>())
                plants.Add(Json(new { id = Id(n), createdAt = Created, nickname = $"{n++:00} {status}", status }));
            plants.Add(Json(new { id = Id(30), createdAt = Created, nickname = "Lives elsewhere", livesElsewhere = true }));
            plants.Add(Json(new { id = Id(31), createdAt = Created, nickname = "Deleted", deletedAt = Deleted }));
            var propagations = new[] { 500, 501, 502, 503, 504, 505, 599 }
                .Select((place, i) => Json(new { id = Id(200 + i), createdAt = Created, nickname = $"{i} in {place}", placeId = Id(place), startedOn = "2026-01-01" }))
                .Append(Json(new { id = Id(220), createdAt = Created, nickname = "Deleted batch", startedOn = "2026-01-01", deletedAt = Deleted }))
                .ToArray();
            return new("rooms, statuses and what is left out", plants.ToArray(), propagations, places);
        }

        private static Collection PropagationStagesMediumsAndParents()
        {
            JsonElement[] plants =
            [
                Json(new { id = Id(1), createdAt = Created, nickname = "Mother, big" }),
                Json(new { id = Id(2), createdAt = Created, nickname = "Deleted mother", deletedAt = Deleted }),
                Json(new { id = Id(3), createdAt = Created }),
                Json(new { id = Id(4), createdAt = Created, genus = "Hoya", nameQualifier = "Sp", livesElsewhere = true }),
                Json(new { id = Id(5), createdAt = Created, nameQualifier = "Unknown", status = "Died" }),
            ];
            var propagations = new List<JsonElement>();
            var n = 200;
            foreach (var stage in Enum.GetNames<PropagationStage>())
                propagations.Add(Json(new { id = Id(n), createdAt = Created, nickname = $"{n++} {stage}", stage, startedOn = "2026-02-28" }));
            foreach (var medium in Enum.GetNames<GrowingMedium>())
                propagations.Add(Json(new { id = Id(n), createdAt = Created, nickname = $"{n++} {medium}", medium, startedOn = "2024-02-29" }));
            foreach (var parent in new[] { 1, 2, 3, 4, 5, 99 })
                propagations.Add(Json(new { id = Id(n), createdAt = Created, nickname = $"{n++} parent {parent}", parentPlantId = Id(parent),
                    collectionNumber = $"{parent}a", startedOn = "2026-12-31" }));
            propagations.Add(Json(new { id = Id(n), createdAt = Created }));
            return new("propagation stages, mediums and parents", plants, propagations.ToArray());
        }

        private static JsonElement[] AroundMidnight() =>
            new[]
            {
                "2026-03-31T23:30:00.0000000+00:00", "2026-04-01T00:30:00.0000000+00:00", "2026-12-31T22:00:00.0000000+00:00",
                "2027-01-01T04:59:59.9999999+00:00", "2026-06-01T00:15:00.0000000+02:00", "2026-06-01T23:45:00.0000000-03:00",
            }.Select((createdAt, i) => Json(new { id = Id(1 + i), createdAt, nickname = $"{i} added" })).ToArray();

        // One record from a set of name fields, with an id and whatever else it needs
        private static JsonElement With(object name, int n, params (string Key, object Value)[] extra)
        {
            var record = new Dictionary<string, object> { ["id"] = Id(n), ["createdAt"] = Created };
            foreach (var property in Json(name).EnumerateObject())
                record[property.Name] = property.Value;
            foreach (var (key, value) in extra)
                record[key] = value;
            return Json(record);
        }
    }
}
