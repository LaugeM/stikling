using Stikling.Core.Care;
using Stikling.Core.Models;

namespace Stikling.Core.Mcp;

/// <summary>One care entry as the connector tells it.</summary>
public sealed record RecentCareEntry(DateOnly Date, string Kind, string? Amount, int? Moisture, int? ReservoirLevel, string? Note);

/// <summary>A plant's care entries over the last days, newest first.</summary>
public sealed record RecentCareResult(IReadOnlyList<RecentCareEntry> Entries, int Total);

/// <summary>The care a plant has had lately, for the connector's questions like "when did I last water it".</summary>
public static class RecentCare
{
    public const int DefaultDays = 14;
    public const int MaxDays = 60;

    /// <summary>The most entries that are returned. <see cref="RecentCareResult.Total"/> says how many there were.</summary>
    public const int MaxEntries = 30;

    /// <summary>
    /// The plant's entries from the last <paramref name="days"/> days up to and including <paramref name="today"/>,
    /// newest first. The days are kept between 1 and <see cref="MaxDays"/>. Care of an own kind goes by
    /// its name in <paramref name="ownKinds"/> (see <see cref="CareLabels.Names"/>).
    /// </summary>
    public static RecentCareResult For(
        IEnumerable<CareLog> logs, Guid plantId, DateOnly today, int days, IReadOnlyDictionary<Guid, OwnCareKind>? ownKinds = null)
    {
        days = Math.Clamp(days, 1, MaxDays);
        var from = today.AddDays(-(days - 1));
        var inWindow = CareSummary.For(logs, plantId)
            .Where(l => l.OccurredOn >= from && l.OccurredOn <= today)
            .ToList();

        return new(
            [.. inWindow.Take(MaxEntries).Select(l => new RecentCareEntry(
                l.OccurredOn,
                CareLabels.For(l, ownKinds, kind => kind.ToString()),
                Harvests.AmountOf(l) ?? (l.WaterLitres is { } litres ? $"{litres:0.##} L of water" : null),
                l.Kind == CareKind.MoistureReading ? l.Moisture : null,
                CareKinds.IsReservoirReading(l) ? l.ReservoirLevel : null,
                string.IsNullOrWhiteSpace(l.Notes) ? null : l.Notes.Trim()))],
            inWindow.Count);
    }
}
