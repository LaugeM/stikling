using System.Text.Json.Serialization;
using Strings = Stikling.Core.Resources;

namespace Stikling.Core.Models;

/// <summary>
/// One germination test of a seed lot: a few seeds sown on damp paper or in a tray on a day, and how
/// many came up. Each test is a record of its own, so a retest adds a line and never changes an earlier
/// one, and two devices testing the same lot both keep their result. A test changes nothing on the lot:
/// not the sow-by day, not the amount.
/// </summary>
public sealed class GerminationTest : Entity
{
    public Guid SeedLotId { get; set; }

    /// <summary>The day the test was read, when the seeds that came up were counted.</summary>
    public DateOnly TestedOn { get; set; }

    /// <summary>How many seeds were sown for the test.</summary>
    public int Sown { get; set; }

    /// <summary>How many of them came up.</summary>
    public int CameUp { get; set; }

    public string? Note { get; set; }

    /// <summary>The share that came up, rounded to a whole percent. Worked out, not stored.</summary>
    [JsonIgnore]
    public int Percent => Sown > 0 ? (int)Math.Round(100.0 * CameUp / Sown, MidpointRounding.AwayFromZero) : 0;

    public GerminationTest Copy() => (GerminationTest)MemberwiseClone();

    public IReadOnlyList<string> Validate(DateOnly today)
    {
        var errors = new List<string>();
        if (SeedLotId == Guid.Empty)
            errors.Add(Strings.Crosses.ErrTestNeedsLot);
        if (TestedOn > today)
            errors.Add(Strings.Crosses.ErrFuture);
        if (Sown < 1)
            errors.Add(Strings.Crosses.ErrTestSown);
        if (CameUp < 0 || CameUp > Sown)
            errors.Add(Strings.Crosses.ErrTestCameUp);
        return errors;
    }
}
