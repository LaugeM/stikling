using System.Text;

namespace Stikling.Core.Search;

/// <summary>
/// Matches a search query against a list of pages: every word of the query must be the start of a
/// word in the page's title or in its everyday search words. Pages that match in their title come
/// before pages that only match through their words, and ties keep the order of the list. With
/// <c>withSynonyms</c>, a word also matches the words <see cref="SearchSynonyms"/> gives for it.
/// </summary>
public static class PageMatcher
{
    /// <summary>
    /// The indexes of the pages that match the query, best first. "kort" matches "Kort over hjemmet",
    /// "rod" matches "Rød", but "ort" does not match "kort": a word has to start the whole word.
    /// </summary>
    public static IReadOnlyList<int> Match(string? query, IReadOnlyList<(string Title, string Words)> pages, bool withSynonyms = false)
    {
        var queryWords = SearchText.Words(query);
        if (queryWords.Count == 0 || pages.Count == 0)
            return [];

        var matched = new List<(int Index, bool TitleMatch)>(pages.Count);
        for (var i = 0; i < pages.Count; i++)
        {
            var titleWords = SplitWords(pages[i].Title);
            var wordWords = SplitWords(pages[i].Words);
            var titleMatch = true;
            var anyMatch = true;
            foreach (var word in queryWords)
            {
                var wanted = withSynonyms ? SearchSynonyms.WithSynonyms(word) : [word];
                var inTitle = titleWords.Any(w => wanted.Any(x => w.StartsWith(x, StringComparison.Ordinal)));
                var inWords = wordWords.Any(w => wanted.Any(x => w.StartsWith(x, StringComparison.Ordinal)));
                if (!inTitle && !inWords)
                {
                    anyMatch = false;
                    break;
                }
                titleMatch &= inTitle;
            }
            if (anyMatch)
                matched.Add((i, titleMatch));
        }

        return [.. matched
            .OrderByDescending(m => m.TitleMatch)
            .ThenBy(m => m.Index)
            .Select(m => m.Index)];
    }

    /// <summary>The words of a text, folded, split on anything that isn't a letter or digit.</summary>
    internal static List<string> SplitWords(string? text)
    {
        var folded = SearchText.Fold(text);
        var words = new List<string>();
        var current = new StringBuilder();
        foreach (var c in folded)
        {
            if (char.IsLetterOrDigit(c))
            {
                current.Append(c);
            }
            else if (current.Length > 0)
            {
                words.Add(current.ToString());
                current.Clear();
            }
        }
        if (current.Length > 0)
            words.Add(current.ToString());
        return words;
    }
}
