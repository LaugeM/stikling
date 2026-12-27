using Stikling.Core.Models;
using Stikling.Core.Timeline;

namespace Stikling.Core.Care;

/// <summary>
/// The days a plant spent dormant, read off its history. A plant rests on a different pace than
/// it grows, so the watering reminder keeps the two apart.
/// </summary>
public sealed class DormantPeriods
{
    private readonly List<(DateOnly Start, DateOnly? End)> periods;
    private IReadOnlyList<DateOnly>? starts;

    private DormantPeriods(List<(DateOnly Start, DateOnly? End)> periods) => this.periods = periods;

    public static DormantPeriods None { get; } = new([]);

    /// <summary>
    /// A period starts at a "Went dormant" line in the plant's history and ends at a "Woke up from
    /// dormancy" line, each on the local day of its entry. While the plant is dormant now, the
    /// period it's in starts on <see cref="Plant.DormantSince"/>, which can have been set to
    /// another day than the entry says. A period left open on a plant that isn't dormant is dropped.
    /// </summary>
    public static DormantPeriods Of(Plant plant, IEnumerable<TimelineEntry> timeline, TimeProvider time)
    {
        List<TimelineEntry>? matching = null;
        foreach (var e in timeline)
        {
            if (e.IsDeleted || e.Kind != TimelineKind.Change
                || e.SubjectType != SubjectType.Plant || e.SubjectId != plant.Id)
                continue;
            if (e.Text is null || !e.Text.Contains("dorman", StringComparison.Ordinal))
                continue;
            matching ??= [];
            matching.Add(e);
        }

        if (matching is null)
            return plant.DormantSince is { } current ? new([(current, null)]) : None;

        if (matching.Count > 1)
            matching.Sort((a, b) => a.OccurredAt.CompareTo(b.OccurredAt));

        var wentDormant = PlantChanges.DormancyText(true);
        var wokeUp = PlantChanges.DormancyText(false);
        var periods = new List<(DateOnly Start, DateOnly? End)>();
        DateOnly? open = null;

        foreach (var entry in matching)
        {
            var day = time.LocalDay(entry.OccurredAt);
            var text = entry.Text!;
            if (!text.Contains('\n'))
            {
                var line = text.Trim();
                if (line == wentDormant)
                    open ??= day;
                else if (line == wokeUp && open is { } start)
                {
                    periods.Add((start, day));
                    open = null;
                }
                continue;
            }

            foreach (var raw in text.Split('\n'))
            {
                var line = raw.Trim();
                if (line == wentDormant)
                    open ??= day;
                else if (line == wokeUp && open is { } start)
                {
                    periods.Add((start, day));
                    open = null;
                }
            }
        }

        if (plant.DormantSince is { } since)
            periods.Add((since, null));

        return periods.Count == 0 ? None : new(periods);
    }

    /// <summary>The days the periods started on, oldest first.</summary>
    public IReadOnlyList<DateOnly> Starts =>
        starts ??= periods.Count == 0 ? [] : periods.Select(p => p.Start).Order().ToList();

    /// <summary>True when the day falls in a period, counting the days it started and ended on.</summary>
    public bool Contains(DateOnly day)
    {
        for (var i = 0; i < periods.Count; i++)
        {
            var (start, end) = periods[i];
            if (day >= start && (end is null || day <= end))
                return true;
        }
        return false;
    }
}
