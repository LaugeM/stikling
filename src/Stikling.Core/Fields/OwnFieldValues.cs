using Stikling.Core.Text;
using Strings = Stikling.Core.Resources;
using System.Globalization;
using Stikling.Core.Models;
using static Stikling.Core.Text.Format;

namespace Stikling.Core.Fields;

/// <summary>
/// The text a plant stores for a field of its own, by kind. A number is written with a point and no
/// extra zeros, a date as yyyy-MM-dd, and text and choices as they are typed.
/// </summary>
public static class OwnFieldValues
{
    public const int MaxTextLength = 200;

    /// <summary>
    /// The text to store for what was entered, or null for nothing (empty input). Sets
    /// <paramref name="error"/> and returns null when the input doesn't fit the kind.
    /// </summary>
    public static string? Normalize(OwnFieldKind kind, string? input, out string? error)
    {
        error = null;
        var text = (input ?? "").Trim();
        if (text.Length == 0)
            return null;

        switch (kind)
        {
            case OwnFieldKind.Number:
                if (TryReadNumber(text, out var number))
                    return number.ToString("0.####", CultureInfo.InvariantCulture);
                error = Strings.Shared.FieldNotNumber;
                return null;
            case OwnFieldKind.Date:
                if (DateOnly.TryParseExact(text, "yyyy-MM-dd", CultureInfo.InvariantCulture, DateTimeStyles.None, out var date))
                    return date.ToString("yyyy-MM-dd", CultureInfo.InvariantCulture);
                error = Strings.Shared.FieldNotDate;
                return null;
            default:
                if (text.Length > MaxTextLength)
                {
                    error = F(Strings.Shared.FieldTextLong, MaxTextLength);
                    return null;
                }
                return text;
        }
    }

    /// <summary>
    /// The text to store for what was entered in this field, or null for nothing. A link gets https://
    /// in front when it was typed without a scheme, and picks are tidied and put in the order of the
    /// field's choices. Otherwise the same as for the kind.
    /// </summary>
    public static string? Normalize(OwnField field, string? input, out string? error)
    {
        if (field.TakesSeveral)
        {
            error = null;
            var picks = SplitPicks(input ?? "");
            var joined = JoinPicks(picks, field.Choices);
            // The whole value is capped like any other, not only each pick
            if (joined is { Length: > MaxTextLength })
            {
                error = F(Strings.Shared.FieldTextLong, MaxTextLength);
                return null;
            }
            return joined;
        }

        if (field.HoldsLink)
        {
            error = null;
            var text = TidyLink(input);
            if (text is null)
                return null;
            if (text.Length > MaxTextLength)
            {
                error = F(Strings.Shared.FieldTextLong, MaxTextLength);
                return null;
            }
            return text;
        }

        return Normalize(field.Kind, input, out error);
    }

    /// <summary>
    /// A link as it is stored: trimmed, with https:// in front when it has no scheme, no spaces and
    /// clearly looks like a web address ("etsy.com/x", "www.shop.dk"). Anything else stays as typed,
    /// so "v1.2", "3.5" and "Hoya.pubi" are not turned into links. Null for nothing.
    /// </summary>
    public static string? TidyLink(string? input)
    {
        var text = (input ?? "").Trim();
        if (text.Length == 0)
            return null;
        // A scheme like mailto: or javascript: is left as typed, and shows as text
        if (!text.Contains(':') && !text.Any(char.IsWhiteSpace) && LooksLikeWebAddress(text))
            return "https://" + text;
        return text;
    }

    private static readonly HashSet<string> CommonDomainEndings = new(StringComparer.OrdinalIgnoreCase)
    {
        "com", "net", "org", "dk", "de", "uk", "se", "no", "fi", "nl", "fr", "es", "it", "pl", "be", "at", "ch",
        "eu", "us", "ca", "au", "nz", "io", "co", "me", "tv", "app", "shop", "store", "info", "biz", "online",
        "site", "blog", "xyz", "dev", "gl", "is"
    };

    // A host with at least two labels of letters, digits and hyphens, that starts with www., ends in a
    // common domain ending, or is followed by a path
    private static bool LooksLikeWebAddress(string text)
    {
        var hostEnd = text.IndexOfAny(['/', '?', '#']);
        var host = hostEnd < 0 ? text : text[..hostEnd];
        var hasPath = hostEnd >= 0;
        var labels = host.Split('.');
        if (labels.Length < 2)
            return false;
        if (labels.Any(l => l.Length == 0 || l.StartsWith('-') || l.EndsWith('-')
                || !l.All(c => char.IsAsciiLetterOrDigit(c) || c == '-')))
            return false;
        var ending = labels[^1];
        if (ending.Length < 2 || !ending.All(char.IsAsciiLetter))
            return false;
        return labels[0].Equals("www", StringComparison.OrdinalIgnoreCase)
            || CommonDomainEndings.Contains(ending)
            || (hasPath && labels.Length >= 2);
    }

    /// <summary>The lines of a stored value, trimmed, with the empty ones dropped. A single choice is one line.</summary>
    public static List<string> Picks(string stored) => SplitPicks(stored ?? "");

    private static List<string> SplitPicks(string text) =>
        [.. text.Split('\n').Select(l => l.Trim()).Where(l => l.Length > 0)];

    /// <summary>
    /// The picks without repeats (ignoring case, the first spelling kept), in the order of the choices
    /// with the ones that aren't choices after them in the order given, joined one per line. Null when none.
    /// </summary>
    public static string? JoinPicks(IEnumerable<string> picks, IReadOnlyList<string> choices)
    {
        var distinct = picks.Select(p => p.Trim()).Where(p => p.Length > 0)
            .Distinct(StringComparer.CurrentCultureIgnoreCase).ToList();
        if (distinct.Count == 0)
            return null;
        var ordered = distinct.Select((p, i) => (Pick: p, Rank: PickRank(p, choices), Index: i))
            .OrderBy(x => x.Rank).ThenBy(x => x.Index).Select(x => x.Pick);
        return string.Join('\n', ordered);
    }

    /// <summary>Where a pick is in the list of choices (ignoring case), or int.MaxValue when it isn't there.</summary>
    public static int PickRank(string pick, IReadOnlyList<string> choices)
    {
        for (var i = 0; i < choices.Count; i++)
            if (string.Equals(choices[i]?.Trim(), pick.Trim(), StringComparison.CurrentCultureIgnoreCase))
                return i;
        return int.MaxValue;
    }

    /// <summary>True when one of the lines of the stored value is this pick, ignoring case.</summary>
    public static bool ContainsPick(string stored, string pick) =>
        Picks(stored).Any(p => string.Equals(p, (pick ?? "").Trim(), StringComparison.CurrentCultureIgnoreCase));

    /// <summary>The address when the text is an absolute http or https address with a host, else null.</summary>
    public static Uri? LinkAddress(string stored) =>
        Uri.TryCreate((stored ?? "").Trim(), UriKind.Absolute, out var uri)
            && (uri.Scheme == Uri.UriSchemeHttp || uri.Scheme == Uri.UriSchemeHttps)
            && uri.Host.Length > 0
            ? uri
            : null;

    /// <summary>The address without the scheme, a leading "www." and a trailing "/".</summary>
    public static string ShortAddress(Uri address)
    {
        var text = address.OriginalString.Trim();
        var at = text.IndexOf("://", StringComparison.Ordinal);
        if (at >= 0)
            text = text[(at + 3)..];
        if (text.StartsWith("www.", StringComparison.OrdinalIgnoreCase))
            text = text[4..];
        return text.TrimEnd('/');
    }

    /// <summary>The value as shown for this field: picks joined with commas, a link as its short address.</summary>
    public static string Display(OwnField field, string stored)
    {
        if (field.Kind == OwnFieldKind.Choice)
            return string.Join(", ", Picks(stored));
        if (field.HoldsLink && LinkAddress(stored) is { } address)
            return ShortAddress(address);
        return Display(field.Kind, stored);
    }

    /// <summary>The value as shown on the plant's page. A value that doesn't fit its kind shows as it was written.</summary>
    public static string Display(OwnFieldKind kind, string stored) => kind switch
    {
        OwnFieldKind.Date when TryReadDate(stored, out var date) => TextCulture.Date(date, Strings.Shared.FieldDateFormat),
        OwnFieldKind.Number when Fits(kind, stored) => ShownNumber.OfStored(stored),
        _ => stored
    };

    /// <summary>True when the stored text reads as this kind. Text and choices always do.</summary>
    public static bool Fits(OwnFieldKind kind, string stored) => kind switch
    {
        OwnFieldKind.Number => TryReadNumber(stored.Trim(), out _),
        OwnFieldKind.Date => TryReadDate(stored, out _),
        _ => true
    };

    private static bool TryReadDate(string text, out DateOnly date) =>
        DateOnly.TryParseExact(text.Trim(), "yyyy-MM-dd", CultureInfo.InvariantCulture, DateTimeStyles.None, out date);

    private static bool TryReadNumber(string text, out decimal number)
    {
        const NumberStyles styles = NumberStyles.AllowLeadingSign | NumberStyles.AllowDecimalPoint;
        // "12,5" and "12.5" both mean twelve and a half, so a comma is read as a decimal point
        var plain = text.Replace(',', '.');
        return decimal.TryParse(plain, styles, CultureInfo.InvariantCulture, out number);
    }
}
