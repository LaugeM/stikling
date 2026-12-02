namespace Stikling.Core.Models;

/// <summary>The months something keeps once opened or mixed, on a supply, a feed or a treatment recipe.</summary>
public static class KeepsMonthsRules
{
    public const int Max = 120;

    /// <summary>Empty is fine. A number has to be from 1 to <see cref="Max"/>.</summary>
    public static bool IsValidKeeps(this int? months) => months is null or >= 1 and <= Max;

    /// <summary>The opened or mixed day plus the months, or null unless both are there and the months are valid.</summary>
    public static DateOnly? UseByFrom(this int? months, DateOnly? from) =>
        months is { } m && from is { } day && ((int?)m).IsValidKeeps() ? day.AddMonths(m) : null;
}
