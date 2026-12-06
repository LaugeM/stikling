using Stikling.Core.Models;

namespace Stikling.Core.Today;

/// <summary>
/// The care logs and plant changes of a <see cref="TodayData"/>, grouped by plant once, so working out
/// the 30-day feeds doesn't scan the whole lists again for every plant on every day. The groups hold
/// deleted records too; the readers filter them as they always did.
/// </summary>
public sealed class TodayIndex
{
    public TodayIndex(IEnumerable<CareLog> careLogs, IEnumerable<TimelineEntry> plantChanges)
    {
        CareLogsByPlant = careLogs.ToLookup(l => l.PlantId);
        PlantChangesBySubject = plantChanges.ToLookup(e => e.SubjectId);
    }

    /// <summary>Every care log, by the plant it is on.</summary>
    public ILookup<Guid, CareLog> CareLogsByPlant { get; }

    /// <summary>Every plant change, by the plant it is about.</summary>
    public ILookup<Guid, TimelineEntry> PlantChangesBySubject { get; }
}
