using Stikling.Core.Measurements;
using Stikling.Core.Models;
using Stikling.Core.Propagations;
using Stikling.Core.Text;
using Strings = Stikling.Core.Resources;

namespace Stikling.Core.Sharing;

/// <summary>
/// The words of a cutting's method card and of the line to paste where pictures don't fit, written from
/// what the app keeps. Nothing here is saved, and the person can change every part before using it.
/// </summary>
public static class ShareMethod
{
    /// <summary>"Cutting from my Monstera", or just "Cutting" when it has no parent.</summary>
    public static string HowItStarted(Propagation propagation, Plant? parent) =>
        parent is null
            ? ShareCardText.TypeWord(propagation.Type)
            : Format.F(Strings.Propagations.ShareTypeFromMy, ShareCardText.TypeWord(propagation.Type), parent.DisplayName);

    /// <summary>The plain name of a medium, like "LECA" or "Corm riser". Null for one the app can't name.</summary>
    public static string? MediumName(GrowingMedium medium) => medium switch
    {
        GrowingMedium.Soil => Strings.Propagations.MediumNameSoil,
        GrowingMedium.OrchidBark => Strings.Propagations.MediumNameOrchidBark,
        GrowingMedium.Leca => Strings.Propagations.MediumNameLeca,
        GrowingMedium.Pon => Strings.Propagations.MediumNamePon,
        GrowingMedium.Perlite => Strings.Propagations.MediumNamePerlite,
        GrowingMedium.Sphagnum => Strings.Propagations.MediumNameSphagnum,
        GrowingMedium.Water => Strings.Propagations.MediumNameWater,
        GrowingMedium.CormRiser => Strings.Propagations.MediumNameCormRiser,
        _ => null
    };

    /// <summary>
    /// A line to paste where a picture won't do: "Pothos cutting, day 19: roots 4 cm, LECA. stikling.app".
    /// </summary>
    /// <param name="name">The name on the card.</param>
    /// <param name="latestRootLength">The newest root length measured on it, or null.</param>
    public static string PasteLine(Propagation p, string name, Measurement? latestRootLength, DateOnly today)
    {
        var seed = p.Type == PropagationType.Seed;
        var typeWord = ShareCardText.TypeWord(p.Type);
        var lowerType = LowerFirst(typeWord);
        var subject = Format.F(Strings.Propagations.PasteSubject, name, lowerType);
        // "stikling af Pothos" starts the line with the kind, so it gets its capital
        if (subject.StartsWith(lowerType, StringComparison.Ordinal))
            subject = char.ToUpperInvariant(subject[0]) + subject[1..];
        var medium = MediumName(p.Medium) is { } named ? LowerFirst(named) : null;

        string text;
        if (p.IsActive)
        {
            var parts = new[] { Growth(p, latestRootLength), medium }.OfType<string>().ToList();
            text = Format.F(Strings.Propagations.PasteDay, subject, p.DaysSinceStart(today));
            if (parts.Count > 0)
                text += ": " + string.Join(", ", parts);
        }
        else
        {
            var after = p.FinishedOn is { } end
                ? ShareCardText.Days(Math.Max(0, end.DayNumber - p.StartedOn.DayNumber))
                : null;
            string what;
            if (PropagationOutcome.DaysToFirstSign(p) is { } sign)
                what = Format.F(seed ? Strings.Propagations.ShareCameUpIn : Strings.Propagations.ShareRootedIn, ShareCardText.Days(sign), "");
            else if (p.Stage == PropagationStage.Failed)
                what = after is null
                    ? Format.F(Strings.Propagations.ShareDidntMakeIt, "")
                    : Format.F(Strings.Propagations.ShareDidntMakeItAfter, after, "");
            else
                what = after is null
                    ? Format.F(Strings.Propagations.SharePottedUp, "")
                    : Format.F(Strings.Propagations.SharePottedUpAfter, after, "");
            text = Format.F(Strings.Propagations.PasteFinished, subject, what);
            if (medium is not null)
                text += ", " + medium;
        }
        return text + ". stikling.app";
    }

    private static string? Growth(Propagation p, Measurement? rootLength)
    {
        if (rootLength is { IsLength: true } m)
            return Format.F(Strings.Propagations.PasteRoots, MeasureText.Length(m.Value));
        if (p.Type != PropagationType.Seed && p.FirstRootOn is { } first)
            return Format.F(Strings.Propagations.ShareFirstRoots, Math.Max(0, first.DayNumber - p.StartedOn.DayNumber), "");
        if (p.Type == PropagationType.Seed && p.SeedsGerminated is > 0 and var up)
            return Format.F(Strings.Propagations.PasteSeedsUp, up, p.InitialCount);
        return null;
    }

    // "LECA" and "PON" stay in capitals
    private static string LowerFirst(string text) =>
        text.Length == 0 || text == text.ToUpperInvariant() ? text : char.ToLowerInvariant(text[0]) + text[1..];
}
