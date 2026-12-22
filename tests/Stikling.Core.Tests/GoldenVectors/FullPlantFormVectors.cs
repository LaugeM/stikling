using System.Text.Json;
using System.Text.Json.Nodes;
using Stikling.Core.Lights;
using Stikling.Core.Models;
using Stikling.Core.People;
using Stikling.Core.Plants;
using Stikling.Core.Rooms;

namespace Stikling.Core.Tests.GoldenVectors;

public partial class GoldenVectors
{
    // "create" and "edit" are the add and edit form, which checks the draft before it saves. "status" is the status
    // sheet on the plant's page, which saves without that check and then gives the plants in its pot the status.
    [Fact]
    public async Task Full_plant_form_saves_the_plant_and_the_changes_in_order()
    {
        var cases = new List<Case>();
        var used = new HashSet<string>();
        var support = new FullFormSupport(cases, used);

        support.Shared();
        await support.CreateCases();
        await support.EditCases();
        await support.HistoryCases();
        await support.StatusCases();
        await support.RefusalCases();

        // Every stored field of a plant is set by at least one case
        var fields = Json(new Plant()).EnumerateObject().Select(f => f.Name)
            .Except(["id", "createdAt", "updatedAt", "deletedAt"]);
        Assert.Empty(fields.Except(used));

        Check("full-plant-form.json",
            "Creating and editing plants with every field, and changing their status. No images are saved.", cases);
    }

    private sealed class FullFormSupport(List<Case> cases, HashSet<string> used)
    {
        private static readonly object Unknown = new { next = new[] { "ochre", "mint" } };
        private static readonly Guid Plant = Id(80);

        // Photo and timeline ids
        private static readonly Guid[] TimelineIds = [.. Enumerable.Range(81, 8).Select(Id)];

        private static readonly Place[] Places =
        [
            new() { Id = Id(2), Name = "West" },
            new() { Id = Id(3), Name = "East" },
            new() { Id = Id(12), Name = "Sill", RoomId = Id(3) },
            new() { Id = Id(13), Name = "WEST" },
            new() { Id = Id(14), Name = "Attic" }
        ];

        private static readonly GrowLight[] Lamps =
        [
            new() { Id = Id(20), Name = "Shelf LED", PlaceId = Id(3) },
            new() { Id = Id(21), Name = "Bar", PlaceId = Id(12) },
            new() { Id = Id(22), Name = "Old", PlaceId = Id(2), DeletedAt = Now }
        ];

        private static readonly Dictionary<Guid, string> PotNames = new()
        {
            [Id(4)] = "Small pot", [Id(5)] = "Outer pot", [Id(10)] = "Wide pot", [Id(11)] = "Self-watering pot"
        };

        private static readonly Dictionary<Guid, string> MixNames = new() { [Id(6)] = "Bark", [Id(15)] = "Coir" };
        private static readonly Dictionary<Guid, string> FeedNames = new() { [Id(9)] = "Leaf feed", [Id(16)] = "Root feed" };
        private static readonly Guid[] SelfWatering = [Id(11)];

        // The words the web app's Labels.For gives in English, which is what the saved text holds
        private static string Label(Enum value) => value switch
        {
            PlantStatus.Active => "In collection",
            PlantStatus.GivenAway => "Given away",
            LeftBecause.LostTrack => "Lost track of it",
            LeftBecause.Pests => "Thrown out for pests",
            GrowingMedium.OrchidBark => "Orchid bark",
            GrowingMedium.Leca => "LECA",
            GrowingMedium.Pon => "PON",
            GrowingMedium.Sphagnum => "Sphagnum moss",
            GrowingMedium.CormRiser => "Corm riser",
            LightLevel.Low => "Low light",
            LightLevel.Medium => "Medium light",
            LightLevel.BrightIndirect => "Bright indirect",
            LightLevel.DirectSun => "Some direct sun",
            _ => value.ToString()
        };

        private static string? Name(Dictionary<Guid, string> names, Guid id) => names.GetValueOrDefault(id);

        private static JsonElement With(JsonElement original, JsonElement fields)
        {
            var combined = JsonNode.Parse(original.GetRawText())!.AsObject();
            foreach (var field in fields.EnumerateObject()) combined[field.Name] = JsonNode.Parse(field.Value.GetRawText());
            return Json(combined);
        }

        private static object Photo(int n, string takenAt) => new { id = Id(n), takenAt };

        private async Task Run(string name, string action, object? start, object fields,
            CollectionRole role = CollectionRole.Editor, object[]? photos = null, object[]? others = null)
        {
            var initial = new { id = Plant, nickname = "Test leaf", createdAt = Now, updatedAt = Now, future = Unknown };
            var prior = start == null ? null : Read<Plant>(With(Json(initial), Json(start)));
            var sent = Json(fields);
            foreach (var field in sent.EnumerateObject()) used.Add(field.Name);
            var draft = Read<Plant>(With(prior == null ? Json(new { id = Plant, future = Unknown }) : Json(prior), sent));

            var potted = (others ?? []).Select(o => Read<Plant>(With(
                Json(new { createdAt = Now, updatedAt = Now, future = Unknown }), Json(o)))).ToList();
            var world = new RoundWorld(Id(7), TimelineIds, Json(new { }));
            var plants = new PlantStore(world);
            foreach (var each in potted.Concat(prior == null ? [] : [prior]).OrderBy(p => p.Id.ToString(), StringComparer.Ordinal))
                plants.Stored[each.Id] = each;
            var service = new PlantService(plants, world.Timeline, world.Time);
            // The service changes the objects it is given, so the input is written down before it runs
            var was = prior == null ? (JsonElement?)null : Json(prior);
            var alongside = potted.Select(Json).ToList();
            var pictures = (photos ?? []).Select(p => Read<Photo>(Json(p))).ToList();
            var places = new Places(Places);

            string? refused = null;
            if (!HelperSync.MaySend("plants", Json(draft), new MemberAccess(Id(7), role, false, false)))
                refused = "role";
            else if (prior?.IsDeleted == true)
                refused = "deleted";
            else if (action != "status" && draft.Validate(world.Time.Today()).Count != 0)
                refused = "invalid";
            else
            {
                try
                {
                    if (prior == null)
                        await service.CreateAsync(draft, pictures);
                    else
                    {
                        var before = prior.Copy();
                        // The status sheet passes no names and no pots, only the labels
                        if (action == "status")
                        {
                            await service.UpdateAsync(before, draft, Label);
                            await service.CarryStatusToPottedWithAsync(draft, before.Status, Label);
                        }
                        else await service.UpdateAsync(before, draft, Label,
                            id => Name(PotNames, id), id => Name(MixNames, id), id => places.NameOf(id),
                            id => SelfWatering.Contains(id) ? new Pot { Id = id, SelfWatering = PotWatering.Submerged } : null,
                            id => Name(FeedNames, id),
                            (from, to) => GrowLights.MoveLines(from, to, Lamps, places));
                    }
                }
                catch (InvalidOperationException)
                {
                    refused = "invalid";
                    Assert.Empty(plants.Written);
                }
            }

            cases.Add(new(name, new
            {
                action, before = was, fields, photos = pictures.Select(p => new { id = p.Id, takenAt = p.TakenAt }),
                others = alongside, future = Unknown, role = role.ToString()
            }, new { refused, plants = plants.Written, timeline = world.Timeline.Written }));
        }

        /// <summary>The first case has no action. It holds what every other case shares.</summary>
        public void Shared() => cases.Add(new("The rooms, lamps, names and ids that every case shares.", new
        {
            id = Plant, timelineIds = TimelineIds, createdBy = Id(7), now = RoundNow, places = Places, lights = Lamps,
            potNames = PotNames, mixNames = MixNames, feedNames = FeedNames, selfWatering = SelfWatering
        }, null));

        private Task Create(string name, object fields, CollectionRole role = CollectionRole.Editor, object[]? photos = null) =>
            Run(name, "create", null, fields, role, photos);

        private Task Edit(string name, object start, object fields, CollectionRole role = CollectionRole.Editor) =>
            Run(name, "edit", start, fields, role);

        private Task Status(string name, object start, object fields, params object[] others) =>
            Run(name, "status", start, fields, others: others);

        public async Task CreateCases()
        {
            await Create("Create a plant with three pot references and clean labels.",
                new
                {
                    nickname = "Synthetic", collectionNumber = " # 13A ", innerPotId = Id(4), outerPotId = Id(5), soilMixId = Id(6),
                    tags = new[] { " pale  blue ", "PALE BLUE", " ", "\u0085Mint" }, needsAHand = new[] { " High ", "High" },
                    count = 1, parentIsGuess = true, livesWith = "Test", notes = "  Keep spacing. "
                });
            await Create("Create a plant with every field filled in.",
                new
                {
                    nickname = "  Full  ", collectionNumber = "#117A", genus = " testus ", species = "Exempli", cultivar = "'Lime'",
                    nameQualifier = "Cf", nameNote = "Code 12", placeId = Id(12), light = "Medium", likesLight = "BrightIndirect",
                    likesWater = "DryPartly", likesHumidity = "High", growingSeason = "Summer", restHow = "Cooler", eatsIt = true,
                    lowestTemperature = 10.5m, goodMonths = new { Cuttings = new[] { 5, 6 }, Future = new[] { 1 } },
                    origin = "Gift", raisedAs = "TissueCulture", acquiredOn = "2026-11-02", source = "A shop", sellerId = Id(17),
                    arrivedIn = "Poor", verdict = "Keep", verdictReason = "Dark", verdictRating = 4,
                    arrivalProblems = new[] { "Pests", "Damaged" }, arrivalNote = "Bent", pricePaid = 79.50m,
                    status = "Active", count = 3, pottedWithPlantId = (Guid?)null, pottedWithSince = (string?)null,
                    livesElsewhere = false, livesWith = "Nobody", statusSince = "2026-10-01", causeOfDeath = "Nothing",
                    leftBecause = "Pests", getAgain = "Maybe", getAgainWhy = "  Why  ", leftTo = "Friend", leftFor = "A swap",
                    soldPrice = 5m, medium = "Pon", innerPotId = Id(4), outerPotId = Id(5), waterInOuterPot = true,
                    outerPotWatering = "Wick", reservoirFillCm = 2.5m, wateringReminder = false, waterAt = 4,
                    wateringSince = "2026-11-03", notLogged = new[] { new { from = "2026-10-01", to = "2026-10-09" } },
                    potsTaken = "None", soilMixId = Id(6), soilBatchId = Id(8), wateringFeedId = Id(9), wateringFeedEvery = 2,
                    notes = "Notes", ownFields = new Dictionary<string, string> { [Id(30).ToString()] = "12.5", [Id(31).ToString()] = "a\nb" },
                    waterBy = "Soak", waterType = "Rain", dryWeightGrams = 200, wateredWeightGrams = 350, weighedOn = "2026-11-04",
                    sitterNote = "Turn it", tags = new[] { "Rare" }, needsAHand = new[] { "Heavy" }, traits = new[] { "Silver" },
                    quarantinedSince = "2026-12-01", quarantineDays = 21, dormantSince = "2026-12-02",
                    transitionSince = "2026-11-01", transitionTo = "Pon", rootsWashedOn = "2026-11-01",
                    firstWaterRootOn = "2026-11-10", firstNewLeafOn = "2026-11-20", transitionCheckWeeks = 8, spare = "UpForSwap",
                    favourite = true, hiddenFromPublicPage = true,
                    attention = new { reason = "Look", since = "2026-12-01", extra = 1 },
                    attentionLater = new { flagSince = "2026-12-01", from = "2027-01" },
                    coverPhotoId = Id(40), parentPlantId = Id(41), parentIsGuess = true, fromPropagationId = Id(42)
                });
            await Create("Create a propagated plant in quarantine with a month instead of a day.",
                new { genus = "Synthetic", origin = "Propagated", acquiredOn = "2024-06", quarantinedSince = "2026-12-17" });
            await Create("Create a plant with just a year.", new { nameQualifier = "Unknown", acquiredOn = "2023" });
            await Create("Create a propagated plant with just a year.", new { genus = "Testus", origin = "Propagated", acquiredOn = "2023" });
            await Create("Create a propagated plant with a day.", new { genus = "Testus", origin = "Propagated", acquiredOn = "2026-11-05" });
            await Create("Create a plant got on an earlier day.", new { nickname = "Old", acquiredOn = "2026-11-02" });
            await Create("The day of arrival can be today.", new { nickname = "Today", acquiredOn = "2026-12-18" });
            await Create("A plant without a date of arrival is added now.", new { nickname = "Now" });
            await Create("A plant that lives elsewhere has a different first entry.",
                new { nickname = "Away", livesElsewhere = true, livesWith = "  Someone  ", acquiredOn = "2025-01-03", quarantinedSince = "2026-12-01" });
            await Create("A count of one is not stored and a guess needs a parent.", new { nickname = "One", count = 1, parentIsGuess = true });
            await Create("A rest kind is kept with a season that rests.",
                new { nickname = "Rest", growingSeason = "Winter", restHow = "DiesBack", parentPlantId = Id(41), parentIsGuess = true });
            await Create("Photos add the plant just before the first one of its day and the newest is the cover.",
                new { nickname = "Photo", acquiredOn = "2026-12-18" },
                photos:
                [
                    Photo(51, "2026-12-18T08:00:00.5+01:00"),
                    Photo(52, "2026-12-18T07:30:00+01:00"),
                    Photo(53, "2026-12-10T12:00:00+02:00"),
                    Photo(54, "2026-12-10T09:00:00+01:00")
                ]);
            await Create("A chosen cover is kept, and photos of other days leave the day of arrival as it is.",
                new { nickname = "Cover", acquiredOn = "2026-11-02", coverPhotoId = Id(52) },
                photos: [Photo(51, "2026-12-01T10:00:00+01:00"), Photo(52, "2026-12-02T10:00:00+01:00")]);
            await Create("A photo at the start of the day dates the plant without crossing into the day before.",
                new { nickname = "Early", acquiredOn = "2026-12-18" }, photos: [Photo(51, "2026-12-18T00:00:00.5+01:00")]);
            await Create("Photos after the time the plant was added change nothing about it.",
                new { nickname = "Later" }, photos: [Photo(51, "2026-12-18T20:00:00+01:00")]);
            await Create("A photo from another zone counts on the day it has where the device is.",
                new { nickname = "Zone" }, photos: [Photo(51, "2026-12-17T23:30:00+00:00"), Photo(52, "2026-12-18T00:30:00+02:00")]);
            foreach (var role in new[] { CollectionRole.Helper, CollectionRole.Viewer })
                await Create($"A {role} cannot create a plant.", new { nickname = "No" }, role);
        }

        public async Task EditCases()
        {
            await Edit("Change a pot, feed, room, light, mix, tags and quarantine in one history entry.",
                new { placeId = Id(2), tags = new[] { "Past", "Mint" }, needsAHand = new[] { "Tall" } },
                new
                {
                    placeId = Id(3), innerPotId = Id(4), outerPotId = Id(5), soilMixId = Id(6), soilBatchId = Id(8), medium = "Leca",
                    wateringFeedId = Id(9), wateringFeedEvery = 2, count = 3, light = "BrightIndirect", waterInOuterPot = true,
                    outerPotWatering = "Wick", tags = new[] { " mint ", "  Pale  blue ", "pale blue" }, needsAHand = new[] { "Heavy" },
                    quarantinedSince = "2026-12-01", dormantSince = "2026-12-08", verdict = "Keep", verdictReason = "  New leaves  ",
                    verdictRating = 4
                });
            await Edit("Changes without history still save an edit.", new { collectionNumber = "#16A" },
                new
                {
                    favourite = true, count = 1, notes = "New", sitterNote = "Turn", spare = "CuttingsToSpare", eatsIt = true,
                    likesLight = "Low", likesWater = "EvenlyMoist", likesHumidity = "Low", growingSeason = "Winter", restHow = "Drier",
                    lowestTemperature = -5m, goodMonths = new { Pruning = new[] { 3 } }, raisedAs = "Seed", origin = "Unknown",
                    source = "Elsewhere", sellerId = Id(17), arrivedIn = "Good", arrivalProblems = new[] { "RootRot" }, arrivalNote = "Fine",
                    pricePaid = 3m, acquiredOn = "2025", traits = new[] { "Dark" }, waterBy = "Top", waterType = "Tap",
                    wateringReminder = false, waterAt = 2, reservoirFillCm = 3m, dryWeightGrams = 1, wateredWeightGrams = 100000,
                    weighedOn = "2026-12-18", hiddenFromPublicPage = true, coverPhotoId = Id(40), parentPlantId = Id(41),
                    parentIsGuess = true, fromPropagationId = Id(42), pottedWithSince = "2026-12-01", soilBatchId = Id(8),
                    transitionCheckWeeks = 4, ownFields = new Dictionary<string, string> { [Id(30).ToString()] = "x" },
                    attention = new { reason = "Look", since = "2026-12-01" },
                    attentionLater = new { flagSince = "2026-12-01", from = "2027-01-02" }, wateringSince = "2026-11-03",
                    notLogged = new[] { new { from = "2026-10-01", to = "2026-10-09" } }, nameNote = "Note"
                });
            await Edit("Saving an unchanged form moves the time of the plant.", new { }, new { });
            await Edit("An old collection number that was not edited is left as it was.", new { collectionNumber = "#117A" },
                new { nickname = "Renamed" });
            await Edit("An edited collection number is tidied.", new { collectionNumber = "#117A" }, new { collectionNumber = " #118B " });
            await Edit("A blank collection number is cleared.", new { collectionNumber = "12" }, new { collectionNumber = " # " });
            await Edit("A new rest kind without a resting season is dropped.", new { growingSeason = "Summer", restHow = "Cooler" },
                new { growingSeason = "NoRest" });
            await Edit("Removing the parent removes the guess.", new { parentPlantId = Id(41), parentIsGuess = true },
                new { parentPlantId = (Guid?)null });
            await Edit("Unticking lives elsewhere forgets who it lives with.", new { livesElsewhere = true, livesWith = "Someone" },
                new { livesElsewhere = false });
            await Edit("A plant that lives elsewhere keeps its dormancy, quarantine and flag.",
                new { dormantSince = "2026-12-01", quarantinedSince = "2026-12-01", quarantineDays = 14,
                    attention = new { reason = "Look", since = "2026-12-01" } },
                new { livesElsewhere = true, livesWith = " Kim " });
            await Edit("Potting it in with another plant ends the dormancy, quarantine and flag.",
                new { dormantSince = "2026-12-01", quarantinedSince = "2026-12-01", quarantineDays = 14,
                    attention = new { reason = "Look", since = "2026-12-01" }, attentionLater = new { flagSince = "2026-12-01", from = "2027-01" } },
                new { pottedWithPlantId = Id(41), pottedWithSince = "2026-12-18" });

            await Edit("Moving from soil to Leca starts the watering history over.", new { wateringSince = "2026-10-01" }, new { medium = "Leca" });
            await Edit("Moving from Leca to Pon keeps the watering history.", new { medium = "Leca", wateringSince = "2026-10-01" },
                new { medium = "Pon" });
            await Edit("Moving into water starts the watering history over.", new { medium = "Leca" }, new { medium = "Water" });
            await Edit("A corm riser waters like a reservoir.", new { medium = "Leca" }, new { medium = "CormRiser" });
            await Edit("Water in the outer pot starts the watering history over.", new { outerPotId = Id(5) }, new { waterInOuterPot = true });
            await Edit("A self-watering inner pot starts the watering history over.", new { }, new { innerPotId = Id(11) });
            await Edit("Taking a self-watering outer pot away starts it over.", new { outerPotId = Id(11) }, new { outerPotId = (Guid?)null });
            await Edit("An ordinary pot does not start it over.", new { innerPotId = Id(4) }, new { innerPotId = Id(10) });
            await Edit("An older plant gets a creation time.", new { createdAt = default(DateTimeOffset), updatedAt = RoundNow.AddDays(-2) },
                new { notes = "x" });
            await Edit("A plant saved a little ahead of the clock moves on by one tick and keeps its offset.",
                new { updatedAt = new DateTimeOffset(RoundNow.UtcDateTime).AddSeconds(30).ToOffset(TimeSpan.FromHours(2)) },
                new { notes = "x" });
            await Edit("A plant saved far ahead of the clock gets the clock.", new { updatedAt = RoundNow.AddDays(2) }, new { notes = "x" });
            await Edit("A stored value that no longer passes can be fixed.", new { dryWeightGrams = 500, wateredWeightGrams = 400 },
                new { wateredWeightGrams = 600 });
            foreach (var role in new[] { CollectionRole.Helper, CollectionRole.Viewer })
                await Edit($"A {role} cannot edit a plant.", new { }, new { nickname = "No" }, role);
        }

        public async Task HistoryCases()
        {
            await Edit("Move between named rooms.", new { placeId = Id(2) }, new { placeId = Id(3) });
            await Edit("Move into a spot.", new { placeId = Id(3) }, new { placeId = Id(12) });
            await Edit("Place a plant that had no room.", new { }, new { placeId = Id(2) });
            await Edit("Move from a room that cannot be named.", new { placeId = Id(99) }, new { placeId = Id(2) });
            await Edit("Remove a plant from its room.", new { placeId = Id(2) }, new { placeId = (Guid?)null });
            await Edit("Remove a plant from a room that cannot be named.", new { placeId = Id(99) }, new { placeId = (Guid?)null });
            await Edit("A move to a room that cannot be named is left unsaid.", new { placeId = Id(2) }, new { placeId = Id(99) });
            await Edit("Rooms whose names differ only in case are no move.", new { placeId = Id(2) }, new { placeId = Id(13) });
            await Edit("Moving under a grow light says so after the move.", new { placeId = Id(2) }, new { placeId = Id(3), light = "Medium" });
            await Edit("Moving out from a grow light says so.", new { placeId = Id(12) }, new { placeId = Id(14) });
            await Edit("Moving between lit places adds nothing about lamps.", new { placeId = Id(12) }, new { placeId = Id(3) });
            await Edit("Lamps on a spot and its room are both named.", new { placeId = Id(14) }, new { placeId = Id(12) });
            await Edit("A move with no line of its own adds no lamp line.", new { placeId = Id(2) }, new { placeId = Id(13) });

            await Edit("Say how many.", new { }, new { count = 4 });
            await Edit("One plant left is stored as no count.", new { count = 4 }, new { count = 1 });
            await Edit("Set the light where it stands.", new { }, new { light = "Low" });
            await Edit("Change the light.", new { light = "Low" }, new { light = "DirectSun" });
            await Edit("Clear the light.", new { light = "Medium" }, new { light = (string?)null });
            await Edit("Remove both pots and the mix.", new { innerPotId = Id(4), outerPotId = Id(5), soilMixId = Id(6) },
                new { innerPotId = (Guid?)null, outerPotId = (Guid?)null, soilMixId = (Guid?)null });
            await Edit("A pot or mix that cannot be named is left unsaid.", new { },
                new { innerPotId = Id(98), outerPotId = Id(97), soilMixId = Id(96) });
            await Edit("Swap a pot, an outer pot and a mix.", new { innerPotId = Id(4), outerPotId = Id(5), soilMixId = Id(6) },
                new { innerPotId = Id(10), outerPotId = Id(10 + 1), soilMixId = Id(15) });

            await Edit("Feed with every watering when no count is said.", new { }, new { wateringFeedId = Id(9) });
            await Edit("Feed every third watering, and clamp a larger number.", new { }, new { wateringFeedId = Id(9), wateringFeedEvery = 7 });
            await Edit("Change from every second to every watering.", new { wateringFeedId = Id(9), wateringFeedEvery = 2 },
                new { wateringFeedEvery = 1 });
            await Edit("No count and one count are the same.", new { wateringFeedId = Id(9) }, new { wateringFeedEvery = 1 });
            await Edit("Change which feed.", new { wateringFeedId = Id(9) }, new { wateringFeedId = Id(16) });
            await Edit("Stop feeding with the watering.", new { wateringFeedId = Id(9), wateringFeedEvery = 2 },
                new { wateringFeedId = (Guid?)null, wateringFeedEvery = (int?)null });
            await Edit("A feed that cannot be named is left unsaid.", new { }, new { wateringFeedId = Id(98) });

            await Edit("Stop watering in the outer pot.", new { outerPotId = Id(5), waterInOuterPot = true, outerPotWatering = "Wick" },
                new { waterInOuterPot = false, outerPotWatering = (string?)null });
            await Edit("Change from a wick to standing in the water.", new { waterInOuterPot = true, outerPotWatering = "Wick" },
                new { outerPotWatering = "Submerged" });
            await Edit("Change from standing in the water to a wick.", new { waterInOuterPot = true }, new { outerPotWatering = "Wick" });
            await Edit("No kind and standing in the water are the same.", new { waterInOuterPot = true }, new { outerPotWatering = "Submerged" });

            await Edit("A tag that only changes case adds nothing.", new { tags = new[] { "Mint" } }, new { tags = new[] { "MINT " } });
            await Edit("Remove every tag and mark.", new { tags = new[] { "A", "B" }, needsAHand = new[] { "High" } },
                new { tags = Array.Empty<string>(), needsAHand = Array.Empty<string>() });
            await Edit("Leave quarantine.", new { quarantinedSince = "2026-12-01", quarantineDays = 14 },
                new { quarantinedSince = (string?)null, quarantineDays = (int?)null });
            await Edit("Wake up.", new { dormantSince = "2026-12-01" }, new { dormantSince = (string?)null });

            await Edit("Keep with a rating and no reason.", new { }, new { verdict = "Keep", verdictRating = 5 });
            await Edit("Change only the reason.", new { verdict = "Pass", verdictReason = "Small", verdictRating = 2 }, new { verdictReason = "Weak" });
            await Edit("Change only the rating.", new { verdict = "Undecided", verdictReason = "Wait", verdictRating = 2 }, new { verdictRating = 3 });
            await Edit("Clear the rating alone.", new { verdict = "Keep", verdictRating = 2 }, new { verdictRating = (int?)null });
            await Edit("Spaces around a reason are no change.", new { verdict = "Keep", verdictReason = "Big" }, new { verdictReason = " Big " });
            await Edit("Pass with no reason.", new { verdict = "Keep" }, new { verdict = "Pass" });
            await Edit("Undecided with a reason.", new { }, new { verdict = "Undecided", verdictReason = "Too young" });
            await Edit("Clear keep or pass.", new { verdict = "Keep", verdictReason = "Big", verdictRating = 4 },
                new { verdict = (string?)null, verdictReason = (string?)null, verdictRating = (int?)null });

            await Edit("Starting a move without a named medium still has a history line.", new { }, new { transitionSince = "2026-11-01" });
            await Edit("Start a move to a medium.", new { }, new { transitionSince = "2026-11-01", transitionTo = "Leca", medium = "Leca" });
            await Edit("A second move after a settled one starts again.",
                new { transitionSince = "2026-09-01", transitionTo = "Leca", firstWaterRootOn = "2026-09-20", firstNewLeafOn = "2026-10-01" },
                new { transitionSince = "2026-12-01", transitionTo = "Pon", firstWaterRootOn = (string?)null, firstNewLeafOn = (string?)null });
            await Edit("Tick the steps of a move.", new { transitionSince = "2026-11-01", transitionTo = "Pon" },
                new { rootsWashedOn = "2026-11-02", firstWaterRootOn = "2026-11-09" });
            await Edit("Finishing a move records each step and how long it took.", new { transitionSince = "2026-11-01", transitionTo = "Pon" },
                new { rootsWashedOn = "2026-11-02", firstWaterRootOn = "2026-11-09", firstNewLeafOn = "2026-11-18" });
            await Edit("A move that settled in under a week counts one.", new { transitionSince = "2026-11-01" },
                new { firstWaterRootOn = "2026-11-02", firstNewLeafOn = "2026-11-02" });
            await Edit("A move without a medium settles in after weeks.", new { transitionSince = "2026-11-01" },
                new { firstWaterRootOn = "2026-11-30", firstNewLeafOn = "2026-11-18" });
            await Edit("Stopping an unsettled move records its old medium.", new { transitionSince = "2026-11-01", transitionTo = "Pon" },
                new { transitionSince = (string?)null, transitionTo = (string?)null });
            await Edit("Stopping an unsettled move without a medium.", new { transitionSince = "2026-11-01" },
                new { transitionSince = (string?)null });
            await Edit("Stopping a settled move adds nothing.",
                new { transitionSince = "2026-11-01", firstWaterRootOn = "2026-11-09", firstNewLeafOn = "2026-11-10" },
                new { transitionSince = (string?)null });
            await Edit("Clearing a step adds nothing.", new { transitionSince = "2026-11-01", rootsWashedOn = "2026-11-02" },
                new { rootsWashedOn = (string?)null });

            await Edit("Identify a plant and move it on the same day.", new { nameQualifier = "Unknown", placeId = Id(2) },
                new { nameQualifier = (string?)null, genus = " syNthetic ", species = " ALBA ", cultivar = "'Lime'", placeId = Id(3) });
            await Edit("Identify a plant with only a genus and a note.", new { nameQualifier = "Sp", genus = "Testus" },
                new { nameQualifier = (string?)null, nameNote = "  EPC 1 " });
            await Edit("Changing how sure a name is, is not identifying it.", new { nameQualifier = "Unknown" },
                new { nameQualifier = "Sp", genus = "Testus" });
            await Edit("Losing the certainty of a name adds nothing.", new { genus = "Testus", species = "alba" }, new { nameQualifier = "Aff" });
        }

        public async Task StatusCases()
        {
            await Status("Selling a plant with its pots fits them and ends what a plant in the collection has.",
                new { innerPotId = Id(4), quarantinedSince = "2026-11-18", quarantineDays = 14, dormantSince = "2026-12-01",
                    attention = new { reason = "Look", since = "2026-12-01" }, attentionLater = new { flagSince = "2026-12-01", from = "2027-01" } },
                new { status = "Sold", leftTo = " Person ", leftFor = " 12 ", soldPrice = 12.75m, getAgain = "Yes", getAgainWhy = " Colour ", potsTaken = "All" });
            await Status("Both pots go with a plant.", new { innerPotId = Id(4), outerPotId = Id(5) },
                new { status = "GivenAway", potsTaken = "All" });
            await Status("Only the inner pot goes with a plant.", new { innerPotId = Id(4), outerPotId = Id(5) },
                new { status = "GivenAway", potsTaken = "Inner" });
            await Status("The outer pot goes with a plant that has no inner pot.", new { outerPotId = Id(5) },
                new { status = "Sold", potsTaken = "All" });
            await Status("A choice of inner pot without one keeps the pots.", new { outerPotId = Id(5) },
                new { status = "Sold", potsTaken = "Inner" });
            await Status("Saying the pots stayed after all.", new { status = "Sold", innerPotId = Id(4), potsTaken = "Inner" },
                new { potsTaken = "None" });
            await Status("Give a plant to someone.", new { }, new { status = "GivenAway", leftTo = "Kim", soldPrice = 4m });
            await Status("Swap a plant.", new { }, new { status = "GivenAway", leftFor = "A cutting" });
            await Status("Give and swap.", new { }, new { status = "GivenAway", leftTo = "Kim", leftFor = "A cutting" });
            await Status("Sell for a text.", new { }, new { status = "Sold", leftFor = "150 kr", soldPrice = 150m });
            await Status("Sell to someone.", new { }, new { status = "Sold", leftTo = "Kim" });
            await Status("Change who got a plant that already left.", new { status = "GivenAway", leftTo = "Kim" }, new { leftTo = "Alex" });
            await Status("Change from given away to sold.", new { status = "GivenAway", leftTo = "Kim" }, new { status = "Sold" });
            await Status("A lost plant does not keep a cause of death.", new { },
                new { status = "Died", leftBecause = "LostTrack", causeOfDeath = "n/a" });
            await Status("A culled plant does not keep a cause either.", new { }, new { status = "Died", leftBecause = "Culled", causeOfDeath = "n/a" });
            await Status("A pest loss records the cause and the reason.", new { },
                new { status = "Died", leftBecause = "Pests", causeOfDeath = " Flecks ", getAgain = "No" });
            await Status("A death records what happened, not who got it.", new { },
                new { status = "Died", causeOfDeath = "Rot", leftTo = "Kim", leftFor = "x", soldPrice = 3m, potsTaken = "All" });
            await Status("Change what happened to a dead plant.", new { status = "Died", causeOfDeath = "Rot" }, new { causeOfDeath = "Cold" });
            await Status("A blank cause and why are dropped.", new { status = "Died", causeOfDeath = "Rot" },
                new { causeOfDeath = " ", getAgain = "Yes", getAgainWhy = " " });
            await Status("Clearing the answer clears the why.", new { status = "Died", getAgain = "Yes", getAgainWhy = "x" }, new { getAgain = (string?)null });
            await Status("Back in the collection clears why it left.",
                new { status = "Died", leftBecause = "Pests", causeOfDeath = "Flecks", getAgain = "No", getAgainWhy = "x", statusSince = "2026-11-01" },
                new { status = "Active" });
            await Status("Back in the collection keeps the dormancy it had.", new { status = "Sold", potsTaken = "None", leftTo = "Kim" },
                new { status = "Active" });
            await Status("A stale later dormancy date is cleared when it leaves.", new { dormantSince = "2027-01-01" }, new { status = "Died" });
            await Status("Plants in its pot get the status and why it left.", new { },
                new { status = "Sold", leftTo = "Kim", leftFor = "20", soldPrice = 20m, getAgain = "Maybe", getAgainWhy = "Big" },
                new { id = Id(62), nickname = "Second", pottedWithPlantId = Plant, innerPotId = Id(4), potsTaken = "None" },
                new { id = Id(61), nickname = "First", pottedWithPlantId = Plant, dormantSince = "2026-12-01", tags = new[] { "a", "A" } },
                new { id = Id(63), nickname = "Dead", pottedWithPlantId = Plant, status = "Died" },
                new { id = Id(64), nickname = "Elsewhere pot", pottedWithPlantId = Id(99) },
                new { id = Id(65), nickname = "Deleted", pottedWithPlantId = Plant, deletedAt = Now });
            await Status("Plants in its pot come back with it.", new { status = "Died", causeOfDeath = "Rot" }, new { status = "Active" },
                new { id = Id(61), nickname = "First", pottedWithPlantId = Plant, status = "Died", causeOfDeath = "Rot" },
                new { id = Id(62), nickname = "Sold alone", pottedWithPlantId = Plant, status = "Sold" });
            await Status("The same status carries nothing.", new { status = "Died" }, new { causeOfDeath = "Cold" },
                new { id = Id(61), nickname = "First", pottedWithPlantId = Plant, status = "Died" });
        }

        public async Task RefusalCases()
        {
            await Create("Future dormancy is refused.", new { nickname = "Test", dormantSince = "2026-12-19" });
            await Create("Future quarantine is refused.", new { nickname = "Test", quarantinedSince = "2026-12-19" });
            await Create("A future move is refused.", new { nickname = "Test", transitionSince = "2026-12-19" });
            await Create("A future arrival month is refused.", new { nickname = "Test", acquiredOn = "2027-01" });
            await Create("A blank name and no genus are refused.", new { nickname = " \u0085 " });
            await Create("No name at all is refused.", new { placeId = Id(2) });
            await Create("A file separator is not white space.", new { nickname = "\u001C" });
            await Create("cf. needs a species.", new { genus = "Testus", nameQualifier = "Cf" });
            await Create("aff. needs a species.", new { genus = "Testus", species = " ", nameQualifier = "Aff" });
            await Create("sp. needs a genus.", new { nickname = "Test", nameQualifier = "Sp" });
            await Edit("A future arrival is refused.", new { }, new { acquiredOn = "2033" });
            await Edit("Its own parent is refused.", new { }, new { parentPlantId = Plant });
            await Edit("Potted in with itself is refused.", new { }, new { pottedWithPlantId = Plant });
            await Edit("A collection number of another shape is refused.", new { }, new { collectionNumber = "12 b" });
            await Edit("A collection number that is too long is refused.", new { }, new { collectionNumber = "1abcdefghijklmnopqrstuvwx" });
            await Edit("The longest collection number is kept.", new { }, new { collectionNumber = "1abcdefghijklmnopqrstuvw" });
            await Edit("A collection number with letters and hyphens is kept.", new { }, new { collectionNumber = "#117C2-A-b3" });
            await Edit("A reservoir filled to nothing is refused.", new { }, new { reservoirFillCm = 0m });
            await Edit("A negative price is refused.", new { }, new { pricePaid = -0.5m });
            await Edit("A negative sale price is refused.", new { }, new { status = "Sold", soldPrice = -1 });
            await Status("A negative sale price is refused on the status sheet.", new { }, new { status = "Sold", soldPrice = -1 });
            await Edit("The same inner and outer pot is refused.", new { }, new { innerPotId = Id(4), outerPotId = Id(4) });
            await Edit("A quarantine of no days is refused.", new { }, new { quarantinedSince = "2026-12-01", quarantineDays = 0 });
            await Edit("A future step is refused.", new { transitionSince = "2026-11-01" }, new { rootsWashedOn = "2026-12-19" });
            await Edit("A step before the start is refused.", new { transitionSince = "2026-11-01" }, new { firstNewLeafOn = "2026-10-31" });
            await Edit("Checking every no weeks is refused.", new { }, new { transitionCheckWeeks = 0 });
            await Edit("Checking after 53 weeks is refused.", new { }, new { transitionCheckWeeks = 53 });
            await Edit("Watering at 0 is refused.", new { }, new { waterAt = 0 });
            await Edit("Watering at 11 is refused.", new { }, new { waterAt = 11 });
            await Edit("A count of none is refused.", new { }, new { count = 0 });
            await Edit("A weight of nothing is refused.", new { }, new { dryWeightGrams = 0 });
            await Edit("A weight beyond the scale is refused.", new { }, new { wateredWeightGrams = 100001 });
            await Edit("A dry weight above the watered one is refused.", new { }, new { dryWeightGrams = 145, wateredWeightGrams = 143 });
            await Edit("Equal weights are refused.", new { }, new { dryWeightGrams = 145, wateredWeightGrams = 145 });
            await Edit("Pots cannot go with a plant that is here.", new { innerPotId = Id(4) }, new { potsTaken = "Inner" });
            await Edit("Colder than the limit is refused.", new { }, new { lowestTemperature = -61m });
            await Edit("Warmer than the limit is refused.", new { }, new { lowestTemperature = 41m });
            await Edit("The limits of temperature are kept.", new { lowestTemperature = -60m }, new { lowestTemperature = 40m });
            await Edit("The name cannot be erased.", new { }, new { nickname = (string?)null });
            await Edit("A deleted record is not edited.", new { deletedAt = Now }, new { nickname = "No" });
        }

        /// <summary>The web app's plant repository, which checks the plant before it keeps it.</summary>
        private sealed class PlantStore(RoundWorld world)
            : RoundRepo<Plant>(world, p => p.Validate(world.Time.Today())), IPlantRepository
        {
            public Task<bool> IsDeletedAsync(Guid id) => Task.FromResult(base.Stored.TryGetValue(id, out var p) && p.IsDeleted);
        }
    }
}
