using Bunit;
using Microsoft.AspNetCore.Components;
using Stikling.Web.Components;

namespace Stikling.Web.Tests;

public class LineChartTests : BunitContext
{
    private static readonly DateOnly First = new(2026, 10, 1);
    private static readonly DateOnly Last = new(2026, 10, 10);
    private static readonly DateOnly Middle = new(2026, 10, 5);

    private static IReadOnlyList<ChartPoint> Points => [new(First, 10), new(Last, 20)];

    private IRenderedComponent<LineChart> RenderChart(
        IReadOnlyList<ChartMarker>? markers = null, ChartBand? band = null,
        EventCallback<ChartMarker>? onMarkerClick = null) =>
        Render<LineChart>(p =>
        {
            p.Add(c => c.Points, Points)
                .Add(c => c.FormatY, v => $"{v} cm")
                .Add(c => c.FormatX, d => d.ToString("d MMM"))
                .Add(c => c.Description, "A growth curve");
            if (markers is not null)
                p.Add(c => c.Markers, markers);
            if (band is not null)
                p.Add(c => c.Band, band);
            if (onMarkerClick is { } click)
                p.Add(c => c.OnMarkerClick, click);
        });

    [Fact]
    public void A_marker_with_a_key_has_a_button_named_by_its_label()
    {
        var cut = RenderChart(markers: [new ChartMarker(Middle, "Repotted, 5 Oct", Guid.NewGuid())]);

        Assert.Equal("Repotted, 5 Oct", cut.Find("button.line-chart-marker-hit").GetAttribute("aria-label"));
    }

    [Fact]
    public void Tapping_a_marker_button_raises_the_click_with_the_marker()
    {
        ChartMarker? tapped = null;
        var marker = new ChartMarker(Middle, "Moved, 5 Oct", Guid.NewGuid());
        var cut = RenderChart(markers: [marker],
            onMarkerClick: EventCallback.Factory.Create<ChartMarker>(this, m => tapped = m));

        cut.Find("button.line-chart-marker-hit").Click();

        Assert.Equal(marker, tapped);
    }

    [Fact]
    public void A_marker_without_a_key_is_drawn_but_has_no_button()
    {
        var cut = RenderChart(markers: [new ChartMarker(Middle, "Fed, 5 Oct")]);

        Assert.Single(cut.FindAll("polygon.line-chart-marker"));
        Assert.Empty(cut.FindAll("button.line-chart-marker-hit"));
    }

    [Fact]
    public void Markers_on_the_first_and_last_day_are_drawn_and_ones_outside_are_not()
    {
        var cut = RenderChart(markers:
        [
            new ChartMarker(First, "Fed, 1 Oct"),
            new ChartMarker(Last, "Fed, 10 Oct"),
            new ChartMarker(First.AddDays(-1), "Fed, 30 Sep"),
            new ChartMarker(Last.AddDays(1), "Fed, 11 Oct")
        ]);

        Assert.Equal(2, cut.FindAll("polygon.line-chart-marker").Count);
    }

    [Fact]
    public void Markers_on_the_same_day_are_drawn_once_with_the_labels_joined()
    {
        var cut = RenderChart(markers:
        [
            new ChartMarker(Middle, "Repotted, 5 Oct", Guid.NewGuid()),
            new ChartMarker(Middle, "Fed, 5 Oct")
        ]);

        Assert.Single(cut.FindAll("polygon.line-chart-marker"));
        Assert.Equal("Repotted, 5 Oct, Fed, 5 Oct", cut.Find("button.line-chart-marker-hit").GetAttribute("aria-label"));
    }

    [Fact]
    public void A_band_is_a_hidden_rect_behind_everything_else()
    {
        var cut = RenderChart(band: new ChartBand(5, 15));

        var rect = cut.Find("rect.line-chart-band");
        Assert.Equal("true", rect.GetAttribute("aria-hidden"));
        Assert.Equal("line-chart-band", cut.Find("svg").Children[0].ClassName);
    }

    [Fact]
    public void A_band_does_not_change_the_scale_of_the_points()
    {
        var withBand = RenderChart(band: new ChartBand(0, 1000));
        var without = RenderChart();

        Assert.Equal(without.Find(".line-chart-y").TextContent, withBand.Find(".line-chart-y").TextContent);
        Assert.Equal("0", withBand.Find("rect.line-chart-band").GetAttribute("y"));
        Assert.Equal("100", withBand.Find("rect.line-chart-band").GetAttribute("height"));
    }

    [Fact]
    public void A_band_and_up_is_clamped_to_the_top_and_one_wholly_outside_is_not_drawn()
    {
        var andUp = RenderChart(band: new ChartBand(15, double.PositiveInfinity));
        Assert.Equal("0", andUp.Find("rect.line-chart-band").GetAttribute("y"));
        Assert.Equal("50", andUp.Find("rect.line-chart-band").GetAttribute("height"));

        var outside = RenderChart(band: new ChartBand(100, 200));
        Assert.Empty(outside.FindAll("rect.line-chart-band"));
    }

    [Fact]
    public void Without_markers_and_a_band_the_chart_has_neither()
    {
        var cut = RenderChart();

        Assert.Empty(cut.FindAll("rect.line-chart-band"));
        Assert.Empty(cut.FindAll("polygon.line-chart-marker"));
        Assert.Empty(cut.FindAll("button.line-chart-marker-hit"));
        Assert.Equal(2, cut.FindAll("button.line-chart-hit").Count);
    }
}
