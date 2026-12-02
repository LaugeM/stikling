using Stikling.Core.Models;
using Stikling.Core.Sharing;

namespace Stikling.Core.Tests;

public class ShareMethodTests
{
    private static readonly DateOnly Today = new(2026, 12, 1);
    private static readonly DateOnly Started = Today.AddDays(-19);

    private static Propagation Cutting(GrowingMedium medium = GrowingMedium.Leca) =>
        new() { Nickname = "Pothos", Type = PropagationType.Cutting, Medium = medium, StartedOn = Started };

    private static Measurement Roots(decimal cm) =>
        new() { Kind = MeasureKind.RootLength, Value = cm, SubjectType = SubjectType.Propagation };

    private static string Line(Propagation p, Measurement? roots = null) =>
        ShareMethod.PasteLine(p, "Pothos", roots, Today);

    [Fact]
    public void A_cutting_going_with_a_root_length_says_day_roots_and_medium()
    {
        Assert.Equal("Pothos cutting, day 19: roots 4 cm, LECA. stikling.app", Line(Cutting(), Roots(4)));
    }

    [Fact]
    public void Without_a_measurement_the_first_roots_are_told()
    {
        var p = Cutting(GrowingMedium.Water);
        p.FirstRootOn = Started.AddDays(12);

        Assert.Equal("Pothos cutting, day 19: first roots on day 12, water. stikling.app", Line(p));
    }

    [Fact]
    public void Seeds_say_how_many_are_up()
    {
        var p = new Propagation { Type = PropagationType.Seed, Medium = GrowingMedium.Soil, StartedOn = Started, InitialCount = 10, SeedsGerminated = 3 };

        Assert.Equal("Pothos seeds, day 19: 3 of 10 up, soil. stikling.app", Line(p));
    }

    [Fact]
    public void With_no_growth_and_no_medium_there_is_only_the_day()
    {
        var p = Cutting(GrowingMedium.Other);
        p.StartedOn = Today.AddDays(-3);

        Assert.Equal("Pothos cutting, day 3. stikling.app", Line(p));
    }

    [Fact]
    public void A_medium_with_no_name_is_left_out_next_to_growth()
    {
        Assert.Equal("Pothos cutting, day 19: roots 4 cm. stikling.app", Line(Cutting(GrowingMedium.Other), Roots(4)));
    }

    [Fact]
    public void A_rooted_one_says_how_long_it_took()
    {
        var p = Cutting();
        p.FirstRootOn = Started.AddDays(18);
        p.RecordPottedUp(1, Started.AddDays(40));

        Assert.Equal("Pothos cutting: rooted in 18 days, LECA. stikling.app", Line(p));
    }

    [Fact]
    public void A_failed_one_says_so()
    {
        var p = Cutting(GrowingMedium.Water);
        p.RecordFailed(1, Started.AddDays(10));

        Assert.Equal("Pothos cutting: didn't make it after 10 days, water. stikling.app", Line(p));
    }

    [Fact]
    public void A_potted_up_one_with_no_sign_says_how_long()
    {
        var p = Cutting();
        p.RecordPottedUp(1, Started.AddDays(30));

        Assert.Equal("Pothos cutting: potted up after 30 days, LECA. stikling.app", Line(p));
    }

    [Fact]
    public void How_it_started_names_the_parent_when_there_is_one()
    {
        Assert.Equal("Cutting from my Monstera", ShareMethod.HowItStarted(Cutting(), new Plant { Nickname = "Monstera" }));
        Assert.Equal("Cutting", ShareMethod.HowItStarted(Cutting(), null));
    }

    [Fact]
    public void A_medium_has_a_plain_name_unless_the_app_cant_name_it()
    {
        Assert.Equal("LECA", ShareMethod.MediumName(GrowingMedium.Leca));
        Assert.Equal("Corm riser", ShareMethod.MediumName(GrowingMedium.CormRiser));
        Assert.Null(ShareMethod.MediumName(GrowingMedium.Other));
    }
}
