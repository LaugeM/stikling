using System.Globalization;

using Stikling.Core.Models;
using Stikling.Core.Text;

using Strings = Stikling.Core.Resources;
using static Stikling.Core.Text.Format;

namespace Stikling.Core.Plants;

/// <summary>
/// The words for the good months, kept out of the pages so they can be tested. They only say when a
/// kind of care suits a plant, never what to do.
/// </summary>
public static class GoodMonthsText
{
    /// <summary>The name of a kind of care, like "Cuttings".</summary>
    public static string KindName(GoodMonthKind kind) => kind switch
    {
        GoodMonthKind.Cuttings => Strings.Plants.GoodMonthCuttings,
        GoodMonthKind.Repotting => Strings.Plants.GoodMonthRepotting,
        GoodMonthKind.Pruning => Strings.Plants.GoodMonthPruning,
        _ => Strings.Plants.GoodMonthDividing
    };

    /// <summary>The name of a kind of care lowercased, for mid-sentence, like "repotting".</summary>
    public static string KindNameLower(GoodMonthKind kind)
    {
        var name = KindName(kind);
        return char.ToLower(name[0], CultureInfo.CurrentCulture) + name[1..];
    }

    /// <summary>The months picked for a plant and a kind of care as text, like "Mar–May". Empty when none are.</summary>
    public static string MonthsOf(Plant plant, GoodMonthKind kind) => Months(GoodMonths.Of(plant, kind));

    /// <summary>
    /// Months as text, with short month names joined with ", ". Three or more in a row become a range
    /// like "Mar–May", also across New Year ("Nov–Feb"), and all twelve are "All year".
    /// </summary>
    public static string Months(IReadOnlyList<int> months)
    {
        var picked = months.Where(m => m is >= 1 and <= 12).Distinct().Order().ToList();
        if (picked.Count == 0)
            return "";
        if (picked.Count == 12)
            return Strings.Plants.GoodMonthsAllYear;

        // Start at a month whose month before isn't picked, so a run across New Year starts where it begins
        var start = picked.FindIndex(m => !picked.Contains(m == 1 ? 12 : m - 1));
        if (start < 0)
            start = 0;

        var parts = new List<string>();
        var run = new List<int>();
        for (var k = 0; k < picked.Count; k++)
        {
            var month = picked[(start + k) % picked.Count];
            if (run.Count > 0 && month != (run[^1] == 12 ? 1 : run[^1] + 1))
            {
                parts.Add(RunText(run));
                run = [];
            }
            run.Add(month);
        }
        parts.Add(RunText(run));
        return string.Join(", ", parts);

        static string RunText(List<int> run) =>
            run.Count >= 3
                ? F(Strings.Plants.GoodMonthsRange, MonthShort(run[0]), MonthShort(run[^1]))
                : string.Join(", ", run.Select(MonthShort));
    }

    private static string MonthShort(int month) =>
        new DateOnly(2000, month, 1).ToString("MMM", TextCulture.ForDates);
}
