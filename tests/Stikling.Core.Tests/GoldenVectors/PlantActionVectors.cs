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
    // The plant actions on the plant's page, run through the real PlantService. A role that may not send
    // plants, and a deleted plant for a single-plant action, are refused before the service is called, as
    // the screens refuse them. "invalid" is a refusal from the service or from the repository's check.
    [Fact]
    public Task Plant_actions_write_the_same_records_on_both_devices() => PlantActionSupport.Run();

    private static class PlantActionSupport
    {
        private static readonly object Unknown = new { next = new[] { "ochre", "mint" } };
        private static readonly Guid[] NewIds = [.. Enumerable.Range(300, 6).Select(Id)];

        private static readonly Place[] PlaceRows =
        [
            new() { Id = Id(2), Name = "West" },
            new() { Id = Id(3), Name = "East" },
            new() { Id = Id(12), Name = "Sill", RoomId = Id(3) },
            new() { Id = Id(14), Name = "Garden", Outdoors = true },
            new() { Id = Id(15), Name = "Bench", RoomId = Id(14) }
        ];

        private static readonly GrowLight[] Lamps = [new() { Id = Id(20), Name = "Shelf LED", PlaceId = Id(12) }];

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

        private static JsonElement With(JsonElement original, JsonElement fields)
        {
            var combined = JsonNode.Parse(original.GetRawText())!.AsObject();
            foreach (var field in fields.EnumerateObject())
                combined[field.Name] = JsonNode.Parse(field.Value.GetRawText());
            return Json(combined);
        }

        /// <summary>The web app's plant repository, which checks the plant before it keeps it.</summary>
        private sealed class ActionPlants(RoundWorld world)
            : RoundRepo<Plant>(world, p => p.Validate(world.Time.Today())), IPlantRepository
        {
            public Task<bool> IsDeletedAsync(Guid id) =>
                Task.FromResult(Stored.TryGetValue(id, out var p) && p.IsDeleted);
        }

        public static async Task Run()
        {
            var cases = new List<Case>();
            var places = new Places(PlaceRows);
            cases.Add(new("The places, lamps and ids that every case shares.", new
            {
                now = RoundNow, zone = "+01:00", personId = RoundPerson, newIds = NewIds,
                places = PlaceRows, lights = Lamps
            }, null));

            JsonElement Row(int n, object? fields = null) => With(Json(new
            {
                id = Id(n), nickname = "Plant " + n, createdAt = Now, updatedAt = Now, future = Unknown
            }), Json(fields ?? new { }));

            // An older record: only the fields it has are stored, and the timestamps were never set
            JsonElement Sparse(int n, object fields) => With(Json(new { id = Id(n) }), Json(fields));

            DateOnly D(string text) => DateOnly.Parse(text);

            // Loads the rows, runs the action and records the case. The rows are written down before the
            // service changes them. A role that may not send plants, or a deleted plant for a single-plant
            // action, is refused before the service is called, as the screens refuse them.
            async Task CaseRun(string name, string action, JsonElement[] rows, object fields, CollectionRole role,
                Func<PlantService, List<Plant>, Task<object?>> act, bool single = true)
            {
                var world = new RoundWorld(RoundPerson, NewIds, Json(new { }));
                var plants = new ActionPlants(world);
                var loaded = rows.Select(Read<Plant>).ToList();
                foreach (var plant in loaded) plants.Stored[plant.Id] = plant;
                var service = new PlantService(plants, world.Timeline, world.Time);
                var input = new Dictionary<string, object?>
                {
                    ["action"] = action, ["role"] = role.ToString(), ["plants"] = rows
                };
                foreach (var property in fields.GetType().GetProperties())
                    input[property.Name] = property.GetValue(fields);
                string? refused = null;
                object? result = null;
                if (!HelperSync.MaySend("plants", rows[0], new MemberAccess(RoundPerson, role, false, false)))
                    refused = "role";
                else if (single && loaded[0].IsDeleted)
                    refused = "deleted";
                else
                {
                    try { result = await act(service, loaded); }
                    catch (InvalidOperationException)
                    {
                        refused = "invalid";
                        Assert.Empty(plants.Written);
                        Assert.Empty(world.Timeline.Written);
                    }
                }
                cases.Add(new(name, input, new
                {
                    refused, result, plants = plants.Written, timeline = world.Timeline.Written
                }));
            }

            async Task Move(string name, JsonElement[] rows, Guid? placeId,
                CollectionRole role = CollectionRole.Editor) =>
                await CaseRun(name, "move", rows, new { placeId }, role,
                    async (s, l) => (object?)await s.MoveAsync(l, placeId, Label,
                        id => places.NameOf(id), (from, to) => GrowLights.MoveLines(from, to, Lamps, places)),
                    single: false);

            async Task Quarantine(string name, JsonElement[] rows, DateOnly? since, int? days,
                CollectionRole role = CollectionRole.Editor) =>
                await CaseRun(name, "setQuarantine", rows, new { since, days }, role,
                    async (s, l) => { await s.SetQuarantineAsync(l[0], since, Label, days); return null; });

            async Task StartTransition(string name, JsonElement[] rows, DateOnly since, GrowingMedium to,
                int? checkWeeks, CollectionRole role = CollectionRole.Editor) =>
                await CaseRun(name, "startTransition", rows, new { since, to = to.ToString(), checkWeeks }, role,
                    async (s, l) =>
                    {
                        await s.StartTransitionAsync(l[0], since, to, checkWeeks, Label);
                        return null;
                    });

            async Task TickStep(string name, JsonElement[] rows, TransitionStep step, DateOnly? on,
                CollectionRole role = CollectionRole.Editor) =>
                await CaseRun(name, "setTransitionStep", rows, new { step = step.ToString(), on }, role,
                    async (s, l) => { await s.SetTransitionStepAsync(l[0], step, on, Label); return null; });

            async Task StopTransition(string name, JsonElement[] rows,
                CollectionRole role = CollectionRole.Editor) =>
                await CaseRun(name, "stopTransition", rows, new { }, role,
                    async (s, l) => { await s.StopTransitionAsync(l[0], Label); return null; });

            async Task Dormant(string name, JsonElement[] rows, DateOnly? since,
                CollectionRole role = CollectionRole.Editor) =>
                await CaseRun(name, "setDormant", rows, new { since }, role,
                    async (s, l) => { await s.SetDormantAsync(l[0], since, Label); return null; });

            async Task Verdict(string name, JsonElement[] rows, KeepVerdict? verdict, string? reason, int? rating,
                CollectionRole role = CollectionRole.Editor) =>
                await CaseRun(name, "setVerdict", rows, new { verdict = verdict?.ToString(), reason, rating }, role,
                    async (s, l) => { await s.SetVerdictAsync(l[0], verdict, reason, rating, Label); return null; });

            async Task Flag(string name, JsonElement[] rows, string? reason, LooseDate? from,
                CollectionRole role = CollectionRole.Editor) =>
                await CaseRun(name, "setAttention", rows, new { reason, from = from?.ToString() }, role,
                    async (s, l) => { await s.SetAttentionAsync(l[0], reason, from); return null; });

            async Task Favourite(string name, JsonElement[] rows, bool favourite,
                CollectionRole role = CollectionRole.Editor) =>
                await CaseRun(name, "setFavourite", rows, new { favourite }, role,
                    async (s, l) => { await s.SetFavouriteAsync(l[0], favourite); return null; });

            async Task Hidden(string name, JsonElement[] rows, bool hidden,
                CollectionRole role = CollectionRole.Editor) =>
                await CaseRun(name, "setHiddenFromPublicPage", rows, new { hidden }, role,
                    async (s, l) => { await s.SetHiddenFromPublicPageAsync(l[0], hidden); return null; });

            async Task NoteName(string name, JsonElement[] rows, string note,
                CollectionRole role = CollectionRole.Editor) =>
                await CaseRun(name, "setNameNote", rows, new { note }, role,
                    async (s, l) => { await s.SetNameNoteAsync(l[0].Id, note); return null; }, single: false);

            async Task AddTags(string name, JsonElement[] rows, string[] tags,
                CollectionRole role = CollectionRole.Editor) =>
                await CaseRun(name, "addTags", rows, new { tags }, role,
                    async (s, l) => (object?)await s.AddTagsAsync(l, tags), single: false);

            async Task RenameTag(string name, JsonElement[] rows, string from, string to,
                CollectionRole role = CollectionRole.Editor) =>
                await CaseRun(name, "renameTag", rows, new { from, to }, role,
                    async (s, l) => (object?)await s.RenameTagAsync(from, to), single: false);

            async Task Spare(string name, JsonElement[] rows, SpareMark? mark,
                CollectionRole role = CollectionRole.Editor) =>
                await CaseRun(name, "setSpare", rows, new { mark = mark?.ToString() }, role,
                    async (s, l) => (object?)await s.SetSpareAsync(l, mark), single: false);

            async Task Raised(string name, JsonElement[] rows, RaisedAs? raised,
                CollectionRole role = CollectionRole.Editor) =>
                await CaseRun(name, "setRaised", rows, new { raised = raised?.ToString() }, role,
                    async (s, l) => (object?)await s.SetRaisedAsync(l, raised), single: false);

            async Task SomeDied(string name, JsonElement[] rows, int count, DateOnly date,
                CollectionRole role = CollectionRole.Editor) =>
                await CaseRun(name, "someDied", rows, new { count, date }, role,
                    async (s, l) => { await s.SomeDiedAsync(l[0], count, date); return null; });

            async Task GaveSomeAway(string name, JsonElement[] rows, int count, string? to, DateOnly date,
                CollectionRole role = CollectionRole.Editor) =>
                await CaseRun(name, "gaveSomeAway", rows, new { count, to, date }, role,
                    async (s, l) => { await s.GaveSomeAwayAsync(l[0], count, to, date); return null; });

            void Static(string name, string action, object fields, object? result)
            {
                var input = new Dictionary<string, object?> { ["action"] = action };
                foreach (var property in fields.GetType().GetProperties())
                    input[property.Name] = property.GetValue(fields);
                cases.Add(new(name, input, new { result }));
            }

            void StartsInQuarantine(string name, PlantOrigin origin, bool settingOn) =>
                Static(name, "startsInQuarantine", new { origin = origin.ToString(), settingOn },
                    PlantService.StartsInQuarantine(origin, settingOn));

            void CameInside(string name, Guid? from, Guid? to) =>
                Static(name, "cameInside", new { from, to }, PlantService.CameInside(from, to, places));

            void OffersTransition(string name, GrowingMedium before, GrowingMedium after) =>
                Static(name, "offersTransition", new { before = before.ToString(), after = after.ToString() },
                    PlantService.OffersTransition(before, after));

            // ---- move ----
            await Move("Move two plants to a room and record it on each.",
                [Row(40, new { placeId = Id(2) }), Row(41)], Id(3));
            await Move("Move a plant that is already in the room writes nothing.",
                [Row(40, new { placeId = Id(3) })], Id(3));
            await Move("Move leaves a deleted plant alone.",
                [Row(40, new { placeId = Id(2), deletedAt = Now }), Row(41, new { placeId = Id(2) })], Id(3));
            await Move("Move several plants out of their rooms.",
                [Row(40, new { placeId = Id(2) }), Row(41, new { placeId = Id(12) })], null);
            await Move("Move under a grow light says so after the move.",
                [Row(40, new { placeId = Id(2) })], Id(12));
            await Move("Move out from under a grow light says so.",
                [Row(40, new { placeId = Id(12) })], Id(2));
            await Move("A viewer cannot move plants.", [Row(40, new { placeId = Id(2) })], Id(3),
                CollectionRole.Viewer);
            await Move("A helper cannot move plants.", [Row(40, new { placeId = Id(2) })], Id(3),
                CollectionRole.Helper);
            await Move("Move an older record with missing fields.",
                [Sparse(40, new { nickname = "Old", placeId = Id(2), future = Unknown })], Id(3));

            // ---- quarantine ----
            await Quarantine("Put a plant in quarantine for the default days.", [Row(40)], D("2026-12-01"), null);
            await Quarantine("Put a plant in quarantine for the days given.", [Row(40)], D("2026-12-01"), 21);
            await Quarantine("Keep the days a plant already has.",
                [Row(40, new { quarantineDays = 7 })], D("2026-12-01"), 21);
            await Quarantine("Take a plant out of quarantine.",
                [Row(40, new { quarantinedSince = "2026-12-01", quarantineDays = 14 })], null, null);
            await Quarantine("Quarantine already as asked writes nothing.",
                [Row(40, new { quarantinedSince = "2026-12-01", quarantineDays = 14 })], D("2026-12-01"), null);
            await Quarantine("A quarantine of no days is refused.", [Row(40)], D("2026-12-01"), 0);
            await Quarantine("Quarantine on a plant that is gone is cleared by the save.",
                [Row(40, new { status = "Died" })], D("2026-12-01"), null);
            await Quarantine("A viewer cannot quarantine a plant.", [Row(40)], D("2026-12-01"), null,
                CollectionRole.Viewer);
            await Quarantine("A deleted plant is not quarantined.",
                [Row(40, new { deletedAt = Now })], D("2026-12-01"), null);
            await Quarantine("Quarantine an older record with missing fields.",
                [Sparse(40, new { nickname = "Old", future = Unknown })], D("2026-12-01"), null);

            // ---- start a move to semi-hydro ----
            await StartTransition("Start a move to LECA with the default check.",
                [Row(40)], D("2026-12-01"), GrowingMedium.Leca, 6);
            await StartTransition("Start a move to PON with a check of another length.",
                [Row(40)], D("2026-12-01"), GrowingMedium.Pon, 4);
            await StartTransition("Starting the move it already tracks saves without a new line.",
                [Row(40, new { transitionSince = "2026-12-01", transitionTo = "Leca" })],
                D("2026-12-01"), GrowingMedium.Leca, 6);
            await StartTransition("A second move starts the steps clean.",
                [Row(40, new
                {
                    transitionSince = "2026-11-01", transitionTo = "Leca",
                    rootsWashedOn = "2026-11-02", firstWaterRootOn = "2026-11-09"
                })], D("2026-12-01"), GrowingMedium.Pon, null);
            await StartTransition("A future start day is refused.",
                [Row(40)], D("2026-12-19"), GrowingMedium.Leca, null);
            await StartTransition("Checking every no weeks is refused.",
                [Row(40)], D("2026-12-01"), GrowingMedium.Leca, 0);
            await StartTransition("A helper cannot start a move.",
                [Row(40)], D("2026-12-01"), GrowingMedium.Leca, null, CollectionRole.Helper);
            await StartTransition("Start a move on an older record with missing fields.",
                [Sparse(40, new { nickname = "Old", future = Unknown })],
                D("2026-12-01"), GrowingMedium.Leca, null);

            // ---- the steps of a move ----
            await TickStep("Tick the day the roots were washed.",
                [Row(40, new { transitionSince = "2026-11-01", transitionTo = "Leca" })],
                TransitionStep.RootsWashed, D("2026-11-02"));
            await TickStep("Tick the first new leaf and settle the move.",
                [Row(40, new
                {
                    transitionSince = "2026-11-01", transitionTo = "Leca",
                    rootsWashedOn = "2026-11-02", firstWaterRootOn = "2026-11-09"
                })], TransitionStep.FirstNewLeaf, D("2026-11-18"));
            await TickStep("A step already as asked writes nothing.",
                [Row(40, new { transitionSince = "2026-11-01", rootsWashedOn = "2026-11-02" })],
                TransitionStep.RootsWashed, D("2026-11-02"));
            await TickStep("Clearing a step saves the plant without a history line.",
                [Row(40, new { transitionSince = "2026-11-01", rootsWashedOn = "2026-11-02" })],
                TransitionStep.RootsWashed, null);
            await TickStep("A step before the start is refused.",
                [Row(40, new { transitionSince = "2026-11-01" })],
                TransitionStep.RootsWashed, D("2026-10-31"));
            await TickStep("A future step is refused.",
                [Row(40, new { transitionSince = "2026-11-01" })],
                TransitionStep.RootsWashed, D("2026-12-19"));
            await TickStep("A viewer cannot tick a step.",
                [Row(40, new { transitionSince = "2026-11-01" })],
                TransitionStep.RootsWashed, D("2026-11-02"), CollectionRole.Viewer);
            await TickStep("Tick a step on an older record with missing fields.",
                [Sparse(40, new { nickname = "Old", transitionSince = "2026-11-01", future = Unknown })],
                TransitionStep.FirstWaterRoot, D("2026-11-09"));

            // ---- stop a move ----
            await StopTransition("Stop an unsettled move and clear its days.",
                [Row(40, new
                {
                    transitionSince = "2026-11-01", transitionTo = "Pon", rootsWashedOn = "2026-11-02"
                })]);
            await StopTransition("Stopping a settled move writes nothing.",
                [Row(40, new
                {
                    transitionSince = "2026-11-01", firstWaterRootOn = "2026-11-09", firstNewLeafOn = "2026-11-18"
                })]);
            await StopTransition("Stopping when no move is tracked writes nothing.", [Row(40)]);
            await StopTransition("A helper cannot stop a move.",
                [Row(40, new { transitionSince = "2026-11-01" })], CollectionRole.Helper);
            await StopTransition("Stop a move on an older record with missing fields.",
                [Sparse(40, new
                {
                    nickname = "Old", transitionSince = "2026-11-01", transitionTo = "Leca", future = Unknown
                })]);

            // ---- dormancy ----
            await Dormant("Mark a plant dormant.", [Row(40)], D("2026-12-01"));
            await Dormant("Wake a plant up.", [Row(40, new { dormantSince = "2026-12-01" })], null);
            await Dormant("Dormant already as asked writes nothing.",
                [Row(40, new { dormantSince = "2026-12-01" })], D("2026-12-01"));
            await Dormant("A future dormancy is refused.", [Row(40)], D("2026-12-19"));
            await Dormant("A viewer cannot mark dormancy.", [Row(40)], D("2026-12-01"), CollectionRole.Viewer);
            await Dormant("Dormancy on an older record with missing fields.",
                [Sparse(40, new { nickname = "Old", future = Unknown })], D("2026-12-01"));

            // ---- keep or pass ----
            await Verdict("Keep a plant with a reason and a rating.", [Row(40)],
                KeepVerdict.Keep, " Dark leaves ", 4);
            await Verdict("Pass a plant with no reason.", [Row(40)], KeepVerdict.Pass, null, null);
            await Verdict("Clear a verdict.",
                [Row(40, new { verdict = "Keep", verdictReason = "Big", verdictRating = 4 })],
                null, null, null);
            await Verdict("A verdict already as asked writes nothing.",
                [Row(40, new { verdict = "Keep", verdictReason = "Big", verdictRating = 4 })],
                KeepVerdict.Keep, " Big ", 4);
            await Verdict("A rating outside one to five is dropped.", [Row(40)], KeepVerdict.Pass, null, 9);
            await Verdict("A long reason is cut to two hundred characters.", [Row(40)],
                KeepVerdict.Keep, new string('x', 250), null);
            await Verdict("A helper cannot set a verdict.", [Row(40)], KeepVerdict.Keep, null, null,
                CollectionRole.Helper);
            await Verdict("A verdict on an older record with missing fields.",
                [Sparse(40, new { nickname = "Old", future = Unknown })],
                KeepVerdict.Undecided, "Too young", 2);

            // ---- the flag for a plant that needs attention ----
            await Flag("Flag a plant as needing attention.", [Row(40)], " Repot soon ", null);
            await Flag("Reword a flag and keep the day it was raised.",
                [Row(40, new { attention = new { reason = "Look", since = "2026-12-01" } })],
                " Look closer ", null);
            await Flag("Clear a flag.",
                [Row(40, new
                {
                    attention = new { reason = "Look", since = "2026-12-01" },
                    attentionLater = new { flagSince = "2026-12-01", from = "2027-01" }
                })], null, null);
            await Flag("Flag for later with a month.", [Row(40)], "Repot", LooseDate.Of(2027, 1));
            await Flag("A later without a flag clears the later.",
                [Row(40, new { attentionLater = new { flagSince = "2026-12-01", from = "2027-01" } })],
                null, LooseDate.Of(2027, 2));
            await Flag("Reword a flag and move its later.",
                [Row(40, new
                {
                    attention = new { reason = "Look", since = "2026-12-01" },
                    attentionLater = new { flagSince = "2026-12-01", from = "2027-01" }
                })], "New", LooseDate.Of(2027, 2));
            await Flag("Flagging with the same reason still saves the plant.",
                [Row(40, new { attention = new { reason = "Look", since = "2026-12-01" } })], "Look", null);
            await Flag("A viewer cannot flag a plant.", [Row(40)], "Look", null, CollectionRole.Viewer);
            await Flag("Flag an older record with missing fields.",
                [Sparse(40, new { nickname = "Old", future = Unknown })], "Look", null);

            // ---- favourite ----
            await Favourite("Pin a plant to the top of the list.", [Row(40)], true);
            await Favourite("Unpin a plant.", [Row(40, new { favourite = true })], false);
            await Favourite("Favourite already as asked writes nothing.", [Row(40)], false);
            await Favourite("A viewer cannot pin a plant.", [Row(40)], true, CollectionRole.Viewer);
            await Favourite("Pin an older record with missing fields.",
                [Sparse(40, new { nickname = "Old", future = Unknown })], true);

            // ---- hidden from the public page ----
            await Hidden("Hide a plant from the public page.", [Row(40)], true);
            await Hidden("Show a plant again.", [Row(40, new { hiddenFromPublicPage = true })], false);
            await Hidden("Hidden already as asked writes nothing.", [Row(40)], false);
            await Hidden("A helper cannot hide a plant.", [Row(40)], true, CollectionRole.Helper);
            await Hidden("Hide an older record with missing fields.",
                [Sparse(40, new { nickname = "Old", future = Unknown })], true);

            // ---- the name note ----
            await NoteName("Write a name note when there is none.", [Row(40)], " Sumatra EPC 123 ");
            await NoteName("Never overwrite a name note.", [Row(40, new { nameNote = "Code 12" })], "New");
            await NoteName("A blank note writes nothing.", [Row(40)], " ");
            await NoteName("A name note on a deleted plant writes nothing.",
                [Row(40, new { deletedAt = Now })], "Code 9");
            await NoteName("A blank stored note is overwritten.", [Row(40, new { nameNote = "  " })], "Code 9");
            await NoteName("A viewer cannot write a name note.", [Row(40)], "Code 9", CollectionRole.Viewer);
            await NoteName("A name note on an older record with missing fields.",
                [Sparse(40, new { nickname = "Old", future = Unknown })], "Code 9");

            // ---- tags ----
            await AddTags("Add the same tags to two plants and record it on each.",
                [Row(40, new { tags = new[] { "Mint" } }), Row(41)], ["For swap", "Rare"]);
            await AddTags("Add a tag a plant already has writes nothing for it.",
                [Row(40, new { tags = new[] { "mint" } })], ["Mint"]);
            await AddTags("Add tags with repeats and blanks are tidied.", [Row(40)], [" Rare ", "rare", " "]);
            await AddTags("Add tags reaches a deleted plant, as the service does.",
                [Row(40, new { deletedAt = Now })], ["Rare"]);
            await AddTags("A viewer cannot add tags.", [Row(40)], ["Rare"], CollectionRole.Viewer);
            await AddTags("Add tags to an older record with missing fields.",
                [Sparse(40, new { nickname = "Old", future = Unknown })], ["Rare"]);

            await RenameTag("Rename a tag on every plant that has it.",
                [Row(40, new { tags = new[] { "Mint", "Rare" } }), Row(41, new { tags = new[] { "mint" } }),
                    Row(42, new { tags = new[] { "Other" } })], "Mint", "Lime");
            await RenameTag("Rename a tag into a name in use merges them.",
                [Row(40, new { tags = new[] { "Mint", "Rare" } })], "Mint", "Rare");
            await RenameTag("Rename a tag to the same spelling writes nothing.",
                [Row(40, new { tags = new[] { "Mint" } })], "Mint", "Mint");
            await RenameTag("An empty new name does nothing.",
                [Row(40, new { tags = new[] { "Mint" } })], "Mint", " ");
            await RenameTag("A viewer cannot rename a tag.",
                [Row(40, new { tags = new[] { "Mint" } })], "Mint", "Lime", CollectionRole.Viewer);
            await RenameTag("Rename a tag on an older record with missing fields.",
                [Sparse(40, new { nickname = "Old", tags = new[] { "Mint" }, future = Unknown })], "Mint", "Lime");

            // ---- spare and raised ----
            await Spare("Mark two plants up for swap.", [Row(40), Row(41)], SpareMark.UpForSwap);
            await Spare("Clear the spare mark.", [Row(40, new { spare = "UpForSwap" })], null);
            await Spare("Spare already as asked writes nothing.",
                [Row(40, new { spare = "UpForSwap" })], SpareMark.UpForSwap);
            await Spare("Skip plants that are not in the collection on their own.",
                [Row(40, new { status = "Died" }), Row(41, new { pottedWithPlantId = Id(40) }),
                    Row(42, new { livesElsewhere = true }), Row(43)], SpareMark.UpForSwap);
            await Spare("Mark spare cuttings.", [Row(40)], SpareMark.CuttingsToSpare);
            await Spare("A viewer cannot mark spare plants.", [Row(40)], SpareMark.UpForSwap,
                CollectionRole.Viewer);
            await Spare("Mark an older record with missing fields.",
                [Sparse(40, new { nickname = "Old", future = Unknown })], SpareMark.UpForSwap);

            await Raised("Say how two plants were raised.",
                [Row(40, new { origin = "Purchased" }), Row(41, new { origin = "Gift" })],
                RaisedAs.NurseryGrown);
            await Raised("Clear how a plant was raised.", [Row(40, new { raisedAs = "Seed" })], null);
            await Raised("Raised already as asked writes nothing.",
                [Row(40, new { raisedAs = "NurseryGrown" })], RaisedAs.NurseryGrown);
            await Raised("Skip plants grown from seed or propagated here.",
                [Row(40, new { origin = "GrownFromSeed" }), Row(41, new { origin = "Propagated" }), Row(42)],
                RaisedAs.Seed);
            await Raised("A helper cannot say how plants were raised.", [Row(40)], RaisedAs.NurseryGrown,
                CollectionRole.Helper);
            await Raised("Say how a plant was raised on an older record.",
                [Sparse(40, new { nickname = "Old", future = Unknown })], RaisedAs.TissueCulture);

            // ---- some died, some given away ----
            await SomeDied("Some of the plants in the pot died.", [Row(40, new { count = 5 })], 2, D("2026-12-10"));
            await SomeDied("Some died today is recorded now.", [Row(40, new { count = 5 })], 2, RoundDay);
            await SomeDied("One left is stored as no count.", [Row(40, new { count = 2 })], 1, D("2026-12-10"));
            await SomeDied("A future day is refused.", [Row(40, new { count = 5 })], 2, D("2026-12-19"));
            await SomeDied("Dying more than the pot holds is refused.", [Row(40, new { count = 5 })], 5,
                D("2026-12-10"));
            await SomeDied("Dying none is refused.", [Row(40, new { count = 5 })], 0, D("2026-12-10"));
            await SomeDied("A viewer cannot record a death.", [Row(40, new { count = 5 })], 2, D("2026-12-10"),
                CollectionRole.Viewer);
            await SomeDied("A deleted plant is not recorded.",
                [Row(40, new { count = 5, deletedAt = Now })], 2, D("2026-12-10"));
            await SomeDied("Some died on an older record with missing fields.",
                [Sparse(40, new { nickname = "Old", count = 4, future = Unknown })], 1, D("2026-12-10"));

            await GaveSomeAway("Some were given away.", [Row(40, new { count = 4 })], 1, null, D("2026-12-10"));
            await GaveSomeAway("Some were given to someone.", [Row(40, new { count = 4 })], 1, " Kim ",
                D("2026-12-10"));
            await GaveSomeAway("A blank who is left out.", [Row(40, new { count = 4 })], 1, " ", D("2026-12-10"));
            await GaveSomeAway("A future day for a gift is refused.", [Row(40, new { count = 4 })], 1, null, D("2026-12-19"));
            await GaveSomeAway("Giving away more than the pot holds is refused.",
                [Row(40, new { count = 4 })], 4, null, D("2026-12-10"));
            await GaveSomeAway("A helper cannot record a gift.", [Row(40, new { count = 4 })], 1, null,
                D("2026-12-10"), CollectionRole.Helper);
            await GaveSomeAway("Some given away on an older record with missing fields.",
                [Sparse(40, new { nickname = "Old", count = 4, future = Unknown })], 2, "Kim", D("2026-12-10"));

            // ---- the answers the screens offer ----
            StartsInQuarantine("Quarantine starts for a purchased plant when the setting is on.",
                PlantOrigin.Purchased, true);
            StartsInQuarantine("Quarantine starts for a plant got in a swap.", PlantOrigin.Swap, true);
            StartsInQuarantine("Quarantine starts for a gift.", PlantOrigin.Gift, true);
            StartsInQuarantine("Quarantine does not start for a propagated plant.", PlantOrigin.Propagated, true);
            StartsInQuarantine("Quarantine does not start when the setting is off.", PlantOrigin.Purchased, false);
            CameInside("A plant came inside from an outdoor room.", Id(14), Id(2));
            CameInside("A spot in an outdoor room counts as outdoors.", Id(15), Id(2));
            CameInside("Moving between indoor rooms is not coming inside.", Id(2), Id(3));
            CameInside("Moving outdoors is not coming inside.", Id(2), Id(14));
            CameInside("A plant with no place before is not coming inside.", null, Id(2));
            CameInside("A plant moved to no place is not coming inside.", Id(14), null);
            OffersTransition("Soil to LECA is a move to semi-hydro.", GrowingMedium.Soil, GrowingMedium.Leca);
            OffersTransition("Water to PON is a move to semi-hydro.", GrowingMedium.Water, GrowingMedium.Pon);
            OffersTransition("LECA to PON is not a move to semi-hydro.", GrowingMedium.Leca, GrowingMedium.Pon);
            OffersTransition("Soil to orchid bark is not a move to semi-hydro.",
                GrowingMedium.Soil, GrowingMedium.OrchidBark);

            Check("plant-actions.json",
                "The plant actions on the plant's page, run through the real PlantService. The first case holds " +
                "the places, lamps and ids the others share. Accepted writes are in service order, per store, " +
                "and each stored plant has an unknown field that must survive. The last cases answer " +
                "StartsInQuarantine, CameInside and OffersTransition with no writes.",
                cases);
        }
    }
}
