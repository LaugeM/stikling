using Stikling.Core.Models;
using Stikling.Core.Propagations;

namespace Stikling.Core.Tests;

public class RootingTimingTests
{
    private static readonly DateOnly Today = new(2026, 12, 27);
    private static Propagation Cutting() => new()
    {
        Genus = " monstera ", Species = "Deliciosa", StartedOn = Today.AddDays(-12)
    };

    private static Propagation Earlier(int days) => new()
    {
        StartedOn = Today.AddDays(-100), RootedOn = Today.AddDays(days - 100),
        Stage = PropagationStage.Done, FirstRootOn = Today.AddDays(-99)
    };

    private sealed class Source : IFirstRootSource
    {
        public int Reads { get; private set; }

        public Task<IReadOnlyList<FirstRootEstimate>> LoadAsync()
        {
            Reads++;
            return Task.FromResult<IReadOnlyList<FirstRootEstimate>>(
            [
                new("Monstera", "deliciosa", GrowingMedium.Water, 14, 21, "A", "https://example.org/a"),
                new("Monstera", "deliciosa", GrowingMedium.Water, 10, 17, "B", "https://example.org/b"),
                new("Monstera", "adansonii", GrowingMedium.Water, 2, 45, "C", "https://example.org/c")
            ]);
        }
    }

    [Fact]
    public async Task Before_three_batches_only_matching_sources_contribute_and_keep_their_own_bounds()
    {
        var roots = Assert.IsType<FirstRoots>(await RootingTiming.ForAsync(Cutting(), [Earlier(5), Earlier(6)], Today, new Source()));
        Assert.True(roots.SourcesDiffer);
        Assert.Equal((10, 21), (roots.Earliest, roots.Latest));
        Assert.Equal(new[] { (14, 21), (10, 17) }, roots.Estimates.Select(e => (e.Earliest, e.Latest)).ToArray());
    }

    [Fact]
    public async Task The_first_root_estimate_requires_an_identified_stem_cutting_still_waiting_for_roots()
    {
        var source = new Source();
        Action<Propagation>[] changes =
        [
            p => p.NameQualifier = NameQualifier.Cf, p => p.Species = null, p => p.Type = PropagationType.Leaf,
            p => p.FirstRootOn = Today, p => p.Stage = PropagationStage.Rooting, p => p.Stage = PropagationStage.Done,
            p => p.RootedOn = Today, p => p.DormantSince = Today, p => p.DeletedAt = DateTimeOffset.UnixEpoch
        ];
        foreach (var change in changes)
        {
            var cutting = Cutting();
            change(cutting);
            Assert.Null(await RootingTiming.ForAsync(cutting, [], Today, source));
        }
        Assert.Equal(0, source.Reads);
        var other = Cutting();
        other.Medium = GrowingMedium.Soil;
        Assert.Null(await RootingTiming.ForAsync(other, [], Today, source));
        other.Medium = GrowingMedium.Water;
        other.Genus = "Philodendron";
        Assert.Null(await RootingTiming.ForAsync(other, [], Today, source));
    }

    [Fact]
    public async Task The_band_uses_rooted_dates_and_leaves_the_average_and_slowest_day_alone()
    {
        var source = new Source();
        var cutting = Cutting();
        Propagation[] history = [Earlier(10), Earlier(90), Earlier(2), Earlier(12), Earlier(11)];
        var band = Assert.IsType<RootingBand>(await RootingTiming.ForAsync(cutting, history, Today, source));
        Assert.Equal((10, 12, 3), (band.Earliest, band.Latest, band.Within));
        Assert.Equal(new RootingPace(12, 25, 5), band.Pace);
        Assert.False(band.Pace.IsSlow);
        Assert.Equal(90, ReadyBy.For(cutting.Type, cutting.Medium, Today, history).SlowestDays);
        Assert.Equal(0, source.Reads);
    }

    [Fact]
    public async Task Three_batches_switch_to_personal_times_and_ties_at_the_edges_count()
    {
        var source = new Source();
        var cutting = Cutting();
        List<Propagation> history = [Earlier(7), Earlier(9), Earlier(7)];
        var band = Assert.IsType<RootingBand>(await RootingTiming.ForAsync(cutting, history, Today, source));
        Assert.Equal((7, 9, 3), (band.Earliest, band.Latest, band.Within));
        history.AddRange([Earlier(7), Earlier(7)]);
        band = Assert.IsType<RootingBand>(await RootingTiming.ForAsync(cutting, history, Today, source));
        Assert.Equal((7, 7, 4), (band.Earliest, band.Latest, band.Within));
        Assert.Equal(0, source.Reads);
    }
}
