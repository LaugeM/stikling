namespace Stikling.Core.Search;

/// <summary>
/// A piece of a note or an answer around the first match, cut between words, with the matches found in
/// what is left, so a page can show the text as it was written with the matches in bold.
/// </summary>
public static class TextSnippet
{
    /// <summary>How much of the text before the first match is kept.</summary>
    public const int BeforeMatch = 60;

    /// <summary>How much of the text after the first match is kept.</summary>
    public const int AfterMatch = 80;

    /// <summary>
    /// About 60 characters before the first match and 80 after, cut between words, with the matches
    /// found in what is left. The ranges count from the start of the snippet, ellipsis included. A text
    /// the words are not in is shown from its start. The words are folded, as <see cref="SearchText.Fold"/>
    /// folds them.
    /// </summary>
    public static (string Snippet, IReadOnlyList<TextRange> Ranges) Around(string? text, IReadOnlyList<string> words)
    {
        var original = text ?? "";
        return Around(original, FoldedText.From(original), words);
    }

    /// <summary>Where the words stand in the text as it was written, in order and not overlapping.</summary>
    public static IReadOnlyList<TextRange> Matches(string? text, IReadOnlyList<string> words)
    {
        var original = text ?? "";
        return Ranges(FoldedText.From(original), words, 0, original.Length);
    }

    internal static (string Snippet, IReadOnlyList<TextRange> Ranges) Around(string text, FoldedText folded, IReadOnlyList<string> words)
    {
        var firstAt = int.MaxValue;
        var firstLength = 0;
        foreach (var word in words)
        {
            // A word that matched through something other than the text isn't in it
            var at = folded.Text.IndexOf(word, StringComparison.Ordinal);
            if (at >= 0 && (at < firstAt || at == firstAt && word.Length > firstLength))
            {
                firstAt = at;
                firstLength = word.Length;
            }
        }

        // Every word matched somewhere else, so there's nothing in the text to show around
        if (firstAt == int.MaxValue)
        {
            var cut = Math.Min(text.Length, BeforeMatch + AfterMatch);
            return (cut < text.Length ? text[..cut].TrimEnd() + "…" : text, []);
        }

        var matchStart = folded.StartOf(firstAt);
        var matchEnd = folded.EndOf(firstAt + firstLength - 1);

        var start = Math.Max(0, matchStart - BeforeMatch);
        if (start > 0 && text[start - 1] != ' ')
        {
            var space = text.IndexOf(' ', start);
            start = space >= 0 && space < matchStart ? space + 1 : text.LastIndexOf(' ', matchStart) + 1;
        }

        var end = Math.Min(text.Length, matchEnd + AfterMatch);
        if (end < text.Length && text[end] != ' ')
        {
            var space = text.LastIndexOf(' ', end - 1);
            if (space >= matchEnd)
                end = space;
            else
            {
                var next = text.IndexOf(' ', end);
                end = next >= 0 ? next : text.Length;
            }
        }

        var prefix = start > 0 ? "…" : "";
        var suffix = end < text.Length ? "…" : "";
        var snippet = prefix + text[start..end] + suffix;

        return (snippet, [.. Ranges(folded, words, start, end)
            .Select(range => new TextRange(range.Start - start + prefix.Length, range.Length))]);
    }

    /// <summary>
    /// Where the words stand in the text as it was written, between <paramref name="from"/> and
    /// <paramref name="to"/>, with the ones that run into each other joined.
    /// </summary>
    internal static IReadOnlyList<TextRange> Ranges(FoldedText folded, IReadOnlyList<string> words, int from, int to)
    {
        var hits = new List<(int Start, int End)>();
        foreach (var word in words)
        {
            if (word.Length == 0)
                continue;
            for (var at = folded.Text.IndexOf(word, StringComparison.Ordinal); at >= 0;
                at = folded.Text.IndexOf(word, at + 1, StringComparison.Ordinal))
            {
                var start = Math.Max(from, folded.StartOf(at));
                var end = Math.Min(to, folded.EndOf(at + word.Length - 1));
                if (end > start)
                    hits.Add((start, end));
            }
        }

        var merged = new List<TextRange>();
        var openStart = -1;
        var openEnd = -1;
        foreach (var (start, end) in hits.OrderBy(hit => hit.Start))
        {
            if (openStart >= 0 && start <= openEnd)
                openEnd = Math.Max(openEnd, end);
            else
            {
                if (openStart >= 0)
                    merged.Add(new TextRange(openStart, openEnd - openStart));
                openStart = start;
                openEnd = end;
            }
        }

        if (openStart >= 0)
            merged.Add(new TextRange(openStart, openEnd - openStart));
        return merged;
    }
}
