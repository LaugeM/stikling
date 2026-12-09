using Stikling.Core.Models;

namespace Stikling.Core.Measurements;

/// <summary>What a marker on a growth curve stands for.</summary>
public enum CurveEventKind
{
    Repotted,
    Moved,
    Fed,
    Treated
}

/// <summary>Something that happened to a plant on a day: a repot, a move, a feed or a pest treatment, and the history entry it has when there is one.</summary>
public sealed record CurveEvent(DateOnly Day, CurveEventKind Kind, Guid? EntryId);

/// <summary>
/// The events of a plant's history that can be drawn as markers on its growth curves: repots, moves,
/// feeds and pest treatments. Nothing is stored for them; they are read from the care log, the history
/// and the pest treatments.
/// </summary>
public static class CurveEvents
{
    /// <summary>
    /// The plant's events, oldest first, by day and then kind. Deleted records are left out, and so is
    /// anything belonging to another plant.
    /// </summary>
    public static IReadOnlyList<CurveEvent> Of(
        Guid plantId, IEnumerable<CareLog> care, IEnumerable<TimelineEntry> timeline,
        IEnumerable<PestTreatment> treatments, Func<DateTimeOffset, DateOnly> localDay)
    {
        var entries = timeline
            .Where(e => !e.IsDeleted && e.SubjectType == SubjectType.Plant && e.SubjectId == plantId)
            .ToList();
        var events = new List<CurveEvent>();

        foreach (var log in care.Where(c => !c.IsDeleted && c.PlantId == plantId))
        {
            if (log.Kind == CareKind.Repotted)
            {
                // The line the app wrote for the repot, which is always saved in English
                var entryId = entries
                    .Where(e => e.Kind == TimelineKind.Change && localDay(e.OccurredAt) == log.OccurredOn
                        && Lines(e).Any(l => l.StartsWith("Repotted", StringComparison.Ordinal)))
                    .OrderByDescending(e => e.OccurredAt)
                    .FirstOrDefault()?.Id;
                events.Add(new(log.OccurredOn, CurveEventKind.Repotted, entryId));
            }
            else if (log.Kind == CareKind.Fertilised)
            {
                events.Add(new(log.OccurredOn, CurveEventKind.Fed, null));
            }
        }

        foreach (var entry in entries.Where(e => e.Kind == TimelineKind.Change
            && Lines(e).Any(l => l.StartsWith("Moved to ", StringComparison.Ordinal)
                || l.StartsWith("Moved from ", StringComparison.Ordinal))))
        {
            events.Add(new(localDay(entry.OccurredAt), CurveEventKind.Moved, entry.Id));
        }

        foreach (var treatment in treatments.Where(t => !t.IsDeleted && t.PlantId == plantId && t.Kind == PestTreatmentKind.Treated))
        {
            var entryId = entries.FirstOrDefault(e => e.PestTreatmentId == treatment.Id)?.Id;
            events.Add(new(treatment.OccurredOn, CurveEventKind.Treated, entryId));
        }

        return [.. events.OrderBy(e => e.Day).ThenBy(e => e.Kind)];
    }

    private static IEnumerable<string> Lines(TimelineEntry entry) =>
        (entry.Text ?? "").Split('\n').Select(l => l.Trim());
}
