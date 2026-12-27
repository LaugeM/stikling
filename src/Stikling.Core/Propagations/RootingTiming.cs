using Stikling.Core.Models;

namespace Stikling.Core.Propagations;

/// <summary>One source's days to the first visible root on a stem cutting.</summary>
public sealed record FirstRootEstimate(string Genus, string Species, GrowingMedium Medium,
    int Earliest, int Latest, string Source, string Url);

public interface IFirstRootSource
{
    Task<IReadOnlyList<FirstRootEstimate>> LoadAsync();
}

/// <summary>Days to the Rooted stage in earlier batches, including ties at either end.</summary>
public sealed record RootingBand(RootingPace Pace, int Earliest, int Latest, int Within) : RootingTiming;

public sealed record FirstRoots(IReadOnlyList<FirstRootEstimate> Estimates) : RootingTiming
{
    public int Earliest => Estimates.Min(e => e.Earliest);
    public int Latest => Estimates.Max(e => e.Latest);
    public bool SourcesDiffer => Estimates.Any(e => e.Earliest != Estimates[0].Earliest || e.Latest != Estimates[0].Latest);
}

/// <summary>Only the detail page needs the spread or the published estimates.</summary>
public abstract record RootingTiming
{
    public static async Task<RootingTiming?> ForAsync(Propagation p, IEnumerable<Propagation> all,
        DateOnly today, IFirstRootSource source)
    {
        if (RootingPace.For(p, all, today, out var days) is { } pace)
        {
            // Drop one fastest and one slowest per five batches. Count all ties inside the bounds.
            days.Sort();
            var trim = days.Count / 5;
            var first = days[trim];
            var last = days[days.Count - 1 - trim];
            return new RootingBand(pace, first, last, days.Count(d => d >= first && d <= last));
        }

        // Rooting already means roots have appeared, even when the exact day wasn't recorded.
        var genus = p.Genus?.Trim();
        var species = p.Species?.Trim();
        if (p.IsDeleted || p.IsDormant || p.Stage != PropagationStage.Started || p.RootedOn is not null
            || p.FirstRootOn is not null || p.Type != PropagationType.Cutting || p.NameQualifier is not null
            || string.IsNullOrEmpty(genus) || string.IsNullOrEmpty(species))
            return null;

        var estimates = (await source.LoadAsync()).Where(e => e.Medium == p.Medium
            && e.Genus.Equals(genus, StringComparison.OrdinalIgnoreCase)
            && e.Species.Equals(species, StringComparison.OrdinalIgnoreCase)).ToList();
        return estimates.Count == 0 ? null : new FirstRoots(estimates);
    }
}
