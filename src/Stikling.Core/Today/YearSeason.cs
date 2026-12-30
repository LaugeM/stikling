namespace Stikling.Core.Today;

/// <summary>The year offered on Today from 1 December through 15 January, unless already hidden for this person.</summary>
public static class YearSeason
{
    public static int? For(DateOnly day, int? hiddenFor)
    {
        int? year = day.Month == 12 ? day.Year : day is { Month: 1, Day: <= 15 } ? day.Year - 1 : null;
        return year == hiddenFor ? null : year;
    }
}
