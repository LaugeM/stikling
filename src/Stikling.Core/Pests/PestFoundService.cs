using Stikling.Core.Edits;
using Stikling.Core.Models;
using Stikling.Core.Timeline;

namespace Stikling.Core.Pests;

/// <summary>The plants that get a line on their history after a case was saved, and the ones whose line comes off.</summary>
public sealed record FoundLines(PestCase Case, DateOnly Day, Queue<Guid> Added, Queue<Guid> Removed);

/// <summary>
/// Marking the plants a pest was seen on. It is the only place that changes
/// <see cref="PestCase.FoundOnPlantIds"/>, so the line each marked plant has on its history always
/// matches the case. Deleting or resolving a case leaves the lines, since the pest was found there.
/// </summary>
public sealed class PestFoundService(IPestCaseRepository cases, ITimelineRepository timeline, TimeProvider time)
{
    /// <summary>
    /// Marks the pest as seen on a plant and writes it on the plant's history. Marking twice does
    /// nothing. On a case on picked plants the plant joins the case, and on a case being watched
    /// the case goes back to treating (pass the case's <paramref name="treatments"/> so a plan is handled right).
    /// The <paramref name="english"/> label turns the pest into its English name for the text saved with the line.
    /// </summary>
    public Task MarkAsync(
        PestCase item, Plant plant, DateOnly on, IEnumerable<PestTreatment>? treatments = null, Func<Enum, string>? english = null) =>
        RecordChanges.ChangeAsync(item, cases.GetWithDeletedAsync, async (_, record) =>
        {
            // The case first, so a save that fails leaves no line, and trying again writes only one
            await cases.SaveAsync(record);
            await PartlySavedException.AfterSaveAsync(() => AddLine(record, plant.Id, on, english));
        }, c =>
        {
            if (c.FoundOnPlantIds.Contains(plant.Id))
                return false;
            c.FoundOnPlantIds.Add(plant.Id);
            if (c.Scope == PestScope.PickedPlants && !c.PlantIds.Contains(plant.Id))
                c.PlantIds.Add(plant.Id);
            Resume(c, treatments);
            return true;
        });

    /// <summary>Takes the mark off a plant and the line it wrote on the plant's history.</summary>
    public async Task UnmarkAsync(PestCase item, Guid plantId)
    {
        // The line is looked for even when the mark is off already, since it can have been left behind
        if (await cases.ChangeAsync(item, c =>
        {
            c.FoundOnPlantIds.Remove(plantId);
            return true;
        }))
            await TakeOffLine(item, plantId);
    }

    /// <summary>
    /// Puts a case being watched back to treating, as when pests are found again. Does nothing for
    /// a case in any other state. Saves the case.
    /// </summary>
    public Task ResumeAsync(PestCase item, IEnumerable<PestTreatment>? treatments = null) =>
        cases.ChangeAsync(item, c => Resume(c, treatments));

    /// <summary>
    /// Saves a case from the form and marks or unmarks the difference between the plants it had
    /// found before and <see cref="PestCase.FoundOnPlantIds"/> now. On picked plants a plant taken
    /// out of the case is unmarked too, so what was seen is always inside the case. The lines are
    /// dated the day the case started when it is new, and today otherwise.
    /// </summary>
    public async Task SaveAsync(
        PestCase item, IReadOnlyCollection<Guid> foundBefore, IReadOnlyList<Plant> plants, Func<Enum, string>? english = null) =>
        await WriteLinesAsync(await SaveCaseAsync(item, foundBefore, plants), english);

    /// <summary>Saves a new case. The lines the plants get come back, for <see cref="WriteLinesAsync"/> to write.</summary>
    public Task<FoundLines> SaveNewAsync(PestCase item, IReadOnlyList<Plant> plants) => SaveCaseAsync(item, [], plants);

    /// <summary>
    /// Saves the form of a case that is stored, unless it has to ask first because the case was changed or deleted
    /// elsewhere. A new status counts from the one the case has now. The lines the plants get come back, for
    /// <see cref="WriteLinesAsync"/> to write, so a line that fails doesn't look like a case that wasn't saved.
    /// </summary>
    /// <param name="first">Runs before each write on the case about to be written, to store a room that was typed.</param>
    public async Task<(EditOutcome Outcome, FoundLines? Lines)> SaveAsync(
        PestCase item, RecordEdit<PestCase> edit, PestCaseStatus statusBefore, IReadOnlyCollection<Guid> foundBefore,
        IReadOnlyList<Plant> plants, IReadOnlyList<PestTreatment> treatments, Func<PestCase, Task> first)
    {
        FoundLines? lines = null;
        var outcome = await edit.SaveAsync(item, cases.GetWithDeletedAsync, async (before, record) =>
        {
            await first(record);
            PestService.StatusChanged(record, before?.Status ?? statusBefore, time.Today(), treatments);
            lines = await SaveCaseAsync(record, before?.FoundOnPlantIds ?? foundBefore, plants);
        }, c => c.Validate(time.Today()));
        return (outcome, lines);
    }

    /// <summary>Writes and takes off the lines a save came to. Safe to run again after one failed.</summary>
    public async Task WriteLinesAsync(FoundLines lines, Func<Enum, string>? english = null)
    {
        while (lines.Added.TryPeek(out var id))
        {
            await AddLine(lines.Case, id, lines.Day, english);
            lines.Added.Dequeue();
        }
        while (lines.Removed.TryPeek(out var id))
        {
            await TakeOffLine(lines.Case, id);
            lines.Removed.Dequeue();
        }
    }

    private async Task<FoundLines> SaveCaseAsync(PestCase item, IReadOnlyCollection<Guid> foundBefore, IReadOnlyList<Plant> plants)
    {
        var isNew = await cases.GetWithDeletedAsync(item.Id) is null;
        var day = isNew ? item.StartedOn : time.Today();
        var known = plants.Where(p => !p.IsDeleted).Select(p => p.Id).ToHashSet();

        var wanted = item.FoundOnPlantIds
            .Where(id => item.Scope != PestScope.PickedPlants || item.PlantIds.Contains(id))
            .Where(id => known.Contains(id) || foundBefore.Contains(id))
            .Distinct().ToList();
        item.FoundOnPlantIds = wanted;

        await cases.SaveAsync(item);

        return new FoundLines(item, day,
            new(wanted.Where(id => !foundBefore.Contains(id))), new(foundBefore.Where(id => !wanted.Contains(id)).Distinct()));
    }

    private bool Resume(PestCase item, IEnumerable<PestTreatment>? treatments) =>
        PestService.TreatAgain(item, time.Today(), treatments);

    private async Task AddLine(PestCase item, Guid plantId, DateOnly day, Func<Enum, string>? english)
    {
        var entry = new TimelineEntry
        {
            SubjectType = SubjectType.Plant,
            SubjectId = plantId,
            Kind = TimelineKind.Change,
            Event = TimelineEvent.Pest,
            PestCaseId = item.Id,
            OccurredAt = time.MomentOn(day)
        };
        HistoryText.Set(entry, [HistoryText.Line("PestFound", HistoryArg.Of(item.Pest))], english ?? (e => e.ToString()));
        await timeline.AddAsync(entry);
    }

    /// <summary>A line with photos stays on the history as a plain photo entry, the way a problem's does.</summary>
    private async Task TakeOffLine(PestCase item, Guid plantId)
    {
        var lines = (await timeline.GetForAsync(plantId))
            .Where(e => !e.IsDeleted && e.PestCaseId == item.Id && e.Event == TimelineEvent.Pest && e.PestTreatmentId is null)
            .ToList();

        foreach (var entry in lines)
        {
            if (entry.PhotoIds.Count > 0)
            {
                entry.Kind = TimelineKind.Photo;
                entry.Event = null;
                entry.Text = null;
                entry.Lines = null;
                entry.PestCaseId = null;
                await timeline.UpdateAsync(entry);
            }
            else
            {
                await timeline.DeleteAsync(entry.Id);
            }
        }
    }
}
