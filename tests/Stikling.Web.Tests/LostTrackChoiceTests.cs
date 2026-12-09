using Bunit;
using Microsoft.Extensions.DependencyInjection;

using Stikling.Core.Models;
using Stikling.Web.Components;
using Stikling.Web.Services;

namespace Stikling.Web.Tests;

/// <summary>The choice under I lost track of watering: since the last watering logged, from a day, or start over from today.</summary>
public class LostTrackChoiceTests : BunitContext
{
    private readonly DateOnly today = TimeProvider.System.Today();

    private IRenderedComponent<LostTrackChoice> Choice(DateOnly? lastWatered = null)
    {
        Services.AddSingleton(TimeProvider.System);
        return Render<LostTrackChoice>(p => p.Add(c => c.LastWatered, lastWatered));
    }

    [Fact]
    public void The_default_choice_is_since_the_last_watering()
    {
        var cut = Choice();

        var radios = cut.FindAll("input[type=radio]");
        Assert.Equal(3, radios.Count);
        Assert.True(radios[0].HasAttribute("checked"));
        Assert.False(radios[1].HasAttribute("checked"));
        Assert.False(radios[2].HasAttribute("checked"));
    }

    [Fact]
    public void With_a_last_watering_the_date_shows_in_the_label()
    {
        var lastWatered = new DateOnly(2026, 11, 5);
        var cut = Choice(lastWatered);

        Assert.Contains("Since the last watering I logged", cut.Markup);
        Assert.Contains(Labels.Date(lastWatered), cut.Markup);
    }

    [Fact]
    public void Picking_from_a_day_shows_the_date_input_with_max_yesterday()
    {
        var cut = Choice();
        Assert.Empty(cut.FindAll("input[type=date]"));

        cut.FindAll("input[type=radio]")[1].Change(true);

        var day = cut.Find("input[type=date]");
        Assert.Equal(today.AddDays(-1).ToString("yyyy-MM-dd"), day.GetAttribute("max"));
        Assert.Equal(today.AddDays(-30).ToString("yyyy-MM-dd"), day.GetAttribute("value"));
    }

    [Fact]
    public void Picking_start_over_shows_the_lost_track_confirm_line()
    {
        var cut = Choice();
        Assert.Contains("Gaps from then until today are left out of the pace.", cut.Markup);

        cut.FindAll("input[type=radio]")[2].Change(true);

        Assert.Contains("Watering will count from today. Earlier waterings stay in the history.", cut.Markup);
        Assert.DoesNotContain("Gaps from then until today are left out of the pace.", cut.Markup);
    }
}
