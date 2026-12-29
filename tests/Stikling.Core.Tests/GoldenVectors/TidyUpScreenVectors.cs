using System.Globalization;
using System.Text.Json;
using Stikling.Core.Models;
using Stikling.Core.Tidy;

namespace Stikling.Core.Tests.GoldenVectors;

public partial class GoldenVectors
{
    [Fact]
    public async Task Tidy_up_screen_lists_match_the_service()
    {
        var cases = new List<Case>();
        await TidyScreenExamples.Run(cases);
        Check("tidy-up-screen.json", "Read the eight lists for Tidy up in screen order. Each pair includes the room shown on the page.", cases);
    }

    private static class TidyScreenExamples
    {
        private static (string Kind, JsonElement Row) Row(string kind, int n, object fields)
        {
            var node = System.Text.Json.Nodes.JsonNode.Parse(Json(fields).GetRawText())!.AsObject();
            node["id"] = Id(n).ToString();
            node["futureDetail"] = "untouched";
            return (kind, Json(node));
        }

        public static async Task Run(List<Case> cases)
        {
            var room = Row("places", 1, new { name = "Window" });
            var spot = Row("places", 2, new { name = "Shelf", roomId = Id(1) });
            var merged = Row("places", 3, new { name = "Old shelf", deletedAt = Now, mergedIntoId = Id(2) });
            var orphan = Id(98).ToString().ToUpperInvariant();
            (string, JsonElement) P(int id, object f) => Row("plants", id, f);
            (string, JsonElement) B(int id, object f) => Row("propagations", id, f);
            (string, JsonElement) F(int id, object f) => Row("photos", id, f);
            (string, JsonElement) D(string kind, int id, int product) =>
                Row(kind, id, new { products = new[] { new { productId = Id(product).ToString().ToUpperInvariant(), amount = "0.5" } } });
            var pairs = new[] {
                room, spot, merged, P(10, new { nickname = " Fern ", placeId = Id(1) }),
                P(11, new { nickname = "FERN", placeId = Id(2) }),
                P(12, new { nickname = "fern", placeId = Id(3) }),
                P(13, new { genus = "Hoya", species = "Carnosa", placeId = Id(1) }),
                P(14, new { genus = " hoya ", species = "carnosa", placeId = Id(2) }),
                P(15, new { genus = "Hoya", species = "carnosa", cultivar = "Mint", placeId = Id(2) }),
                P(16, new { nickname = "Hoya carnosa", placeId = Id(1) }),
                P(17, new { placeId = Id(1) }), P(18, new { placeId = Id(1) })
            };
            var gone = Now;
            var missing = new[] {
                room, P(11, new { nickname = "A", tags = new[] { "kept" } }),
                P(12, new { status = "Sold", tags = new[] { "  Old   pot ", "OLD POT", "Kept" }, soilMixId = Id(39) }),
                P(13, new { livesElsewhere = true, tags = new[] { "Spare" } }),
                P(14, new { pottedWithPlantId = Id(11) }), P(15, new { deletedAt = gone, tags = new[] { "Lost" } }),
                B(16, new { parentPlantId = Id(15) }), B(17, new { parentPlantId = orphan, nickname = "Pink" }),
                B(18, new { parentPlantId = Id(12) }), B(19, new { parentPlantId = orphan, stage = "Done" }),
                B(20, new { parentPlantId = orphan, deletedAt = gone }), B(21, new { stage = "Failed", soilMixId = Id(38) }),
                F(22, new { subjectId = Id(11), subjectType = "Wish" }),
                F(23, new { subjectId = Id(11), subjectType = "Plant", deletedAt = gone }),
                Row("soilMixes", 37, new { name = "Free" }), Row("soilMixes", 38, new { name = "Used by finished batch" }),
                Row("soilMixes", 39, new { name = "Used by gone plant" })
            };
            var products = Enumerable.Range(40, 7).Select(i => Row("products", i, new { name = "P" + i })).Concat(new[] {
                D("careLogs", 50, 40), D("propagationCareLogs", 51, 41), D("feeds", 52, 42),
                Row("supplies", 53, new { productId = Id(43) }), Row("supplies", 54, new { productId = Id(44), deletedAt = gone }),
                Row("feeds", 55, new { products = new[] { new { productId = Id(45) } }, deletedAt = gone })
            }).ToArray();
            foreach (var language in new[] { "en-GB", "da-DK" })
            {
                await One(cases, "Nothing is reported", language);
                await One(cases, "A complete plant has no issues", language, room, P(10, new { genus = "Hoya", placeId = Id(1) }), F(11, new { subjectId = Id(10) }));
                await One(cases, "Pairs use the room and their own name source", language, pairs);
                await One(cases, "Only live permanent dismissals count", language, [..pairs,
                    Row("putOffs", 41, new { key = TidyChecks.SameKey(Id(11), Id(10)), until = "9999-12-31" }),
                    Row("putOffs", 42, new { key = TidyChecks.SameKey(Id(11), Id(12)), until = "2026-03-01" }),
                    Row("putOffs", 43, new { key = TidyChecks.SameKey(Id(10), Id(12)), until = "9999-12-31", deletedAt = gone })]);
                await One(cases, "Only live parents, plant photos and tags in the collection count", language, missing);
                await One(cases, "Every dose and the supplies protect products", language, products);
                await One(cases, "The page orders names in its own language and follows the last field", language,
                    P(7, new { nickname = "Ål" }), P(6, new { nickname = "Aal" }), P(5, new { nickname = "Able" }),
                    ("plants", Json(new Dictionary<string, object> { ["id"] = Id(8), ["nickname"] = "Wrong", ["NICKNAME"] = "Zed" })), P(9, new { genus = "Hoya", species = "carnosa", nameQualifier = "Sp" }));
                await One(cases, "Botanical names use invariant character casing", language,
                    P(60, new { genus = "HOYA", species = "İZMİR", cultivar = "Mint", nameQualifier = "Cf" }),
                    P(61, new { genus = "ΜΟΣ" }), P(62, new { genus = "ıLEX", species = "ΜΟΣ" }),
                    B(63, new { genus = "HOYA", species = "İZMİR", parentPlantId = orphan }),
                    B(64, new { genus = "ΜΟΣ", parentPlantId = orphan }));
                await One(cases, "Valid future integer dose and water units protect products", language,
                    Row("products", 65, new { name = "Future dose" }),
                    Row("products", 66, new { name = "Future water" }),
                    Row("products", 67, new { name = "Known units" }),
                    Row("careLogs", 68, new { products = new[] { new { productId = Id(65), amount = 1, unit = 51, perUnit = 71 } } }),
                    Row("propagationCareLogs", 69, new { products = new[] { new { productId = Id(66), amount = 1, unit = "52", perUnit = "72" } } }),
                    Row("feeds", 70, new { products = new[] { new { productId = Id(67), amount = 1, unit = "Grams, Drops", perUnit = "Litres" } } }));
                foreach (var kind in new[] { "careLogs", "propagationCareLogs", "feeds" })
                    foreach (var field in new[] { "unit", "perUnit" })
                        RejectedDose(cases, language, kind, field);

            }
        }

        // A bad enum prevents the web repository from constructing a dose, before TidyService reads the rows.
        private static void RejectedDose(List<Case> cases, string language, string kind, string field)
        {
            var dose = new Dictionary<string, object> { ["productId"] = Id(80), ["amount"] = 1, ["name"] = "Example", [field] = "FutureDose" };
            var row = Row(kind, 81, new { products = new[] { dose } });
            switch (kind)
            {
                case "careLogs": Assert.Throws<JsonException>(() => Read<CareLog>(row.Row)); break;
                case "propagationCareLogs": Assert.Throws<JsonException>(() => Read<PropagationCareLog>(row.Row)); break;
                case "feeds": Assert.Throws<JsonException>(() => Read<Feed>(row.Row)); break;
            }
            cases.Add(new($"Unreadable {field} in {kind} is rejected in {language}",
                new { language, rows = new[] { new { row.Kind, row.Row } } }, new { rejected = true }));
        }

        private static async Task One(List<Case> cases, string name, string language, params (string Kind, JsonElement Row)[] rows)
        {
            var p = new FakePlantRepository(); var b = new FakePropagationRepository(); var ph = new FakePhotoRepository();
            var places = new FakePlaceRepository(); var pr = new FakeProductRepository(); var care = new FakeCareLogRepository();
            var batchCare = new FakePropagationCareLogRepository(); var feed = new FakeFeedRepository(); var stock = new FakeSupplyRepository();
            var mixes = new FakeSoilMixRepository(); var puts = new FakePutOffRepository();
            var previous = CultureInfo.CurrentCulture; var previousUi = CultureInfo.CurrentUICulture;
            try
            {
                CultureInfo.CurrentUICulture = CultureInfo.CurrentCulture = CultureInfo.GetCultureInfo(language);
                foreach (var (kind, row) in rows)
                {
                    var id = row.GetProperty("id").GetGuid();
                    switch (kind)
                    {
                        case "plants": p.Plants[id] = Read<Plant>(row); break;
                        case "propagations": b.Propagations[id] = Read<Propagation>(row); break;
                        case "photos": ph.Photos[id] = Read<Photo>(row); break;
                        case "places": places.Places[id] = Read<Place>(row); break;
                        case "products": pr.Products[id] = Read<Product>(row); break;
                        case "careLogs": care.Logs.Add(Read<CareLog>(row)); break;
                        case "propagationCareLogs": batchCare.Logs.Add(Read<PropagationCareLog>(row)); break;
                        case "feeds": feed.Feeds[id] = Read<Feed>(row); break;
                        case "supplies": stock.Supplies[id] = Read<Supply>(row); break;
                        case "soilMixes": mixes.Mixes[id] = Read<SoilMix>(row); break;
                        case "putOffs": puts.PutOffs[id] = Read<PutOff>(row); break;
                    }
                }
                var tidy = new TidyService(p, b, ph, places, pr, care, batchCare, feed, stock, mixes, puts,
                    new FakeSoilBatchRepository(), new FakeFeedMixingRepository(), new FakeSavedViewRepository(), new FakeCareIntervalRepository());
                var r = await tidy.GetAsync();
                static object PlantRow(Plant plant) => new { plant.Id, name = plant.DisplayName };
                cases.Add(new(name + " in " + language, new { language, rows = rows.Select(x => new { x.Kind, x.Row }).ToArray() }, new {
                    noGenus = r.NoGenus.Select(PlantRow).ToArray(), noPhoto = r.NoPhoto.Select(PlantRow).ToArray(), noRoom = r.NoRoom.Select(PlantRow).ToArray(),
                    parentMissing = r.ParentMissing.Select(x => new { x.Id, name = x.DisplayName }).ToArray(),
                    maybeSame = r.MaybeSame.Select(x => new { first = PlantRow(x.First), second = PlantRow(x.Second), room = places.Current.RoomOf(x.First.PlaceId)?.Name }).ToArray(),
                    unusedTags = r.UnusedTags, unusedProducts = r.UnusedProducts.Select(x => new { x.Id, name = x.Name ?? "" }),
                    unusedMixes = r.UnusedMixes.Select(x => new { x.Id, name = x.Name ?? "" }), r.IsEmpty
                }));
            }
            finally { CultureInfo.CurrentCulture = previous; CultureInfo.CurrentUICulture = previousUi; }
        }
    }
}
