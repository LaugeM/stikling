using System.Text.Json;
using System.Text.Json.Nodes;
using Stikling.Core.Models;
using Stikling.Core.People;
using Stikling.Core.Plants;
using Stikling.Core.Rooms;
using Stikling.Core.Timeline;

namespace Stikling.Core.Tests.GoldenVectors;

public partial class GoldenVectors
{
    [Fact]
    public Task PottedTogetherWritesMatchTheWebService() => PottedTogetherSupport.Run();

    private static class PottedTogetherSupport
    {
        private static readonly object FutureInfo = new { figures = new object[] { 9, new { text = "untouched" } } };

        private static readonly Dictionary<Guid, string> PotNames = new()
        {
            [Id(11)] = "Small pot", [Id(12)] = "Outer pot", [Id(15)] = "New pot"
        };
        private static readonly Dictionary<Guid, string> MixNames = new()
        {
            [Id(13)] = "Bark mix", [Id(14)] = "Coir mix"
        };
        private static readonly object[] PlaceRows =
        [
            new { id = Id(21), name = "West" },
            new { id = Id(22), name = "East" },
            new { id = Id(23), name = "Sill", roomId = Id(22) }
        ];
        private static readonly JsonElement FullLookups = Json(new
        {
            potNames = PotNames, mixNames = MixNames, places = PlaceRows
        });
        private static readonly JsonElement NullLookups = Json(null);
        private static readonly JsonElement EmptyLookups = Json(new
        {
            potNames = (object?)null, mixNames = (object?)null, places = (object?)null
        });

        /// <summary>The raw records and the ordered writes of one service call.</summary>
        private sealed class PottedWorld
        {
            private readonly Queue<Guid> ids;

            public PottedWorld(JsonElement stored, Guid? person, IEnumerable<Guid> newIds)
            {
                Person = person;
                ids = new(newIds);
                Time = new FixedTime(RoundNow, RoundOffset);
                Plants = new PottedPlants(this);
                Timeline = new PottedTimeline(this);
                if (stored.TryGetProperty("plants", out var rows))
                    foreach (var row in rows.EnumerateArray()) Plants.Seed(row);
            }

            public Guid? Person { get; }
            public FixedTime Time { get; }
            public PottedPlants Plants { get; }
            public PottedTimeline Timeline { get; }
            public List<(string Kind, JsonElement Record)> Written { get; } = [];
            public Guid NextId() => ids.Dequeue();
            public object Rows() => Written.Select(w => new { kind = w.Kind, record = w.Record }).ToArray();
        }

        /// <summary>The browser repository's validation, timestamps, soft delete and unknown-field merge.</summary>
        private sealed class PottedPlants(PottedWorld world) : IPlantRepository
        {
            private readonly Dictionary<Guid, JsonElement> stored = [];

            public void Seed(JsonElement row) => stored[row.GetProperty("id").GetGuid()] = row;

            public Task<IReadOnlyList<Plant>> GetAllAsync() =>
                Task.FromResult<IReadOnlyList<Plant>>(stored.Values
                    .OrderBy(row => row.GetProperty("id").GetString(), StringComparer.Ordinal)
                    .Select(row => Read<Plant>(row)).Where(plant => !plant.IsDeleted).ToList());

            public Task<Plant?> GetAsync(Guid id) => Task.FromResult(ReadStored(id) is { IsDeleted: false } plant ? plant : null);

            public Task<bool> IsDeletedAsync(Guid id) => Task.FromResult(ReadStored(id) is { IsDeleted: true });

            public Task SaveAsync(Plant plant)
            {
                var errors = plant.Validate(world.Time.Today());
                if (errors.Count > 0)
                    throw new InvalidOperationException(string.Join(" ", errors));
                var now = world.Time.GetUtcNow();
                if (plant.CreatedAt == default)
                    plant.CreatedAt = now;
                plant.TouchUpdatedAt(now);
                Capture(plant);
                return Task.CompletedTask;
            }

            public Task DeleteAsync(Guid id)
            {
                if (ReadStored(id) is not { IsDeleted: false } plant)
                    return Task.CompletedTask;
                plant.TouchUpdatedAt(world.Time.GetUtcNow());
                plant.DeletedAt = plant.UpdatedAt;
                Capture(plant);
                return Task.CompletedTask;
            }

            private Plant? ReadStored(Guid id) => stored.TryGetValue(id, out var row) ? Read<Plant>(row) : null;

            private void Capture(Plant plant)
            {
                var after = Json(plant);
                if (!stored.TryGetValue(plant.Id, out var row))
                {
                    stored[plant.Id] = after;
                    world.Written.Add(("plants", after));
                    return;
                }

                // Compare typed snapshots, but merge into the raw row so absent and unknown fields stay absent and intact.
                var before = (JsonObject)JsonNode.Parse(Json(Read<Plant>(row)).GetRawText())!;
                var afterFields = (JsonObject)JsonNode.Parse(after.GetRawText())!;
                var merged = (JsonObject)JsonNode.Parse(row.GetRawText())!;
                foreach (var property in afterFields)
                    if (!before.TryGetPropertyValue(property.Key, out var old) || !JsonNode.DeepEquals(old, property.Value))
                        merged[property.Key] = property.Value?.DeepClone();
                var result = JsonSerializer.SerializeToElement(merged);
                stored[plant.Id] = result;
                world.Written.Add(("plants", result));
            }
        }

        /// <summary>The timeline repository's AddAsync. These service methods only add entries.</summary>
        private sealed class PottedTimeline(PottedWorld world) : ITimelineRepository
        {
            public Task AddAsync(TimelineEntry entry)
            {
                entry.Id = world.NextId();
                entry.CreatedAt = world.Time.GetUtcNow();
                entry.TouchUpdatedAt(entry.CreatedAt);
                entry.CreatedBy ??= world.Person;
                if (entry.OccurredAt == default)
                    entry.OccurredAt = entry.CreatedAt;
                world.Written.Add(("timeline", Json(entry)));
                return Task.CompletedTask;
            }

            public Task<IReadOnlyList<TimelineEntry>> GetForAsync(Guid subjectId) => throw new NotSupportedException();
            public Task<IReadOnlyDictionary<Guid, TimelineEntry>> GetLatestPerSubjectAsync() => throw new NotSupportedException();
            public Task<IReadOnlyList<TimelineEntry>> GetRecentAsync(
                int count, IReadOnlySet<Guid> subjectIds, DateTimeOffset since, IReadOnlySet<Guid>? referencePhotoIds = null) =>
                throw new NotSupportedException();
            public Task<IReadOnlyList<TimelineEntry>> GetPlantChangesAsync() => throw new NotSupportedException();
            public Task<IReadOnlyList<TimelineEntry>> GetComingBackAsync() => throw new NotSupportedException();
            public Task<IReadOnlyDictionary<Guid, DateTimeOffset>> GetLastActivityBeforeAsync(DateTimeOffset before) =>
                throw new NotSupportedException();
            public Task<IReadOnlyList<TimelineEntry>> GetSinceAsync(DateTimeOffset since) => throw new NotSupportedException();
            public Task UpdateAsync(TimelineEntry entry) => throw new NotSupportedException();
            public Task DeleteAsync(Guid id) => throw new NotSupportedException();
        }

        private static JsonElement Plant(int n, string? nickname, object? fields = null)
        {
            var row = new Dictionary<string, object?>
            {
                ["id"] = Id(n), ["nickname"] = nickname,
                ["createdAt"] = RoundNow.AddDays(-20), ["updatedAt"] = RoundNow.AddDays(-20)
            };
            if (fields is not null)
                foreach (var property in Json(fields).EnumerateObject())
                    row[property.Name] = property.Value;
            return Json(row);
        }

        private static JsonElement[] VectorRows(params object[] rows) =>
            [.. rows.Select(row => row is JsonElement element ? element : Json(row))];

        private static Dictionary<Guid, string>? Names(JsonElement lookups, string key) =>
            lookups.TryGetProperty(key, out var value) && value.ValueKind != JsonValueKind.Null
                ? Read<Dictionary<Guid, string>>(value)
                : null;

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

        public static async Task Run()
        {
            var cases = new List<Case>();

            async Task Example(string name, string action, JsonElement[] rows, Guid plantId,
                Guid? intoId = null, int days = 0, Guid? innerPotId = null, bool innerGiven = false,
                CollectionRole role = CollectionRole.Editor, JsonElement lookups = default,
                JsonElement? stored = null, Guid[]? newIds = null)
            {
                var storedJson = stored ?? Json(new { plants = rows });
                var ids = newIds ?? Enumerable.Range(101, 16).Select(Id).ToArray();
                var world = new PottedWorld(storedJson, RoundPerson, ids);
                var service = new PlantService(world.Plants, world.Timeline, world.Time);
                var sample = rows.Where(row => row.GetProperty("id").GetGuid() == plantId)
                    .Select(row => (JsonElement?)row).FirstOrDefault();
                var member = new MemberAccess(RoundPerson, role, false, false);
                var refused = !HelperSync.MaySend("plants", sample ?? Json(new { }), member);
                if (!refused)
                {
                    try
                    {
                        var source = action == "delete" && sample is null
                            ? new Plant { Id = plantId }
                            : Read<Plant>(sample ?? throw new InvalidOperationException("Missing plant"));
                        var date = RoundDay.AddDays(days);
                        var lookupData = lookups.ValueKind is JsonValueKind.Undefined or JsonValueKind.Null
                            ? Json(new { }) : lookups;
                        var potNames = Names(lookupData, "potNames");
                        var mixNames = Names(lookupData, "mixNames");
                        Func<Guid, string?>? potName = potNames is null ? null : id => potNames!.GetValueOrDefault(id);
                        Func<Guid, string?>? mixName = mixNames is null ? null : id => mixNames!.GetValueOrDefault(id);
                        Place[] placeRows = lookupData.TryGetProperty("places", out var places) && places.ValueKind != JsonValueKind.Null
                            ? places.EnumerateArray().Select(Read<Place>).ToArray()
                            : [];
                        var placeList = new Places(placeRows);
                        Func<Guid, string?>? placeName = id => placeList.NameOf(id);
                        var inner = innerGiven ? innerPotId : null;
                        switch (action)
                        {
                            case "potTogether":
                                var into = Read<Plant>(rows.First(row => row.GetProperty("id").GetGuid() == intoId));
                                if (lookups.ValueKind == JsonValueKind.Undefined)
                                    await service.PotTogetherAsync(source, into, date, Label);
                                else
                                    await service.PotTogetherAsync(source, into, date, Label, potName, mixName, placeName);
                                break;
                            case "takeOut":
                                if (lookups.ValueKind == JsonValueKind.Undefined)
                                    await service.TakeOutAsync(source, date, inner, Label);
                                else
                                    await service.TakeOutAsync(source, date, inner, Label, potName);
                                break;
                            case "delete":
                                await service.DeleteAsync(source, Label);
                                break;
                            default:
                                throw new InvalidOperationException("Unknown action");
                        }
                    }
                    catch (Exception error) when (error is InvalidOperationException or ArgumentException or JsonException)
                    {
                        refused = true;
                    }
                }

                foreach (var (kind, record) in world.Written)
                {
                    if (kind != "plants" || !record.TryGetProperty("futureInfo", out var after)) continue;
                    var before = rows.First(row => row.GetProperty("id").GetGuid() == record.GetProperty("id").GetGuid());
                    Assert.Equal(before.GetProperty("futureInfo").GetRawText(), after.GetRawText());
                }

                var input = new Dictionary<string, object?>
                {
                    ["action"] = action, ["now"] = RoundNow, ["zone"] = "+01:00", ["personId"] = RoundPerson,
                    ["role"] = role.ToString(), ["newIds"] = ids, ["stored"] = storedJson,
                    ["plantId"] = plantId, ["date"] = RoundDay.AddDays(days)
                };
                if (action == "potTogether") input["intoId"] = intoId;
                if (innerGiven) input["innerPotId"] = innerPotId;
                if (lookups.ValueKind != JsonValueKind.Undefined) input["lookups"] = lookups;
                cases.Add(new Case(name, input, new { refused, writes = world.Rows() }));
            }

            var plain = VectorRows(Plant(1, "Source"), Plant(2, "Target"));
            await Example("Pot together two plants with no optional fields and no lookups", "potTogether", plain, Id(1), Id(2));
            await Example("Pot together on a past date with explicit null lookups", "potTogether", plain, Id(1), Id(2),
                days: -1, lookups: NullLookups);
            await Example("Pot together with each lookup left null", "potTogether", plain, Id(1), Id(2), lookups: EmptyLookups);

            var richSource = Plant(1, "Source", new
            {
                count = 3, medium = "Soil", innerPotId = Id(15), soilMixId = Id(14), placeId = Id(21),
                dormantSince = RoundDay.AddDays(-2), quarantinedSince = RoundDay.AddDays(-2), quarantineDays = 14,
                attention = new { reason = "Look", since = RoundDay.AddDays(-2) }, reservoirFillCm = 7m, futureInfo = FutureInfo
            });
            var richTarget = Plant(2, "Target", new
            {
                count = 2, medium = "Leca", innerPotId = Id(11), outerPotId = Id(12), waterInOuterPot = true,
                outerPotWatering = "Wick", reservoirFillCm = 4.5m, soilMixId = Id(13), soilBatchId = Id(14),
                placeId = Id(23), futureInfo = FutureInfo
            });
            var richRows = VectorRows(
                Plant(4, "Second child", new { pottedWithPlantId = Id(1), pottedWithSince = RoundDay.AddDays(-3), futureInfo = FutureInfo }),
                richTarget,
                Plant(3, "First child", new { pottedWithPlantId = Id(1), pottedWithSince = RoundDay.AddDays(-3), count = 2, futureInfo = FutureInfo }),
                richSource,
                Plant(5, "Deleted child", new { pottedWithPlantId = Id(1), deletedAt = RoundNow.AddDays(-1), futureInfo = FutureInfo }),
                Plant(6, "Unrelated", new { futureInfo = FutureInfo }));
            await Example("Pot together copies media pots places and reparents children in id order", "potTogether", richRows,
                Id(1), Id(2), days: -1, lookups: FullLookups);
            await Example("Pot together with only pot names supplied", "potTogether", VectorRows(richSource, richTarget),
                Id(1), Id(2), lookups: Json(new { potNames = PotNames, mixNames = (object?)null, places = (object?)null }));
            await Example("Pot together with only mix names supplied", "potTogether", VectorRows(richSource, richTarget),
                Id(1), Id(2), lookups: Json(new { potNames = (object?)null, mixNames = MixNames, places = (object?)null }));
            await Example("Pot together with only place names supplied", "potTogether", VectorRows(richSource, richTarget),
                Id(1), Id(2), lookups: Json(new { potNames = (object?)null, mixNames = (object?)null, places = PlaceRows }));
            await Example("Pot together keeps the source fill line when the target has none", "potTogether",
                VectorRows(richSource, Plant(2, "Target", new { futureInfo = FutureInfo })), Id(1), Id(2), lookups: FullLookups);

            await Example("Pot together refuses a future date", "potTogether", plain, Id(1), Id(2), days: 1);
            await Example("Pot together refuses itself", "potTogether", VectorRows(Plant(1, "Source")), Id(1), Id(1));
            await Example("Pot together refuses a target outside the collection", "potTogether",
                VectorRows(Plant(1, "Source"), Plant(2, "Target", new { status = "Died" })), Id(1), Id(2));
            await Example("Pot together refuses a source outside the collection", "potTogether",
                VectorRows(Plant(1, "Source", new { status = "Died" }), Plant(2, "Target")), Id(1), Id(2));
            await Example("Pot together refuses a source already potted with another", "potTogether",
                VectorRows(Plant(1, "Source", new { pottedWithPlantId = Id(3) }), Plant(2, "Target"), Plant(3, "Other")), Id(1), Id(2));
            await Example("Pot together refuses an unreadable source", "potTogether",
                VectorRows(Plant(1, "Source", new { medium = "Air" }), Plant(2, "Target")), Id(1), Id(2));
            await Example("Pot together refuses an unreadable target", "potTogether",
                VectorRows(Plant(1, "Source"), Plant(2, "Target", new { medium = "Air" })), Id(1), Id(2));
            foreach (var role in new[] { CollectionRole.Helper, CollectionRole.Viewer })
                await Example($"A {role} cannot pot plants together", "potTogether", plain, Id(1), Id(2), role: role);

            var takeSource = Plant(1, "Source", new
            {
                pottedWithPlantId = Id(2), pottedWithSince = RoundDay.AddDays(-3), count = 2,
                innerPotId = Id(11), outerPotId = Id(12), waterInOuterPot = true, outerPotWatering = "Wick",
                futureInfo = FutureInfo
            });
            var takeTarget = Plant(2, "Target", new { count = 5, futureInfo = FutureInfo });
            var takeRows = VectorRows(takeSource, takeTarget);
            await Example("Take out with the inner pot argument left out", "takeOut", takeRows, Id(1));
            await Example("Take out with an explicit null inner pot and null lookups", "takeOut", takeRows, Id(1),
                innerGiven: true, innerPotId: null, lookups: NullLookups);
            await Example("Take out with a new inner pot on a past date", "takeOut", takeRows, Id(1), days: -1,
                innerGiven: true, innerPotId: Id(15), lookups: FullLookups);
            await Example("Take out when the other plant is deleted", "takeOut",
                VectorRows(takeSource, Plant(2, "Target", new { deletedAt = RoundNow.AddDays(-1), futureInfo = FutureInfo })), Id(1));
            await Example("Take out when the other plant is missing", "takeOut", VectorRows(takeSource), Id(1));
            await Example("Take out a self reference does not loop", "takeOut",
                VectorRows(Plant(1, "Source", new { pottedWithPlantId = Id(1), futureInfo = FutureInfo })), Id(1));
            await Example("Take out a plant that is gone still lowers the other count", "takeOut",
                VectorRows(Plant(1, "Source", new { pottedWithPlantId = Id(2), status = "Died", futureInfo = FutureInfo }), takeTarget), Id(1));
            await Example("Take out when the other plant is gone still lowers its count", "takeOut",
                VectorRows(Plant(1, "Source", new { pottedWithPlantId = Id(2), futureInfo = FutureInfo }),
                    Plant(2, "Target", new { status = "Died", count = 5, futureInfo = FutureInfo })), Id(1));
            await Example("Take out refuses a plant that is not potted", "takeOut", plain, Id(1));
            await Example("Take out refuses a future date", "takeOut", takeRows, Id(1), days: 1);
            await Example("Take out refuses a date before it was potted", "takeOut", takeRows, Id(1), days: -4);
            await Example("Take out refuses an unreadable source", "takeOut",
                VectorRows(Plant(1, "Source", new { pottedWithPlantId = Id(2), medium = "Air" }), takeTarget), Id(1));
            foreach (var role in new[] { CollectionRole.Helper, CollectionRole.Viewer })
                await Example($"A {role} cannot take a plant out", "takeOut", takeRows, Id(1), role: role);

            await Example("Delete a plant on its own", "delete", plain, Id(1));
            var deleteTarget = Plant(2, "Target", new { count = 5, futureInfo = FutureInfo });
            var deleteRows = VectorRows(
                Plant(3, "First child", new { pottedWithPlantId = Id(2), pottedWithSince = RoundDay.AddDays(-2), count = 2, futureInfo = FutureInfo }),
                deleteTarget,
                Plant(4, "Second child", new { pottedWithPlantId = Id(2), pottedWithSince = RoundDay.AddDays(-2), futureInfo = FutureInfo }));
            var withOtherStores = Json(new
            {
                plants = deleteRows,
                photos = new[] { new { id = Id(31), subjectType = "Plant", subjectId = Id(2), futureInfo = FutureInfo } },
                careLogs = new[] { new { id = Id(32), plantId = Id(2), kind = "Watered", futureInfo = FutureInfo } },
                timeline = new[] { new { id = Id(33), subjectType = "Plant", subjectId = Id(2), kind = "Note", futureInfo = FutureInfo } }
            });
            await Example("Delete takes out two children before the plant and leaves other stores alone", "delete", deleteRows,
                Id(2), stored: withOtherStores);
            await Example("Delete a plant that sits in another plant's pot", "delete",
                VectorRows(Plant(1, "Source", new
                {
                    pottedWithPlantId = Id(2), pottedWithSince = RoundDay.AddDays(-2), count = 2,
                    innerPotId = Id(11), outerPotId = Id(12), waterInOuterPot = true, futureInfo = FutureInfo
                }), Plant(2, "Target", new { count = 5, futureInfo = FutureInfo })), Id(1), lookups: FullLookups);
            await Example("Delete with children and a parent uses each earlier count", "delete",
                VectorRows(
                    Plant(1, "Source", new { pottedWithPlantId = Id(2), pottedWithSince = RoundDay.AddDays(-2), count = 4, futureInfo = FutureInfo }),
                    Plant(2, "Target", new { count = 8, futureInfo = FutureInfo }),
                    Plant(3, "Child", new { pottedWithPlantId = Id(1), pottedWithSince = RoundDay.AddDays(-2), count = 2, futureInfo = FutureInfo })), Id(1));
            await Example("Delete refuses a child whose potted date is in the future", "delete",
                VectorRows(Plant(1, "Child", new { pottedWithPlantId = Id(2), pottedWithSince = RoundDay.AddDays(1) }),
                    Plant(2, "Target")), Id(2));
            await Example("Delete refuses a plant whose own potted date is in the future", "delete",
                VectorRows(Plant(1, "Source", new { pottedWithPlantId = Id(2), pottedWithSince = RoundDay.AddDays(1) }),
                    Plant(2, "Target")), Id(1));
            await Example("Delete an already deleted plant still takes out its live children", "delete",
                VectorRows(Plant(1, "Source", new { pottedWithPlantId = Id(2), pottedWithSince = RoundDay.AddDays(-2), futureInfo = FutureInfo }),
                    Plant(2, "Target", new { deletedAt = RoundNow.AddDays(-1), futureInfo = FutureInfo })), Id(2));
            await Example("Delete a missing plant still takes out its live children", "delete",
                VectorRows(Plant(1, "Source", new { pottedWithPlantId = Id(2), pottedWithSince = RoundDay.AddDays(-2), futureInfo = FutureInfo })), Id(2));
            await Example("Delete a plant that is gone", "delete",
                VectorRows(Plant(1, "Source", new { status = "Died", futureInfo = FutureInfo })), Id(1));
            foreach (var role in new[] { CollectionRole.Helper, CollectionRole.Viewer })
                await Example($"A {role} cannot delete a plant", "delete", plain, Id(1), role: role);

            Check("potted-together.json",
                "PotTogetherAsync, TakeOutAsync and DeleteAsync run on raw stored plants. expected.writes holds every plant and timeline record in service order, with edits merged into the raw record so unknown and absent fields survive. New timeline ids come from input.newIds. Other stores are never written by DeleteAsync.",
                cases);
        }
    }
}
