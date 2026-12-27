using System.Globalization;
using Stikling.Core.Models;
using Stikling.Core.Rooms;

namespace Stikling.Core.Today;

/// <summary>
/// The lists on Today around the frost dates typed in Settings: plants to bring in before the first frost, and the ones
/// to put out again after the last. Nothing is fetched, and nothing shows until a date is typed.
/// </summary>
public static class FrostDates
{
    /// <summary>How many days before the first frost date the list comes up.</summary>
    public const int DaysBefore = 7;

    /// <summary>How many days after the first frost date plants still outside stay listed.</summary>
    public const int DaysAfterFirst = 14;

    /// <summary>How many days after the last frost date the plants to put out are listed.</summary>
    public const int DaysAfterLast = 28;

    /// <summary>A month and day as it is stored, like "10-15".</summary>
    public static string Store(int month, int day) =>
        string.Create(CultureInfo.InvariantCulture, $"{month:00}-{Math.Clamp(day, 1, DaysIn(month)):00}");

    /// <summary>The month and day of a stored date. Null when there is none, or it can't be read.</summary>
    public static (int Month, int Day)? Read(string? stored) =>
        // A leap year, so 29 February can be read
        DateOnly.TryParseExact("2024-" + stored, "yyyy-MM-dd", CultureInfo.InvariantCulture, DateTimeStyles.None, out var date)
            ? (date.Month, date.Day)
            : null;

    /// <summary>How many days the month has at most.</summary>
    public static int DaysIn(int month) => DateTime.DaysInMonth(2024, month);

    /// <summary>The first frost date whose list is up on the day, or null.</summary>
    public static DateOnly? FirstAround(string? firstFrost, DateOnly day) => Around(firstFrost, day, DaysBefore, DaysAfterFirst);

    /// <summary>The last frost date whose list is up on the day, or null. The list starts the day after.</summary>
    public static DateOnly? LastAround(string? lastFrost, DateOnly day) => Around(lastFrost, day, -1, DaysAfterLast);

    // The list can be up on both sides of New Year, so the years around are tried too
    private static DateOnly? Around(string? stored, DateOnly day, int before, int after)
    {
        if (Read(stored) is not { } date)
            return null;

        for (var year = day.Year - 1; year <= day.Year + 1; year++)
        {
            var frost = new DateOnly(year, date.Month, Math.Min(date.Day, DateTime.DaysInMonth(year, date.Month)));
            if (day >= frost.AddDays(-before) && day <= frost.AddDays(after))
                return frost;
        }
        return null;
    }

    /// <summary>The key of the put-off for bringing plants in, with the year of the frost date in it.</summary>
    public static string BringInKey(DateOnly firstFrost) => $"bring-in:{firstFrost.Year}";

    /// <summary>The key of the put-off for putting plants out, with the year of the frost date in it.</summary>
    public static string PutOutKey(DateOnly lastFrost) => $"put-out:{lastFrost.Year}";

    /// <summary>The day after the list of plants to bring in ends, which Not this year hides it until.</summary>
    public static DateOnly BringInEnds(DateOnly firstFrost) => firstFrost.AddDays(DaysAfterFirst + 1);

    /// <summary>The day after the list of plants to put out ends, which Not this year hides it until.</summary>
    public static DateOnly PutOutEnds(DateOnly lastFrost) => lastFrost.AddDays(DaysAfterLast + 1);

    /// <summary>
    /// The plants standing outdoors in a place that isn't frost free. The ones that take no frost come first, and of
    /// those the ones that take the least cold. Empty outside the days around the frost date or once put off.
    /// </summary>
    public static IReadOnlyList<Plant> BringIn(
        IEnumerable<Plant> plants, Places places, string? firstFrost, DateOnly day, PutOffs putOffs)
    {
        if (FirstAround(firstFrost, day) is not { } frost || putOffs.IsPutOff(BringInKey(frost), day))
            return [];

        return [.. plants
            .Where(p => !p.IsDeleted && p.InCollection && InFrost(p, places))
            .OrderByDescending(p => p.LowestTemperature > 0 ? p.LowestTemperature : null)
            .ThenBy(p => p.DisplayName, StringComparer.CurrentCultureIgnoreCase)];
    }

    /// <summary>
    /// The plants indoors now that were moved in from an outdoors place in the year up to the last frost date, read from
    /// the room changes in their history. Empty outside the weeks after the frost date or once put off.
    /// </summary>
    public static IReadOnlyList<Plant> PutOut(
        IEnumerable<Plant> plants, IEnumerable<TimelineEntry> changes, Places places, string? lastFrost, DateOnly day,
        PutOffs putOffs, Func<DateTimeOffset, DateOnly> localDay) =>
        PutOut(plants, changes, places, lastFrost, day, putOffs, localDay, changesBySubject: null);

    internal static IReadOnlyList<Plant> PutOut(
        IEnumerable<Plant> plants, IEnumerable<TimelineEntry> changes, Places places, string? lastFrost, DateOnly day,
        PutOffs putOffs, Func<DateTimeOffset, DateOnly> localDay, ILookup<Guid, TimelineEntry>? changesBySubject)
    {
        if (LastAround(lastFrost, day) is not { } frost || putOffs.IsPutOff(PutOutKey(frost), day))
            return [];

        var frostPlaceIds = places.InFrost.Select(p => p.Id).ToList();
        if (frostPlaceIds.Count == 0)
            return [];

        var inside = plants
            .Where(p => !p.IsDeleted && p.InCollection && p.PlaceId is not null && !InFrost(p, places))
            .ToList();
        if (inside.Count == 0)
            return [];

        var settled = SpotHistory.SettlePlants(places, inside, changes, localDay, changesBySubject);
        var stood = settled.PlantsMovedOutIn(frostPlaceIds, frost.AddYears(-1), frost);
        return [.. inside.Where(p => stood.Contains(p.Id)).OrderBy(p => p.DisplayName, StringComparer.CurrentCultureIgnoreCase)];
    }

    internal static IReadOnlyList<Plant> PutOutWithSettled(
        IReadOnlyList<Plant> inside, SpotHistory.Settled settled, IReadOnlyList<Guid> frostPlaceIds, DateOnly frost)
    {
        if (inside.Count == 0 || frostPlaceIds.Count == 0)
            return [];

        var stood = settled.PlantsMovedOutIn(frostPlaceIds, frost.AddYears(-1), frost);
        return [.. inside.Where(p => stood.Contains(p.Id)).OrderBy(p => p.DisplayName, StringComparer.CurrentCultureIgnoreCase)];
    }

    internal static bool InFrost(Plant plant, Places places) =>
        places.IsOutdoors(plant.PlaceId) && !places.IsFrostFree(plant.PlaceId);
}
