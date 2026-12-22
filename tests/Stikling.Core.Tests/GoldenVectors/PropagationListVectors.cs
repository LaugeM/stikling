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

        var activeTies = new object[]
        {
            new { id = Id(70), nickname = "Zulu", startedOn = Today },
            new { id = Id(71), nickname = "Alfa", startedOn = Today },
            new { id = Id(72), nickname = "Older", startedOn = Today.AddDays(-3), stage = "Rooted" },
            new { id = Id(73), nickname = "Hidden", deletedAt = Now, startedOn = Today.AddDays(-10) },
            new { id = Id(74), nickname = "Ended", stage = "Done", startedOn = Today, updatedAt = Now, pottedUpCount = 1 }
        };
        var goneTies = new object[]
        {
            new { id = Id(75), nickname = "Zulu", stage = "Done", startedOn = Today.AddDays(-10), updatedAt = Now, pottedUpCount = 1 },
            new { id = Id(76), nickname = "Alfa", stage = "Failed", startedOn = Today.AddDays(-3), updatedAt = Now, failedCount = 1 },
            new { id = Id(77), nickname = "Third", stage = "Done", startedOn = Today.AddDays(-1), updatedAt = Now.AddDays(-1), pottedUpCount = 1 }
        };
        var danish = new object[]
        {
            new { id = Id(78), nickname = "", genus = "Ficus", source = "Frø fra en blå æske", startedOn = Today },
            new { id = Id(79), source = "Øst", startedOn = Today.AddDays(-1) },
            new { id = Id(80), nickname = "Frø", source = "Blå æske", stage = "Done", pottedUpCount = 1, startedOn = Today }
        };
        Check("propagation-list.json", "PropagationFilter, batch counts and days, own photos and timeline order.",
        [
            BuildCase("A mixed collection", batches, batches, "CENTRE hoy #117", photos, timeline),
            BuildCase("Equal start days and stage groups", activeTies, Read<Propagation[]>(Json(activeTies)), ""),
            BuildCase("Finished batches with tied update times", goneTies, Read<Propagation[]>(Json(goneTies)), ""),
            BuildCase("Danish search across fields and blank names", danish, Read<Propagation[]>(Json(danish)), "  ÆSKE   FRØ BLÅ "),
            BuildCase("Danish search with the ring of å typed on its own", danish, Read<Propagation[]>(Json(danish)), "BLA\u030A")
        ]);

        static Case BuildCase(string name, object inputBatches, Propagation[] rows, string search,
            Photo[]? ownPhotos = null, TimelineEntry[]? ownTimeline = null)
        {
            var photos = ownPhotos ?? [];
            var timeline = ownTimeline ?? [];
            var active = new PropagationFilter().Apply(rows);
            var all = new PropagationFilter(Progress: ProgressFilter.All).Apply(rows).ToArray();
            return new Case(name, new { Today, batches = inputBatches, photos, timeline, search },
                new
                {
                    active = PropagationFilter.ByStage(active).SelectMany(group => group.Items).Select(p => p.Id),
                    finished = new PropagationFilter(Progress: ProgressFilter.Finished).Apply(rows).Select(p => p.Id),
                    found = PropagationFilter.ByStage(new PropagationFilter(search).Apply(rows))
                        .SelectMany(group => group.Items).Select(p => p.Id),
                    all = all.Select(p => new { p.Id, p.DisplayName, p.StartedCount, p.RemainingCount,
                        p.SpareAvailable, days = p.DaysSinceStart(Today), p.DaysToRoot }),
                    photos = PhotoKinds.GhostChoices(photos).Select(p => p.Id),
                    cover = PhotoKinds.ValidCover(all[0].CoverPhotoId, photos),
                    timeline = TimelineOrder.NewestFirst(timeline).Select(e => e.Id)
                });
        }
    }
}
