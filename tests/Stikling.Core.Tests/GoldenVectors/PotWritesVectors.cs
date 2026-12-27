using System.Text.Json;
using System.Text.Json.Nodes;
using Stikling.Core.Models;
using Stikling.Core.People;
using Stikling.Core.Pots;
using Stikling.Core.Timeline;

namespace Stikling.Core.Tests.GoldenVectors;

public partial class GoldenVectors
{
    [Fact]
    public Task Pot_writes_match_the_records_the_service_saves() => PotWritesSupport.Run();

    private static class PotWritesSupport
    {
        // The repositories keep the records as raw JSON, the way IndexedDB does, and stamp what they save
        // the way IndexedDbEntityRepository and IndexedDbPhotoRepository do. A save of a stored record is
        // captured as that record with the fields the save changed, so fields and values this version
        // doesn't know stay; a new record is captured whole, as System.Text.Json writes the entity.
        private abstract class RawRepo<T>(World world, string kind) where T : Entity
        {
            private readonly Dictionary<Guid, JsonElement> stored = [];
            protected World World { get; } = world;
            protected string Kind { get; } = kind;

            public void Seed(JsonElement row) => stored[row.GetProperty("id").GetGuid()] = row;

            public T? Load(Guid id) => stored.TryGetValue(id, out var row) ? Read<T>(row) : null;

            protected List<T> All() => stored.Values.Select(Read<T>).ToList();

            protected void Capture(T entity)
            {
                var after = (JsonObject)JsonNode.Parse(Json(entity).GetRawText())!;
                if (!stored.TryGetValue(entity.Id, out var row))
                {
                    stored[entity.Id] = JsonSerializer.SerializeToElement(after);
                    World.Written.Add((Kind, after));
                    return;
                }
                var before = (JsonObject)JsonNode.Parse(Json(Read<T>(row)).GetRawText())!;
                var merged = (JsonObject)JsonNode.Parse(row.GetRawText())!;
                foreach (var property in after)
                    if (!before.TryGetPropertyValue(property.Key, out var old) || !JsonNode.DeepEquals(old, property.Value))
                    {
                        // Set the effective key, keeping the spelling and unrelated members of the stored row.
                        var key = merged.LastOrDefault(k => string.Equals(k.Key, property.Key, StringComparison.OrdinalIgnoreCase)).Key;
                        merged[key ?? property.Key] = property.Value?.DeepClone();
                    }
                stored[entity.Id] = JsonSerializer.SerializeToElement(merged);
                World.Written.Add((Kind, merged));
            }
        }

        private sealed class World
        {
            public FixedTime Time { get; } = new(Now);
            public List<(string Kind, JsonObject Record)> Written { get; } = [];
        }

        private sealed class Pots(World world) : RawRepo<Pot>(world, "pots"), IPotRepository
        {
            public Task<bool> AddAdoptedAsync(Pot item)
            {
                Capture(item);
                return Task.FromResult(true);
            }

            public Task<ContainerList> GetContainersAsync() => Task.FromResult(new ContainerList(All()));
            public Task<IReadOnlyList<Pot>> GetAllAsync() =>
                Task.FromResult<IReadOnlyList<Pot>>(All().Where(p => !p.IsDeleted).ToList());
            public Task<Pot?> GetAsync(Guid id) => Task.FromResult(Load(id) is { IsDeleted: false } p ? p : null);
            public Task SaveAsync(Pot pot)
            {
                if (pot.Validate().Count != 0) throw new InvalidOperationException("The pot is not valid.");
                if (pot.CreatedAt == default) pot.CreatedAt = Now;
                pot.TouchUpdatedAt(Now);
                Capture(pot);
                return Task.CompletedTask;
            }
            public Task DeleteAsync(Guid id)
            {
                if (Load(id) is { IsDeleted: false } p)
                {
                    p.TouchUpdatedAt(Now);
                    p.DeletedAt = p.UpdatedAt;
                    Capture(p);
                }
                return Task.CompletedTask;
            }
        }

        private sealed class Photos(World world) : RawRepo<Photo>(world, "photos"), IPhotoRepository
        {
            public Task<IReadOnlyList<Photo>> GetForAsync(Guid subjectId) =>
                Task.FromResult<IReadOnlyList<Photo>>(All()
                    .Where(p => p.SubjectId == subjectId && !p.IsDeleted)
                    .OrderByDescending(p => p.TakenAt)
                    .ToList());

            public Task UpdateAsync(Photo photo)
            {
                photo.TouchUpdatedAt(World.Time.GetUtcNow());
                Capture(photo);
                return Task.CompletedTask;
            }

            public Task DeleteAsync(Guid id)
            {
                if (Load(id) is not { IsDeleted: false } photo)
                    return Task.CompletedTask;
                photo.TouchUpdatedAt(World.Time.GetUtcNow());
                photo.DeletedAt = photo.UpdatedAt;
                Capture(photo);
                return Task.CompletedTask;
            }

            public Task<Photo?> GetAsync(Guid id) => throw new NotSupportedException();
            public Task<IReadOnlyList<Photo>> GetOfKindAsync(SubjectType subjectType) => throw new NotSupportedException();
            public Task<IReadOnlyList<Photo>> GetAllAsync() => throw new NotSupportedException();
            public Task<IReadOnlyDictionary<Guid, Photo>> GetNewestPerSubjectAsync() => throw new NotSupportedException();
            public Task<IReadOnlySet<Guid>> GetDeletedIdsAsync() => throw new NotSupportedException();
            public Task AddAsync(Photo photo) => throw new NotSupportedException();
        }

        public static async Task Run()
        {
            var cases = new List<Case>();
            var key = ContainerName.IdFor("Box");
            var earlier = Now.AddDays(-2);
            var potId = Id(101);
            var photoId = Id(201);
            // The input can contain fields that the version being tested does not recognise.
            JsonElement PotRow(Guid id, string name, bool container = true, DateTimeOffset? date = null, bool deleted = false) =>
                Json(new { id, name, forPropagation = container, createdAt = date ?? earlier, updatedAt = earlier,
                    deletedAt = deleted ? earlier : (DateTimeOffset?)null, future = new { word = "keep" } });
            JsonElement Prop(int id, string? name, string stage = "Started", Guid? linked = null, bool deleted = false) =>
                Json(new { id = Id(id), container = name, stage, containerPotId = linked,
                    deletedAt = deleted ? earlier : (DateTimeOffset?)null, alsoUnknown = "keep" });
            JsonElement Photo(int id, Guid owner, int minutes, bool deleted = false) =>
                Json(new { id = Id(id), subjectType = "Pot", subjectId = owner, takenAt = Now.AddMinutes(minutes),
                    updatedAt = earlier, deletedAt = deleted ? earlier : (DateTimeOffset?)null, futureImage = true });
            async Task Example(string name, string action, JsonElement[]? pots = null, JsonElement[]? photos = null,
                JsonElement[]? props = null, string? text = null, Guid? current = null, bool collision = false,
                CollectionRole role = CollectionRole.Editor)
            {
                var world = new World();
                var repository = new Pots(world);
                var images = new Photos(world);
                var propagations = new FakePropagationRepository();
                foreach (var row in pots ?? []) repository.Seed(row);
                foreach (var row in photos ?? []) images.Seed(row);
                foreach (var row in props ?? [])
                {
                    var item = Read<Propagation>(row);
                    propagations.Propagations[item.Id] = item;
                }
                var service = new PotService(repository, new FakePlantRepository(), images, propagations);
                var refused = false;
                object? result = null;
                Guid? fresh = null;
                try
                {
                    if (!HelperSync.MaySend("pots", Json(new { }), new MemberAccess(RoundPerson, role, false, false)))
                        throw new InvalidOperationException("This role may not change pots.");
                    switch (action)
                    {
                        case "choose":
                            var choice = await service.ChooseContainerAsync(text, current);
                            if (collision)
                            {
                                // The service picks a fresh random id at a collision. Replace only this id for replay.
                                Assert.NotNull(choice.PotId);
                                Assert.Equal(4, choice.PotId.Value.Version);
                                Assert.DoesNotContain(pots!, p => p.GetProperty("id").GetGuid() == choice.PotId);
                                var write = Assert.Single(world.Written);
                                Assert.Equal(choice.PotId, write.Record["id"]!.GetValue<Guid>());
                                fresh = Id(999);
                                write.Record["id"] = JsonValue.Create(fresh.Value);
                                choice = choice with { PotId = fresh };
                            }
                            result = new { choice.PotId, choice.Name };
                            break;
                        case "adopt":
                            result = await service.AdoptContainersAsync();
                            Assert.Equal(0, await service.AdoptContainersAsync());
                            break;
                        case "cover":
                            refused = !await service.TrySetCoverAsync(potId, Read<Photo>(photos!.First()));
                            break;
                        case "delete":
                            result = await service.DeleteAsync(potId);
                            break;
                        default: throw new ArgumentOutOfRangeException(nameof(action));
                    }
                }
                catch (InvalidOperationException) { refused = true; }
                catch (JsonException) { refused = true; }
                cases.Add(new Case(name, new { action, role = role.ToString(), now = Now, personId = RoundPerson, potId,
                        text, current, fresh, pots = pots ?? [], photos = photos ?? [], propagations = props ?? [] },
                    new { refused, result, writes = world.Written.Select(w => new { kind = w.Kind, record = w.Record }).ToArray() }));
            }

            await Example("Blank text clears the link.", "choose", text: " \t ");
            await Example("A new container tidies Unicode whitespace.", "choose", [PotRow(Id(204), "Jar")], text: "  Blue\u0085  BÆGER ");
            await Example("The dotted capital I keeps its invariant spelling.", "choose", text: "İris Σ");
            await Example("An exact current link wins over the oldest name match.", "choose",
                [PotRow(Id(4), "box"), PotRow(Id(5), "BOX", date: Now)], text: " Box ", current: Id(5));
            await Example("A tie on age picks the lower id and preserves stored spelling.", "choose",
                [PotRow(Id(5), "Box"), PotRow(Id(4), " BOX ")], text: " box ", current: Id(9));
            await Example("Deleted containers and ordinary pots are not named candidates.", "choose",
                [PotRow(Id(4), "box", deleted: true), PotRow(Id(5), "box", false)], text: "Box");
            await Example("Choosing a deleted container name makes a fresh id.", "choose",
                [PotRow(key, "Box", deleted: true)], text: "Box", collision: true);
            await Example("Choosing a renamed container name makes a fresh id.", "choose",
                [PotRow(key, "Jar")], text: "box", collision: true);
            await Example("A helper cannot choose a new pot.", "choose", text: "jar", role: CollectionRole.Helper);
            await Example("Adoption counts active cuttings, keeps first spelling and owns at least one.", "adopt",
                props: [Prop(1, " Box "), Prop(2, "box", "Rooted"), Prop(3, "BOX", "Done"), Prop(4, "Tray", "Failed"),
                    Prop(5, "old", deleted: true), Prop(6, "linked", linked: Id(110)), Prop(7, "   "), Prop(8, null)]);
            await Example("Adoption respects an existing name, a renamed pot and a deleted id.", "adopt",
                [PotRow(Id(6), "jAR"), PotRow(key, "Different"), PotRow(ContainerName.IdFor("Tray"), "tray", deleted: true)],
                props: [Prop(1, "Box"), Prop(2, "jar"), Prop(3, "Tray")]);
            await Example("A viewer cannot adopt containers.", "adopt", props: [Prop(1, "Jar")], role: CollectionRole.Viewer);
            await Example("Set a cover without discarding unknown fields.", "cover",
                [Json(new { id = potId, name = "High pot", future = 3 })], [Photo(201, potId, -1)]);
            await Example("Setting the same cover advances a slightly future timestamp.", "cover",
                [Json(new { id = potId, coverPhotoId = photoId, createdAt = earlier, updatedAt = Now.AddSeconds(1), unknown = true })],
                [Photo(201, potId, -1)]);
            await Example("A pot with no owned copies cannot be saved.", "cover", [Json(new { id = potId, owned = 0 })],
                [Photo(201, potId, -1)]);
            await Example("A rim that leaves no room is refused.", "cover", [Json(new { id = potId, topCm = 4, rimMm = 20 })],
                [Photo(201, potId, -1)]);
            await Example("A pot can be exactly one decimal unit wider than its bottom.", "cover",
                [Json(new { id = potId, topCm = 4.000000000000000000000000001m, bottomCm = 4m,
                    rimMm = 20m, future = "unchanged" })], [Photo(201, potId, -1)]);
            await Example("A bottom wider by one decimal unit is refused.", "cover",
                [Json(new { id = potId, topCm = 4m, bottomCm = 4.000000000000000000000000001m })], [Photo(201, potId, -1)]);
            await Example("A future edit preserves its original offset when it advances a tick.", "cover",
                [Json(new { id = potId, createdAt = earlier, updatedAt = Now.AddMinutes(2).ToOffset(TimeSpan.FromHours(-4)) })],
                [Photo(201, potId, -1)]);
            await Example("A cover cannot bring back a deleted pot.", "cover",
                [PotRow(potId, "Box", deleted: true)], [Photo(201, potId, -1)]);
            await Example("A helper cannot set the cover.", "cover", [PotRow(potId, "Box")], [Photo(201, potId, -1)],
                role: CollectionRole.Helper);
            await Example("Delete writes the newest live photos first and leaves unrelated photos alone.", "delete",
                [PotRow(potId, "Blue")], [Photo(201, potId, -4), Photo(202, potId, 0), Photo(203, Id(25), 3),
                    Photo(204, potId, 2, true), Photo(205, potId, 0)]);
            await Example("A missing parent does not hide its remaining photo.", "delete", photos: [Photo(201, potId, 0)]);
            await Example("Deleting an already deleted pot does not touch it.", "delete", [PotRow(potId, "Blue", deleted: true)]);
            await Example("A viewer cannot delete.", "delete", [PotRow(potId, "Blue")], role: CollectionRole.Viewer);
            // A dictionary preserves the original member spelling, unlike an anonymous object's web naming policy.
            var mixed = Json(new Dictionary<string, object> { ["id"] = potId, ["Name"] = "Glas",
                ["ForPropagation"] = true, ["UpdatedAt"] = earlier, ["FutureLabel"] = "keep" });
            await Example("Choosing a mixed-case container uses its original id.", "choose", [mixed], text: "glas");
            await Example("Adopting text does not duplicate a mixed-case container.", "adopt", [mixed], props: [Prop(1, "glas")]);
            await Example("Setting a cover preserves the spelling of a recognised field.", "cover",
                [mixed], [Photo(201, potId, -1)]);
            foreach (var size in new[] { "+5", ".5", "5.", " 5 " })
                await Example($"Set a cover on a pot with the quoted dimension '{size}'.", "cover",
                    [Json(new { id = potId, topCm = size, futureShape = "keep" })], [Photo(201, potId, -1)]);
            Check("pot-writes.json", "Synthetic containers and pot photos. Compare the chosen container, adoption count or deleted photo ids, and every write in service order. Unknown fields survive edits.", cases);
        }
    }
}
