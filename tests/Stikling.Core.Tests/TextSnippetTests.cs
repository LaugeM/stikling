using Stikling.Core.Search;

namespace Stikling.Core.Tests;

/// <summary>
/// The piece of a note or an answer a search shows: the text around the first match, cut between words, with
/// where the matches stand in it, so a page can put them in bold where they were written.
/// </summary>
public class TextSnippetTests
{
    [Fact]
    public void A_short_text_is_shown_whole_with_the_matches_marked()
    {
        const string text = "Saw mealybugs on the new leaf";

        var (snippet, ranges) = TextSnippet.Around(text, Words("mealybugs", "new"));

        Assert.Equal(text, snippet);
        Assert.Equal(["mealybugs", "new"], Marks(snippet, ranges));
    }

    [Fact]
    public void A_long_text_is_cut_between_words_with_an_ellipsis_at_each_cut_end()
    {
        var before = string.Join(' ', Enumerable.Repeat("before", 30));
        var after = string.Join(' ', Enumerable.Repeat("after", 40));
        var text = $"{before} Mealybugs {after}";

        var (snippet, ranges) = TextSnippet.Around(text, Words("mealybugs"));

        Assert.StartsWith("…before", snippet);
        Assert.EndsWith("after…", snippet);
        var inner = snippet.Trim('…');
        Assert.InRange(inner.IndexOf("Mealybugs", StringComparison.Ordinal), 1, TextSnippet.BeforeMatch);
        Assert.InRange(inner.Length - inner.IndexOf("Mealybugs", StringComparison.Ordinal) - "Mealybugs".Length,
            TextSnippet.AfterMatch - 10, TextSnippet.AfterMatch);
        Assert.Equal(["Mealybugs"], Marks(snippet, ranges));
    }

    [Fact]
    public void A_text_the_words_are_not_in_is_shown_from_its_start()
    {
        var text = string.Join(' ', Enumerable.Repeat("leaf", 40));

        var (snippet, ranges) = TextSnippet.Around(text, Words("nowhere"));

        Assert.StartsWith("leaf leaf", snippet);
        Assert.EndsWith("…", snippet);
        Assert.InRange(snippet.Length, TextSnippet.BeforeMatch + TextSnippet.AfterMatch,
            TextSnippet.BeforeMatch + TextSnippet.AfterMatch + 1);
        Assert.Empty(ranges);
    }

    [Fact]
    public void A_danish_letter_is_marked_where_it_stands_though_it_folds_into_two()
    {
        // "pærer" folds into six letters, so a range counted in folded letters would be one place too far
        const string text = "Køb blåbær og pærer i dag";

        var (snippet, ranges) = TextSnippet.Around(text, Words("pærer"));

        Assert.Equal(text, snippet);
        Assert.Equal(["pærer"], Marks(snippet, ranges));
    }

    [Fact]
    public void A_match_that_ends_inside_a_folded_letter_covers_the_whole_letter()
    {
        const string text = "en pære i glasset";

        var (snippet, ranges) = TextSnippet.Around(text, Words("pæ"));

        Assert.Equal(text, snippet);
        Assert.Equal(["pæ"], Marks(snippet, ranges));
    }

    [Fact]
    public void Matches_that_run_into_each_other_are_one_mark()
    {
        const string text = "mealybugs on the stem";

        var (snippet, ranges) = TextSnippet.Around(text, Words("meal", "mealybugs"));

        Assert.Equal(text, snippet);
        Assert.Equal(["mealybugs"], Marks(snippet, ranges));
    }

    [Fact]
    public void The_marks_of_a_whole_text_stand_where_the_words_are_written()
    {
        const string text = "Æbler og pærer";

        var ranges = TextSnippet.Matches(text, Words("æbler", "pærer"));

        Assert.Equal(["Æbler", "pærer"], Marks(text, ranges));
    }

    [Fact]
    public void A_blank_text_keeps_the_words_from_matching_anything()
    {
        var missing = TextSnippet.Around(null, Words("backup"));
        var blank = TextSnippet.Around("", Words("backup"));

        Assert.Equal("", missing.Snippet);
        Assert.Empty(missing.Ranges);
        Assert.Equal("", blank.Snippet);
        Assert.Empty(blank.Ranges);
        Assert.Empty(TextSnippet.Matches(null, Words("backup")));
    }

    /// <summary>The words as the search holds them, folded, from what a person typed.</summary>
    private static IReadOnlyList<string> Words(params string[] words) => [.. words.Select(SearchText.Fold)];

    private static string[] Marks(string text, IReadOnlyList<TextRange> ranges) =>
        [.. ranges.Select(range => text.Substring(range.Start, range.Length))];
}
