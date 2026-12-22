using System.Text.Json;
using Stikling.Core.Care;
using Stikling.Core.Models;
using Stikling.Core.People;
using Stikling.Core.Plants;
using Stikling.Core.Rooms;
using Stikling.Core.Text;

namespace Stikling.Core.Tests.GoldenVectors;

public partial class GoldenVectors
{
    [Fact]
    public Task CareIntervalWritesMatchTheServiceAndForm() => CareIntervalWritesSupport.RunAsync();

    private static class CareIntervalWritesSupport
    {
        private sealed class Intervals(RoundWorld w, bool newId)
            : RoundRepo<CareInterval>(w, i => i.Validate(), newId: newId), ICareIntervalRepository;

        private sealed class OwnKinds(RoundWorld w)
            : RoundRepo<OwnCareKind>(w, _ => []), IOwnCareKindRepository
        {
            public Task<IReadOnlyList<OwnCareKind>> GetStoredAsync() =>
                Task.FromResult<IReadOnlyList<OwnCareKind>>(Stored.Values.ToList());
        }

        public static async Task RunAsync()
        {
            var cases = new List<Case>();
            var plant1 = Id(1);
            var plant2 = Id(2);
            var feedId = Id(20);
            var roomId = Id(50);
            var ownFeedId = Id(40);
            var ownOtherId = Id(41);
            var ownWaterId = Id(42);
            var old = RoundNow.AddDays(-5);
            var futureInfo = new { nested = new object[] { 3, new { note = "kept" } } };

            var ownFeed = Whole<OwnCareKind>(Json(new
            {
                id = ownFeedId, name = "  Root tonic ", countsAs = "Fertilised", onHistory = true,
                createdAt = old, updatedAt = old
            }));
            var ownOther = Whole<OwnCareKind>(Json(new
            {
                id = ownOtherId, name = "Misted", onHistory = false,
                createdAt = old, updatedAt = old
            }));
            var ownWater = Whole<OwnCareKind>(Json(new
            {
                id = ownWaterId, name = "Bottom water", countsAs = "Watered", onHistory = false,
                createdAt = old, updatedAt = old
            }));
            var ownDeleted = Whole<OwnCareKind>(Json(new
            {
                id = Id(43), name = "Old mist", onHistory = true,
                createdAt = old, updatedAt = old, deletedAt = old
            }));

            // ---- create, edit, delete ----
            async Task FormCase(
                string name,
                string action,
                object? draftFields = null,
                object? sourceFields = null,
                CollectionRole role = CollectionRole.Editor,
                JsonElement[]? ownKinds = null,
                bool anyCase = false)
            {
                var ownList = ownKinds ?? [ownFeed, ownOther, ownWater, ownDeleted];
                var isCreate = action == "create";
                var isDelete = action == "delete";
                var newIds = isCreate ? new[] { Id(110) } : Array.Empty<Guid>();
                // In the any case examples the record keeps its own spelling, as something else may have written it
                var source = sourceFields is null ? (JsonElement?)null
                    : anyCase ? Json(sourceFields) : Whole<CareInterval>(Json(sourceFields));
                var world = new RoundWorld(RoundPerson, newIds, Json(new { }));
                var repo = new Intervals(world, newId: isCreate);
                var ownRepo = new OwnKinds(world);
                foreach (var row in ownList)
                    ownRepo.Stored[Read<OwnCareKind>(row).Id] = Read<OwnCareKind>(row);
                if (source is { } src)
                {
                    var loaded = Read<CareInterval>(src);
                    repo.Stored[loaded.Id] = loaded;
                }

                var draft = draftFields is null ? (JsonElement?)null : Json(draftFields);
                var member = new MemberAccess(RoundPerson, role, false, false);
                var accepted = false;
                var ownLookup = CareLabels.Lookup(await ownRepo.GetAllAsync());

                if (HelperSync.MaySend("careIntervals", source ?? Json(new { }), member))
                {
                    if (isDelete)
                    {
                        var item = Read<CareInterval>(source!.Value);
                        await repo.DeleteAsync(item.Id);
                        accepted = true;
                    }
                    else
                    {
                        var input = Read<CareInterval>(draft!.Value);
                        CareInterval? target;
                        if (isCreate)
                        {
                            target = new CareInterval { StartsOn = RoundDay };
                        }
                        else
                        {
                            target = (await repo.GetAsync(Read<CareInterval>(source!.Value).Id))?.Copy();
                        }

                        if (target is not null && !CareIntervals.CountsAsWatering(target, ownLookup))
                        {
                            // Exact cleaning sequence from CareIntervalEdit.razor
                            target.Kind = input.Kind;
                            target.OwnKindId = input.OwnKindId;
                            target.FeedId = input.FeedId;
                            target.Every = input.Every;
                            target.Unit = input.Unit;
                            target.FromMonth = input.FromMonth;
                            target.ToMonth = input.ToMonth;
                            target.Scope = input.Scope;
                            target.OnlySemiHydro = input.OnlySemiHydro;
                            target.PlaceId = target.Scope == CareScope.Room ? input.PlaceId : null;
                            target.Tag = target.Scope == CareScope.Tag ? PlantTags.Clean(input.Tag) : null;
                            target.PlantIds = target.Scope == CareScope.PickedPlants ? [.. input.PlantIds.Distinct()] : [];
                            if (!target.IsFeed)
                                target.FeedId = null;
                            target.Notes = Stikling.Core.Text.Format.Clean(input.Notes);

                            if (!CareIntervals.CountsAsWatering(target, ownLookup) && target.Validate().Count == 0)
                            {
                                await repo.SaveAsync(target);
                                accepted = true;
                            }
                        }
                    }
                }

                if (!accepted)
                    Assert.Empty(repo.Written);
                if (source is { } s && repo.Written.Count > 0 && s.TryGetProperty("futureInfo", out var kept))
                    Assert.Equal(kept.GetRawText(), repo.Written.Single().GetProperty("futureInfo").GetRawText());

                cases.Add(new(name, new
                {
                    action, role = role.ToString(), now = RoundNow, personId = RoundPerson, newIds,
                    source, draft, ownCareKinds = ownList, anyCase
                }, new
                {
                    accepted,
                    writes = repo.Written.Select(record => new { kind = "careIntervals", record }).ToArray()
                }));
            }

            await FormCase("Create a fertilising interval with a feed and trimmed notes", "create",
                new { kind = "Fertilised", feedId, every = 2, unit = "Weeks", scope = "Everywhere", notes = "  Half strength  " });
            await FormCase("Create a semi-hydro flush interval", "create",
                new { kind = "Flushed", every = 1, unit = "Months", scope = "Everywhere", onlySemiHydro = true });
            await FormCase("Create a repot interval every two years", "create",
                new { kind = "Repotted", every = 2, unit = "Years", scope = "Everywhere" });
            await FormCase("Create a seasonal pruning interval", "create",
                new { kind = "Pruned", every = 3, unit = "Weeks", fromMonth = 4, toMonth = 10, scope = "Everywhere" });
            await FormCase("Create a rotating interval wrapping over the new year", "create",
                new { kind = "Rotated", every = 10, unit = "Days", fromMonth = 11, toMonth = 2, scope = "Everywhere" });
            await FormCase("Create a room interval for cleaning leaves", "create",
                new { kind = "LeavesCleaned", every = 1, unit = "Months", scope = "Room", placeId = roomId });
            await FormCase("Create a tag interval that tidies spacing", "create",
                new { kind = "Harvested", every = 5, unit = "Days", scope = "Tag", tag = "  Semi   hydro\u0085  " });
            await FormCase("Create a picked plants interval that deduplicates ids", "create",
                new { kind = "Fertilised", every = 2, unit = "Weeks", scope = "PickedPlants", plantIds = new[] { plant1, plant2, plant1 } });
            await FormCase("Create an own feed interval", "create",
                new { kind = "Fertilised", ownKindId = ownFeedId, feedId, every = 2, unit = "Weeks", scope = "Everywhere" });
            await FormCase("Create an own kind interval clearing feed and unused scope fields", "create",
                new
                {
                    kind = "Rotated", ownKindId = ownOtherId, feedId, every = 1, unit = "Weeks",
                    scope = "Everywhere", placeId = roomId, tag = "Unused", plantIds = new[] { plant1 }, notes = "\u0085"
                });
            await FormCase("Create keeps a file separator in notes", "create",
                new { kind = "Fertilised", every = 2, unit = "Weeks", scope = "Everywhere", notes = "\u001c" });

            // Validation refusals
            await FormCase("Refuse watering as an interval kind", "create",
                new { kind = "Watered", every = 1, unit = "Weeks", scope = "Everywhere" });
            await FormCase("Refuse topping up as an interval kind", "create",
                new { kind = "ToppedUp", every = 1, unit = "Weeks", scope = "Everywhere" });
            await FormCase("Refuse moisture reading as an interval kind", "create",
                new { kind = "MoistureReading", every = 1, unit = "Weeks", scope = "Everywhere" });
            await FormCase("Refuse an own kind with a pruned log kind", "create",
                new { kind = "Pruned", ownKindId = ownOtherId, every = 1, unit = "Weeks", scope = "Everywhere" });
            await FormCase("Refuse an own kind that counts as watering", "create",
                new { kind = "Rotated", ownKindId = ownWaterId, every = 1, unit = "Weeks", scope = "Everywhere" });
            await FormCase("Refuse every less than one", "create",
                new { kind = "Fertilised", every = 0, unit = "Weeks", scope = "Everywhere" });
            await FormCase("Refuse only fromMonth set", "create",
                new { kind = "Fertilised", every = 2, unit = "Weeks", fromMonth = 4, scope = "Everywhere" });
            await FormCase("Refuse only toMonth set", "create",
                new { kind = "Fertilised", every = 2, unit = "Weeks", toMonth = 10, scope = "Everywhere" });
            await FormCase("Refuse month out of range", "create",
                new { kind = "Fertilised", every = 2, unit = "Weeks", fromMonth = 1, toMonth = 13, scope = "Everywhere" });
            await FormCase("Refuse semi-hydro on a room scope", "create",
                new { kind = "Flushed", every = 2, unit = "Weeks", scope = "Room", placeId = roomId, onlySemiHydro = true });
            await FormCase("Refuse room scope without a room", "create",
                new { kind = "Fertilised", every = 2, unit = "Weeks", scope = "Room" });
            await FormCase("Refuse tag scope with blank tag", "create",
                new { kind = "Fertilised", every = 2, unit = "Weeks", scope = "Tag", tag = "  \u0085  " });
            await FormCase("Refuse picked plants scope with no plants", "create",
                new { kind = "Fertilised", every = 2, unit = "Weeks", scope = "PickedPlants", plantIds = Array.Empty<Guid>() });

            // Edit and delete
            var existing = new
            {
                id = Id(60), kind = "Fertilised", feedId, every = 2, unit = "Weeks",
                fromMonth = 4, toMonth = 10, scope = "Everywhere", onlySemiHydro = false,
                startsOn = RoundDay.AddDays(-30), notes = "Old note",
                createdAt = old, updatedAt = old, futureInfo
            };
            await FormCase("Edit changes fields while keeping startsOn and unknown fields", "edit",
                new { kind = "Pruned", feedId, every = 3, unit = "Months", scope = "Tag", tag = "  Tropical  ", notes = "  Spring cut " },
                existing);
            await FormCase("Edit advances a slightly ahead updatedAt by one tick and keeps its offset", "edit",
                new { kind = "Fertilised", every = 1, unit = "Weeks", scope = "Everywhere" },
                new
                {
                    id = Id(60), kind = "Fertilised", every = 2, unit = "Weeks", scope = "Everywhere",
                    startsOn = RoundDay.AddDays(-10), createdAt = old,
                    updatedAt = RoundNow.AddSeconds(30).ToOffset(TimeSpan.FromHours(2)), futureInfo
                });
            await FormCase("Edit replaces an updatedAt far ahead of the clock", "edit",
                new { kind = "Fertilised", every = 1, unit = "Weeks", scope = "Everywhere" },
                new
                {
                    id = Id(60), kind = "Fertilised", every = 2, unit = "Weeks", scope = "Everywhere",
                    startsOn = RoundDay.AddDays(-10), createdAt = old, updatedAt = RoundNow.AddMinutes(10), futureInfo
                });
            await FormCase("Edit stamps an unstamped legacy interval", "edit",
                new { kind = "Fertilised", every = 1, unit = "Weeks", scope = "Everywhere" },
                new
                {
                    id = Id(60), kind = "Fertilised", every = 2, unit = "Weeks", scope = "Everywhere",
                    startsOn = RoundDay.AddDays(-10), createdAt = default(DateTimeOffset), updatedAt = old, futureInfo
                });
            await FormCase("Refuse editing a deleted interval", "edit",
                new { kind = "Fertilised", every = 1, unit = "Weeks", scope = "Everywhere" },
                new
                {
                    id = Id(60), kind = "Fertilised", every = 2, unit = "Weeks", scope = "Everywhere",
                    startsOn = RoundDay.AddDays(-10), createdAt = old, updatedAt = old, deletedAt = old, futureInfo
                });
            var offInterval = new
            {
                id = Id(61), kind = "Rotated", ownKindId = ownWaterId, every = 1, unit = "Weeks",
                scope = "Everywhere", startsOn = RoundDay.AddDays(-10), createdAt = old, updatedAt = old, futureInfo
            };
            await FormCase("Refuse editing an interval whose own kind now counts as watering", "edit",
                new { kind = "Fertilised", every = 1, unit = "Weeks", scope = "Everywhere" }, offInterval);
            await FormCase("Delete an interval soft-deletes and keeps unknown fields", "delete", sourceFields: existing);
            await FormCase("Delete an interval turned off by a watering kind succeeds", "delete", sourceFields: offInterval);
            await FormCase("Delete an already deleted interval writes nothing", "delete",
                sourceFields: new
                {
                    id = Id(60), kind = "Fertilised", every = 2, unit = "Weeks", scope = "Everywhere",
                    startsOn = RoundDay.AddDays(-10), createdAt = old, updatedAt = old, deletedAt = old, futureInfo
                });

            // Field names in any letter case and numbers written as text, as the web reads them
            var otherSpelling = new Dictionary<string, object?>
            {
                ["id"] = Id(60), ["Kind"] = "fertilised", ["Every"] = "2", ["UNIT"] = "weeks",
                ["FromMonth"] = "4", ["ToMonth"] = "10", ["Scope"] = "Everywhere", ["StartsOn"] = RoundDay.AddDays(-30),
                ["CreatedAt"] = old, ["UpdatedAt"] = old, ["futureInfo"] = futureInfo
            };
            await FormCase("Edit reads names in any letter case and numbers written as text", "edit",
                new { kind = "Flushed", every = 3, unit = "Weeks", fromMonth = 4, toMonth = 10, scope = "Everywhere" },
                otherSpelling, anyCase: true);
            await FormCase("Delete reads names in any letter case", "delete", sourceFields: otherSpelling, anyCase: true);
            var deletedSpelling = new Dictionary<string, object?>(otherSpelling) { ["DeletedAt"] = old };
            await FormCase("Refuse editing a deleted interval spelled another way", "edit",
                new { kind = "Fertilised", every = 1, unit = "Weeks", scope = "Everywhere" },
                deletedSpelling, anyCase: true);
            await FormCase("Delete an interval deleted under another spelling writes nothing", "delete",
                sourceFields: deletedSpelling, anyCase: true);
            var shouted = Json(new Dictionary<string, object?>
            {
                ["id"] = ownWaterId, ["Name"] = "Bottom water", ["CountsAs"] = "watered",
                ["createdAt"] = old, ["updatedAt"] = old
            });
            await FormCase("Refuse a watering kind spelled another way", "create",
                new { kind = "Rotated", ownKindId = ownWaterId, every = 1, unit = "Weeks", scope = "Everywhere" },
                ownKinds: [shouted]);

            foreach (var role in new[] { CollectionRole.Helper, CollectionRole.Viewer })
            {
                await FormCase($"A {role} cannot create a care interval", "create",
                    new { kind = "Fertilised", every = 2, unit = "Weeks", scope = "Everywhere" }, role: role);
                await FormCase($"A {role} cannot edit a care interval", "edit",
                    new { kind = "Fertilised", every = 1, unit = "Weeks", scope = "Everywhere" }, existing, role: role);
                await FormCase($"A {role} cannot delete a care interval", "delete", sourceFields: existing, role: role);
            }

            // ---- logging a due group and undoing it ----
            async Task LogCase(
                string name,
                CareKind kind,
                Guid[] plantIds,
                Guid? groupFeedId = null,
                Guid? groupOwnKindId = null,
                object? feed = null,
                JsonElement[]? ownKinds = null,
                CollectionRole role = CollectionRole.Editor,
                bool anonymous = false)
            {
                var person = anonymous ? (Guid?)null : RoundPerson;
                var member = new MemberAccess(person ?? Guid.Empty, role, false, false);
                var ownList = ownKinds ?? [ownFeed, ownOther, ownDeleted];
                var stored = Json(new
                {
                    plants = Rows(new { id = plant1, nickname = "Fern" }, new { id = plant2, nickname = "Fig" }),
                    feeds = feed is null ? [] : Rows(feed),
                    products = feed is null ? [] : RoundProductRows,
                    ownCareKinds = ownList
                });
                var newIds = Enumerable.Range(201, 8).Select(Id).ToArray();
                var world = new RoundWorld(person, newIds, stored);
                var ownRepo = new OwnKinds(world);
                foreach (var row in ownList)
                    ownRepo.Stored[Read<OwnCareKind>(row).Id] = Read<OwnCareKind>(row);
                var care = new CareService(world.CareLogs, world.Timeline, world.Plants, world.Feeds, world.Products, ownRepo, world.Time)
                    { WritesHistory = member.CanEdit };
                var service = new CareIntervalService(care, world.CareLogs, world.Feeds, world.Products, ownRepo, world.Time);
                var group = new IntervalGroup(kind, groupOwnKindId, groupFeedId, "Group",
                    new CareInterval { Id = Id(70), Kind = kind, OwnKindId = groupOwnKindId, FeedId = groupFeedId }, []);

                IReadOnlyList<Guid> entryIds = [];
                var rejected = !member.CanLog;
                if (!rejected)
                {
                    try
                    {
                        entryIds = await service.LogAsync(group, plantIds, e => e.ToString());
                    }
                    catch (InvalidOperationException)
                    {
                        rejected = true;
                        Assert.Empty(world.CareLogs.Written);
                        Assert.Empty(world.Timeline.Written);
                    }
                }

                var writes = world.CareLogs.Written.Select(r => new { kind = "careLogs", record = r })
                    .Concat(world.Timeline.Written.Select(r => new { kind = "timeline", record = r }))
                    .ToList();
                // Interleave in exact service write order (each careLog followed immediately by its timeline entry)
                var ordered = new List<object>();
                var timelineIdx = 0;
                foreach (var log in world.CareLogs.Written)
                {
                    ordered.Add(new { kind = "careLogs", record = log });
                    if (timelineIdx < world.Timeline.Written.Count &&
                        world.Timeline.Written[timelineIdx].GetProperty("subjectId").GetGuid() == log.GetProperty("plantId").GetGuid())
                    {
                        ordered.Add(new { kind = "timeline", record = world.Timeline.Written[timelineIdx++] });
                    }
                }
                Assert.Equal(writes.Count, ordered.Count);

                cases.Add(new(name, new
                {
                    action = "log", role = role.ToString(), now = RoundNow, personId = person,
                    newIds = newIds.Take(ordered.Count),
                    group = new { kind = kind.ToString(), ownKindId = groupOwnKindId, feedId = groupFeedId },
                    plantIds, stored
                }, new
                {
                    accepted = !rejected,
                    entryIds = rejected ? [] : entryIds,
                    writes = rejected ? [] : ordered
                }));
            }

            await LogCase("Log a feeding group with a live feed deduplicates plants and renames products",
                CareKind.Fertilised, [plant1, plant2, plant1], groupFeedId: feedId, feed: RoundFeed);
            await LogCase("Log a feeding group whose feed was deleted saves without feed or doses",
                CareKind.Fertilised, [plant1], groupFeedId: feedId,
                feed: new { id = feedId, name = "Gone", deletedAt = old, products = Rows(new { name = "A" }) });
            await LogCase("Log a repotting group as editor adds care logs and history lines",
                CareKind.Repotted, [plant1, plant2]);
            await LogCase("Log a flush group as helper writes care logs without history",
                CareKind.Flushed, [plant1, plant2], role: CollectionRole.Helper);
            await LogCase("Log an own feed group with history writes care logs and English history lines",
                CareKind.Fertilised, [plant1], groupFeedId: feedId, groupOwnKindId: ownFeedId, feed: RoundFeed);
            await LogCase("Log an own kind group whose own kind was deleted is refused",
                CareKind.Rotated, [plant1], groupOwnKindId: Id(43));
            await LogCase("Log with no plants writes nothing", CareKind.Fertilised, []);
            await LogCase("A viewer cannot log a care interval group", CareKind.Fertilised, [plant1], role: CollectionRole.Viewer);
            await LogCase("A viewer cannot log even an empty selection", CareKind.Fertilised, [], role: CollectionRole.Viewer);

            // ---- undo ----
            async Task UndoCase(string name, Guid[] entryIds, CareLog[] logs, CollectionRole role = CollectionRole.Editor)
            {
                var member = new MemberAccess(RoundPerson, role, false, false);
                var stored = Json(new { careLogs = logs });
                var world = new RoundWorld(RoundPerson, [], stored);
                var care = world.Care();
                var service = new CareIntervalService(care, world.CareLogs, world.Feeds, world.Products, new FakeOwnCareKindRepository(), world.Time);

                var rejected = !member.CanLog || entryIds.Distinct().Any(id =>
                    world.CareLogs.Stored.TryGetValue(id, out var existingLog) && !existingLog.IsDeleted &&
                    !HelperSync.MaySend("careLogs", Json(existingLog), member));
                if (!rejected)
                    await service.UndoAsync(entryIds);

                cases.Add(new(name, new
                {
                    action = "undo", role = role.ToString(), now = RoundNow, personId = RoundPerson,
                    entryIds, stored
                }, new
                {
                    accepted = !rejected,
                    writes = rejected ? [] : world.CareLogs.Written.Select(record => new { kind = "careLogs", record }).ToArray()
                }));
            }

            CareLog LogRow(int n, Guid? creator = null, bool deleted = false) => new()
            {
                Id = Id(n), PlantId = plant1, CreatedBy = creator ?? RoundPerson, Kind = CareKind.Fertilised,
                OccurredOn = RoundDay, CreatedAt = old, UpdatedAt = old,
                DeletedAt = deleted ? old : null,
                ExtensionData = new() { ["futureInfo"] = Json(futureInfo) }
            };

            await UndoCase("Undo deletes multiple logged entries and keeps unknown fields",
                [Id(81), Id(82), Id(81)], [LogRow(81), LogRow(82)]);
            await UndoCase("Undo skips missing and already deleted entries",
                [Id(81), Id(82), Id(99)], [LogRow(81), LogRow(82, deleted: true)]);
            await UndoCase("A helper can undo their own logged entries",
                [Id(81)], [LogRow(81, RoundPerson)], role: CollectionRole.Helper);
            await UndoCase("A helper cannot undo another person's logged entry",
                [Id(81)], [LogRow(81, Id(9))], role: CollectionRole.Helper);
            await UndoCase("A viewer cannot undo logged entries",
                [Id(81)], [LogRow(81)], role: CollectionRole.Viewer);

            // ---- firstDue ----
            var pActive = new Plant { Id = plant1, Nickname = "Fern", CreatedAt = RoundNow.AddDays(-20) };
            var pDormant = new Plant { Id = plant2, Nickname = "Bulb", DormantSince = RoundDay.AddDays(-5), CreatedAt = RoundNow.AddDays(-20) };
            var pRecent = new Plant { Id = Id(3), Nickname = "Aloe", CreatedAt = RoundNow.AddDays(-2) };
            var logOld = new CareLog { Id = Id(90), PlantId = plant1, Kind = CareKind.Fertilised, OccurredOn = RoundDay.AddDays(-10) };

            void FirstDueCase(string name, CareInterval interval, Plant[] plants, CareLog[] logs)
            {
                var places = new Places([]);
                var due = CareIntervals.FirstDue(interval, plants, places, logs, new FixedTime(RoundNow, RoundOffset));
                cases.Add(new(name, new
                {
                    action = "firstDue", now = RoundNow,
                    interval = Whole<CareInterval>(Json(interval)),
                    plants = plants.Select(p => Whole<Plant>(Json(p))).ToArray(),
                    careLogs = logs.Select(l => Whole<CareLog>(Json(l))).ToArray()
                }, due is var (earliest, latest) ? new { earliest, latest } : null));
            }

            FirstDueCase("First due skips dormant plants for a feeding and returns a range",
                new CareInterval { Id = Id(71), Kind = CareKind.Fertilised, Every = 2, Unit = IntervalUnit.Weeks, StartsOn = RoundDay.AddDays(-5) },
                [pActive, pDormant, pRecent], [logOld]);
            FirstDueCase("First due includes dormant plants for a non-feeding interval",
                new CareInterval { Id = Id(72), Kind = CareKind.Rotated, Every = 1, Unit = IntervalUnit.Weeks, StartsOn = RoundDay },
                [pDormant], []);
            FirstDueCase("First due moves into the seasonal window",
                new CareInterval { Id = Id(73), Kind = CareKind.Pruned, Every = 1, Unit = IntervalUnit.Months, FromMonth = 4, ToMonth = 10, StartsOn = RoundDay },
                [pActive], []);
            FirstDueCase("First due is null when only dormant plants are covered by a feeding",
                new CareInterval { Id = Id(74), Kind = CareKind.Fertilised, Every = 2, Unit = IntervalUnit.Weeks, StartsOn = RoundDay },
                [pDormant], []);

            // A date past the last one there is becomes the last one
            void LastDayCase(string name, int n, IntervalUnit unit, int every, int? from = null, int? to = null) =>
                FirstDueCase(name,
                    new CareInterval { Id = Id(n), Kind = CareKind.Repotted, Every = every, Unit = unit, FromMonth = from, ToMonth = to, StartsOn = RoundDay },
                    [pActive], []);

            LastDayCase("First due stops at the last date for years", 75, IntervalUnit.Years, 9999);
            LastDayCase("First due stops at the last date for months", 76, IntervalUnit.Months, int.MaxValue);
            LastDayCase("First due stops at the last date for weeks", 77, IntervalUnit.Weeks, int.MaxValue);
            LastDayCase("First due stops at the last date for days", 78, IntervalUnit.Days, int.MaxValue);
            LastDayCase("First due stops at the last date when the season starts after it", 79, IntervalUnit.Years, 9999, 4, 10);
            LastDayCase("First due in the last year that fits is not cut short", 80, IntervalUnit.Years, 9999 - RoundDay.Year);

            Check("care-interval-writes.json",
                "Care interval create, edit, delete, due-group logging, undo and first-due calculations.",
                cases);
        }
    }
}
