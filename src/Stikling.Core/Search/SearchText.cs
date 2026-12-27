using System.Globalization;
using System.Text;

namespace Stikling.Core.Search;

/// <summary>Makes text comparable for search: no accents, no capitals.</summary>
public static class SearchText
{
    /// <summary>
    /// "Café" becomes "cafe" and "ALOCASIA" becomes "alocasia". Null becomes an empty string. The Danish
    /// letters go the way å already did by losing its ring: å to a, ø to o (as ö), and æ to ae, so
    /// "Blåbær" and "blabaer" find each other and so do "Rød" and "rod".
    /// </summary>
    public static string Fold(string? text)
    {
        if (string.IsNullOrEmpty(text))
            return "";
        if (Ascii.IsValid(text))
            return text.ToLowerInvariant();
        var folded = new StringBuilder(text.Length);
        foreach (var rune in text.EnumerateRunes())
            FoldedText.Append(folded, rune, null, null, 0);
        return folded.ToString();
    }

    /// <summary>The words of a query, folded. Empty for an empty or blank query.</summary>
    public static IReadOnlyList<string> Words(string? query) =>
        [.. (query ?? "")
            .Split((char[]?)null, StringSplitOptions.RemoveEmptyEntries)
            .Select(Fold)
            .Where(w => w.Length > 0)];
}

/// <summary>
/// Text folded for matching, with where each folded character came from in the original, so a match
/// can be shown in the text as it was written.
/// </summary>
internal sealed class FoldedText
{
    public string Text { get; }

    // Null for plain ASCII, where every character folds to one in the same place
    private readonly int[]? starts;
    private readonly int[]? ends;

    private FoldedText(string text, int[]? starts, int[]? ends)
    {
        Text = text;
        this.starts = starts;
        this.ends = ends;
    }

    /// <summary>Where the original character of a folded one starts.</summary>
    public int StartOf(int at) => starts is null ? at : starts[at];

    /// <summary>Where the original character of a folded one ends (exclusive).</summary>
    public int EndOf(int at) => ends is null ? at + 1 : ends[at];

    public static FoldedText From(string? original)
    {
        if (string.IsNullOrEmpty(original))
            return new("", null, null);
        if (Ascii.IsValid(original))
            return new(original.ToLowerInvariant(), null, null);

        var text = new StringBuilder(original.Length);
        var starts = new List<int>(original.Length);
        var ends = new List<int>(original.Length);
        var at = 0;
        foreach (var rune in original.EnumerateRunes())
        {
            Append(text, rune, starts, ends, at);
            at += rune.Utf16SequenceLength;
        }

        return new(text.ToString(), [.. starts], [.. ends]);
    }

    /// <summary>
    /// Adds the folded characters of one rune that starts at <paramref name="at"/> in the original, and
    /// where each came from when the lists are given.
    /// </summary>
    internal static void Append(StringBuilder text, Rune rune, List<int>? starts, List<int>? ends, int at)
    {
        var length = rune.Utf16SequenceLength;
        void Add(char c)
        {
            text.Append(c);
            starts?.Add(at);
            ends?.Add(at + length);
        }

        // Plain ASCII has no accents to drop
        if (rune.IsAscii)
        {
            Add(char.ToLowerInvariant((char)rune.Value));
            return;
        }

        // The Danish letters are in most Danish texts, so they skip the splitting below
        switch (rune.Value)
        {
            case 'å' or 'Å':
                Add('a');
                return;
            case 'ø' or 'Ø':
                Add('o');
                return;
            case 'æ' or 'Æ':
                Add('a');
                Add('e');
                return;
        }

        // Normalizing throws on a noncharacter like U+FFFE. None of them splits or has a lower case, so it stays as it is
        if (rune.Value is (>= 0xFDD0 and <= 0xFDEF) || (rune.Value & 0xFFFE) == 0xFFFE)
        {
            foreach (var c in rune.ToString())
                Add(c);
            return;
        }

        // An accented letter splits into the letter and a mark, and the mark is dropped
        foreach (var c in rune.ToString().Normalize(NormalizationForm.FormD))
        {
            if (CharUnicodeInfo.GetUnicodeCategory(c) == UnicodeCategory.NonSpacingMark)
                continue;
            switch (char.ToLowerInvariant(c))
            {
                // Letters of their own that don't split, folded like å, which does
                case 'ø':
                    Add('o');
                    break;
                case 'æ':
                    Add('a');
                    Add('e');
                    break;
                case var lower:
                    Add(lower);
                    break;
            }
        }
    }
}
