namespace Stikling.Core.Search;

/// <summary>
/// Everyday words that mean the same in English and Danish, so either one finds the other: on the Help page,
/// in its search (<see cref="HelpSearch"/>) and in the Search page's words.
/// </summary>
public static class SearchSynonyms
{
    /// <summary>The pairs.</summary>
    public static readonly IReadOnlyList<(string A, string B)> Pairs =
    [
        ("backup", "sikkerhedskopi"),
        ("map", "kort"),
        ("room", "rum"),
        ("spot", "plads"),
        ("cutting", "stikling"),
        ("pest", "skadedyr"),
        ("water", "vand"),
        ("light", "lys"),
        ("settings", "indstillinger"),
        ("holiday", "ferie"),
        ("away", "væk"),
        ("sitter", "passer"),
    ];

    private static readonly Dictionary<string, string[]> Partners = Build();

    /// <summary>The folded word, then the folded words that mean the same.</summary>
    public static IReadOnlyList<string> WithSynonyms(string foldedWord) =>
        Partners.TryGetValue(foldedWord, out var partners) ? [foldedWord, .. partners] : [foldedWord];

    private static Dictionary<string, string[]> Build()
    {
        var partners = new Dictionary<string, List<string>>();
        void Add(string from, string to)
        {
            if (!partners.TryGetValue(from, out var list))
                partners[from] = list = [];
            list.Add(to);
        }

        foreach (var (a, b) in Pairs)
        {
            var fa = SearchText.Fold(a);
            var fb = SearchText.Fold(b);
            Add(fa, fb);
            Add(fb, fa);
        }
        return partners.ToDictionary(p => p.Key, p => p.Value.ToArray());
    }
}
