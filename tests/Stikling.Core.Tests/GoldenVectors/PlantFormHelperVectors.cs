using System.Globalization;
using System.Resources;
using System.Text.Json;
using Stikling.Core.Fields;
using Stikling.Core.Models;
using Stikling.Core.Names;
using Stikling.Core.Plants;
using Stikling.Core.Rooms;
using Stikling.Core.Sellers;
using Stikling.Core.Settings;
using Stikling.Core.Text;
using Stikling.Core.Wishlist;

namespace Stikling.Core.Tests.GoldenVectors;

public partial class GoldenVectors
{
    // What the add and edit form does around the save itself: why it refuses, the names it suggests, collection numbers,
    // parents, plants with the same name, units, and whole forms filled in step by step on the real PlantForm.
    [Fact]
    public async Task Plant_form_helpers_answer_the_same()
    {
        var cases = new List<Case>();
        static string Text(string file, string key) =>
            new ResourceManager($"Stikling.Core.Resources.{file}", typeof(Plant).Assembly).GetString(key, CultureInfo.InvariantCulture)!;
        var errors = new Dictionary<string, string>
        {
            [Text("Plants", "ErrNameNeeded")] = "NameNeeded",
            [PlantNames.QualifierErrors("Hoya", null, NameQualifier.Cf).Single()] = "QualifierNeedsSpecies",
            [PlantNames.QualifierErrors(null, null, NameQualifier.Sp).Single()] = "QualifierNeedsGenus",
            [Text("Plants", "ErrOwnParent")] = "OwnParent",
            [CollectionNumbers.NotValidText] = "NumberNotValid",
            [Text("Plants", "ErrReservoirFill")] = "ReservoirFill",
            [Text("Plants", "ErrPriceNegative")] = "PriceNegative",
            [Text("Plants", "ErrSoldPriceNegative")] = "SoldPriceNegative",
            [Text("Plants", "ErrAcquiredFuture")] = "AcquiredFuture",
            [Text("Plants", "ErrSamePot")] = "SamePot",
            [Text("Plants", "ErrQuarantineFuture")] = "QuarantineFuture",
            [Text("Plants", "ErrQuarantineDays")] = "QuarantineDays",
            [Text("Plants", "ErrDormantFuture")] = "DormantFuture",
            [Text("Plants", "ErrTransitionFuture")] = "TransitionFuture",
            [Text("Plants", "ErrStepFuture")] = "StepFuture",
            [Text("Plants", "ErrStepBeforeStart")] = "StepBeforeStart",
            [Text("Plants", "ErrCheckWeeks")] = "CheckWeeks",
            [Text("Plants", "ErrWaterAt")] = "WaterAt",
            [Text("Plants", "ErrCount")] = "Count",
            [Text("Plants", "ErrPottedSelf")] = "PottedSelf",
            [Text("Weighing", "ErrWeightRange")] = "WeightRange",
            [Text("Weighing", "ErrDryBelowWatered")] = "DryBelowWatered",
            [Text("Plants", "ErrPotsTaken")] = "PotsTaken",
            [new Plant { Nickname = "x", LowestTemperature = 90 }.Validate(Today).Single()] = "LowestTemperature"
        };

        Problems(cases, errors);
        Suggestions(cases);
        Others(cases);
        Units(cases);
        await Forms(cases, errors);

        Check("plant-form-helpers.json",
            "What the add and edit form for a plant works out around the save, and whole forms filled in step by step.", cases);
    }

    private static void Problems(List<Case> cases, Dictionary<string, string> errors)
    {
        object[] plants =
        [
            new { }, new { nickname = " " }, new { nickname = "Fern" }, new { nameQualifier = "Unknown" },
            new { genus = "Hoya", nameQualifier = "Cf" }, new { nickname = "Fern", nameQualifier = "Sp" },
            new { genus = "Hoya", nameQualifier = "Sp" }, new { nickname = "Fern", parentPlantId = Id(1) },
            new { nickname = "Fern", collectionNumber = "x1" }, new { nickname = "Fern", collectionNumber = "#12B" },
            new { nickname = "Fern", reservoirFillCm = 0 }, new { nickname = "Fern", pricePaid = -1, soldPrice = -0.5 },
            new { nickname = "Fern", acquiredOn = "2026-11-02" }, new { nickname = "Fern", acquiredOn = "2026-11" },
            new { nickname = "Fern", acquiredOn = "2027" }, new { nickname = "Fern", innerPotId = Id(4), outerPotId = Id(4) },
            new { nickname = "Fern", quarantinedSince = "2026-11-02", quarantineDays = 0 },
            new { nickname = "Fern", dormantSince = "2026-11-02", transitionSince = "2026-11-02" },
            new { nickname = "Fern", rootsWashedOn = "2026-11-02" },
            new { nickname = "Fern", transitionSince = "2026-10-20", firstNewLeafOn = "2026-10-19", transitionCheckWeeks = 53 },
            new { nickname = "Fern", waterAt = 0, count = 0 }, new { nickname = "Fern", waterAt = 10, count = 1 },
            new { nickname = "Fern", waterAt = 11, pottedWithPlantId = Id(1) },
            new { nickname = "Fern", dryWeightGrams = 0, wateredWeightGrams = 100001 },
            new { nickname = "Fern", dryWeightGrams = 400, wateredWeightGrams = 400 },
            new { nickname = "Fern", potsTaken = "All" }, new { nickname = "Fern", potsTaken = "All", status = "Sold" },
            new { nickname = "Fern", lowestTemperature = -60 }, new { nickname = "Fern", lowestTemperature = -60.5 },
            new { nickname = "Fern", lowestTemperature = 40.1 }
        ];
        foreach (var (plant, i) in plants.Select((p, i) => (p, i)))
        {
            var read = Read<Plant>(With(Json(new { id = Id(1) }), Json(plant)));
            cases.Add(new($"problems {i + 1}", new { kind = "problems", id = Id(1), today = Today, plant },
                read.Validate(Today).Select(e => errors[e]).ToList()));
        }
    }

    private static void Suggestions(List<Case> cases)
    {
        var names = new PlantNameData
        {
            Genera =
            [
                new()
                {
                    Name = "Monstera", Species = ["adansonii", "deliciosa", "deliciosa var. borsigiana", "obliqua"],
                    Synonyms = new Dictionary<string, string> { ["friedrichsthalii"] = "Monstera adansonii", ["latevaginata"] = "Rhaphidophora korthalsii" },
                    Cultivars = [new("Albo", "deliciosa"), new("Thai Constellation", "deliciosa"), new("Burle Marx Flame")]
                },
                new() { Name = "Hoya", Species = ["carnosa", "kerrii"], Cultivars = [new("Krimson Queen", "carnosa"), new("Compacta")] },
                new() { Name = "Philodendron", Species = ["× evansii", "hederaceum var. oxycardium", "hederaceum"], Cultivars = [new("Brasil", "hederaceum")] },
                new() { Name = "Pothos", Now = "Epipremnum", Synonyms = new Dictionary<string, string> { ["aureus"] = "Epipremnum aureum" } },
                new() { Name = "Epipremnum", Species = ["aureum", "pinnatum"], Cultivars = [new("N'Joy", "aureum"), new("Marble Queen", "aureum")] }
            ]
        };
        Plant[] plants =
        [
            new() { Genus = "hoya", Species = "Carnosa", Cultivar = "'Home Made'" }, new() { Genus = "Hoya", Species = "carnosa" },
            new() { Genus = "Hoya", Species = "linearis" }, new() { Genus = "Monstera" }, new() { Nickname = "No name" }
        ];
        Propagation[] batches = [new() { Genus = "Begonia", Species = "maculata", Cultivar = "Wightii" }];
        var used = plants.Select(p => new { p.Genus, p.Species, p.Cultivar })
            .Concat(batches.Select(b => new { b.Genus, b.Species, b.Cultivar })).ToList();
        cases.Add(new("suggest shared", new { kind = "names", data = new { names.Genera }, used }, null));
        var suggester = new NameSuggester(new PlantDictionary(names), plants, batches);
        (NameField, string?, string?, string?)[] typed =
        [
            (NameField.Genus, null, null, null), (NameField.Genus, "h", null, null), (NameField.Genus, "PO", null, null),
            (NameField.Genus, "Hoya", null, null), (NameField.Genus, "zz", null, null), (NameField.Genus, " ", null, null),
            (NameField.Species, "Hoya", null, null), (NameField.Species, "Hoya", "k", null), (NameField.Species, "monstera", "del", null),
            (NameField.Species, "monstera", "var", null), (NameField.Species, "Monstera", "fri", null), (NameField.Species, "Monstera", "lat", null),
            (NameField.Species, null, "c", null), (NameField.Species, null, "ca", null), (NameField.Species, "Pothos", "au", null),
            (NameField.Species, "Philodendron", "ev", null), (NameField.Species, "Philodendron", "hederaceum", null),
            (NameField.Cultivar, "Hoya", "carnosa", null), (NameField.Cultivar, "Hoya", null, null), (NameField.Cultivar, "Hoya", "kerrii", null),
            (NameField.Cultivar, "Monstera", "deliciosa", "con"), (NameField.Cultivar, "Epipremnum", "aureum", "n joy"),
            (NameField.Cultivar, null, null, "m"), (NameField.Cultivar, null, null, "que"), (NameField.Cultivar, "Hoya", "carnosa", "'home")
        ];
        foreach (var (field, genus, species, cultivar) in typed)
            cases.Add(new($"suggest {field} {genus ?? "-"} {species ?? "-"} {cultivar ?? "-"}", new { kind = "suggest", field, genus, species, cultivar },
                suggester.Suggest(field, genus, species, cultivar).Select(s => new { s.Genus, s.Species, s.Cultivar, s.Formerly }).ToList()));
    }

    private static void Others(List<Case> cases)
    {
        Plant[] plants =
        [
            new() { Id = Id(1), Nickname = "Ada", Genus = "Hoya", Species = "carnosa", CollectionNumber = "12" },
            new() { Id = Id(2), Nickname = "Bo", Genus = "hoya", Species = "Carnosa", ParentPlantId = Id(1), CollectionNumber = "#12B" },
            new() { Id = Id(3), Genus = "Hoya", Species = "carnosa", ParentPlantId = Id(2), Status = PlantStatus.Died, GetAgain = GetAgain.No },
            new() { Id = Id(4), Genus = "Hoya", Species = "carnosa", Status = PlantStatus.Died, LeftBecause = LeftBecause.Culled },
            new() { Id = Id(5), Genus = "Hoya", Species = "carnosa", Status = PlantStatus.GivenAway, GetAgain = GetAgain.No },
            new() { Id = Id(6), Nickname = "ada", CollectionNumber = "7", FromPropagationId = Id(20) },
            new() { Id = Id(7), Nickname = "Cleo", LivesWith = "A neighbour", CollectionNumber = "12" },
            new() { Id = Id(8), Genus = "Hoya", Species = "carnosa", NameQualifier = NameQualifier.Cf }
        ];
        Propagation[] batches =
        [
            new() { Id = Id(20), Nickname = "Leaf in water", CollectionNumber = "7" },
            new() { Id = Id(21), Nickname = "Stem in moss", CollectionNumber = "12b" }
        ];
        cases.Add(new("others shared", new { kind = "others", plants, batches }, null));

        foreach (var typed in new[] { null, "", " ", "#", "12", "#12B", "012", "12 b", "abc", "1234567", "12b-x2", "12-", "12æ" })
            cases.Add(new($"number {typed ?? "null"}", new { kind = "number", typed },
                new { stored = CollectionNumbers.Normalize(typed), fits = CollectionNumbers.Normalize(typed) is not { } code || CollectionNumbers.IsValid(code) }));
        cases.Add(new("next number", new { kind = "next" }, CollectionNumbers.NextFree(plants)));
        foreach (var (self, typed) in new[] { (1, "12"), (99, "12"), (99, "12B"), (6, "7"), (20, "7"), (99, "7"), (99, "8"), (99, "") })
            cases.Add(new($"clashes {self} {typed}", new { kind = "clashes", id = Id(self), typed },
                CollectionNumbers.Normalize(typed) is not { } code ? []
                    : CollectionNumbers.Clashes(code, Id(self), plants, batches).Select(c => new { c.Id, c.Name, c.IsPropagation }).ToList()));
        foreach (var self in new[] { 1, 2, 3, 99 })
            cases.Add(new($"parents {self}", new { kind = "parents", id = Id(self) },
                PlantLineage.PossibleParents(new Plant { Id = Id(self) }, plants).Select(p => p.Id).ToList()));
        Plant[] drafts =
        [
            new() { Genus = "HOYA ", Species = "carnosa" }, new() { Genus = "Hoya" }, new() { Nickname = " ADA" }, new() { Nickname = "Bo", Id = Id(2) },
            new() { Genus = "Hoya", Species = "carnosa", NameQualifier = NameQualifier.Cf }, new()
        ];
        foreach (var (draft, i) in drafts.Select((d, i) => (d, i)))
        {
            if (draft.Id != Id(2)) draft.Id = Id(99);
            cases.Add(new($"matches {i + 1}", new { kind = "matches", plant = draft }, new
            {
                same = PlantMatches.SameName(draft, plants).Select(p => p.Id),
                died = PlantMatches.DiedBefore(draft, plants).Select(p => p.Id),
                notAgain = PlantMatches.WouldNotGetAgain(draft, plants).Select(p => p.Id)
            }));
        }
    }

    private static void Units(List<Case> cases)
    {
        static string Plain(decimal value) => value.ToString("0.############", CultureInfo.InvariantCulture);
        foreach (var other in new[] { false, true })
        {
            using var lengths = Lengths.Scope(other ? LengthUnit.Inches : LengthUnit.Centimetres);
            using var degrees = Climate.Scope(other ? TemperatureUnit.Fahrenheit : TemperatureUnit.Celsius);
            foreach (var text in new[] { "", "0", "5", "12.5", "12,5", "1,320", "1,320.5", "1.320,5", "1.320.000", "1,32", "-3", "0,125", "1e5", "ten", "1,3,2" })
            {
                var fits = Weights.TryParse(text, out var grams);
                cases.Add(new($"weight {other} {text}", new { kind = "read", key = "dryWeightGrams", other, text },
                    new { fits, value = grams is { } g ? (int?)Math.Round(g, MidpointRounding.AwayFromZero) : null }));
            }
            foreach (var typed in new[] { 0m, 5m, 12.5m, -3m, 3.25m, 41.9m, 68m })
            {
                cases.Add(new($"temperature {other} {Plain(typed)}", new { kind = "read", key = "lowestTemperature", other, text = Plain(typed) },
                    new { fits = true, value = Climate.TemperatureFromInput(typed, 2) }));
                cases.Add(new($"length {other} {Plain(typed)}", new { kind = "read", key = "reservoirFillCm", other, text = Plain(typed) },
                    new { fits = true, value = Lengths.CmFromInput(typed) }));
                cases.Add(new($"shown temperature {other} {Plain(typed)}", new { kind = "shown", key = "lowestTemperature", other, value = typed },
                    Plain(Climate.TemperatureToInput(typed))));
                cases.Add(new($"shown length {other} {Plain(typed)}", new { kind = "shown", key = "reservoirFillCm", other, value = typed },
                    Plain(Lengths.CmToInput(typed))));
            }
            foreach (var grams in new[] { 1, 100, 1234, 99999 })
                cases.Add(new($"shown weight {other} {grams}", new { kind = "shown", key = "wateredWeightGrams", other, value = grams },
                    Plain(Weights.ToInput(grams))));
        }
    }

    private static async Task Forms(List<Case> cases, Dictionary<string, string> errors)
    {
        Place[] places =
        [
            new() { Id = Id(2), Name = "West", CreatedAt = Now }, new() { Id = Id(3), Name = "Garden", Outdoors = true, CreatedAt = Now },
            new() { Id = Id(12), Name = "Sill", RoomId = Id(2), CreatedAt = Now }, new() { Id = Id(13), Name = "Bench", RoomId = Id(3), CreatedAt = Now }
        ];
        Pot[] pots =
        [
            new() { Id = Id(4), Name = "Small pot" }, new() { Id = Id(5), Name = "Cover", Group = PotGroup.Outer },
            new() { Id = Id(6), Name = "Wick pot", SelfWatering = PotWatering.Wick }
        ];
        Seller[] sellers = [new() { Id = Id(30), Name = "Green corner", CreatedAt = Now }];
        OwnField[] fields =
        [
            new() { Id = Id(40), Name = "Shelf" }, new() { Id = Id(41), Name = "Height", Kind = OwnFieldKind.Number },
            new() { Id = Id(42), Name = "Seen", Kind = OwnFieldKind.Date }
        ];
        Feed[] feeds = [new() { Id = Id(9), Name = "Leaf feed" }];
        var stored = new Plant
        {
            Id = Id(1), Nickname = "Fern", Genus = "Hoya", Medium = GrowingMedium.Soil, PlaceId = Id(3), SellerId = Id(30), Source = "Green corner",
            OuterPotId = Id(5), WaterInOuterPot = true, OuterPotWatering = PotWatering.Wick, DryWeightGrams = 300, WeighedOn = new DateOnly(2026, 10, 1),
            Tags = ["Rare", "Window"], OwnFields = new() { [Id(40)] = "Top", [Id(41)] = "20" }, AcquiredOn = Read<LooseDate>(Json("2025-06")),
            GoodMonths = null, CreatedAt = Now, UpdatedAt = Now
        };
        cases.Add(new("forms shared", new { kind = "forms", now = Now, places, pots, sellers, ownFields = fields, feeds, plant = stored }, null));

        await Run("a new plant", null, true, ["set", "nickname", "Leafy"], ["origin", "Gift"], ["place", "West / Sill"]);
        await Run("a new plant from the owner's own cutting", null, true, ["set", "genus", "Hoya"], ["origin", "Propagated"], ["seller", "A friend"]);
        await Run("a new plant without the quarantine setting", null, false, ["set", "nickname", "Leafy"], ["origin", "Gift"]);
        await Run("quarantine unticked before the origin", null, true, ["set", "nickname", "Leafy"], ["quarantine", "false"], ["origin", "Swap"]);
        await Run("a self-watering pot suggests a medium", null, false, ["set", "nickname", "Leafy"], ["inner", Id(6).ToString()]);
        await Run("a picked medium stays with a self-watering pot", null, false, ["set", "nickname", "Leafy"], ["medium", "Soil"], ["inner", Id(6).ToString()]);
        await Run("a new room and a new seller", null, false, ["set", "nickname", "Leafy"], ["place", "Loft"], ["seller", "Market stall"]);
        await Run("a new spot in a room that is there", null, false, ["set", "nickname", "Leafy"], ["place", "West / Shelf"], ["seller", "green CORNER"]);
        await Run("a young plant", Id(1), true, ["set", "nickname", "Small one"]);
        await Run("nothing filled in", null, false);
        await Run("nothing changed", Id(1), false, ["edit"]);
        await Run("notes changed", Id(1), false, ["edit"], ["set", "notes", "New leaf"]);
        await Run("the outer pot taken off", Id(1), false, ["edit"], ["outer", ""]);
        await Run("a weight added", Id(1), false, ["edit"], ["wet", "450"]);
        await Run("the weight cleared", Id(1), false, ["edit"], ["dry", ""]);
        await Run("a feed picked", Id(1), false, ["edit"], ["feed", Id(9).ToString()]);
        await Run("own fields changed", Id(1), false, ["edit"], ["field", Id(40).ToString(), ""], ["field", Id(41).ToString(), "21,5"], ["field", Id(42).ToString(), "2026-10-30"]);
        await Run("own fields that don't fit", Id(1), false, ["edit"], ["field", Id(41).ToString(), "tall"], ["field", Id(42).ToString(), "soon"], ["set", "nickname", ""], ["set", "genus", ""]);
        await Run("moved inside with a check", Id(1), true, ["edit"], ["place", "West"], ["back", "both"]);
        await Run("moved to a new spot outside", Id(1), true, ["edit"], ["place", "Garden / Table"], ["back", "both"]);
        await Run("moved to a new room", Id(1), true, ["edit"], ["place", "Loft"], ["back", "both"]);
        await Run("place cleared", Id(1), true, ["edit"], ["place", ""], ["back", "both"]);
        await Run("moved to semi-hydro", Id(1), false, ["edit"], ["medium", "Leca"]);
        await Run("moved to semi-hydro without following it", Id(1), false, ["edit"], ["medium", "Leca"], ["track", "false"]);
        await Run("moved to semi-hydro after changing back and forth", Id(1), false, ["edit"], ["medium", "Leca"], ["track", "false"], ["medium", "Soil"], ["medium", "Pon"]);
        await Run("the seller changed", Id(1), false, ["edit"], ["seller", "Market stall"]);
        await Run("the seller cleared", Id(1), false, ["edit"], ["seller", ""]);

        async Task Run(string name, Guid? plantId, bool quarantineNew, params string[][] steps)
        {
            var plants = new FakePlantRepository();
            plants.Plants[stored.Id] = stored.Copy();
            var timeline = new FakeTimelineRepository();
            var placeStore = new FakePlaceRepository();
            foreach (var place in places) placeStore.Places[place.Id] = Read<Place>(Json(place));
            var potStore = new FakePotRepository();
            foreach (var pot in pots) potStore.Pots[pot.Id] = pot;
            var sellerStore = new FakeSellerRepository();
            foreach (var seller in sellers) sellerStore.Sellers[seller.Id] = Read<Seller>(Json(seller));
            var fieldStore = new FakeOwnFieldRepository();
            foreach (var field in fields) fieldStore.Fields[field.Id] = field;
            var feedStore = new FakeFeedRepository();
            foreach (var feed in feeds) feedStore.Feeds[feed.Id] = feed;
            var pests = new FakePestTreatmentRepository();
            var settingsStore = new FakeSettingsRepository();
            settingsStore.Settings[UserSettings.SettingsId] = new UserSettings { QuarantineNewPlants = quarantineNew, QuarantineDays = 20 };
            var settings = new SettingsService(settingsStore);
            var propagations = new FakePropagationRepository();
            var forms = new PlantForms(plants, propagations, potStore, new FakeSoilMixRepository(), feedStore, pests, settings,
                new PlantService(plants, timeline, Time), new WishService(new FakeWishRepository(), new FakePhotoRepository(), Time),
                new PlantNameService(new FakePlantNameSource(PlantNameData.Empty), plants, propagations, settings, new FakeDeviceLanguages()),
                new RoomService(placeStore, plants, propagations), new SellerService(sellerStore, plants, propagations),
                new OwnFieldService(fieldStore, plants), Time);

            var edits = steps.FirstOrDefault()?[0] == "edit";
            var form = edits ? (await forms.EditAsync(plantId!.Value, FullFormSupport.Label))! : await forms.NewAsync(null, null, plantId, FullFormSupport.Label);
            foreach (var step in steps.Skip(edits ? 1 : 0))
            {
                var value = step[^1] is { Length: > 0 } text ? text : null;
                Guid? Picked() => value is null ? null : Guid.Parse(value);
                switch (step[0])
                {
                    case "set":
                        typeof(Plant).GetProperty(char.ToUpperInvariant(step[1][0]) + step[1][1..])!.SetValue(form.Plant, value);
                        break;
                    case "origin":
                        form.Plant.Origin = Enum.Parse<PlantOrigin>(value!);
                        form.OriginChanged();
                        break;
                    case "quarantine": form.SetQuarantine(bool.Parse(value!)); break;
                    case "medium": form.SetMedium(Enum.Parse<GrowingMedium>(value!)); break;
                    case "inner": form.SetInnerPot(Picked()); break;
                    case "outer": form.SetOuterPot(Picked()); break;
                    case "feed": form.SetWateringFeed(Picked()); break;
                    case "dry": form.SetDryWeight(value is null ? null : int.Parse(value, CultureInfo.InvariantCulture)); break;
                    case "wet": form.SetWateredWeight(value is null ? null : int.Parse(value, CultureInfo.InvariantCulture)); break;
                    case "place": form.Location = value; break;
                    case "seller": form.SellerText = value; break;
                    case "field": form.SetFieldInput(Guid.Parse(step[1]), value); break;
                    case "track": form.TrackTransition = bool.Parse(value!); break;
                    case "back": form.BackQuarantine = form.BackChecked = true; break;
                    default: throw new InvalidOperationException(step[0]);
                }
            }
            var cameInside = form.CameInside;
            var offers = form.OffersTransition;
            var result = await form.SaveAsync([]);
            var input = new { kind = "form", edits, plantId, quarantineNew, quarantineDays = 20, steps };
            if (result.Errors.Count > 0)
            {
                cases.Add(new($"form: {name}", input, new { cameInside, offers, errors = result.Errors.Select(Reason).ToList() }));
                return;
            }
            Assert.Null(result.LaterError);
            var saved = Json(plants.Plants[form.Plant.Id]).EnumerateObject()
                .Where(p => p.Name is not ("id" or "placeId" or "sellerId" or "createdAt" or "updatedAt")).ToDictionary(p => p.Name, p => p.Value);
            var placed = await placeStore.GetPlacesAsync();
            cases.Add(new($"form: {name}", input, new
            {
                cameInside, offers, plant = saved, place = placed.NameOf(form.Plant.PlaceId),
                seller = form.Plant.SellerId is { } id ? sellerStore.Sellers[id].Name : null,
                places = placeStore.Places.Count, sellers = sellerStore.Sellers.Count,
                history = timeline.Entries.Select(e => Json(e).EnumerateObject()
                    .Where(p => p.Name is not ("id" or "subjectId" or "createdAt" or "updatedAt")).ToDictionary(p => p.Name, p => p.Value)).ToList(),
                isChecked = pests.Treatments.Count
            }));
        }

        string Reason(string error)
        {
            if (errors.TryGetValue(error, out var reason)) return reason;
            Assert.Contains(": ", error);
            return error.StartsWith("Height", StringComparison.Ordinal) ? "NotANumber" : "NotADate";
        }
    }

    private static JsonElement With(JsonElement original, JsonElement fields)
    {
        var combined = original.EnumerateObject().ToDictionary(p => p.Name, p => p.Value);
        foreach (var field in fields.EnumerateObject()) combined[field.Name] = field.Value;
        return Json(combined);
    }
}
