using System.Text.Json;
using System.Text.Json.Nodes;
using Stikling.Core.Models;
using Stikling.Core.People;
using Stikling.Core.Timeline;
using Stikling.Core.Wishlist;

namespace Stikling.Core.Tests.GoldenVectors;

public partial class GoldenVectors
{
    [Fact]
    public Task Wish_writes_match_the_records_the_service_saves() => WishWritesSupport.Run();

    private static class WishWritesSupport
    {
        private static readonly TimeSpan Zone = TimeSpan.FromHours(1);
        private static readonly DateTimeOffset Before = RoundNow.AddDays(-4);

        // The form's ten fields, as the page's wish has them when it is saved. A field left null is
        // null on the wish too; the page stores what was typed, trimming only when it shows a name.
        private sealed record Form(string? Genus = null, string? Species = null, string? Cultivar = null,
            string? NameQualifier = null, string? Priority = null, string? NameNote = null, string? Name = null,
            string? FoundAt = null, string? Notes = null, decimal? MostToPay = null);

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
                        merged[property.Key] = property.Value?.DeepClone();
                stored[entity.Id] = JsonSerializer.SerializeToElement(merged);
                World.Written.Add((Kind, merged));
            }
        }

        private sealed class World
        {
            public FixedTime Time { get; } = new(RoundNow, Zone);
            public List<(string Kind, JsonObject Record)> Written { get; } = [];
            public Wishes Wishes { get; }
            public Photos Photos { get; }

            public World()
            {
                Wishes = new Wishes(this);
                Photos = new Photos(this);
            }

            public object Rows() => Written.Select(w => new { kind = w.Kind, record = w.Record }).ToArray();
        }

        private sealed class Wishes(World world) : RawRepo<Wish>(world, "wishes"), IWishRepository
        {
            public Task<IReadOnlyList<Wish>> GetAllAsync() =>
                Task.FromResult<IReadOnlyList<Wish>>(All().Where(w => !w.IsDeleted).ToList());

            public Task<Wish?> GetAsync(Guid id) =>
                Task.FromResult(Load(id) is { IsDeleted: false } wish ? wish : null);

            public Task SaveAsync(Wish wish)
            {
                var errors = wish.Validate(World.Time.Today());
                if (errors.Count > 0)
                    throw new InvalidOperationException(string.Join(" ", errors));
                var now = World.Time.GetUtcNow();
                if (wish.CreatedAt == default)
                    wish.CreatedAt = now;
                wish.TouchUpdatedAt(now);
                Capture(wish);
                return Task.CompletedTask;
            }

            public Task DeleteAsync(Guid id)
            {
                if (Load(id) is not { IsDeleted: false } wish)
                    return Task.CompletedTask;
                wish.TouchUpdatedAt(World.Time.GetUtcNow());
                wish.DeletedAt = wish.UpdatedAt;
                Capture(wish);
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
            var member = (CollectionRole role) => new MemberAccess(RoundPerson, role, false, false);

            async Task Create(string name, Form form, CollectionRole role = CollectionRole.Editor, Guid? newId = null)
            {
                var world = new World();
                var service = new WishService(world.Wishes, world.Photos, world.Time);
                var draft = Read<Wish>(Json(form));
                draft.Id = newId ?? Id(301);
                var refused = false;
                if (!HelperSync.MaySend("wishes", Json(draft), member(role)))
                    refused = true;
                else
                    try { await service.SaveAsync(draft); }
                    catch (InvalidOperationException) { refused = true; }
                cases.Add(new Case(name, new
                {
                    action = "create", role = role.ToString(), now = RoundNow, zone = "+01:00",
                    personId = RoundPerson, newIds = new[] { draft.Id }, form
                }, new { refused, result = (object?)null, writes = world.Rows() }));
            }

            async Task Edit(string name, JsonElement row, Form form, CollectionRole role = CollectionRole.Editor)
            {
                var world = new World();
                world.Wishes.Seed(row);
                var service = new WishService(world.Wishes, world.Photos, world.Time);
                var refused = false;
                if (!HelperSync.MaySend("wishes", row, member(role)))
                    refused = true;
                else
                {
                    var draft = Read<Wish>(row);
                    var values = Read<Wish>(Json(form));
                    draft.Genus = values.Genus;
                    draft.Species = values.Species;
                    draft.Cultivar = values.Cultivar;
                    draft.NameQualifier = values.NameQualifier;
                    draft.Priority = values.Priority;
                    draft.NameNote = values.NameNote;
                    draft.Name = values.Name;
                    draft.FoundAt = values.FoundAt;
                    draft.Notes = values.Notes;
                    draft.MostToPay = values.MostToPay;
                    try { await service.SaveAsync(draft); }
                    catch (InvalidOperationException) { refused = true; }
                }
                cases.Add(new Case(name, new
                {
                    action = "edit", role = role.ToString(), now = RoundNow, zone = "+01:00", personId = RoundPerson,
                    wishId = row.GetProperty("id").GetGuid(), stored = new { wishes = new[] { row } }, form
                }, new { refused, result = (object?)null, writes = world.Rows() }));
            }

            async Task Delete(string name, JsonElement wishRow, JsonElement[] photoRows,
                CollectionRole role = CollectionRole.Editor)
            {
                var world = new World();
                world.Wishes.Seed(wishRow);
                foreach (var row in photoRows)
                    world.Photos.Seed(row);
                var service = new WishService(world.Wishes, world.Photos, world.Time);
                var wishId = wishRow.GetProperty("id").GetGuid();
                var refused = false;
                IReadOnlyList<Guid> gone = [];
                if (!HelperSync.MaySend("wishes", wishRow, member(role)))
                    refused = true;
                else
                    gone = await service.DeleteAsync(wishId);
                cases.Add(new Case(name, new
                {
                    action = "delete", role = role.ToString(), now = RoundNow, zone = "+01:00", personId = RoundPerson,
                    wishId, stored = new { wishes = new[] { wishRow }, photos = photoRows }
                }, new
                {
                    refused,
                    result = refused ? null : new { photoIds = gone },
                    writes = world.Rows()
                }));
            }

            async Task MarkGot(string name, JsonElement wishRow, JsonElement[] photoRows, Guid? plantId,
                Guid? propagationId, CollectionRole role = CollectionRole.Editor)
            {
                var world = new World();
                world.Wishes.Seed(wishRow);
                foreach (var row in photoRows)
                    world.Photos.Seed(row);
                var service = new WishService(world.Wishes, world.Photos, world.Time);
                var wishId = wishRow.GetProperty("id").GetGuid();
                var refused = false;
                var marked = false;
                if (!HelperSync.MaySend("wishes", wishRow, member(role)))
                    refused = true;
                else
                    try { marked = await service.MarkGotAsync(wishId, plantId, propagationId); }
                    catch (InvalidOperationException) { refused = true; }
                cases.Add(new Case(name, new
                {
                    action = "markGot", role = role.ToString(), now = RoundNow, zone = "+01:00", personId = RoundPerson,
                    wishId, plantId, propagationId,
                    stored = new { wishes = new[] { wishRow }, photos = photoRows }
                }, new
                {
                    refused,
                    result = refused ? null : new { marked },
                    writes = world.Rows()
                }));
            }

            async Task PutBack(string name, JsonElement wishRow, JsonElement[] photoRows,
                CollectionRole role = CollectionRole.Editor)
            {
                var world = new World();
                world.Wishes.Seed(wishRow);
                foreach (var row in photoRows)
                    world.Photos.Seed(row);
                var service = new WishService(world.Wishes, world.Photos, world.Time);
                var wishId = wishRow.GetProperty("id").GetGuid();
                var refused = false;
                if (!HelperSync.MaySend("wishes", wishRow, member(role)))
                    refused = true;
                else
                    try { await service.PutBackAsync(wishId); }
                    catch (InvalidOperationException) { refused = true; }
                cases.Add(new Case(name, new
                {
                    action = "putBack", role = role.ToString(), now = RoundNow, zone = "+01:00", personId = RoundPerson,
                    wishId, stored = new { wishes = new[] { wishRow }, photos = photoRows }
                }, new { refused, result = (object?)null, writes = world.Rows() }));
            }

            void Display(string name, object row)
            {
                var wish = Read<Wish>(Json(row));
                // Where Core takes the text from a resource, the phone shows its own text instead.
                var shown = wish.BotanicalName ?? (string.IsNullOrWhiteSpace(wish.Name) ? null : wish.Name.Trim());
                cases.Add(new Case(name, new { action = "display", wish = Json(row) },
                    new { displayName = shown, isGot = wish.IsGot }));
            }

            // ---- create ----
            await Create("Create a wish with every field filled in", new Form(
                Genus: "monstera", Species: "Deliciosa", Cultivar: "Thai Constellation", Priority: "MustHave",
                NameNote: "Sumatra EPC 123", Name: "the one", FoundAt: "Plant fair", Notes: "Big leaves",
                MostToPay: 150.5m));
            await Create("Create a wish with only a name", new Form(Name: "that pink syngonium"), newId: Id(302));
            await Create("Create a wish with only a genus", new Form(Genus: "Hoya"), newId: Id(303));
            await Create("Create a wish with no name at all is refused", new Form(), newId: Id(304));
            await Create("Create a wish with a negative price is refused", new Form(Name: "x", MostToPay: -5m), newId: Id(305));
            await Create("Create a wish with a decimal price", new Form(Name: "x", MostToPay: 19.99m), newId: Id(306));
            await Create("Create a wish with a name with spaces around it", new Form(Name: "  Pink one  "), newId: Id(307));
            await Create("Create a wish with an unsure name", new Form(Genus: "Hoya", Species: "carnosa", NameQualifier: "Cf"), newId: Id(308));
            await Create("Create a wish with a lost name and a genus", new Form(Genus: "Hoya", NameQualifier: "Unknown"), newId: Id(309));
            await Create("Create a sp. wish with no genus is refused", new Form(Name: "x", NameQualifier: "Sp"), newId: Id(310));
            await Create("Create a cf. wish with no species is refused", new Form(Genus: "Hoya", NameQualifier: "Cf"), newId: Id(311));
            await Create("A helper cannot create a wish", new Form(Name: "x"), CollectionRole.Helper, Id(312));
            await Create("A viewer cannot create a wish", new Form(Name: "x"), CollectionRole.Viewer, Id(313));

            // ---- edit ----
            await Edit("Edit the notes of a wish keeps what a version doesn't know",
                Json(new { id = Id(320), genus = "Hoya", notes = "old note", createdAt = Before, updatedAt = Before,
                    futureInfo = new { keep = true } }),
                new Form(Genus: "Hoya", Notes: "new note"));
            await Edit("An unknown priority survives an edit of the notes",
                Json(new { id = Id(321), genus = "Hoya", priority = "MustHaveItNow", notes = "old note",
                    createdAt = Before, updatedAt = Before }),
                new Form(Genus: "Hoya", Notes: "new note"));
            await Edit("An edit that changes the name writes the computed names too",
                Json(new { id = Id(322), genus = "Hoya", createdAt = Before, updatedAt = Before }),
                new Form(Genus: "Hoya", Species: "carnosa"));
            await Edit("An edit of an older wish with no creation time gives it one",
                Json(new { id = Id(323), genus = "Hoya", updatedAt = Before }),
                new Form(Genus: "Hoya", Notes: "note"));
            await Edit("A helper cannot edit a wish",
                Json(new { id = Id(324), genus = "Hoya", createdAt = Before, updatedAt = Before }),
                new Form(Genus: "Hoya", Notes: "x"), CollectionRole.Helper);
            await Edit("A viewer cannot edit a wish",
                Json(new { id = Id(325), genus = "Hoya", createdAt = Before, updatedAt = Before }),
                new Form(Genus: "Hoya", Notes: "x"), CollectionRole.Viewer);

            // ---- delete ----
            await Delete("Delete a wish with two photos, one already deleted",
                Json(new { id = Id(330), genus = "Hoya", createdAt = Before, updatedAt = Before }),
                [
                    Json(new { id = Id(401), subjectType = "Wish", subjectId = Id(330), takenAt = RoundNow.AddHours(-2),
                        createdAt = Before, updatedAt = Before }),
                    Json(new { id = Id(402), subjectType = "Wish", subjectId = Id(330), takenAt = RoundNow.AddHours(-1),
                        createdAt = Before, updatedAt = Before, deletedAt = Before })
                ]);
            await Delete("Delete a wish with two live photos, newest first",
                Json(new { id = Id(331), genus = "Hoya", createdAt = Before, updatedAt = Before }),
                [
                    Json(new { id = Id(403), subjectType = "Wish", subjectId = Id(331), takenAt = RoundNow.AddHours(-1),
                        createdAt = Before, updatedAt = Before }),
                    Json(new { id = Id(404), subjectType = "Wish", subjectId = Id(331), takenAt = RoundNow.AddHours(-3),
                        createdAt = Before, updatedAt = Before })
                ]);
            await Delete("Delete a wish with no photos",
                Json(new { id = Id(332), genus = "Hoya", createdAt = Before, updatedAt = Before }), []);
            await Delete("Delete a wish saved a little ahead of the clock moves on by one tick",
                Json(new { id = Id(333), genus = "Hoya", createdAt = Before, updatedAt = RoundNow.AddSeconds(30) }), []);
            await Delete("A helper cannot delete a wish",
                Json(new { id = Id(334), genus = "Hoya", createdAt = Before, updatedAt = Before }), [], CollectionRole.Helper);
            await Delete("A viewer cannot delete a wish",
                Json(new { id = Id(335), genus = "Hoya", createdAt = Before, updatedAt = Before }), [], CollectionRole.Viewer);

            // ---- markGot ----
            await MarkGot("Mark got with a plant moves the photos to it as reference photos",
                Json(new { id = Id(340), genus = "Hoya", createdAt = Before, updatedAt = Before }),
                [
                    Json(new { id = Id(411), subjectType = "Wish", subjectId = Id(340), takenAt = RoundNow.AddHours(-1),
                        isReference = false, createdAt = Before, updatedAt = Before })
                ], Id(501), null);
            await MarkGot("Mark got with a propagation moves the photos to it",
                Json(new { id = Id(341), genus = "Hoya", createdAt = Before, updatedAt = Before }),
                [
                    Json(new { id = Id(412), subjectType = "Wish", subjectId = Id(341), takenAt = RoundNow.AddHours(-1),
                        createdAt = Before, updatedAt = Before })
                ], null, Id(502));
            await MarkGot("Mark got with neither leaves the photos where they are",
                Json(new { id = Id(342), genus = "Hoya", createdAt = Before, updatedAt = Before }),
                [
                    Json(new { id = Id(413), subjectType = "Wish", subjectId = Id(342), takenAt = RoundNow.AddHours(-1),
                        createdAt = Before, updatedAt = Before })
                ], null, null);
            await MarkGot("Mark got on a wish already got gives no writes",
                Json(new { id = Id(343), genus = "Hoya", gotOn = RoundDay.AddDays(-2), plantId = Id(501),
                    createdAt = Before, updatedAt = Before }), [], Id(501), null);
            await MarkGot("Mark got twice keeps the first plant",
                Json(new { id = Id(344), genus = "Hoya", gotOn = RoundDay.AddDays(-2), plantId = Id(501),
                    createdAt = Before, updatedAt = Before }), [], Id(503), null);
            await MarkGot("Mark got on a deleted wish gives no writes",
                Json(new { id = Id(345), genus = "Hoya", createdAt = Before, updatedAt = Before, deletedAt = Before }),
                [], Id(501), null);
            await MarkGot("A helper cannot mark got",
                Json(new { id = Id(346), genus = "Hoya", createdAt = Before, updatedAt = Before }), [], Id(501), null,
                CollectionRole.Helper);
            await MarkGot("A viewer cannot mark got",
                Json(new { id = Id(347), genus = "Hoya", createdAt = Before, updatedAt = Before }), [], Id(501), null,
                CollectionRole.Viewer);

            // ---- putBack ----
            await PutBack("Put back a got wish clears what it became and leaves the photos",
                Json(new { id = Id(350), genus = "Hoya", gotOn = RoundDay.AddDays(-2), plantId = Id(501),
                    createdAt = Before, updatedAt = Before }),
                [
                    Json(new { id = Id(421), subjectType = "Plant", subjectId = Id(501), takenAt = RoundNow.AddHours(-1),
                        isReference = true, createdAt = Before, updatedAt = Before })
                ]);
            await PutBack("Put back a wish got as a cutting clears the propagation",
                Json(new { id = Id(351), genus = "Hoya", gotOn = RoundDay.AddDays(-2), propagationId = Id(502),
                    createdAt = Before, updatedAt = Before }), []);
            await PutBack("Put back an open wish writes nothing",
                Json(new { id = Id(352), genus = "Hoya", createdAt = Before, updatedAt = Before }), []);
            await PutBack("Put back a deleted wish writes nothing",
                Json(new { id = Id(353), genus = "Hoya", gotOn = RoundDay.AddDays(-2), createdAt = Before,
                    updatedAt = Before, deletedAt = Before }), []);
            await PutBack("A helper cannot put back",
                Json(new { id = Id(354), genus = "Hoya", gotOn = RoundDay.AddDays(-2), createdAt = Before, updatedAt = Before }),
                [], CollectionRole.Helper);
            await PutBack("A viewer cannot put back",
                Json(new { id = Id(355), genus = "Hoya", gotOn = RoundDay.AddDays(-2), createdAt = Before, updatedAt = Before }),
                [], CollectionRole.Viewer);

            // ---- display ----
            Display("Display a botanical name", new { id = Id(360), genus = "monstera", species = "Deliciosa", cultivar = "Thai Constellation" });
            Display("Display an own name with spaces around it", new { id = Id(361), name = "  Pink one  " });
            Display("Display only a genus", new { id = Id(362), genus = "Hoya" });
            Display("Display a lost name with no name gives no text", new { id = Id(363), nameQualifier = "Unknown" });
            Display("Display nothing at all gives no text", new { id = Id(364) });
            Display("Display an unsure name with cf.", new { id = Id(365), genus = "Hoya", species = "carnosa", nameQualifier = "Cf" });
            Display("Display an unsure name with aff.", new { id = Id(366), genus = "Hoya", species = "carnosa", nameQualifier = "Aff" });
            Display("Display sp. with a locality note", new { id = Id(367), genus = "Hoya", nameQualifier = "Sp", nameNote = "Sumatra EPC 123" });
            Display("Display a cultivar with the quotes typed in", new { id = Id(368), genus = "Hoya", cultivar = "'Krimson Queen'" });
            Display("Display a got wish", new { id = Id(369), genus = "Hoya", gotOn = RoundDay.AddDays(-1) });

            Check("wish-writes.json",
                "Synthetic wishes and their photos. create and edit save the form's ten fields as the page leaves them, " +
                "delete soft-deletes the wish's live photos newest first and then the wish, markGot moves a wish to Got " +
                "with a plant id, a propagation id or neither and moves its photos as reference photos, putBack returns " +
                "it to the open wishes, and display gives the display name, null where Core takes the text from a " +
                "resource, and whether it is got. Writes are in service order; an edit is the stored record with the " +
                "fields the save changed, so fields and values a version doesn't know stay.",
                cases);
        }
    }
}
