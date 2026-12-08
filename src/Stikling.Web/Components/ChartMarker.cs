namespace Stikling.Web.Components;

/// <summary>One marker on a <see cref="LineChart"/>: a day along the bottom of the chart, what happened
/// that day, and what a tap on it is about when it has one.</summary>
/// <param name="X">The day, which the marker is drawn at.</param>
/// <param name="Label">What the marker is called, in a button's name and in the chart's description.</param>
/// <param name="Key">What a tap on the marker is about, like the id of the history entry it came from. Null when there is nothing to go to.</param>
public sealed record ChartMarker(DateOnly X, string Label, Guid? Key = null);

/// <summary>A band behind a <see cref="LineChart"/>'s line, from one value to another. The scale of the
/// points is not changed by it.</summary>
/// <param name="Low">The lower edge of the band, in the points' values.</param>
/// <param name="High">The upper edge, or <see cref="double.PositiveInfinity"/> for "and up".</param>
public sealed record ChartBand(double Low, double High);
