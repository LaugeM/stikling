using Stikling.Core.Models;
using Stikling.Core.Propagations;
using Stikling.Core.Timeline;

namespace Stikling.Core.Tests.GoldenVectors;

public partial class GoldenVectors
{
    [Fact]
    public void PropagationList()
    {
        Propagation[] batches =
        [
            new() { Id = Id(1), Genus = "Hoya", Species = "carnosa", CollectionNumber = "117a", Source = "Garden centre",
                Stage = PropagationStage.Rooted, StartedOn = Today.AddDays(-12), RootedOn = Today.AddDays(-2),
                InitialCount = 9, PottedUpCount = 2, FailedCount = 1, GivenAwayCount = 1, SplitOffCount = 2, SpareCount = 8 },
            new() { Id = Id(2), Nickname = "Seeds", Type = PropagationType.Seed, StartedOn = Today.AddDays(1) },
            new() { Id = Id(3), Nickname = "Old", StartedOn = Today.AddDays(-5) },
            new() { Id = Id(4), Nickname = "Gone", Stage = PropagationStage.Failed, FailedCount = 1,
                StartedOn = Today.AddDays(-8), UpdatedAt = Now.AddDays(-1) },
            new() { Id = Id(5), Nickname = "Split", Stage = PropagationStage.Done, StartedOn = Today.AddDays(-9),
                InitialCount = 3, SplitOffCount = 2, PottedUpCount = 1, UpdatedAt = Now, SpareCount = 1 },
            new() { Id = Id(6), DeletedAt = Now }
        ];
        Photo[] photos =
        [
            new() { Id = Id(10), TakenAt = Now.AddDays(-1) },
            new() { Id = Id(11), TakenAt = Now, IsReference = true },
            new() { Id = Id(12), TakenAt = Now, DeletedAt = Now },
            new() { Id = Id(13), TakenAt = Now.AddDays(-2) }
        ];
        batches[0].CoverPhotoId = Id(13);
        TimelineEntry[] timeline =
        [
            new() { Id = Id(20), OccurredAt = Now, CreatedAt = Now.AddDays(-1), Text = "First", Kind = TimelineKind.Note },
            new() { Id = Id(21), OccurredAt = Now, CreatedAt = Now, Kind = TimelineKind.Change },
            new() { Id = Id(22), OccurredAt = Now, DeletedAt = Now }
        ];
        foreach (var photo in photos)
        {
            photo.SubjectType = SubjectType.Propagation;
            photo.SubjectId = Id(1);
        }
        foreach (var entry in timeline)
        {
            entry.SubjectType = SubjectType.Propagation;
            entry.SubjectId = Id(1);
        }

        var active = new PropagationFilter().Apply(batches);
        var all = new PropagationFilter(Progress: ProgressFilter.All).Apply(batches);
        Check("propagation-list.json", "PropagationFilter, batch counts and days, own photos and timeline order.",
        [
            new Case("A mixed collection", new { Today, batches, photos, timeline, search = "CENTRE hoy #117" },
                new
                {
                    active = PropagationFilter.ByStage(active).SelectMany(group => group.Items).Select(p => p.Id),
                    finished = new PropagationFilter(Progress: ProgressFilter.Finished).Apply(batches).Select(p => p.Id),
                    found = new PropagationFilter("CENTRE hoy #117").Apply(batches).Select(p => p.Id),
                    all = all.Select(p => new { p.Id, p.DisplayName, p.StartedCount, p.RemainingCount,
                        p.SpareAvailable, days = p.DaysSinceStart(Today), p.DaysToRoot }),
                    photos = PhotoKinds.GhostChoices(photos).Select(p => p.Id),
                    cover = PhotoKinds.ValidCover(batches[0].CoverPhotoId, photos),
                    timeline = TimelineOrder.NewestFirst(timeline).Select(e => e.Id)
                })
        ]);
    }
}
