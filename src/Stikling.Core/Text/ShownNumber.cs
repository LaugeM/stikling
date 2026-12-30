using System.Globalization;
using System.Text.RegularExpressions;

namespace Stikling.Core.Text;

/// <summary>
/// Numbers in text people read, with the decimal sign of the language: "7,5" in Danish and "7.5" in English.
/// Text that is saved is made with <see cref="SavedText.InEnglish"/> or <c>HistoryText.English</c>, which switch
/// the language, so a number written here inside them keeps its point. Never use it for a value that is stored,
/// put in a CSV file, compared or read again.
/// </summary>
public static partial class ShownNumber
{
    // The language of the text, not CurrentCulture: SavedText only switches the language
    private static CultureInfo Culture => CultureInfo.CurrentUICulture;

    /// <summary>The number with up to two decimals, like "7,5", or in another <paramref name="format"/>.</summary>
    public static string Of(decimal value, string format = "0.##") => value.ToString(format, Culture);

    /// <summary>A number that is stored as text, like "12.5", with only its point changed.</summary>
    public static string OfStored(string stored) => stored.Replace(".", Culture.NumberFormat.NumberDecimalSeparator);

    /// <summary>
    /// The doses of a saved history line, like "Silica, 0.5 ml/L + Bloom 7.5, 5 ml per 1.5 L". Only the amounts
    /// change. The names, and a note an old line has after them, stay as they were typed.
    /// </summary>
    public static string InSavedDoses(string saved) =>
        SavedDose().Replace(saved, dose => OfStored(dose.Value));

    [GeneratedRegex(@", [0-9]+(?:\.[0-9]+)? (?:ml|g|drops?)(?:/L| per [0-9]+(?:\.[0-9]+)? (?:L|ml))(?= \+ | · |$)", RegexOptions.CultureInvariant)]
    private static partial Regex SavedDose();
}
