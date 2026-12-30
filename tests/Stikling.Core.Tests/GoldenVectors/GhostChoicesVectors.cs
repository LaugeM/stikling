using Stikling.Core.Models;
using Stikling.Core.Timeline;

namespace Stikling.Core.Tests.GoldenVectors;

public partial class GoldenVectors
{
    [Fact]
    public void GhostChoicesFile()
    {
        var photos = new object[]
        {
            new { id = Id(1), subjectId = Id(80), takenAt = Now.AddDays(-2) },
            new { id = Id(2), subjectId = Id(80), takenAt = Now.AddDays(1), isReference = true },
            new { id = Id(3), subjectId = Id(80), takenAt = Now },
            new { id = Id(4), subjectId = Id(80), takenAt = Now.AddDays(1), deletedAt = Now },
            new { id = Id(5), subjectId = Id(81), takenAt = Now.AddDays(1) },
            new { id = Id(6), subjectId = Id(80), subjectType = "Propagation", takenAt = Now.AddHours(1) },
            new { id = Id(7), subjectId = Id(80), takenAt = Now },
        };
        var cases = new List<Case>();
        foreach (var (type, subject) in new[] {
            (SubjectType.Plant, Id(80)), (SubjectType.Propagation, Id(80)), (SubjectType.Plant, Id(82)),
        })
        {
            var mine = Read<Photo[]>(Json(photos)).Where(p => p.SubjectType == type && p.SubjectId == subject);
            cases.Add(new Case($"{type} {subject}", new { type, subject, photos },
                PhotoKinds.GhostChoices(mine).Select(p => p.Id).ToArray()));
        }
        Check("ghost-choices.json", "Earlier photos for the same-angle camera, in the order shown.", cases);
    }
}
