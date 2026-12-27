using System.Text.Json;
using Stikling.Core.Models;
using Stikling.Core.People;
using Stikling.Core.Rooms;

namespace Stikling.Core.Tests.GoldenVectors;

public partial class GoldenVectors
{
    [Fact]
    public async Task The_plant_form_resolves_and_adds_places_as_the_web_does()
    {
        var cases = new List<Case>();
        var room = Json(new { id = Id(22), name = "Synthetic room", future = new { child = new[] { 4, 2 } } });
        var spot = Json(new { id = Id(23), name = "Shelf", roomId = Id(22), future = "unchanged" });
        var left = Json(new { id = Id(24), name = "Old room", leftOn = "2024-02-01" });
        var deleted = Json(new { id = Id(25), name = "Lost room", deletedAt = Now });
        var merged = Json(new { id = Id(26), name = "Former room", deletedAt = Now, mergedIntoId = Id(22) });
        async Task Run(string label, string action, string? name, Guid? parent = null, Guid? current = null,
            CollectionRole role = CollectionRole.Editor, DateTimeOffset? at = null)
        {
            var stored = new[] { room, spot, left, deleted, merged, Json(new { id = Id(27), name = "I" }) };
            var repo = new PlantFormSupport.PlacesStore(stored, at ?? Now);
            var service = new RoomService(repo, new FakePlantRepository(), new FakePropagationRepository());
            Guid? result = null;
            bool? existed = null;
            string? refused = null;
            try
            {
                if (!HelperSync.MaySend("places", Json(new { }), new MemberAccess(Id(7), role, false, false)))
                    refused = "role";
                else if (action == "add")
                {
                    var found = await service.AddPlaceAsync(name, parent);
                    result = found.Place.Id;
                    existed = found.Existed;
                }
                else
                    result = repo.IdFor(await service.PlaceIdAsync(name, current));
            }
            catch (ArgumentException e) { refused = e.ParamName; }
            cases.Add(new(label, new { action, name, parent, current, role = role.ToString(), now = at ?? Now,
                newIds = new[] { Id(81), Id(82) }, stored }, new { result, existed, refused, writes = repo.Writes }));
        }
        await Run("Add a new room.", "add", " Kitchen ");
        await Run("Reuse a room with a matching name.", "add", " synthetic ROOM ");
        await Run("Reuse a spot in a room.", "add", "Shelf", Id(22));
        await Run("Add a spot through a merged room id.", "add", " Near / the lamp ", Id(26));
        await Run("Do not add a spot to a deleted room.", "add", "Shelf", Id(25));
        await Run("A room may not contain a slash.", "add", "One / two");
        await Run("Reject a blank spot.", "add", "/ /", Id(22));
        await Run("Resolve a new room and a nested spot.", "resolve", " /  New  / high // shelf /");
        await Run("Resolve an existing spot without saving its room.", "resolve", "Synthetic room / shelf");
        await Run("Keep the old room when its name is unchanged.", "resolve", "old room", current: Id(24));
        await Run("Do not reuse a left-behind room for a different plant.", "resolve", "old room");
        await Run("No place is selected for blank text.", "resolve", " /  / ");
        await Run("Dotless i is a distinct room.", "add", "\u0131", at: Now.AddTicks(-1234567));
        await Run("NEL around a name is trimmed.", "add", "\u0085Bathroom\u0085", at: Now.AddTicks(-7));
        await Run("A file separator is not white space, so the room is a new one.", "add", "\u001CI");
        foreach (var role in new[] { CollectionRole.Helper, CollectionRole.Viewer })
        {
            await Run($"A {role} cannot add a room.", "add", "Test room", role: role);
            await Run($"A {role} cannot place a plant.", "resolve", "Test room", role: role);
        }
        Check("plant-form-places.json", "Plant form room and spot actions, with deterministic local ids and timestamps.", cases);
    }

    private static class PlantFormSupport
    {
        internal sealed class PlacesStore(IEnumerable<JsonElement> rows, DateTimeOffset at) : IPlaceRepository
        {
            readonly List<Place> places = rows.Select(Read<Place>).ToList();
            readonly Dictionary<Guid, Guid> fixedIds = [];
            public List<JsonElement> Writes { get; } = [];
            // The service makes its own ids, so each is swapped for one the Android test can be given
            public Guid? IdFor(Guid? made) => made is { } id ? fixedIds.GetValueOrDefault(id, id) : null;
            public Task<Places> GetPlacesAsync() => Task.FromResult(new Places(places.Where(p => !p.IsDeleted || p.MergedIntoId != null)));
            public Task SaveAsync(Place place)
            {
                Assert.Empty(place.Validate());
                fixedIds[place.Id] = Id(81 + Writes.Count);
                place.Id = fixedIds[place.Id];
                place.RoomId = IdFor(place.RoomId);
                place.CreatedAt = at;
                place.TouchUpdatedAt(at);
                places.Add(place);
                Writes.Add(Json(place));
                return Task.CompletedTask;
            }
            public Task DeleteAsync(Guid id) => throw new NotSupportedException();
        }
    }
}
