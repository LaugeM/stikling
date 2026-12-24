using System.ComponentModel;
using ModelContextProtocol.Server;
using Stikling.Api.Collections;
using Stikling.Api.Sync;
using Stikling.Core.Care;
using Stikling.Core.Mcp;
using Stikling.Core.Models;
using Stikling.Core.Sync;
using Stikling.Core.Today;

namespace Stikling.Api.Mcp;

/// <summary>
/// What ChatGPT or Claude can ask Stikling. Each tool starts by finding who is calling and reading their
/// collection, and answers with the reason as a sentence when that fails.
/// </summary>
[McpServerToolType]
public sealed class StiklingTools
{
    private const string NoAccess = "Stikling can't read this collection.";
    private const string NoWriteAccess = "Stikling can't add to this collection with this account.";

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
        var ownKinds = CareLabels.Names(await records.OwnCareKinds.GetStoredAsync());
        var result = RecentCare.For(await records.CareLogs.GetAllAsync(), plant.Id, caller.Time.Today(), shown, ownKinds);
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

    [McpServerTool(Name = "log_care", ReadOnly = false, Destructive = false, Idempotent = false, OpenWorld = false)]
    [Description("Logs that a plant was watered today, or a moisture meter reading taken today, in the person's Stikling collection. "
        + "One plant per call. Use find_plant first to get the plant's id, and ask the person when it isn't clear which plant they mean. "
        + "It never logs fertiliser: when the answer says the plant usually gets a feed with its watering, ask the person whether it was fed, "
        + "and tell them to log the feed in the Stikling app. Tell the person what the answer says was saved.")]
    public static async Task<object> LogCare(
        McpGrants grants,
        McpReceipts receipts,
        CollectionWriter writer,
        [Description("The id of the plant, from find_plant.")] Guid plantId,
        [Description("watered, or moisture for a moisture meter reading.")] string kind,
        [Description("The meter reading, a whole number from 0 (dry) to 10 (wet). Only with kind moisture.")] int? moisture = null,
        [Description("A short note on the entry, if the person gave one.")] string? note = null,
        [Description("Only true when the person confirms the same thing really happened twice within a couple of minutes.")] bool again = false)
    {
        var (caller, problem) = await grants.FindForWritingAsync();
        if (caller is null)
            return problem!;

        var careKind = kind?.Trim().ToLowerInvariant() switch
        {
            "watered" => CareKind.Watered,
            "moisture" => CareKind.MoistureReading,
            _ => (CareKind?)null,
        };
        if (careKind is not { } logged)
            return "kind has to be watered or moisture.";
        if (logged == CareKind.Watered && moisture is not null)
            return "A moisture reading goes with kind moisture, not with watered.";
        if (logged == CareKind.MoistureReading && moisture is not (>= 0 and <= 10))
            return "Give the moisture reading as a whole number from 0 to 10.";

        var cleanNote = string.IsNullOrWhiteSpace(note) ? null : note.Trim();
        const string tool = "log_care";
        var hash = McpReceipts.Hash(tool, new { plantId, kind = logged.ToString(), moisture, note = cleanNote?.ToLowerInvariant() });

        try
        {
            var result = await writer.WriteAsync<object>(caller.CollectionId, caller.PersonId, CollectionRight.Edit, caller.Time, async records =>
            {
                if (await receipts.ProblemAsync(caller, tool, hash, again) is { } refused)
                    return refused;
                if (await records.Plants.GetAsync(plantId) is not { InCollection: true, IsDeleted: false } plant)
                    return SprayAnswers.NoSuchPlant;

                var care = new CareService(records.CareLogs, records.Timeline, records.Plants, records.Feeds, records.Products,
                    records.OwnCareKinds, records.Time);
                Feed? usualFeed = null;
                if (logged == CareKind.Watered)
                {
                    // Before saving, since saving changes what is due
                    usualFeed = await care.FeedDueWithWateringAsync(plantId);
                    // Never care.LogAsync here: it adds a Fertilised entry of its own
                    await care.LogWateringsAsync([new PassWatering(plantId, CareKind.Watered, null, cleanNote)], k => k.ToString());
                }
                else
                {
                    var entry = care.Start(plantId, CareKind.MoistureReading);
                    entry.Moisture = moisture;
                    entry.Notes = cleanNote;
                    await care.LogAsync(entry, k => k.ToString());
                }
                receipts.Add(caller, tool, hash, records.Written);

                var name = plant.DisplayName;
                var feedName = usualFeed is null ? null : string.IsNullOrWhiteSpace(usualFeed.Name) ? "its feed" : usualFeed.Name.Trim();
                var message = logged == CareKind.Watered
                    ? $"Saved: watered {name} today."
                    : $"Saved: moisture reading {moisture} for {name} today.";
                if (feedName is not null)
                    message += $" {name} usually gets {feedName} with its watering, and this was saved without it. Ask whether it was fed; the feed is logged in the Stikling app.";
                return (object)new
                {
                    saved = logged == CareKind.Watered ? "watered" : "moisture",
                    plant = name,
                    date = records.Time.Today().ToString("yyyy-MM-dd"),
                    moisture,
                    note = cleanNote,
                    usualFeed = feedName,
                    message,
                };
            });
            return result.Allowed ? result.Value! : NoWriteAccess;
        }
        catch (InvalidOperationException e)
        {
            return $"Stikling couldn't save this: {e.Message}";
        }
    }

    [McpServerTool(Name = "log_pest_treatment", ReadOnly = false, Destructive = false, Idempotent = false, OpenWorld = false)]
    [Description("Logs that one or more plants were sprayed or treated against pests today, on the open pest case that covers them in the person's Stikling collection. "
        + "Use find_plant first to get the plants' ids. Never guess what was used or which pest: when the answer asks something, ask the person and call again with the answer. "
        + "When it says nothing was saved, tell the person why. Tell the person what the answer says was saved, including the plan step.")]
    public static async Task<object> LogPestTreatment(
        McpGrants grants,
        McpReceipts receipts,
        CollectionWriter writer,
        [Description("The ids of the plants that were sprayed, from find_plant.")] Guid[] plantIds,
        [Description("The id of the pest case, when the answer listed more than one to pick from.")] Guid? caseId = null,
        [Description("Only when the answer asks which pest: one of SpiderMites, Thrips, FungusGnats, Mealybugs, Scale, Aphids, Whitefly or Other. This opens a new pest case for the plants.")] string? pest = null,
        [Description("What was sprayed or used, in the person's words. Required unless asPlanned is true.")] string? used = null,
        [Description("True only when the person confirmed they used what the plan step says.")] bool asPlanned = false,
        [Description("True when the person says this was an extra treatment outside the plan.")] bool extra = false,
        [Description("Days to wait before eating from the plant, if the person said so.")] int? daysBeforeEating = null,
        [Description("A short note, if the person gave one.")] string? notes = null,
        [Description("Only true when the person confirms the same thing really happened twice within a couple of minutes.")] bool again = false)
    {
        var (caller, problem) = await grants.FindForWritingAsync();
        if (caller is null)
            return problem!;

        Pest? parsedPest = null;
        if (!string.IsNullOrWhiteSpace(pest))
        {
            var name = pest.Trim();
            if (!Enum.TryParse<Pest>(name, ignoreCase: true, out var found) || !string.Equals(found.ToString(), name, StringComparison.OrdinalIgnoreCase))
                return "pest has to be one of SpiderMites, Thrips, FungusGnats, Mealybugs, Scale, Aphids, Whitefly or Other.";
            parsedPest = found;
        }
        if (daysBeforeEating < 0)
            return "daysBeforeEating can't be below 0.";

        var ids = (plantIds ?? []).Distinct().Order().ToList();
        var cleanUsed = string.IsNullOrWhiteSpace(used) ? null : used.Trim();
        var cleanNotes = string.IsNullOrWhiteSpace(notes) ? null : notes.Trim();
        const string tool = "log_pest_treatment";
        var hash = McpReceipts.Hash(tool, new
        {
            plantIds = ids,
            caseId,
            pest = parsedPest?.ToString(),
            used = cleanUsed?.ToLowerInvariant(),
            asPlanned,
            extra,
            daysBeforeEating,
            notes = cleanNotes?.ToLowerInvariant(),
        });

        try
        {
            var result = await writer.WriteAsync<object>(caller.CollectionId, caller.PersonId, CollectionRight.Edit, caller.Time, async records =>
            {
                if (await receipts.ProblemAsync(caller, tool, hash, again) is { } refused)
                    return refused;

                var today = records.Time.Today();
                var plants = (await records.Plants.GetAllAsync()).Where(p => p is { InCollection: true, IsDeleted: false }).ToList();
                var cases = await records.PestCases.GetAllAsync();
                var outcome = SprayDraft.Build(
                    new SprayRequest(ids, caseId, parsedPest, cleanUsed, asPlanned, extra, daysBeforeEating, cleanNotes),
                    plants,
                    cases,
                    await records.PestTreatments.GetAllAsync(),
                    await records.TreatmentRecipes.GetAllAsync(),
                    await records.Places.GetPlacesAsync(),
                    today,
                    PutOffs.From(await records.AllAsync(RecordKinds.PutOffs), today));
                if (outcome.Stop is not null)
                    return SprayAnswers.Stopped(outcome);

                if (outcome.NewCase is { } newCase)
                    await records.PestCases.SaveAsync(newCase);
                await records.PestTreatments.SaveAsync(outcome.Treatment!);
                receipts.Add(caller, tool, hash, records.Written);

                var pestCase = outcome.NewCase ?? cases.First(c => c.Id == outcome.Treatment!.CaseId);
                var sprayed = ids.Select(id => plants.First(p => p.Id == id)).ToList();
                return SprayAnswers.Saved(outcome, pestCase, sprayed, today);
            });
            return result.Allowed ? result.Value! : NoWriteAccess;
        }
        catch (InvalidOperationException e)
        {
            return $"Stikling couldn't save this: {e.Message}";
        }
    }
}
