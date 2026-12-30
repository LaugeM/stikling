using Stikling.Core.Models;
using Stikling.Core.Pests;

namespace Stikling.Core.Tests.GoldenVectors;

public partial class GoldenVectors
{
    [Fact]
    public void Trap_counts_say_what_was_caught_since_last_time()
    {
        var started = Today.AddDays(-30);
        object Count(int id, int day, int? onTrap, bool newTrap = false, int minute = 0, bool deleted = false, int caseId = 1, string kind = "TrapCount") => new
        {
            id = Id(id), caseId = Id(caseId), kind, occurredOn = started.AddDays(day), onTrap, newTrap,
            createdAt = Now.AddMinutes(minute), updatedAt = Now, deletedAt = deleted ? Now : (DateTimeOffset?)null
        };

        var cases = new (string Name, object[] Counts)[]
        {
            ("nothing counted", []),
            ("only a new trap", [Count(10, 2, null, newTrap: true)]),
            ("the first count runs from the day the case started", [Count(10, 7, 12)]),
            ("counted on the day the case started", [Count(10, 0, 12)]),
            ("counted before the case started", [Count(10, -3, 12), Count(11, 4, 15)]),
            ("the same trap counted again", [Count(10, 7, 12), Count(11, 14, 15), Count(12, 28, 15)]),
            ("stored newest first", [Count(12, 28, 20), Count(11, 14, 15), Count(10, 7, 12)]),
            ("a new trap after counting", [Count(10, 7, 12, newTrap: true), Count(11, 14, 15)]),
            ("a new trap between two counts", [Count(10, 7, 12), Count(11, 10, null, newTrap: true), Count(12, 14, 3)]),
            ("fewer than last time", [Count(10, 7, 12), Count(11, 14, 5), Count(12, 21, 9)]),
            ("twice on one day", [Count(11, 7, 14, minute: 5), Count(10, 7, 12)]),
            ("half a one is rounded to the even number", [Count(10, 14, 5), Count(11, 28, 12), Count(12, 30, 13)]),
            ("deleted ones, other cases and treatments are left out",
                [Count(10, 7, 12), Count(11, 10, 40, deleted: true), Count(12, 11, 50, caseId: 2), Count(13, 12, null, kind: "Treated"), Count(14, 14, 13)]),
        }.Select(c =>
        {
            var input = new { @case = new { id = Id(1), pest = "Thrips", startedOn = started }, treatments = c.Counts };
            var raw = Json(input);
            var catches = PestService.Catches(Read<PestCase>(raw.GetProperty("case")), Read<PestTreatment[]>(raw.GetProperty("treatments")));
            return new Case(c.Name, input, catches.Select(x => new
            {
                on = x.On, caught = x.Caught, days = x.Days, perWeek = x.PerWeek is { } rate ? (int?)Math.Round(rate) : null
            }).ToArray());
        }).ToList();

        Check("trap-catches.json", "What each count of a sticky trap caught since the last one, and the catch per week.", cases);
    }
}
