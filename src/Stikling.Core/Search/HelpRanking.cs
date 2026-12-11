namespace Stikling.Core.Search;

/// <summary>
/// Ranks Help questions for a search query with the same rules as <see cref="PageMatcher"/>: every
/// word of the query must be the start of a word in the question or the answer, and questions that
/// match come before answers that only match on their own.
/// </summary>
public static class HelpRanking
{
    /// <summary>The indexes of the items that match the query, best first.</summary>
    public static IReadOnlyList<int> Rank(string? query, IReadOnlyList<(string Question, string Answer)> items) =>
        PageMatcher.Match(query, [.. items.Select(item => (item.Question, item.Answer))], withSynonyms: true);
}
