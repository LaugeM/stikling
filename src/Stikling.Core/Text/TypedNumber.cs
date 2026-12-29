using System.Globalization;

namespace Stikling.Core.Text;

/// <summary>A number typed in a form: either decimal separator, never a thousands separator.
/// Empty is a deliberate clear; anything else that cannot be read stays in the form.</summary>
public static class TypedNumber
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

    public static string? Show(decimal? value) => value?.ToString(CultureInfo.CurrentCulture);
}
