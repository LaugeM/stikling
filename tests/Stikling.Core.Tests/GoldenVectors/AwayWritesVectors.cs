using System.Text.Json;
using Stikling.Core.Away;
using Stikling.Core.Models;
using Stikling.Core.People;
using Stikling.Core.Sync;

namespace Stikling.Core.Tests.GoldenVectors;

public partial class GoldenVectors
{
    [Fact]
    public Task AwayStretchesWriteTheSameRecordsOnBothDevices() => AwayWritesSupport.Run();

    private static class AwayWritesSupport
    {
        /// <summary>
        /// A clock, a person and the new ids one case gets. The repository stamps what it saves
        /// the way the browser's does.
        /// </summary>
        private sealed class AwayWorld
        {
            private readonly Queue<Guid> ids;

            public AwayWorld(Guid? person, IEnumerable<Guid> newIds)
            {
                Person = person;
                ids = new(newIds);
                Time = new(RoundNow, RoundOffset);
                Stretches = new(this);
            }

            public Guid? Person { get; }
            public FixedTime Time { get; }
            public AwayRepo Stretches { get; }
            public Guid NextId() => ids.Dequeue();
        }

        /// <summary>The same steps as IndexedDbEntityRepository.SaveAsync and DeleteAsync, with the records kept in memory.</summary>
        private sealed class AwayRepo(AwayWorld world) : IAwayStretchRepository
        {
            public Dictionary<Guid, AwayStretch> Stored { get; } = [];
            public List<JsonElement> Written { get; } = [];

            public Task<IReadOnlyList<AwayStretch>> GetAllAsync() =>
                Task.FromResult<IReadOnlyList<AwayStretch>>(Stored.Values.Where(e => !e.IsDeleted).ToList());

            public Task<AwayStretch?> GetAsync(Guid id) =>
                Task.FromResult(Stored.TryGetValue(id, out var e) && !e.IsDeleted ? e : null);

            public Task SaveAsync(AwayStretch entity)
            {
                var errors = entity.Validate();
                if (errors.Count > 0)
                    throw new InvalidOperationException(string.Join(" ", errors));
                var now = world.Time.GetUtcNow();
                if (entity.CreatedAt == default)
                {
                    // The app takes new ids from its caller, so the test does too
                    entity.Id = world.NextId();
                    entity.CreatedAt = now;
                }
                entity.TouchUpdatedAt(now);
                Put(entity);
                return Task.CompletedTask;
            }

            public Task DeleteAsync(Guid id)
            {
                if (!Stored.TryGetValue(id, out var entity) || entity.IsDeleted)
                    return Task.CompletedTask;
                entity.TouchUpdatedAt(world.Time.GetUtcNow());
                entity.DeletedAt = entity.UpdatedAt;
                Put(entity);
                return Task.CompletedTask;
            }

            public void Load(JsonElement stored)
            {
                if (stored.TryGetProperty("awayStretches", out var rows))
                    foreach (var row in rows.EnumerateArray())
                    {
                        var stretch = Read<AwayStretch>(row);
                        Stored[stretch.Id] = stretch;
                    }
            }

            private void Put(AwayStretch entity)
            {
                Stored[entity.Id] = entity;
                Written.Add(Json(entity));
            }
        }

        // A stored record as the web app has it: every field it knows, and an unknown one that stays
        private static JsonElement Stored(int n, int fromDays, int untilDays, AwayKind kind = AwayKind.Away,
            bool deleted = false, object? extra = null)
        {
            var at = RoundNow.AddDays(-10);
            var fields = new Dictionary<string, object?>
            {
                ["id"] = Id(n), ["from"] = RoundDay.AddDays(fromDays), ["until"] = RoundDay.AddDays(untilDays),
                ["kind"] = kind, ["createdAt"] = at, ["updatedAt"] = at,
                ["deletedAt"] = deleted ? at : null
            };
            if (extra is not null)
                foreach (var property in Json(extra).EnumerateObject())
                    fields[property.Name] = property.Value;
            return Whole<AwayStretch>(Json(fields));
        }

        public static async Task Run()
        {
            var cases = new List<Case>();
            var futureInfo = new { figures = new object[] { 9, new { text = "untouched" } } };
            var empty = Json(new { });

            async Task Example(string name, string action, CollectionRole role = CollectionRole.Editor,
                int? from = null, int? until = null, AwayKind kind = AwayKind.Away,
                JsonElement[]? stored = null, int today = 0, int[]? newIds = null)
            {
                var ids = (newIds ?? []).Select(Id).ToArray();
                var world = new AwayWorld(RoundPerson, ids);
                var storedJson = Json(new { awayStretches = stored ?? [] });
                world.Stretches.Load(storedJson);
                var service = new AwayService(world.Stretches);
                var member = new MemberAccess(RoundPerson, role, false, false);
                var rows = new List<object>();
                var accepted = false;

                // The page offers the action only to a role that may send the kind
                var first = stored is { Length: > 0 } ? stored[0] : empty;
                if (HelperSync.MaySend(RecordKinds.AwayStretches.Name, first, member))
                {
                    try
                    {
                        switch (action)
                        {
                            case "create":
                                var item = new AwayStretch
                                {
                                    From = RoundDay.AddDays(from!.Value),
                                    Until = RoundDay.AddDays(until!.Value),
                                    Kind = kind
                                };
                                // The edit page refuses what Validate refuses before saving
                                if (item.Validate().Count == 0)
                                {
                                    await service.SaveAsync(item);
                                    accepted = true;
                                }
                                break;
                            case "edit":
                                // The page loads the stretch from GetAllAsync, so a deleted one is not found
                                var existing = (await service.GetAllAsync()).FirstOrDefault();
                                if (existing is not null)
                                {
                                    existing.From = RoundDay.AddDays(from!.Value);
                                    existing.Until = RoundDay.AddDays(until!.Value);
                                    existing.Kind = kind;
                                    if (existing.Validate().Count == 0)
                                    {
                                        await service.SaveAsync(existing);
                                        accepted = true;
                                    }
                                }
                                break;
                            case "delete":
                                var found = (await service.GetAllAsync()).FirstOrDefault();
                                if (found is not null)
                                {
                                    await service.DeleteAsync(found.Id);
                                    accepted = true;
                                }
                                break;
                            case "imBack":
                                await service.ImBackAsync(RoundDay.AddDays(today));
                                accepted = true;
                                break;
                        }
                    }
                    catch (Exception ex) when (ex is ArgumentException or InvalidOperationException) { }
                }
                rows.AddRange(world.Stretches.Written.Select(record => new { kind = RecordKinds.AwayStretches.Name, record }));
                var input = new Dictionary<string, object?>
                {
                    ["action"] = action, ["role"] = role.ToString(), ["now"] = RoundNow,
                    ["personId"] = RoundPerson, ["newIds"] = ids, ["stored"] = storedJson
                };
                if (from is int f) input["from"] = RoundDay.AddDays(f);
                if (until is int u) input["until"] = RoundDay.AddDays(u);
                if (action is "create" or "edit") input["kind"] = kind.ToString();
                if (action == "imBack") input["today"] = RoundDay.AddDays(today);
                cases.Add(new(name, input, new { accepted, writes = rows }));
            }

            // ---- create ----
            await Example("create an away stretch", "create", from: 0, until: 7, newIds: [101]);
            await Example("create a quiet stretch", "create", from: 1, until: 8, kind: AwayKind.Quiet, newIds: [101]);
            await Example("create with the day back equal to the first day is refused", "create", from: 0, until: 0, newIds: [101]);
            await Example("create with the day back before the first day is refused", "create", from: 5, until: 3, newIds: [101]);
            await Example("a helper cannot create", "create", role: CollectionRole.Helper, from: 0, until: 7, newIds: [101]);
            await Example("a viewer cannot create", "create", role: CollectionRole.Viewer, from: 0, until: 7, newIds: [101]);

            // ---- edit ----
            var storedEdit = Stored(21, -3, 4, extra: new { futureInfo });
            var numbered = System.Text.Json.Nodes.JsonNode.Parse(storedEdit.GetRawText())!.AsObject();
            numbered["kind"] = 1;
            Assert.Equal(AwayKind.Quiet, Read<AwayStretch>(Json(numbered)).Kind);
            await Example("switching a quiet stretch stored by number to a trip changes the saved kind", "edit",
                from: -3, until: 4, kind: AwayKind.Away, stored: [Json(numbered)]);
            await Example("edit changes the days and keeps an unknown field", "edit", from: -1, until: 5,
                stored: [storedEdit]);
            await Example("edit changes the kind", "edit", from: -3, until: 4, kind: AwayKind.Quiet,
                stored: [storedEdit]);
            await Example("edit that changes nothing still stamps updatedAt", "edit", from: -3, until: 4,
                stored: [storedEdit]);
            await Example("edit with the day back equal to the first day is refused", "edit", from: 2, until: 2,
                stored: [storedEdit]);
            await Example("edit with the day back before the first day is refused", "edit", from: 5, until: 3,
                stored: [storedEdit]);
            await Example("edit a deleted stretch is refused", "edit", from: -1, until: 5,
                stored: [Stored(21, -3, 4, deleted: true)]);
            await Example("a helper cannot edit", "edit", role: CollectionRole.Helper, from: -1, until: 5,
                stored: [storedEdit]);
            await Example("a viewer cannot edit", "edit", role: CollectionRole.Viewer, from: -1, until: 5,
                stored: [storedEdit]);

            // ---- delete ----
            await Example("delete a stretch", "delete", stored: [storedEdit]);
            await Example("delete an already deleted stretch writes nothing", "delete",
                stored: [Stored(21, -3, 4, deleted: true)]);
            await Example("a helper cannot delete", "delete", role: CollectionRole.Helper, stored: [storedEdit]);
            await Example("a viewer cannot delete", "delete", role: CollectionRole.Viewer, stored: [storedEdit]);

            // ---- im back ----
            await Example("im back ends one stretch that is on", "imBack",
                stored: [Stored(31, -2, 3, extra: new { futureInfo })]);
            await Example("im back shortens a future numbered kind without changing its number", "imBack",
                stored: [Stored(31, -2, 3, (AwayKind)7, extra: new { futureInfo })]);
            await Example("im back joins the same numbered kinds but not other kinds that touch", "imBack",
                stored: [Stored(31, -2, 1, (AwayKind)7), Stored(32, 1, 3, (AwayKind)7),
                    Stored(33, 3, 5, (AwayKind)8), Stored(34, 3, 5), Stored(35, 3, 5, AwayKind.Quiet)]);
            await Example("im back ends two overlapping stretches", "imBack",
                stored: [Stored(31, -2, 3), Stored(32, 0, 5)]);
            await Example("im back ends two of the same kind that touch", "imBack",
                stored: [Stored(31, -2, 1), Stored(32, 1, 4)]);
            await Example("im back leaves a quiet stretch that touches an away one", "imBack",
                stored: [Stored(31, -2, 1, AwayKind.Away), Stored(32, 1, 4, AwayKind.Quiet)]);
            await Example("im back deletes a stretch that starts today", "imBack",
                stored: [Stored(31, 0, 5)]);
            await Example("im back deletes one joined that starts tomorrow", "imBack",
                stored: [Stored(31, -2, 1), Stored(32, 1, 5)]);
            await Example("im back with nothing on today writes nothing", "imBack",
                stored: [Stored(31, 2, 5)]);
            await Example("im back ignores a deleted stretch that would otherwise join", "imBack",
                stored: [Stored(31, -2, 1), Stored(32, 1, 5, deleted: true)]);
            await Example("a helper cannot say im back", "imBack", role: CollectionRole.Helper,
                stored: [Stored(31, -2, 3)]);
            await Example("a viewer cannot say im back", "imBack", role: CollectionRole.Viewer,
                stored: [Stored(31, -2, 3)]);

            Check("away-writes.json",
                "The records each change to an away stretch writes, as stored, for each action on the web page " +
                "and for I'm back. input.stored holds what the rule reads. New records take their ids from " +
                "input.newIds in the order they are written. expected holds every record written, in write order, " +
                "with the whole stored record for an edit. Accepted writes are in service order. Each stored " +
                "record has an unknown nested field.",
                cases);
        }
    }
}
