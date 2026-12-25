using System.Text.RegularExpressions;
using System.Xml.Linq;
using Stikling.Core.Guides;
using Stikling.Core.Help;

namespace Stikling.Core.Tests;

/// <summary>
/// The Help page is structure in Core and text in Stikling.Web's Resources/Help.resx and Calendar.resx.
/// These keep the two in step: every question the page asked before is still asked once, in both languages,
/// under a name a link in the app still finds, and shown in a way the model can render without the page.
/// docs/dev/help-page.md has the page itself.
/// </summary>
public class HelpBookTests
{
    private static readonly string[] ResourceFiles = ["Help.resx", "Help.da.resx", "Calendar.resx", "Calendar.da.resx"];

    /// <summary>The nine topics the page had before it was regrouped. Links to them stand in the app.</summary>
    private static readonly string[] LegacyTopics =
        ["start", "data", "plants", "rooms", "propagations", "today", "history", "pests", "supplies"];

    /// <summary>The forty three questions the page had on an element of its own, which links in the app name.</summary>
    private static readonly string[] LegacyEntries =
    [
        "guides", "share-collection", "collection-roles", "stocktake", "collection-numbers", "plant-story",
        "describe-plant", "catalogue", "labels", "label-qr", "plant-link", "name-check", "delete-plant",
        "recently-removed", "sellers", "own-kinds-of-care", "care-intervals", "swap", "swap-list", "promises",
        "compare", "share-list", "what-it-likes", "care-suggestions", "toxic-to-pets", "flowering", "variegated",
        "wishlist", "orders", "money", "week-ahead", "notifications", "calendar", "reference-photos",
        "describe-photo", "photos-from-computer", "same-angle", "compare-photos", "mark-up-photos", "growth",
        "add-photos", "attach-files", "shelf-photos"
    ];

    /// <summary>The answers that are only where the app has accounts, which is what the page hides.</summary>
    private static readonly string[] NeedsAnAccount =
    [
        "NeedAccount", "Passkey", "WhenSync", "ThereLimitOnPhotos", "HappensWhenSignOut", "SeeServerHasAboutMe",
        "DeleteAccount", "ShareCollection", "CollectionRoles", "OpenSharedCollection", "LeaveCollection",
        "WhoSeesName", "GetNotificationEachDay", "WhyDidnTNotificationCome", "NotificationsOnIPhone",
        "WillTellMeWater", "HelpCanISee", "HelpWho"
    ];

    /// <summary>The few answers worth reading first.</summary>
    private static readonly string[] ReadFirst =
        ["StiklingFor", "WhereStart", "TryBeforeAddingOwnPlants", "PutOnPhoneSHome", "BackUp", "WorkWithoutSignal"];

    private static readonly Lazy<Dictionary<string, Dictionary<string, string>>> Texts =
        new(() => ResourceFiles.ToDictionary(file => file, Read));

    public static TheoryData<string> TopicIds => new(HelpBook.Topics.Select(t => t.Id));

    [Fact]
    public void The_page_has_thirteen_topics_and_asks_no_question_twice()
    {
        Assert.Equal(13, HelpBook.Topics.Count);
        Assert.Equal(4, HelpBook.Topics.Select(t => t.Band).Distinct().Count());
        Assert.Equal(244, HelpBook.AllEntries.Count);
        Assert.Equal(HelpBook.Topics.Count, HelpBook.Topics.Select(t => t.Id).Distinct().Count());
        Assert.Equal(HelpBook.AllEntries.Count, HelpBook.AllEntries.Select(e => e.Id).Distinct().Count());
        Assert.Equal(HelpBook.Topics.Sum(t => t.Entries.Count), HelpBook.AllEntries.Count);
        Assert.All(HelpBook.Topics, topic => Assert.NotNull(HelpBook.FindTopic(topic.Id)));
    }

    [Fact]
    public void Every_question_in_the_two_resource_files_is_asked_once()
    {
        var asked = English(HelpSource.Help).Keys
            .Where(key => key.EndsWith('Q'))
            .Concat(["HelpCanISeeQ", "HelpWhoQ"])
            .ToList();
        var inBook = HelpBook.AllEntries.Select(e => e.QuestionKey).ToList();

        Assert.Equal(244, asked.Count);
        Assert.Equal(asked.Order(), inBook.Order());
        Assert.All(HelpBook.AllEntries.Where(e => e.Source == HelpSource.Help),
            e => Assert.True(English(HelpSource.Help).ContainsKey(e.QuestionKey), e.QuestionKey));
        Assert.All(HelpBook.AllEntries.Where(e => e.Source == HelpSource.Calendar),
            e => Assert.True(English(HelpSource.Calendar).ContainsKey(e.QuestionKey), e.QuestionKey));

        // The two the calendar answers are not on the Help page's own text, so they cannot be read from there
        Assert.False(English(HelpSource.Help).ContainsKey("HelpCanISeeQ"));
    }

    [Fact]
    public void Every_question_and_answer_has_English_and_Danish()
    {
        foreach (var entry in HelpBook.AllEntries)
        {
            var english = English(entry.Source);
            var danish = Danish(entry.Source);
            foreach (var key in entry.Keys)
            {
                Assert.True(english.TryGetValue(key, out var en) && en.Length > 0, key + " has no English");
                Assert.True(danish.TryGetValue(key, out var da) && da.Length > 0, key + " has no Danish");
            }
        }
    }

    [Fact]
    public void Every_title_line_and_heading_has_English_and_Danish()
    {
        foreach (var topic in HelpBook.Topics)
        {
            var keys = new[] { topic.TitleKey, topic.LeadKey }.Concat(topic.Groups.Select(g => g.TitleKey));
            foreach (var key in keys)
            {
                Assert.True(Texts.Value["Help.resx"].TryGetValue(key, out var en) && en.Length > 0, key + " has no English");
                Assert.True(Texts.Value["Help.da.resx"].TryGetValue(key, out var da) && da.Length > 0, key + " has no Danish");
            }
        }
    }

    [Fact]
    public void The_two_languages_hold_the_same_texts()
    {
        Assert.Equal(Texts.Value["Help.resx"].Keys.Order(), Texts.Value["Help.da.resx"].Keys.Order());
        Assert.Equal(Texts.Value["Calendar.resx"].Keys.Order(), Texts.Value["Calendar.da.resx"].Keys.Order());
    }

    [Fact]
    public void Every_name_the_page_had_before_still_points_at_its_question()
    {
        Assert.Equal(9, LegacyTopics.Length);
        Assert.All(LegacyTopics, id => Assert.NotNull(HelpBook.FindTopic(id)));

        Assert.Equal(43, LegacyEntries.Length);
        Assert.Equal(LegacyEntries.Length, LegacyEntries.Distinct().Count());
        foreach (var id in LegacyEntries)
        {
            Assert.True(HelpBook.FindEntry(id) is not null, "help#" + id + " points at nothing");
            Assert.NotNull(HelpBook.TopicOf(id));
            Assert.NotNull(HelpBook.GroupOf(id));
            Assert.Equal(id, HelpBook.Resolve("help#" + id)?.Entry?.Id);
        }

        // The name check is the one a plant's page links to, and it is now under the names
        Assert.NotNull(HelpBook.FindEntry("name-check"));
        Assert.Equal(HelpBook.Names, HelpBook.TopicOf("name-check")?.Id);
    }

    [Fact]
    public void A_fragment_points_at_a_topic_or_a_question()
    {
        Assert.Equal(HelpBook.Start, HelpBook.Resolve("help#start")?.Topic.Id);
        Assert.Equal(HelpBook.Start, HelpBook.Resolve("#start")?.Topic.Id);
        Assert.Equal(HelpBook.Start, HelpBook.Resolve("start")?.Topic.Id);
        Assert.Equal(HelpBook.Data, HelpBook.Resolve("help?from=pests#data")?.Topic.Id);
        Assert.Equal("back-up", HelpBook.Resolve("help#back-up")?.Entry?.Id);
        Assert.Equal(HelpBook.Data, HelpBook.Resolve("help#back-up")?.Topic.Id);

        Assert.Null(HelpBook.Resolve("not-a-question"));
        Assert.Null(HelpBook.Resolve("help"));
        Assert.Null(HelpBook.Resolve("   "));
        Assert.Null(HelpBook.Resolve(null));
    }

    [Fact]
    public void Every_question_knows_the_topic_and_heading_it_stands_under()
    {
        foreach (var topic in HelpBook.Topics)
        {
            foreach (var entry in topic.Entries)
            {
                Assert.Equal(topic.Id, HelpBook.TopicOf(entry.Id)?.Id);
                Assert.Equal(entry.Group, HelpBook.GroupOf(entry.Id)?.Id);
                Assert.Equal(entry, HelpBook.FindEntry(entry.Id));
            }
        }

        Assert.Null(HelpBook.TopicOf("nothing-here"));
        Assert.Null(HelpBook.GroupOf("nothing-here"));
        Assert.Null(HelpBook.FindEntry(" "));
        Assert.Null(HelpBook.FindTopic(null));
    }

    [Theory]
    [MemberData(nameof(TopicIds))]
    public void A_topic_has_two_to_five_headings_and_no_more_than_thirty_two_questions(string id)
    {
        var topic = HelpBook.FindTopic(id)!;

        Assert.InRange(topic.Groups.Count, 2, 5);
        Assert.Equal(topic.Groups.Count, topic.Groups.Select(g => g.Id).Distinct().Count());
        Assert.InRange(topic.Entries.Count, 1, 32);
        Assert.All(topic.Entries, entry => Assert.Contains(entry.Group, topic.Groups.Select(g => g.Id)));
        Assert.All(topic.Groups, group => Assert.InRange(topic.Entries.Count(e => e.Group == group.Id), 1, 12));
    }

    [Fact]
    public void The_answers_to_read_first_are_few()
    {
        var readFirst = HelpBook.AllEntries.Where(e => e.Essential).Select(e => e.Key).ToList();

        Assert.InRange(readFirst.Count, 1, 8);
        Assert.Equal(ReadFirst.Order(), readFirst.Order());
    }

    [Fact]
    public void The_answers_that_need_an_account_are_the_ones_the_page_hides()
    {
        var needsOne = HelpBook.AllEntries
            .Where(e => e.Needs == HelpAvailability.AccountAvailable)
            .Select(e => e.Key)
            .ToList();

        Assert.Equal(18, needsOne.Count);
        Assert.Equal(NeedsAnAccount.Order(), needsOne.Order());
    }

    [Fact]
    public void An_answer_holds_only_the_tags_the_page_shows()
    {
        string[] allowed = ["em", "strong", "b", "a", "br"];
        var tag = new Regex("<(/?)([a-zA-Z0-9]+)");

        foreach (var entry in HelpBook.AllEntries)
        {
            var english = English(entry.Source);
            foreach (var key in entry.Keys)
                foreach (Match match in tag.Matches(english[key]))
                    Assert.True(allowed.Contains(match.Groups[2].Value.ToLowerInvariant()),
                        key + " has <" + match.Groups[2].Value + "> in it");
        }
    }

    [Fact]
    public void A_paragraph_with_a_tag_in_it_is_shown_as_markup()
    {
        foreach (var entry in HelpBook.AllEntries)
        {
            var english = English(entry.Source);
            foreach (var block in entry.Blocks)
            {
                if (block is HelpText { Markup: false } text)
                    Assert.False(english[text.Key].Contains('<'), text.Key + " has a tag and would be shown as plain text");
                if (block is HelpFilled { Markup: false } filled)
                    Assert.False(english[filled.Key].Contains('<'), filled.Key + " has a tag and would be shown as plain text");
            }
        }
    }

    [Fact]
    public void A_text_with_a_value_in_it_is_the_one_that_gets_it()
    {
        foreach (var entry in HelpBook.AllEntries)
        {
            var english = English(entry.Source);
            foreach (var block in entry.Blocks)
            {
                switch (block)
                {
                    case HelpText text:
                        Assert.False(english[text.Key].Contains("{0}"), text.Key + " has a value and nothing to fill it with");
                        break;

                    case HelpFilled filled:
                        Assert.Contains("{0}", english[filled.Key]);
                        Assert.DoesNotContain("{0}", english[filled.VariantKey]);
                        if (filled.OtherwiseKey is not null)
                            Assert.DoesNotContain("{0}", english[filled.OtherwiseKey]);
                        break;

                    case HelpExplanation explanation:
                        Assert.Contains("{0}", english[explanation.Key]);
                        break;
                }
            }
        }
    }

    [Fact]
    public void No_answer_keeps_a_value_in_it_with_or_without_an_account()
    {
        foreach (var accountAvailable in new[] { true, false })
        {
            foreach (var entry in HelpBook.AllEntries)
            {
                var english = English(entry.Source);
                foreach (var answer in Answers(entry, english, accountAvailable))
                    Assert.DoesNotContain("{0}", answer);
            }
        }
    }

    [Fact]
    public void The_guide_and_the_questions_an_answer_points_at_exist()
    {
        foreach (var entry in HelpBook.AllEntries)
        {
            IReadOnlyList<string> guides = entry.Guides ?? [];
            IReadOnlyList<string> related = entry.Related ?? [];

            Assert.All(guides, id => Assert.NotNull(GuideBook.Find(id)));
            Assert.Equal(related.Count, related.Distinct().Count());
            foreach (var id in related)
            {
                var other = HelpBook.FindEntry(id);
                Assert.True(other is not null, entry.Id + " points at " + id);
                Assert.NotEqual(entry.Id, id);
                Assert.Contains(entry.Id, other!.Related ?? []);
            }
        }

        Assert.Contains(HelpBook.AllEntries, e => e.Guides?.Count > 0);
        Assert.Contains(HelpBook.AllEntries, e => e.Related?.Count > 0);
    }

    [Fact]
    public void A_page_an_answer_opens_is_a_page_of_the_app()
    {
        var pages = Regex.Matches(File.ReadAllText(Path.Combine(WebFolder(), "Services", "AppPages.cs")), "new\\(\"([^\"]+)\",")
            .Select(match => match.Groups[1].Value)
            .ToHashSet();
        Assert.NotEmpty(pages);

        var opens = HelpBook.AllEntries.Select(e => e.Opens).OfType<IReadOnlyList<HelpOpen>>().SelectMany(o => o).ToList();
        foreach (var open in opens)
        {
            Assert.Contains(open.Href, pages);
            Assert.True(Texts.Value["Help.resx"].ContainsKey(open.LabelKey), open.LabelKey);
        }
    }

    [Fact]
    public void Every_link_to_the_Help_page_in_the_app_points_at_something_here()
    {
        var link = new Regex("help[^\"'\\s]*#([a-z0-9-]+)");
        var checkedLinks = 0;

        foreach (var file in Directory.EnumerateFiles(Path.Combine(RepoRoot(), "src"), "*.razor", SearchOption.AllDirectories))
        {
            if (file.Contains(Path.DirectorySeparatorChar + "obj" + Path.DirectorySeparatorChar)
                || file.Contains(Path.DirectorySeparatorChar + "bin" + Path.DirectorySeparatorChar))
                continue;

            foreach (Match match in link.Matches(File.ReadAllText(file)))
            {
                checkedLinks++;
                Assert.True(HelpBook.Resolve(match.Groups[1].Value) is not null,
                    Path.GetFileName(file) + " links to " + match.Value);
            }
        }

        Assert.True(checkedLinks > 0, "No link to the Help page was found to check.");
    }

    /// <summary>The answers of a question, with the value each one gets, as the page would show them.</summary>
    private static IEnumerable<string> Answers(HelpEntry entry, Dictionary<string, string> text, bool accountAvailable)
    {
        foreach (var block in entry.Blocks)
        {
            switch (block)
            {
                case HelpText plain when Shown(plain.When, accountAvailable):
                    yield return text[plain.Key];
                    break;

                case HelpFilled filled when Shown(filled.When, accountAvailable):
                    var variant = accountAvailable ? text[filled.VariantKey] : filled.OtherwiseKey is null ? "" : text[filled.OtherwiseKey];
                    yield return text[filled.Key].Replace("{0}", variant);
                    break;

                case HelpExplanation explanation:
                    yield return text[explanation.Key].Replace("{0}", "LECA");
                    break;
            }
        }
    }

    private static bool Shown(HelpWhen when, bool accountAvailable) => when switch
    {
        HelpWhen.AccountAvailable => accountAvailable,
        HelpWhen.NoAccount => !accountAvailable,
        _ => true
    };

    private static Dictionary<string, string> English(HelpSource source) =>
        Texts.Value[source == HelpSource.Calendar ? "Calendar.resx" : "Help.resx"];

    private static Dictionary<string, string> Danish(HelpSource source) =>
        Texts.Value[source == HelpSource.Calendar ? "Calendar.da.resx" : "Help.da.resx"];

    private static string RepoRoot()
    {
        var folder = new DirectoryInfo(AppContext.BaseDirectory);
        while (folder is not null && !File.Exists(Path.Combine(folder.FullName, "Stikling.slnx")))
            folder = folder.Parent;
        return folder?.FullName ?? throw new InvalidOperationException("Stikling.slnx not found.");
    }

    private static string WebFolder() => Path.Combine(RepoRoot(), "src", "Stikling.Web");

    private static Dictionary<string, string> Read(string file) =>
        XDocument.Load(Path.Combine(WebFolder(), "Resources", file)).Root!
            .Elements("data")
            .ToDictionary(d => d.Attribute("name")!.Value, d => d.Element("value")!.Value);
}
