using System.ComponentModel;
using ModelContextProtocol.Server;
using Stikling.Api.Sync;
using Stikling.Core.Mcp;
using Stikling.Core.Models;

namespace Stikling.Api.Mcp;

/// <summary>
/// What ChatGPT or Claude can ask Stikling. Each tool starts by finding who is calling and reading their
/// collection, and answers with the reason as a sentence when that fails.
/// </summary>
[McpServerToolType]
public sealed class StiklingTools
{
    private const string NoAccess = "Stikling can't read this collection.";

    [McpServerTool(Name = "find_plant", ReadOnly = true, Destructive = false, Idempotent = true, OpenWorld = false)]
    [Description("Finds plants in the person's Stikling collection by name, nickname, genus, species, place or collection number. "
        + "Returns up to 5 candidates with their id, name, place and collection number, and how many plants matched in all. "
        + "If more than one plant matches, or the match is not exact, ask the person which plant they mean. Never guess.")]
    public static async Task<object> FindPlant(
        McpGrants grants,
        CollectionWriter writer,
        [Description("What the person called the plant, such as a name, a nickname, a place or a collection number like #12.")] string query)
    {
        var (caller, problem) = await grants.FindAsync();
        if (caller is null)
            return problem!;
        if (await writer.ReadAsync(caller.CollectionId, caller.PersonId, caller.Time) is not { } records)
            return NoAccess;

        var plants = await records.Plants.GetAllAsync();
        var places = await records.Places.GetPlacesAsync();
        var matches = PlantFinder.Find(query, plants, places);
        return new
        {
            candidates = matches.Candidates.Select(c => new { id = c.Id, name = c.Name, place = c.Place, number = c.Number }),
            total = matches.Total,
        };
    }

    [McpServerTool(Name = "recent_care", ReadOnly = true, Destructive = false, Idempotent = true, OpenWorld = false)]
    [Description("Lists the care a plant has had in the last days, newest first, at most 30 entries: the date, what was done, "
        + "an amount or moisture meter reading when there is one, and the note. Use find_plant first to get the plant's id.")]
    public static async Task<object> RecentCareFor(
        McpGrants grants,
        CollectionWriter writer,
        [Description("The id of the plant, from find_plant.")] Guid plantId,
        [Description("How many days back to look, counting today. 14 if left out, at most 60.")] int days = RecentCare.DefaultDays)
    {
        var (caller, problem) = await grants.FindAsync();
        if (caller is null)
            return problem!;
        if (await writer.ReadAsync(caller.CollectionId, caller.PersonId, caller.Time) is not { } records)
            return NoAccess;

        if (await records.Plants.GetAsync(plantId) is not { InCollection: true, IsDeleted: false } plant)
            return "There is no plant with that id in this collection. Use find_plant to look it up.";

        var shown = Math.Clamp(days, 1, RecentCare.MaxDays);
        var result = RecentCare.For(await records.CareLogs.GetAllAsync(), plant.Id, caller.Time.Today(), shown);
        return new
        {
            plant = plant.DisplayName,
            days = shown,
            entries = result.Entries.Select(e => new
            {
                date = e.Date.ToString("yyyy-MM-dd"),
                kind = e.Kind,
                amount = e.Amount,
                moisture = e.Moisture,
                reservoirLevel = e.ReservoirLevel,
                note = e.Note,
            }),
            total = result.Total,
        };
    }
}
