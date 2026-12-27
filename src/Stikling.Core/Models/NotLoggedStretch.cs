using System.Text.Json;
using System.Text.Json.Serialization;

namespace Stikling.Core.Models;

/// <summary>
/// Days a plant was looked after without anything being logged, set with I lost track of watering. The
/// watering reminder leaves out every gap between waterings, and every dry-down, that crosses the stretch,
/// since the log says nothing true about those days. See <see cref="Care.WateringGuess"/>.
/// </summary>
/// <param name="From">The day logging stopped, often the last watering that was logged.</param>
/// <param name="To">The day it was said, the last day of the stretch.</param>
public sealed record NotLoggedStretch(DateOnly From, DateOnly To)
{
    /// <summary>Fields this version of the app doesn't know, kept so saving doesn't erase what a newer version added.</summary>
    [JsonExtensionData]
    public Dictionary<string, JsonElement>? ExtensionData { get; set; }

    // The days say which stretch it is. The fields above are a new object each time the plant is read
    public bool Equals(NotLoggedStretch? other) => other is not null && From == other.From && To == other.To;

    public override int GetHashCode() => HashCode.Combine(From, To);

    /// <summary>
    /// True when the days from <paramref name="start"/> to <paramref name="end"/> cross the stretch. A gap that
    /// ends on <see cref="From"/> or starts on <see cref="To"/> only touches it, so it counts.
    /// </summary>
    public bool Crosses(DateOnly start, DateOnly end) => start < To && end > From;

    /// <summary>True when any of the plant's stretches crosses the days from <paramref name="start"/> to <paramref name="end"/>.</summary>
    public static bool AnyCrosses(Plant plant, DateOnly start, DateOnly end) =>
        plant.NotLogged.Any(s => s.Crosses(start, end));
}
