using System.Globalization;
using System.Text.Json;
using Stikling.Core.Care;
using Stikling.Core.Models;
using Stikling.Core.People;
using Stikling.Core.Today;

namespace Stikling.Core.Tests.GoldenVectors;

public partial class GoldenVectors
{
    [Fact]
    public async Task PlantCareActionsMatchTheCareService()
    {
        Check("plant-care-actions.json",
            "CareService writes in a collection. Edits show the whole saved record. A helper must own every changed entry.",
            await PlantCareActionExamples.BuildAsync());
    }

    private static class PlantCareActionExamples
    {
        private static readonly Guid Plant = Id(1);
        private static readonly Guid Other = Id(2);
        private static readonly Guid Own = Id(40);
        private static readonly DateTimeOffset Old = RoundNow.AddDays(-1);

        private static CareLog Row(int n, CareKind kind = CareKind.Watered, int seconds = 0) => new()
        {
            Id = Id(n), PlantId = Plant, CreatedBy = RoundPerson, Kind = kind, OccurredOn = RoundDay,
            CreatedAt = Old.AddSeconds(seconds), UpdatedAt = Old,
            FeedId = kind == CareKind.Fertilised ? Id(20) : null,
            ExtensionData = new() { ["futureField"] = Json(new { a = new[] { 1, 2 } }) }
        };

        internal static async Task<List<Case>> BuildAsync()
        {
            var cases = new List<Case>();
            var plant = new { id = Plant, wateringFeedId = Id(20), wateringFeedEvery = 3, futurePlant = true };
            var putOff = new { id = Id(90), key = PutOffs.Water(Plant, RoundDay), until = RoundDay.AddDays(2), futureKey = 1 };
            var visible = new { id = Own, name = "  Root tonic ", onHistory = true };
            var badFeed = new { id = Id(20), name = "Bad dose", products = new[] { new { name = "A", per = 0 } } };

            async Task Run(string name, string action, object? fields = null, Guid[]? ids = null,
                CareLog[]? logs = null, object? feed = null, object? own = null, int days = 0,
                CollectionRole role = CollectionRole.Editor, bool anonymous = false, bool danish = false)
            {
                var person = anonymous ? (Guid?)null : RoundPerson;
                var access = new MemberAccess(person ?? Guid.Empty, role, false, false);
                var day = RoundDay.AddDays(days);
                var values = Json(fields ?? new { });
                var entry = Read<CareLog>(values);
                entry.OccurredOn = day;
                ids ??= [Plant];
                var stored = Json(new
                {
                    plants = new[] { plant }, putOffs = new[] { putOff },
                    feeds = feed is null ? [] : Rows(feed),
                    products = feed is null ? [] : RoundProductRows,
                    ownCareKinds = own is null ? [] : Rows(own),
                    careLogs = logs ?? []
                });
                // RoundWorld allocates an id on first stamp. An unstamped existing row keeps its own id.
                var newIds = (logs ?? []).Where(l => l.CreatedAt == default).Select(l => l.Id)
                    .Concat(Enumerable.Range(301, 8).Select(Id)).ToArray();
                var w = new RoundWorld(person, newIds, stored);
                var kinds = new FakeOwnCareKindRepository();
                if (own is not null)
                    kinds.Kinds[Own] = Read<OwnCareKind>(Json(own));
                var service = new CareService(w.CareLogs, w.Timeline, w.Plants, w.Feeds, w.Products, kinds, w.Time)
                    { WritesHistory = access.CanEdit };
                static string Label(Enum kind) => kind.ToString();
                int? count = null;
                var rejected = false;
                var previous = CultureInfo.CurrentUICulture;
                try
                {
                    if (danish)
                        CultureInfo.CurrentUICulture = CultureInfo.GetCultureInfo("da");
                    switch (action)
                    {
                        case "log":
                            if (values.TryGetProperty("id", out var existing))
                                entry = w.CareLogs.Stored[existing.GetGuid()].Copy();
                            entry.PlantId = ids[0];
                            await service.LogAsync(entry, Label);
                            break;
                        case "many":
                            count = await service.LogManyAsync(ids, entry.Kind, day, entry.Notes, Label,
                                entry.Moisture, entry.Products,
                                entry.FeedId is { } id ? new Feed { Id = id, Name = entry.FeedName } : null,
                                entry.WaterLitres, entry.Ec, entry.Ph, entry.OwnKindId, entry.OwnKindName,
                                entry.HarvestAmount, entry.HarvestUnit);
                            break;
                        case "reservoir":
                            await service.LogReservoirAsync(ids[0], entry.ReservoirLevel!.Value, Label, day, entry.Notes);
                            break;
                        case "update":
                            entry.Id = ids[0];
                            await service.UpdateAsync(w.CareLogs, entry, RoundDay);
                            break;
                        case "mark":
                            await service.MarkOuterPotEmptiedAsync(ids);
                            break;
                        case "undo":
                            await service.UndoWateringAsync(ids[0]);
                            break;
                        case "delete":
                            await service.DeleteAsync(ids[0]);
                            break;
                        default: throw new ArgumentOutOfRangeException(nameof(action));
                    }
                }
                catch (InvalidOperationException)
                {
                    rejected = true;
                    Assert.Empty(w.CareLogs.Written);
                    Assert.Empty(w.Timeline.Written);
                }
                finally
                {
                    CultureInfo.CurrentUICulture = previous;
                }

                // Check the whole action before offering any of its writes to the store.
                var denied = !access.CanLog || w.CareLogs.Written.Any(row =>
                    !HelperSync.MaySend("careLogs", row, access) ||
                    (logs ?? []).Any(old => old.Id == row.GetProperty("id").GetGuid() && !access.CanChangeEntry(old.CreatedBy)));
                cases.Add(new(name, new
                {
                    action, fields = values, ids, day, stored, role, person, now = RoundNow,
                    newIds = newIds.Take(w.CareLogs.Written.Count + w.Timeline.Written.Count), danish
                }, new
                {
                    rejected = rejected || denied, count = denied ? null : count,
                    careLogs = denied ? [] : w.CareLogs.Written, timeline = w.Timeline.Written,
                    plants = w.Plants.Written, putOffs = w.PutOffs.Written
                }));
            }

            var doses = Rows(new { name = "  A ", amount = 0.125m, unit = "Grams", futureDose = new { b = true } },
                new { name = "\u0085", amount = -1 }, new { name = "B", amount = 1, unit = "Drops", per = 500, perUnit = "Millilitres" },
                new { name = " C ", amount = 2, unit = "Drops", per = 2 }, new { name = "D" });
            await Run("Saving an existing watering cannot plan a second feed.", "log",
                new { id = Id(10) }, logs: [Row(10)], feed: RoundFeed);
            await Run("Saving an existing repot records another history line.", "log",
                new { id = Id(10) }, logs: [Row(10, CareKind.Repotted)]);
            await Run("Watering saves a separate feed with current and former product names.", "log",
                new { kind = "Watered", notes = "  Rain  ", futureField = 42 }, feed: RoundFeed);
            await Run("A top up takes the feed on the same row.", "log", new { kind = "ToppedUp" }, feed: RoundFeed);
            await Run("A top up keeps its own products.", "log", new { kind = "ToppedUp",
                products = Rows(new { name = "  B  ", futureDose = 3 }), waterLitres = 1, ec = 0, ph = 14 }, feed: RoundFeed);
            await Run("A bad automatic feed leaves the watering alone.", "log", feed: badFeed);
            await Run("A bad automatic dose stops a top up.", "log", new { kind = "ToppedUp" }, feed: badFeed);
            await Run("A deleted feed stays out of the watering.", "log", feed: new { id = Id(20), deletedAt = Old,
                products = Rows(new { name = "A" }) });
            await Run("Watering before the third time skips the feed.", "log", feed: RoundFeed,
                logs: [Row(10, CareKind.Fertilised)]);
            var last = Row(10, CareKind.ToppedUp);
            last.Products.Add(new() { Name = "A" });
            last.OccurredOn = RoundDay.AddDays(-3);
            await Run("The third watering after a fed top up gets a feed once per plant.", "many",
                new { notes = "  Rain\u0085" }, [Plant, Other, Plant], [last, Row(11), Row(12)], RoundFeed);
            await Run("A batch checks every plant before saving any.", "many", ids: [Plant, Guid.Empty], feed: RoundFeed);
            await Run("A batch refuses a bad dose on the second top up.", "many", new { kind = "ToppedUp" },
                [Other, Plant], feed: badFeed);
            await Run("An empty selection saves nothing.", "many", ids: []);
            await Run("An own feed keeps decimal precision and the English dose labels.", "log",
                new { kind = "Fertilised", products = Rows(new { name = "Trace", amount = 0.995m },
                    new { name = "Base", amount = 1.00m, unit = "Drops" }), waterLitres = 1.25m,
                    ec = 0, ph = 14, ownKindId = Own, ownKindName = "Tonic" }, own: visible);
            await Run("An own feed can have a note without products.", "many",
                new { kind = "Fertilised", ownKindId = Own, ownKindName = "Tonic", notes = "  Weak " }, own: visible);
            await Run("A manual feed tidies doses and adds an English history line for a renamed kind.", "many",
                new { kind = "Fertilised", products = doses, feedId = Id(20), feedName = "  Mix  ", waterLitres = 0.75m,
                    ec = 20, ph = 6.235m, ownKindId = Own, ownKindName = " Old ", notes = "  Test  " },
                [Other, Plant, Other], own: visible, days: -2, danish: true);
            await Run("An own watering saves its history before the extra feeding.", "log",
                new { kind = "Watered", ownKindId = Own, ownKindName = " Old " }, own: visible, feed: RoundFeed);
            await Run("A removed own kind adds no history.", "many",
                new { kind = "Rotated", ownKindId = Own, ownKindName = " Mist " },
                own: new { id = Own, name = "Mist", onHistory = true, deletedAt = Old });
            await Run("An own kind without history stays in the log.", "log",
                new { kind = "Rotated", ownKindId = Own, ownKindName = "Mist" }, own: new { id = Own, name = "Mist" });
            await Run("A repot today saves the local time and trims only the history note.", "log",
                new { kind = "Repotted", notes = "  New pot  ", futureField = true }, anonymous: true);
            await Run("An earlier pruning uses local noon.", "many", new { kind = "Pruned", notes = "\u0085" }, days: -2);
            await Run("A flush adds one line for each distinct plant.", "many", new { kind = "Flushed" }, [Plant, Other, Plant]);
            await Run("Cleaning leaves makes no history.", "log", new { kind = "LeavesCleaned" });
            await Run("A harvest can be weighed.", "log", new { kind = "Harvested", harvestAmount = 2.50m, harvestUnit = "Grams" });
            await Run("A harvest can be counted.", "many", new { kind = "Harvested", harvestAmount = 3, harvestUnit = "Pieces" });
            await Run("A batch drops the unit without an amount.", "many", new { kind = "Harvested", harvestUnit = "Pieces" });
            await Run("A single harvest rejects a unit without an amount.", "log", new { kind = "Harvested", harvestUnit = "Pieces" });
            await Run("An amount needs a unit.", "many", new { kind = "Harvested", harvestAmount = 1 });
            await Run("A harvest must be positive.", "many", new { kind = "Harvested", harvestAmount = 0, harvestUnit = "Grams" });
            await Run("Only a harvest can have an amount.", "log", new { harvestAmount = 1, harvestUnit = "Grams" });
            await Run("An own kind needs a name.", "many", new { ownKindId = Own, ownKindName = "\u0085" });
            await Run("An own kind cannot count as pruning.", "log", new { kind = "Pruned", ownKindId = Own, ownKindName = "Trim" });
            await Run("Tomorrow is too late.", "many", days: 1);
            await Run("Only a reading takes moisture.", "log", new { moisture = 1 });
            await Run("Plain watering cannot hold products.", "log", new { products = Rows(new { name = "A" }) });
            await Run("A single feed rejects an empty product name.", "log", new { kind = "Fertilised", products = Rows(new { name = "\u0085" }) });
            await Run("A negative dose is refused.", "many", new { kind = "Fertilised", products = Rows(new { name = "A", amount = -1 }) });
            await Run("Water must be positive.", "many", new { kind = "Fertilised", waterLitres = 0 });
            await Run("A rotation takes no water.", "many", new { kind = "Rotated", waterLitres = 1 });
            await Run("EC above twenty is refused.", "many", new { kind = "Fertilised", ec = 20.00000000000000001m });
            await Run("Negative pH is refused.", "log", new { kind = "ToppedUp", ph = -0.01m });
            await Run("A helper logs a flush without history.", "log", new { kind = "Flushed" }, role: CollectionRole.Helper);
            await Run("A helper can save the watering and its extra feed.", "many", feed: RoundFeed, role: CollectionRole.Helper);
            await Run("A viewer cannot add care.", "log", role: CollectionRole.Viewer);

            var watering = Row(10);
            watering.UpdatedAt = RoundNow.AddSeconds(3).ToOffset(TimeSpan.FromHours(-4));
            var gone = Row(11);
            gone.DeletedAt = Old;
            var ticked = Row(12);
            ticked.OuterPotEmptiedAt = Old;
            var legacy = Row(13);
            legacy.CreatedAt = default;
            legacy.CreatedBy = null;
            var other = Row(14);
            other.CreatedBy = Id(9);
            var reminder = Row(15, CareKind.ToppedUp);
            await Run("A reservoir reading keeps the Danish name.", "reservoir",
                new { reservoirLevel = 100, notes = "  Checked  " }, logs: [watering], days: -2, danish: true);
            await Run("An empty reservoir records zero and no whitespace note.", "reservoir",
                new { reservoirLevel = 0, notes = "\u0085" }, role: CollectionRole.Helper);
            await Run("A reading above one hundred is rejected.", "reservoir", new { reservoirLevel = 101 });
            await Run("A negative reading is rejected.", "reservoir", new { reservoirLevel = -1 });
            await Run("A future reservoir reading is rejected.", "reservoir", new { reservoirLevel = 25 }, days: 1);
            await Run("Ticking reminders skips duplicate, missing, deleted and finished entries.", "mark",
                ids: [Id(15), Id(11), Id(12), Id(10), Id(15), Id(99)], logs: [watering, gone, ticked, reminder]);
            await Run("The first save stamps an old reminder.", "mark", ids: [Id(13)], logs: [legacy]);
            await Run("A helper cannot tick another person's reminder.", "mark",
                ids: [Id(10), Id(14)], logs: [watering, other], role: CollectionRole.Helper);
            await Run("A helper can tick their own reminder.", "mark", ids: [Id(10)], logs: [watering], role: CollectionRole.Helper);

            var fed = Row(16, CareKind.Fertilised);
            fed.Products = [Read<ProductDose>(doses[0])];
            fed.FeedName = "Old mix";
            fed.Ec = 5;
            fed.OuterPotEmptiedAt = Old;
            await Run("A correction stamps past a small clock difference.", "update",
                new { notes = "  Earlier " }, [watering.Id], [watering]);
            await Run("A correction keeps the plant, kind, feed, doses and reminder.", "update",
                new { plantId = Other, kind = "Rotated", feedName = "New", ph = 0, waterLitres = 2.5m, notes = "  Fixed  " },
                [fed.Id], [fed], days: -3, role: CollectionRole.Helper);
            await Run("A correction refuses pH above fourteen.", "update", new { ph = 14.01m }, [fed.Id], [fed]);
            await Run("A correction cannot add EC to watering.", "update", new { ec = 1 }, [watering.Id], [watering]);
            await Run("An earlier pruning can be corrected without a history line.", "update",
                new { notes = "\u0085" }, [Id(10)], [Row(10, CareKind.Pruned)], days: -1);
            await Run("A correction refuses a future date.", "update", ids: [Id(10)], logs: [watering], days: 1);
            await Run("A correction refuses a deleted row.", "update", ids: [gone.Id], logs: [gone]);
            await Run("A correction refuses a missing row.", "update", ids: [Id(99)]);
            await Run("A helper cannot change an unowned row.", "update", ids: [legacy.Id], logs: [legacy], role: CollectionRole.Helper);
            await Run("An editor can correct an unstamped row.", "update", ids: [legacy.Id], logs: [legacy]);
            var harvest = Row(17, CareKind.Harvested);
            harvest.HarvestAmount = 5;
            harvest.HarvestUnit = HarvestUnit.Pieces;
            await Run("A correction can change the harvest unit.", "update",
                new { harvestAmount = 7.25m, harvestUnit = "Grams" }, [harvest.Id], [harvest]);
            await Run("Removing the amount clears the harvest unit.", "update",
                new { harvestUnit = "Pieces" }, [harvest.Id], [harvest]);
            var level = Row(18, CareKind.Rotated);
            level.OwnKindId = CareKinds.ReservoirReadingId;
            level.OwnKindName = "Vandstand";
            level.ReservoirLevel = 30;
            await Run("A correction keeps the original reservoir name.", "update", new { reservoirLevel = 70 }, [level.Id], [level]);
            await Run("A reservoir level cannot be cleared.", "update", ids: [level.Id], logs: [level]);
            await Run("An ordinary entry takes no level.", "update", new { reservoirLevel = 70 }, [watering.Id], [watering]);

            var above = Row(24, CareKind.Fertilised, 5);
            above.CreatedAt = above.CreatedAt.AddTicks(1);
            var before = Row(29, CareKind.Fertilised, -5);
            before.CreatedAt = before.CreatedAt.AddTicks(-1);
            var otherPlant = Row(25, CareKind.Fertilised);
            otherPlant.PlantId = Other;
            var manual = Row(26, CareKind.Fertilised);
            manual.FeedId = null;
            var yesterday = Row(27, CareKind.Fertilised);
            yesterday.OccurredOn = RoundDay.AddDays(-1);
            var removed = Row(28, CareKind.Fertilised);
            removed.DeletedAt = Old;
            var early = Row(20, CareKind.Fertilised, -5);
            early.CreatedAt = early.CreatedAt.ToOffset(RoundOffset);
            var late = Row(21, CareKind.Fertilised, 5);
            await Run("Undo includes both five second boundaries and excludes the next tick.", "undo",
                ids: [watering.Id], logs: [late, watering, above, otherPlant, manual, yesterday, early, removed, before]);
            await Run("Undoing a top up leaves a separate feeding alone.", "undo", ids: [reminder.Id], logs: [reminder, fed]);
            await Run("Undoing an absent watering changes nothing.", "undo", ids: [Id(99)]);
            await Run("Undoing a deleted watering changes nothing.", "undo", ids: [gone.Id], logs: [gone, late]);
            await Run("Undoing an unrelated kind changes nothing.", "undo", ids: [fed.Id], logs: [fed]);
            await Run("A helper can undo both of their entries.", "undo", ids: [watering.Id], logs: [watering, fed], role: CollectionRole.Helper);
            var foreignFeed = Row(30, CareKind.Fertilised);
            foreignFeed.CreatedBy = Other;
            await Run("A helper cannot undo someone else's feeding with their watering.", "undo",
                ids: [watering.Id], logs: [watering, foreignFeed], role: CollectionRole.Helper);
            await Run("Deleting an entry leaves the associated feeding alone.", "delete", ids: [watering.Id], logs: [watering, fed]);
            await Run("Deleting an absent entry changes nothing.", "delete", ids: [Id(99)]);
            await Run("Deleting a deleted entry changes nothing.", "delete", ids: [gone.Id], logs: [gone]);
            await Run("A helper cannot delete another person's entry.", "delete", ids: [other.Id], logs: [other], role: CollectionRole.Helper);
            return cases;
        }
    }
}
