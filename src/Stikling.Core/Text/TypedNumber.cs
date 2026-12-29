using System.Globalization;
using System.Text.RegularExpressions;

namespace Stikling.Core.Text;

/// <summary>A number typed in a form: either decimal separator, never a thousands separator.
/// Empty is a deliberate clear; anything else that cannot be read stays in the form.</summary>
public static partial class TypedNumber
{
    public static bool TryRead(string? text, out decimal? value)
    {
        value = null;
        if (string.IsNullOrWhiteSpace(text))
            return true;
        if (!decimal.TryParse(text.Trim().Replace(',', '.'), NumberStyles.AllowDecimalPoint | NumberStyles.AllowLeadingSign,
                CultureInfo.InvariantCulture, out var number))
            return false;
        value = number;
        return true;
    }

    public static bool TryReadCount(string? text, out int? value)
    {
        value = null;
        if (string.IsNullOrWhiteSpace(text))
            return true;
        if (!int.TryParse(text.Trim(), NumberStyles.AllowLeadingSign, CultureInfo.InvariantCulture, out var number))
            return false;
        value = number;
        return true;
    }

    /// <summary>
    /// True for text like 12.000 or 12,000, which may be meant as twelve thousand. A box for a value that is
    /// often that large, like lux, watts, a price or a count of seeds, refuses it instead of reading 12.
    /// </summary>
    public static bool LooksGrouped(string? text) => text is not null && Grouped().IsMatch(text.Trim());

    [GeneratedRegex(@"^[+-]?[1-9][0-9]{0,2}([.,][0-9]{3})+$")]
    private static partial Regex Grouped();

    /// <summary>The number for a box, without trailing zeros and with every other decimal it has.</summary>
    public static string? Show(decimal? value) => value?.ToString("0.############################", CultureInfo.CurrentCulture);
}
