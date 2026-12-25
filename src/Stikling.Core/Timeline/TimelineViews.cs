using Stikling.Core.Models;

namespace Stikling.Core.Timeline;

/// <summary>Views of the timeline computed in memory from one read of the store.</summary>
public static class TimelineViews
{
    /// <summary>The subject's entries, newest first, excluding deleted ones.</summary>
    public static IReadOnlyList<TimelineEntry> ForSubject(IEnumerable<TimelineEntry> entries, Guid subjectId) =>
        TimelineOrder.NewestFirst(entries.Where(e => e.SubjectId == subjectId));

    /// <summary>The newest live entry per subject, using the same order as <see cref="TimelineOrder.NewestFirst"/>.</summary>
    public static IReadOnlyDictionary<Guid, TimelineEntry> LatestPerSubject(IEnumerable<TimelineEntry> entries)
    {
        var latest = new Dictionary<Guid, TimelineEntry>();
        foreach (var entry in entries)
        {
            if (entry.IsDeleted)
                continue;
            if (!latest.TryGetValue(entry.SubjectId, out var seen)
                || entry.OccurredAt > seen.OccurredAt
                || (entry.OccurredAt == seen.OccurredAt && entry.CreatedAt > seen.CreatedAt))
                latest[entry.SubjectId] = entry;
        }
        return latest;
    }

    /// <summary>The change lines on plants' histories, leaving out looking over and measuring.</summary>
    public static IReadOnlyList<TimelineEntry> PlantChanges(IEnumerable<TimelineEntry> entries) =>
        entries.Where(e => !e.IsDeleted && e.Kind == TimelineKind.Change && e.SubjectType == SubjectType.Plant
            && TimelineEvents.Of(e) is not (TimelineEvent.LookedOver or TimelineEvent.Measured))
            .ToList();
}
