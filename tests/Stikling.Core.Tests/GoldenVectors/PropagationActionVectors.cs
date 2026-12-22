using System.Text.Json;
using Stikling.Core.Models;
using Stikling.Core.People;
using Stikling.Core.Pots;
using Stikling.Core.Propagations;
using Stikling.Core.Rooms;
using Stikling.Core.SoilMixes;

namespace Stikling.Core.Tests.GoldenVectors;

public partial class GoldenVectors
{
    [Fact]
    public async Task Logging_care_on_a_batch_matches_the_web_service()
    {
        Check("propagation-care-writes.json",
            "The Care sheet on a propagation. PropagationCareService logs and deletes, and the sheet decides what goes with it.",
            await PropagationCareExamples.BuildAsync());
    }

    [Fact]
    public async Task Correcting_a_batch_date_matches_the_web_save()
    {
        Check("propagation-date-writes.json",
            "The date rows of the stage sheet. A first seedling and every Remove save the batch as it is, with no history line.",
            await PropagationDateExamples.BuildAsync());
    }

    [Fact]
    public void The_pot_up_sheet_starts_and_offers_what_the_web_does()
    {
        Check("pot-up-sheet.json",
            "What PotUpForm starts with, the medium a picked pot suggests, the soil batches MixPicker offers and the kinds of care by medium.",
            PotUpSheetExamples.Build());
    }

    private static class PropagationCareExamples
    {
        private sealed class Logs(RoundWorld w)
            : RoundRepo<PropagationCareLog>(w, l => l.Validate(), createdBy: true, newId: true), IPropagationCareLogRepository;

        public static async Task<List<Case>> BuildAsync()
        {
            var cases = new List<Case>();
            var old = RoundNow.AddDays(-12);
            var other = Id(8);

            async Task Run(string name, string kind = "Watered", int days = 0, int? moisture = null, bool feed = false,
                string feedName = "  Rooting water ", CollectionRole role = CollectionRole.Editor, bool signedOut = false,
                Action<Propagation>? change = null, string? delete = null, bool refused = false)
            {
                var batch = Read<Propagation>(Json(new
                {
                    id = Id(101), nickname = "Cuttings", startedOn = RoundDay.AddDays(-12), medium = "Water",
                    createdAt = old, updatedAt = old
                }));
                change?.Invoke(batch);
                var products = new object[]
                {
                    new { id = Id(30), name = "  Silica ", createdAt = old, updatedAt = old },
                    new { id = Id(31), name = "Gone", deletedAt = old, createdAt = old, updatedAt = old }
                };
                var saved = new
                {
                    id = Id(20), name = feedName, createdAt = old, updatedAt = old,
                    products = new object[]
                    {
                        new { productId = Id(30), name = "Old name", amount = 2m, unit = "Millilitres", per = 1m, perUnit = "Litres", futureDose = 1 },
                        new { productId = Id(31), name = "Kept name", amount = 1.5m, unit = "Grams", per = 2m, perUnit = "Litres" },
                        new { name = "Hormone" }
                    }
                };
                var person = signedOut ? (Guid?)null : RoundPerson;
                var access = new MemberAccess(person ?? Guid.Empty, role, false, false);
                var w = new RoundWorld(person, Enumerable.Range(301, 4).Select(Id), Json(new { }));
                var logs = new Logs(w);
                var service = new PropagationCareService(logs, w.Time);
                JsonElement? entry = null;
                if (delete is not null)
                {
                    var row = Read<PropagationCareLog>(Json(new
                    {
                        createdBy = delete == "own" ? person : delete == "other" ? other : (Guid?)null,
                        propagationId = batch.Id, occurredOn = RoundDay.AddDays(-1), kind = "ChangedWater",
                        id = Id(300), createdAt = old, updatedAt = old,
                        deletedAt = delete == "deleted" ? (DateTimeOffset?)old : null, futureField = new[] { 1 }
                    }));
                    logs.Stored[row.Id] = row;
                    entry = Json(row);
                }

                var rejected = false;
                try
                {
                    if (delete is null)
                    {
                        if (!access.CanLog) throw new InvalidOperationException();
                        // The sheet only passes the feed with a watering or a water change
                        var fed = feed && PropagationCareLog.TakesFeed(Enum.Parse<PropagationCareKind>(kind))
                            ? Read<Feed>(Json(saved))
                            : null;
                        var doses = fed?.Doses(products.Select(p => Read<Product>(Json(p))).ToList());
                        await service.LogAsync(batch, Enum.Parse<PropagationCareKind>(kind), RoundDay.AddDays(days),
                            moisture, doses, fed);
                    }
                    else
                    {
                        var row = logs.Stored[Id(300)];
                        if (!row.IsDeleted && !access.CanChangeEntry(row)) throw new InvalidOperationException();
                        await service.DeleteAsync(row.Id);
                    }
                }
                catch (InvalidOperationException) { rejected = true; }

                Assert.True(rejected == refused, name);
                cases.Add(new Case(name, new
                {
                    batch = Json(batch), kind, day = RoundDay.AddDays(days), moisture,
                    feed = feed ? (object)saved : null, products, entry, delete = delete is not null,
                    now = RoundNow, offset = "+01:00", person, role, ids = Enumerable.Range(301, 4).Select(Id)
                }, new { rejected, propagationCareLogs = logs.Written }));
            }

            await Run("A water change is logged today.", "ChangedWater");
            await Run("A watering on an earlier day.", days: -12);
            await Run("A moisture reading keeps its number.", "MoistureReading", moisture: 0);
            await Run("The highest moisture reading.", "MoistureReading", moisture: 10);
            await Run("A feed goes in with a water change.", "ChangedWater", feed: true);
            await Run("A feed with a blank name has no name on the entry.", feed: true, feedName: "  ");
            await Run("A moisture reading never carries the feed.", "MoistureReading", moisture: 4, feed: true);
            await Run("Signed out, nobody is noted.", signedOut: true);
            await Run("A helper may log care.", role: CollectionRole.Helper);
            await Run("A viewer may not log care.", role: CollectionRole.Viewer, refused: true);
            await Run("A finished batch takes no care.", change: b => b.Stage = PropagationStage.Done, refused: true);
            await Run("A failed batch takes no care.", change: b => b.Stage = PropagationStage.Failed, refused: true);
            await Run("Care cannot be in the future.", days: 1, refused: true);
            await Run("Care cannot be before the start.", days: -13, refused: true);
            await Run("A reading needs a number.", "MoistureReading", refused: true);
            await Run("A reading above ten is refused.", "MoistureReading", moisture: 11, refused: true);
            await Run("A reading below zero is refused.", "MoistureReading", moisture: -1, refused: true);
            await Run("A watering has no number.", moisture: 4, refused: true);
            await Run("An editor removes somebody else's entry.", delete: "other");
            await Run("A helper removes their own entry.", delete: "own", role: CollectionRole.Helper);
            await Run("A helper cannot remove somebody else's entry.", delete: "other", role: CollectionRole.Helper, refused: true);
            await Run("A helper cannot remove an entry with no name on it.", delete: "none", role: CollectionRole.Helper, refused: true);
            await Run("A viewer cannot remove an entry.", delete: "own", role: CollectionRole.Viewer, refused: true);
            await Run("Removing a removed entry writes nothing.", delete: "deleted");
            return cases;
        }
    }

    private static class PropagationDateExamples
    {
        private sealed class Batches(RoundWorld w) : RoundRepo<Propagation>(w, p => p.Validate(RoundDay));

        public static async Task<List<Case>> BuildAsync()
        {
            var cases = new List<Case>();
            var old = RoundNow.AddDays(-12);

            async Task Run(string name, string field, int? days, CollectionRole role = CollectionRole.Editor,
                Action<Propagation>? change = null, bool refused = false)
            {
                var batch = Read<Propagation>(Json(new
                {
                    id = Id(101), nickname = "Cuttings", startedOn = RoundDay.AddDays(-12), medium = "Water",
                    stage = "Rooting", firstRootOn = RoundDay.AddDays(-6), firstLeafOn = RoundDay.AddDays(-3),
                    firstGerminatedOn = RoundDay.AddDays(-9), createdAt = old, updatedAt = old,
                    futureField = new { label = "not changed" }
                }));
                change?.Invoke(batch);
                var original = Json(batch);
                var w = new RoundWorld(RoundPerson, [], Json(new { }));
                var batches = new Batches(w);
                batches.Stored[batch.Id] = batch;
                var day = days is { } d ? RoundDay.AddDays(d) : (DateOnly?)null;
                var rejected = false;
                var written = batches.Written;
                try
                {
                    if (role != CollectionRole.Editor || batch.IsDeleted) throw new InvalidOperationException();
                    var copy = batch.Copy();
                    switch (field)
                    {
                        case "FirstGerminated": copy.FirstGerminatedOn = day; break;
                        case "FirstRoot": copy.FirstRootOn = day; break;
                        default: copy.FirstLeafOn = day; break;
                    }
                    await batches.SaveAsync(copy);
                }
                catch (InvalidOperationException) { rejected = true; }

                Assert.True(rejected == refused, name);
                cases.Add(new Case(name, new
                {
                    record = original, field, day, now = RoundNow, offset = "+01:00", person = RoundPerson, role
                }, new { rejected, propagations = written }));
            }

            await Run("A first seedling is set.", "FirstGerminated", -2);
            await Run("A first seedling on the start day.", "FirstGerminated", -12);
            await Run("A first seedling date is removed.", "FirstGerminated", null);
            await Run("A first root date is removed and the stage stays.", "FirstRoot", null);
            await Run("A first leaf date is removed.", "FirstLeaf", null);
            await Run("A date is removed from a batch with a newer stamp.", "FirstLeaf", null,
                change: b => b.UpdatedAt = RoundNow.AddMinutes(1).ToOffset(RoundOffset));
            await Run("A seedling before the start is refused.", "FirstGerminated", -13, refused: true);
            await Run("A seedling in the future is refused.", "FirstGerminated", 1, refused: true);
            await Run("A helper cannot correct a date.", "FirstLeaf", null, CollectionRole.Helper, refused: true);
            await Run("A viewer cannot correct a date.", "FirstLeaf", null, CollectionRole.Viewer, refused: true);
            await Run("A deleted batch is refused.", "FirstLeaf", null, change: b => b.DeletedAt = old, refused: true);
            return cases;
        }
    }

    private static class PotUpSheetExamples
    {
        public static List<Case> Build()
        {
            var cases = new List<Case>();
            var places = new Places(
            [
                new Place { Id = Id(70), Name = "Kitchen" },
                new Place { Id = Id(71), Name = "Window", RoomId = Id(70) }
            ]);

            // What PotUpForm starts with
            void Start(string name, object fields)
            {
                var batch = Read<Propagation>(Json(fields));
                var w = new RoundWorld(RoundPerson, [], Json(new { }));
                var form = new UnitForms(null!, null!, null!, w.Time).PotUp(batch, places, v => v.ToString());
                cases.Add(new Case(name, new { action = "start", batch = Json(batch) }, new
                {
                    nickname = form.Nickname, medium = form.Medium, soilMixId = form.SoilMixId,
                    soilBatchId = form.SoilBatchId, location = form.Location
                }));
            }

            Start("A cutting in water starts in soil with its nickname.", new { id = Id(101), nickname = "Sprig", medium = "Water" });
            Start("A cutting with a genus keeps the name for the plant empty.", new { id = Id(101), nickname = "Sprig", genus = "Ficta" });
            Start("A cutting in LECA stays in LECA.", new { id = Id(101), genus = "Ficta", medium = "Leca", soilMixId = Id(75) });
            Start("A cutting in soil keeps its mix and batch.",
                new { id = Id(101), genus = "Ficta", medium = "Soil", soilMixId = Id(75), soilBatchId = Id(76), placeId = Id(71) });
            Start("A mix left on a cutting in water is not carried.",
                new { id = Id(101), genus = "Ficta", medium = "Water", soilMixId = Id(75), soilBatchId = Id(76), placeId = Id(70) });

            // The medium once pots are picked, one after the other
            void Pick(string name, string medium, string[] pots, string? chosenFirst = null)
            {
                var batch = Read<Propagation>(Json(new { id = Id(101), genus = "Ficta", medium }));
                var w = new RoundWorld(RoundPerson, [], Json(new { }));
                var form = new UnitForms(null!, null!, null!, w.Time).PotUp(batch, places, v => v.ToString());
                if (chosenFirst is not null)
                    form.PickMedium(Enum.Parse<GrowingMedium>(chosenFirst));
                var after = new List<GrowingMedium>();
                foreach (var pot in pots)
                {
                    form.PickPot(Id(80), pot == "none" ? null : new Pot { SelfWatering = pot == "self" ? PotWatering.Wick : null });
                    after.Add(form.Medium);
                }

                cases.Add(new Case(name, new { action = "pickPot", batch = Json(batch), chosen = chosenFirst, pots }, new { mediums = after }));
            }

            Pick("A self-watering pot suggests LECA and the next pot keeps it.", "Water", ["plain", "self", "plain", "none"]);
            Pick("A medium the person picked stays.", "Water", ["self"], "Soil");
            Pick("A cutting already in a medium keeps it.", "Sphagnum", ["self"]);

            // The batches of soil offered for a mix
            void Batches(string name, Guid? current, object[] batches, object[] mixings)
            {
                var options = SoilBatches.Options(batches.Select(b => Read<SoilBatch>(Json(b))),
                    mixings.Select(m => Read<BatchMixing>(Json(m))));
                cases.Add(new Case(name, new { action = "batches", mixId = Id(75), current, batches, mixings }, new
                {
                    choices = SoilBatches.Choices(Id(75), current, options)
                        .Select(o => new { o.Id, o.Litres, usedUp = o.Batch.IsUsedUp }),
                    newest = SoilBatches.Newest(Id(75), options)?.Id
                }));
            }

            object Batch(int n, int day, int mix = 75, bool usedUp = false, bool deleted = false, int created = 0) => new
            {
                id = Id(n), soilMixId = Id(mix), mixedOn = RoundDay.AddDays(day),
                usedUpOn = usedUp ? (DateOnly?)RoundDay : null, deletedAt = deleted ? (DateTimeOffset?)RoundNow : null,
                createdAt = RoundNow.AddDays(-30).AddMinutes(created)
            };
            object Mixing(int n, int batch, decimal litres, bool deleted = false) => new
            {
                id = Id(n), batchId = Id(batch), litres, deletedAt = deleted ? (DateTimeOffset?)RoundNow : null
            };

            Batches("The newest batch that is not used up.", null,
                [Batch(61, -3), Batch(62, -1, usedUp: true), Batch(63, -2), Batch(64, -1, mix: 77), Batch(65, 0, deleted: true)],
                [Mixing(91, 61, 1.5m), Mixing(92, 61, 2m), Mixing(93, 61, 9m, deleted: true), Mixing(94, 63, 0.25m)]);
            Batches("A used up batch is offered when it is the one picked.", Id(62),
                [Batch(61, -3), Batch(62, -1, usedUp: true)], [Mixing(91, 62, 3m)]);
            Batches("Two batches of one day go by when they were made.", null,
                [Batch(61, -1, created: 1), Batch(62, -1, created: 5), Batch(63, -1, created: 5)], []);
            Batches("No batch is left to pick.", null, [Batch(61, -1, usedUp: true)], []);

            foreach (var medium in Enum.GetValues<GrowingMedium>())
                cases.Add(new Case($"Care for a cutting in {medium}.", new { action = "kinds", medium },
                    new { kinds = PropagationCareService.KindsFor(medium) }));
            return cases;
        }
    }
}
