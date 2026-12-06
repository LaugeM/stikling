using System.Globalization;
using Strings = Stikling.Core.Resources;

namespace Stikling.Core.Text;

/// <summary>
/// Shows weights in grams or ounces and converts what is typed. Weights are always stored in grams, so
/// only what is shown and typed changes. The unit follows the length setting: ounces when lengths are
/// in inches, see <see cref="Lengths"/>.
/// </summary>
public static class Weights
{
    private const decimal GramsPerOunce = 28.349523125m;

    /// <summary>The most a pot or a harvest can weigh, in grams.</summary>
    public const int MaxGrams = 100000;

    /// <summary>The unit of a weight stored in grams: "g" or "oz".</summary>
    public static string UnitName => Lengths.IsInches ? Strings.Weighing.UnitOunce : Strings.Weighing.UnitGram;

    // Grams is for showing, with the decimal sign of the language. Never save it.

    /// <summary>A weight stored in grams with its unit, like "1,320 g" or "46.6 oz".</summary>
    public static string Grams(decimal grams) =>
        Lengths.IsInches
            ? (grams / GramsPerOunce).ToString("#,##0.0", CultureInfo.CurrentCulture) + " " + UnitName
            : grams.ToString("#,##0.##", CultureInfo.CurrentCulture) + " " + UnitName;

    /// <summary>The number for an input box showing a weight stored in grams.</summary>
    public static decimal ToInput(decimal grams) => Lengths.IsInches ? Math.Round(grams / GramsPerOunce, 1) : grams;

    /// <summary>The grams to store for a number typed in an input box. Ounces are rounded to a tenth of a gram.</summary>
    public static decimal FromInput(decimal typed) => Lengths.IsInches ? Math.Round(typed * GramsPerOunce, 1) : typed;

    /// <summary>The whole grams to store for a number typed in an input box, for a weight kept as a whole number.</summary>
    public static int WholeFromInput(decimal typed) => (int)Math.Round(FromInput(typed), MidpointRounding.AwayFromZero);

    /// <summary>
    /// Reads what was typed in an input box, with a point or a comma as the decimal sign. Null for an
    /// empty box, and false for text that isn't a number.
    /// </summary>
    /// <remarks>
    /// A point is always the decimal sign, since it is what a number box gives back. A comma is too,
    /// except before a group of exactly three digits, like 1,320, which is a thousand separator: a
    /// weight in grams with three decimals isn't something anyone types. With both, the last one is
    /// the decimal sign, so 1,320.5 and 1.320,5 are both 1320.5. An exponent like 1e5 is refused.
    /// </remarks>
    public static bool TryParse(string? text, out decimal? grams)
    {
        grams = null;
        var trimmed = text?.Trim() ?? "";
        if (trimmed.Length == 0)
            return true;
        if (ReadNumber(trimmed) is not { } typed)
            return false;
        grams = FromInput(typed);
        return true;
    }

    private static decimal? ReadNumber(string text)
    {
        var sign = text[0] is '-' or '+' ? text[..1] : "";
        var digits = text[sign.Length..];
        if (!digits.Any(char.IsAsciiDigit) || digits.Any(c => !char.IsAsciiDigit(c) && c is not ('.' or ',')))
            return null;

        var last = digits.LastIndexOfAny(['.', ',']);
        string whole, fraction;
        if (last < 0)
            (whole, fraction) = (digits, "");
        else if (digits.Contains('.') && digits.Contains(','))
        {
            // Both: the last one is the decimal sign and the other kind separates thousands
            var thousands = digits[last] == '.' ? ',' : '.';
            whole = digits[..last];
            fraction = digits[(last + 1)..];
            if (whole.Contains(digits[last]) || !ThousandGroups(whole, thousands, out whole))
                return null;
        }
        else if (digits.Count(c => c is '.' or ',') > 1)
        {
            // Only one kind, more than once: it separates thousands, like 1.320.000
            if (!ThousandGroups(digits, digits[last], out whole))
                return null;
            fraction = "";
        }
        else if (digits[last] == ',' && digits.Length - last - 1 == 3 && last is >= 1 and <= 3 && digits[0] != '0')
            (whole, fraction) = (digits[..last] + digits[(last + 1)..], "");
        else
            (whole, fraction) = (digits[..last], digits[(last + 1)..]);

        var plain = sign + whole + (fraction.Length > 0 ? "." + fraction : "");
        return decimal.TryParse(plain, NumberStyles.AllowLeadingSign | NumberStyles.AllowDecimalPoint, CultureInfo.InvariantCulture, out var value)
            ? value
            : null;
    }

    // 1.320.000 as 1320000: one to three digits first, then groups of exactly three
    private static bool ThousandGroups(string text, char separator, out string digits)
    {
        var groups = text.Split(separator);
        digits = string.Concat(groups);
        return groups[0].Length is >= 1 and <= 3 && groups.Skip(1).All(g => g.Length == 3);
    }
}
