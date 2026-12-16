using System.Net;
using System.Text.RegularExpressions;
using System.Xml.Linq;
using Stikling.Core.Help;
using Stikling.Core.Search;

namespace Stikling.Core.Tests;

/// <summary>
/// The search on the Help page, which the page and the search panel share. The questions and answers come from
/// the real Resources/Help.resx and Calendar.resx, so a text that stops being found by the words it is looked
/// for by is caught here rather than by whoever cannot find it.
/// </summary>
public class HelpSearchTests
{
    private static readonly string[] ResourceFiles = ["Help.resx", "Help.da.resx", "Calendar.resx", "Calendar.da.resx"];

    private static readonly Lazy<Dictionary<string, Dictionary<string, string>>> Texts =
        new(() => ResourceFiles.ToDictionary(file => file, Read));

    private static readonly Regex Tag = new("<[^>]+>", RegexOptions.Compiled);

    private static readonly Regex Whitespace = new(@"\s{2,}", RegexOptions.Compiled);

    [Fact]
    public void A_danish_search_for_rum_puts_the_rooms_topic_and_its_first_answer_first()
    {
        var result = HelpSearch.Search("rum", Topics(danish: true));

        Assert.Equal(HelpBook.Rooms, result.Topics.FirstOrDefault()?.Id);
        Assert.Equal("rooms-spots-work", result.Strong.FirstOrDefault()?.EntryId);
    }

    [Fact]
    public void An_english_word_finds_the_danish_topic_and_answer_that_mean_it()
    {
        // "room" is not in the Danish text, but "rum" is, and the two words are in SearchSynonyms
        var result = HelpSearch.Search("room", Topics(danish: true));

        Assert.Equal(HelpBook.Rooms, result.Topics.FirstOrDefault()?.Id);
        Assert.Equal("rooms-spots-work", result.Strong.FirstOrDefault()?.EntryId);
    }

    [Fact]
    public void Rumme_is_only_the_start_of_a_word_and_never_a_strong_match_for_rum()
    {
        // rum takes an echoing letter before its ending (rummet, rummene), but rumme is a word of its own
        var result = HelpSearch.Search("rumme", Topics(danish: true));

        Assert.DoesNotContain(result.Strong, hit => hit.TopicId == HelpBook.Rooms);
    }

    [Theory]
    [InlineData("backup")]
    [InlineData("backups")]
    public void An_english_word_for_a_backup_finds_the_danish_answer(string query)
    {
        var result = HelpSearch.Search(query, Topics(danish: true));

        Assert.Contains(result.Strong, hit => hit.EntryId == "back-up");
    }

    [Fact]
    public void The_questions_that_need_an_account_are_only_found_where_there_are_accounts()
    {
        var calendar = HelpBook.FindEntry("calendar")!;
        var query = LongestWord(Question(calendar, danish: true));

        var withoutAccounts = HelpSearch.Search(query, Topics(danish: true));
        var withAccounts = HelpSearch.Search(query, Topics(accountAvailable: true, danish: true));

        Assert.DoesNotContain(withoutAccounts.Strong.Concat(withoutAccounts.Weak),
            hit => hit.EntryId is "calendar" or "help-who");
        Assert.Contains(withAccounts.Strong.Concat(withAccounts.Weak), hit => hit.EntryId == "calendar");
    }

    [Fact]
    public void Rum_finds_the_forms_with_an_echoing_letter_but_rumme_only_the_start_of_one()
    {
        var topics = Crafted("Hvor stort er rummet?", "Rummet står i den store stue.");

        Assert.Single(HelpSearch.Search("rum", topics).Strong);
        Assert.Empty(HelpSearch.Search("rumme", topics).Strong);
        Assert.Single(HelpSearch.Search("rumme", topics).Weak);
    }

    [Fact]
    public void An_english_word_finds_the_danish_word_it_means_in_a_plain_text()
    {
        var topics = Crafted("Hvor ofte skal jeg vande?", "Vanding sker sjældnere om vinteren.");

        Assert.Single(HelpSearch.Search("watering", topics).Strong);
    }

    [Fact]
    public void The_short_words_around_a_search_are_left_out_of_it()
    {
        var topics = Crafted("Hvordan virker rummet?", "Det står i stuen.");

        var plain = HelpSearch.Search("rum", topics);
        var withStopWords = HelpSearch.Search("hvordan virker rum", topics);

        Assert.Equal(plain.Strong.Count, withStopWords.Strong.Count);
        Assert.Equal(plain.Strong.First().EntryId, withStopWords.Strong.First().EntryId);
    }

    [Theory]
    [InlineData("qr", "QR-koder")]
    [InlineData("ph", "pH-værdi")]
    [InlineData("værdi", "pH-værdi")]
    public void Letters_digits_and_the_danish_letters_are_words_of_their_own(string query, string word)
    {
        var topics = Crafted($"Hvad er en {word}?", "Noget helt andet.");

        Assert.Single(HelpSearch.Search(query, topics).Strong);
    }

    [Fact]
    public void A_danish_letter_is_found_by_the_plain_letters_that_stand_for_it()
    {
        var topics = Crafted("Hvor står planten?", "Øverst på hylden.");

        var hit = Assert.Single(HelpSearch.Search("overst", topics).Strong);

        Assert.Equal(["Øverst"], Marks(hit.Snippet, hit.SnippetHighlights));
    }

    [Fact]
    public void An_answer_its_own_words_do_not_hold_is_only_weak()
    {
        var topics = new List<HelpSearchTopic>
        {
            new(HelpBook.Rooms, "Rum", "Rum og pladser",
                [new HelpSearchEntry("Rum", "other", "Hvad er en plads?", "Et sted i hjemmet.", false)])
        };

        var result = HelpSearch.Search("rum", topics);

        Assert.Empty(result.Strong);
        Assert.Single(result.Weak);
        Assert.Equal(HelpBook.Rooms, Assert.Single(result.Topics).Id);
    }

    [Fact]
    public void An_answer_that_holds_the_word_in_its_answers_comes_after_one_that_asks_it()
    {
        var topics = new List<HelpSearchTopic>
        {
            new(HelpBook.Rooms, "Rum", "",
            [
                new HelpSearchEntry("Rum og pladser", "answered", "Hvad er en plads?", "Et rum er et sted i hjemmet.", false),
                new HelpSearchEntry("Rum og pladser", "asked", "Hvad er et rum?", "Noget helt andet.", false)
            ])
        };

        var result = HelpSearch.Search("rum", topics);

        Assert.Equal(["asked", "answered"], result.Strong.Select(hit => hit.EntryId));
    }

    [Fact]
    public void Two_answers_worth_the_same_keep_the_order_of_the_page()
    {
        var topics = new List<HelpSearchTopic>
        {
            new(HelpBook.Rooms, "Rum", "",
            [
                new HelpSearchEntry("Rum og pladser", "first", "Hvad er et rum?", "Noget.", false),
                new HelpSearchEntry("Rum og pladser", "second", "Hvad er et andet rum?", "Noget andet.", false)
            ])
        };

        var result = HelpSearch.Search("rum", topics);

        Assert.Equal(["first", "second"], result.Strong.Select(hit => hit.EntryId));
    }

    [Fact]
    public void The_words_that_matched_are_marked_in_the_question_and_in_the_piece_of_the_answer()
    {
        var topics = Crafted("Hvor stort er rummet?", "Rummet står i den store stue.");

        var hit = Assert.Single(HelpSearch.Search("rum", topics).Strong);

        Assert.Equal(["rummet"], Marks(hit.Question, hit.QuestionHighlights));
        Assert.Equal(["Rummet"], Marks(hit.Snippet, hit.SnippetHighlights));
    }

    [Fact]
    public void A_long_answer_is_shown_as_a_piece_around_the_match()
    {
        var before = string.Join(' ', Enumerable.Repeat("ord", 30));
        var after = string.Join(' ', Enumerable.Repeat("ord", 40));
        var topics = Crafted("Hvad er et rum?", $"{before} rummet {after}");

        var hit = Assert.Single(HelpSearch.Search("rum", topics).Strong);

        Assert.StartsWith("…", hit.Snippet);
        Assert.EndsWith("…", hit.Snippet);
        Assert.Equal(["rummet"], Marks(hit.Snippet, hit.SnippetHighlights));
    }

    [Theory]
    [InlineData("")]
    [InlineData("   ")]
    [InlineData(null)]
    public void A_blank_search_finds_nothing(string? query) =>
        Assert.True(HelpSearch.Search(query, Topics()).IsEmpty);

    /// <summary>One topic with one question, for the rules about single words.</summary>
    private static IReadOnlyList<HelpSearchTopic> Crafted(string question, string answer) =>
    [
        new(HelpBook.Rooms, "Rum", "Rum og pladser",
            [new HelpSearchEntry("Rum og pladser", "rummet", question, answer, false)])
    ];

    /// <summary>The Help page as the search reads it, in one language and for one account state.</summary>
    private static IReadOnlyList<HelpSearchTopic> Topics(bool accountAvailable = false, bool danish = false) =>
    [
        .. HelpBook.Topics.Select(topic => new HelpSearchTopic(
            topic.Id,
            Text(danish ? "Help.da.resx" : "Help.resx", topic.TitleKey),
            Text(danish ? "Help.da.resx" : "Help.resx", topic.LeadKey),
            [.. topic.Entries
                .Where(entry => entry.Needs == HelpAvailability.Always || accountAvailable)
                .Select(entry => new HelpSearchEntry(
                    Text(danish ? "Help.da.resx" : "Help.resx", topic.Groups.First(group => group.Id == entry.Group).TitleKey),
                    entry.Id,
                    Question(entry, danish),
                    Answer(entry, accountAvailable, danish),
                    entry.Essential))]))
    ];

    private static string Question(HelpEntry entry, bool danish) =>
        Plain(Text(FileOf(entry.Source, danish), entry.QuestionKey));

    // The answers as the page shows them, with the one value each takes and with nothing left empty
    private static string Answer(HelpEntry entry, bool accountAvailable, bool danish)
    {
        var text = Texts.Value[FileOf(entry.Source, danish)];
        var parts = new List<string>();
        foreach (var block in entry.Blocks)
        {
            switch (block)
            {
                case HelpText plain when Shown(plain.When, accountAvailable):
                    parts.Add(text[plain.Key]);
                    break;

                case HelpFilled filled when Shown(filled.When, accountAvailable):
                    var value = accountAvailable
                        ? text[filled.VariantKey]
                        : filled.OtherwiseKey is null ? "" : text[filled.OtherwiseKey];
                    parts.Add(text[filled.Key].Replace("{0}", value));
                    break;

                case HelpExplanation explanation:
                    parts.Add(text[explanation.Key].Replace("{0}", "LECA"));
                    break;
            }
        }
        return Plain(string.Join(' ', parts));
    }

    private static bool Shown(HelpWhen when, bool accountAvailable) => when switch
    {
        HelpWhen.AccountAvailable => accountAvailable,
        HelpWhen.NoAccount => !accountAvailable,
        _ => true
    };

    private static string FileOf(HelpSource source, bool danish) =>
        (source == HelpSource.Calendar ? "Calendar" : "Help") + (danish ? ".da.resx" : ".resx");

    private static string Text(string file, string key) => Texts.Value[file][key];

    /// <summary>The longest word of a question, which is one the search has to find it by.</summary>
    private static string LongestWord(string question) =>
        Regex.Matches(question, @"[\p{L}\p{N}]+")
            .Select(match => match.Value)
            .Where(word => word.Length > 3)
            .OrderByDescending(word => word.Length)
            .First();

    // The text without its tags, its entities and its runs of space, as HelpTexts shows it
    private static string Plain(string text) =>
        Whitespace.Replace(WebUtility.HtmlDecode(Tag.Replace(text, "")), " ").Trim();

    private static string[] Marks(string text, IReadOnlyList<TextRange> ranges) =>
        [.. ranges.Select(range => text.Substring(range.Start, range.Length))];

    private static Dictionary<string, string> Read(string file) =>
        XDocument.Load(Path.Combine(RepoRoot(), "src", "Stikling.Web", "Resources", file)).Root!
            .Elements("data")
            .ToDictionary(data => data.Attribute("name")!.Value, data => data.Element("value")!.Value);

    private static string RepoRoot()
    {
        var folder = new DirectoryInfo(AppContext.BaseDirectory);
        while (folder is not null && !File.Exists(Path.Combine(folder.FullName, "Stikling.slnx")))
            folder = folder.Parent;
        return folder?.FullName ?? throw new InvalidOperationException("Stikling.slnx not found.");
    }
}
