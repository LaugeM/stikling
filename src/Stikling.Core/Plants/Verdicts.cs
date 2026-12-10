using Stikling.Core.Models;
using Stikling.Core.Timeline;
using Strings = Stikling.Core.Resources;
using static Stikling.Core.Text.Format;
using static Stikling.Core.Timeline.HistoryText;

namespace Stikling.Core.Plants;

/// <summary>
/// Keep or pass on a seedling or a cutting: the rules for what is stored, when a plant shows it,
/// how it reads on a screen and how a change reads on the history.
/// </summary>
public static class Verdicts
{
    public const int MaxReasonLength = 200;

    /// <summary>
    /// What gets stored: the reason trimmed, null when blank and cut to 200 characters, a rating
    /// outside 1 to 5 as none, and no reason or rating without a verdict.
    /// </summary>
    public static (KeepVerdict? Verdict, string? Reason, int? Rating) Normalize(KeepVerdict? verdict, string? reason, int? rating)
    {
        if (verdict is null)
            return (null, null, null);

        var text = Clean(reason);
        if (text is { Length: > MaxReasonLength })
            text = text[..MaxReasonLength].TrimEnd();
        return (verdict, text, rating is >= 1 and <= 5 ? rating : null);
    }

    /// <summary>
    /// True when a plant shows keep or pass: it was raised from seed or as a cutting, was potted up
    /// from a propagation, or already has a verdict.
    /// </summary>
    public static bool ShowsFor(Plant plant) =>
        plant.Raised is RaisedAs.Seed or RaisedAs.Cutting || plant.FromPropagationId is not null || plant.Verdict is not null;

    /// <summary>"Kept, 4 of 5, dark new leaves" style summary, parts joined with a dot. Null with no verdict.</summary>
    public static string? Summary(KeepVerdict? verdict, string? reason, int? rating)
    {
        if (verdict is not { } v)
            return null;

        var parts = new List<string>
        {
            v switch
            {
                KeepVerdict.Keep => Strings.Crosses.VerdictKept,
                KeepVerdict.Pass => Strings.Crosses.VerdictPassed,
                _ => Strings.Crosses.VerdictUndecided
            }
        };
        if (rating is { } r)
            parts.Add(F(Strings.Crosses.VerdictRatingOf, r));
        if (Clean(reason) is { } why)
            parts.Add(why);
        return string.Join(" · ", parts);
    }

    internal static void AddLines(
        List<HistoryLine> changes,
        KeepVerdict? beforeVerdict, string? beforeReason, int? beforeRating,
        KeepVerdict? afterVerdict, string? afterReason, int? afterRating)
    {
        var was = Clean(beforeReason);
        var now = Clean(afterReason);

        if (afterVerdict is { } verdict)
        {
            if (beforeVerdict != verdict || !string.Equals(was, now, StringComparison.Ordinal))
            {
                var key = verdict switch
                {
                    KeepVerdict.Keep => "VerdictKept",
                    KeepVerdict.Pass => "VerdictPassed",
                    _ => "VerdictUndecided"
                };
                changes.Add(now is null ? Line(key + "NoReason") : Line(key, HistoryArg.Of(now)));
            }
            if (beforeRating != afterRating && afterRating is { } rating)
                changes.Add(Line("VerdictRated", HistoryArg.Of(rating)));
        }
        else if (beforeVerdict is not null)
        {
            changes.Add(Line("VerdictCleared"));
        }
    }
}
