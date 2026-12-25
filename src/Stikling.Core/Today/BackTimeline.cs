using Stikling.Core.Models;
using Stikling.Core.Timeline;

namespace Stikling.Core.Today;

/// <summary>Reads the timeline entries the list of what to look at first on the day back needs.</summary>
public static class BackTimeline
{
    /// <summary>
    /// The plant changes (for telling when plants were dormant), the entries since the day back
    /// (for what has been looked over) and the newest entry of each subject (for how long since a
    /// cutting in water was looked at), each once.
    /// </summary>
    public static async Task<IReadOnlyList<TimelineEntry>> LoadAsync(ITimelineRepository entries, DateOnly backDay, TimeProvider time) =>
        From(await entries.GetAllAsync(), backDay, time);

    /// <summary>The same entries as <see cref="LoadAsync"/>, worked out in memory from an already-read timeline.</summary>
    public static IReadOnlyList<TimelineEntry> From(
        IEnumerable<TimelineEntry> entries,
        DateOnly backDay,
        TimeProvider time,
        IReadOnlyDictionary<Guid, TimelineEntry>? latest = null,
        IReadOnlyList<TimelineEntry>? changes = null)
    {
        var sinceMoment = time.MomentAt(backDay.ToDateTime(TimeOnly.MinValue));
        var since = entries.Where(e => !e.IsDeleted && e.OccurredAt >= sinceMoment);
        latest ??= TimelineViews.LatestPerSubject(entries);
        changes ??= TimelineViews.PlantChanges(entries);
        return [.. changes.Concat(since).Concat(latest.Values).DistinctBy(e => e.Id)];
    }
}
