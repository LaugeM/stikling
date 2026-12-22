using Stikling.Core.Models;
using Stikling.Core.People;
using Stikling.Core.Plants;
using Stikling.Core.Timeline;

namespace Stikling.Core.Tests.GoldenVectors;

public partial class GoldenVectors
{
    [Fact]
    public async Task Creating_or_editing_a_simple_plant_writes_the_same_history_as_the_plant_form()
    {
        var cases = new List<Case>();
        var unknown = new { next = new[] { new { colour = "ochre", hidden = true } } };
        string? PlaceName(Guid id) => id == Id(2) ? "West room" : id == Id(3) ? "East room" : id == Id(4) ? "I" : id == Id(5) ? "\u0131" : id == Id(6) ? "WEST ROOM" : null;

        async Task Run(string label, bool create, string? name, Guid? oldPlace, Guid? newPlace,
            CollectionRole role = CollectionRole.Editor, bool deleted = false, DateTimeOffset? previous = null, bool unstamped = false)
        {
            var id = Id(80);
            var prior = Read<Plant>(Json(new { id, nickname = "Old name", placeId = oldPlace,
                createdAt = unstamped ? default : Now, updatedAt = previous ?? Now, deletedAt = deleted ? Now : (DateTimeOffset?)null, future = unknown }));
            var stored = Json(new { plants = create ? Array.Empty<Plant>() : new[] { prior } });
            var world = new RoundWorld(Id(7), [Id(81)], stored);
            var service = new PlantService(world.Plants, world.Timeline, world.Time);
            var draft = create ? Read<Plant>(Json(new { id, future = unknown })) : Read<Plant>(Json(prior));
            draft.Nickname = name;
            draft.PlaceId = newPlace;
            string? refused = null;
            if (!HelperSync.MaySend("plants", Json(draft), new MemberAccess(Id(7), role, false, false)))
                refused = "role";
            else if (!create && await world.Plants.GetAsync(id) is null)
                refused = "deleted";
            else if (draft.Validate(DateOnly.FromDateTime(RoundNow.UtcDateTime)).Count > 0)
                refused = "name";
            else if (create)
                await service.CreateAsync(draft);
            else
                await service.UpdateAsync(prior, draft, e => e.ToString(), placeName: PlaceName);
            cases.Add(new(label, new { action = create ? "create" : "edit", role = role.ToString(), id,
                before = create ? null : (object)prior, future = unknown, name, newPlace,
                now = RoundNow, createdBy = Id(7), timelineId = Id(81) },
                new { refused, plants = world.Plants.Written, timeline = world.Timeline.Written }));
        }

        await Run("Create a plant with a nickname.", true, "  Birch  ", null, null);
        await Run("Create a plant in a room.", true, "Fern", null, Id(2));
        await Run("Refuse to create an unnamed plant.", true, "  ", null, null);
        await Run("Rename without adding a history entry.", false, "New name", Id(2), Id(2));
        await Run("Move between named places and record the move.", false, "Old name", Id(2), Id(3));
        await Run("Move from an unnamed place to a named room.", false, "Old name", Id(8), Id(2));
        await Run("Remove a named location.", false, "Old name", Id(2), null);
        await Run("Remove a location whose name cannot be resolved.", false, "Old name", Id(8), null);
        await Run("Do not edit a deleted plant.", false, "New name", null, null, deleted: true);
        await Run("Refuse to erase the last available name.", false, null, null, null);
        await Run("Refuse a nickname made only of NEL.", true, "\u0085", null, null);
        await Run("A file separator is not white space.", true, "\u001C", null, null);
        await Run("Moving between rooms whose names differ only in case adds no history.", false, "Old name", Id(2), Id(6));
        await Run("A dotless i is another room than I.", false, "Old name", Id(4), Id(5));
        await Run("A plant saved a little ahead of the clock moves on by one tick and keeps its offset.", false, "New name", null, null,
            previous: new DateTimeOffset(RoundNow.UtcDateTime).AddSeconds(30).ToOffset(TimeSpan.FromHours(2)));
        await Run("A plant saved far ahead of the clock gets the clock.", false, "New name", null, null, previous: RoundNow.AddDays(2));
        await Run("An older plant without a creation time gets one.", false, "New name", null, null, previous: RoundNow.AddDays(-2), unstamped: true);
        foreach (var role in new[] { CollectionRole.Helper, CollectionRole.Viewer })
        {
            await Run($"A {role} cannot create a plant.", true, "Fern", null, null, role);
            await Run($"A {role} cannot edit a plant.", false, "Fern", null, null, role);
        }
        Check("plant-form-basic.json", "New nickname-only plants and basic field edits without photos or grow lights.", cases);
    }
}
