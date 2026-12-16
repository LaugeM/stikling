using Stikling.Core.Search;
using System.Collections.Concurrent;
using System.Globalization;
using System.Net;
using System.Text.RegularExpressions;
using Stikling.Core.Help;
using Strings = Stikling.Web.Resources;
using static Stikling.Core.Text.Format;

namespace Stikling.Web.Services;

/// <summary>One part of an answer, ready to show: a paragraph, or the link to the list of guides.</summary>
public abstract record HelpPart;

/// <summary>A paragraph. <paramref name="Markup"/> says whether it has HTML in it, which is shown as it is.</summary>
public sealed record HelpParagraph(string Text, bool Markup) : HelpPart;

/// <summary>The link to the list of guides, which stands where a paragraph would.</summary>
public sealed record HelpGuideLink(string Href, string Text) : HelpPart;

/// <summary>A question with its answers, in the language of the app.</summary>
/// <param name="Id">The name in the address, help#Id.</param>
/// <param name="Question">The question.</param>
/// <param name="Parts">The answers, in the order they are shown.</param>
/// <param name="Essential">Whether it is one of the few answers worth reading first.</param>
public sealed record HelpEntryText(string Id, string Question, IReadOnlyList<HelpPart> Parts, bool Essential)
{
    /// <summary>
    /// The question and its answers as one line, for the search: the HTML and the entities taken out,
    /// and only the answers that fit the app for the person reading, so no two variants sit next to each other.
    /// </summary>
    public string Search { get; } =
        string.Join(' ', new[] { Plain(Question) }.Concat(Parts.Select(Part))).Replace("  ", " ").Trim();

    private static string Part(HelpPart part) => part switch
    {
        HelpParagraph paragraph => Plain(paragraph.Text),
        HelpGuideLink link => Plain(link.Text),
        _ => ""
    };

    // Whitespace is collapsed, since a tag in the middle of a sentence leaves a gap where it stood
    private static string Plain(string text) =>
        Whitespace.Replace(WebUtility.HtmlDecode(Tag.Replace(text, "")), " ").Trim();

    private static readonly Regex Tag = new("<[^>]+>", RegexOptions.Compiled);

    private static readonly Regex Whitespace = new(@"\s{2,}", RegexOptions.Compiled);
}

/// <summary>A heading with the questions that stand under it.</summary>
public sealed record HelpGroupText(string Id, string Title, IReadOnlyList<HelpEntryText> Entries);

/// <summary>One part of the Help page, with its text in the language of the app.</summary>
public sealed record HelpTopicText(string Id, string Title, string Lead, HelpBand Band, IReadOnlyList<HelpGroupText> Groups);

/// <summary>
/// The Help page in the language of the app, worked out once for each language and again for each
/// account state. The questions and their answers are in <see cref="HelpBook"/>, and the text is in
/// Resources/Help.resx and Resources/Calendar.resx. docs/dev/help-page.md has the rest.
/// </summary>
public static class HelpTexts
{
    /// <summary>
    /// The Help page's text, flattened for <see cref="HelpSearch"/>. The page and this panel both read it here,
    /// so a question is found by the same words in the search and on the Help page.
    /// </summary>
    public static IReadOnlyList<HelpSearchTopic> SearchTopics(bool accountAvailable) =>
    [
        .. HelpTexts.Topics(accountAvailable).Select(topic => new HelpSearchTopic(topic.Id, topic.Title, topic.Lead,
            [.. topic.Groups.SelectMany(group => group.Entries.Select(entry =>
                new HelpSearchEntry(group.Title, entry.Id, entry.Question, AnswerOf(entry), entry.Essential)))]))
    ];

    // What HelpEntryText.Search puts after the question is the answers, which is what the search reads
    private static string AnswerOf(HelpEntryText entry) =>
        entry.Search.StartsWith(entry.Question, StringComparison.Ordinal)
            ? entry.Search[entry.Question.Length..].Trim()
            : entry.Search;


    private static readonly ConcurrentDictionary<(string Culture, bool Account), IReadOnlyList<HelpTopicText>> byCulture = new();

    /// <summary>The topics, in the order the page shows them.</summary>
    /// <param name="accountAvailable">Whether the app has accounts here, which adds the answers that need one.</param>
    public static IReadOnlyList<HelpTopicText> Topics(bool accountAvailable) =>
        byCulture.GetOrAdd((CultureInfo.CurrentUICulture.Name, accountAvailable), key => Load(key.Account));

    /// <summary>Every question, in the order the page shows them.</summary>
    public static IReadOnlyList<HelpEntryText> AllEntries(bool accountAvailable) =>
        Topics(accountAvailable).SelectMany(t => t.Groups).SelectMany(g => g.Entries).ToList();

    /// <summary>The topic with this id, or null.</summary>
    public static HelpTopicText? Topic(string? id, bool accountAvailable) =>
        Topics(accountAvailable).FirstOrDefault(t => t.Id == id);

    /// <summary>The question with this id, or null.</summary>
    public static HelpEntryText? Entry(string? id, bool accountAvailable) =>
        AllEntries(accountAvailable).FirstOrDefault(e => e.Id == id);

    /// <summary>The few answers worth reading first.</summary>
    public static IReadOnlyList<HelpEntryText> Essential(bool accountAvailable) =>
        AllEntries(accountAvailable).Where(e => e.Essential).ToList();

    /// <summary>
    /// What a fragment of an address points at, or null when it names nothing here: "help#back-up",
    /// "#back-up" or "back-up". A topic id points at the topic, and an entry id at its question.
    /// </summary>
    public static (HelpTopicText Topic, HelpEntryText? Entry)? Resolve(string? fragment, bool accountAvailable)
    {
        if (HelpBook.Resolve(fragment) is not { } target)
            return null;

        var topics = Topics(accountAvailable);
        if (topics.FirstOrDefault(t => t.Id == target.Topic.Id) is not { } topic)
            return null;
        if (target.Entry is null)
            return (topic, null);

        var entry = topic.Groups.SelectMany(g => g.Entries).FirstOrDefault(e => e.Id == target.Entry.Id);
        return (topic, entry);
    }

    private static IReadOnlyList<HelpTopicText> Load(bool accountAvailable) =>
        HelpBook.Topics
            .Select(topic => new HelpTopicText(topic.Id, Text(topic.TitleKey), Text(topic.LeadKey), topic.Band,
                topic.Groups
                    .Select(group => new HelpGroupText(group.Id, Text(group.TitleKey),
                        topic.Entries
                            .Where(e => e.Group == group.Id && (e.Needs == HelpAvailability.Always || accountAvailable))
                            .Select(e => Entry(e, accountAvailable))
                            .ToList()))
                    .Where(g => g.Entries.Count > 0)
                    .ToList()))
            .Where(t => t.Groups.Count > 0)
            .ToList();

    private static HelpEntryText Entry(HelpEntry entry, bool accountAvailable) =>
        new(entry.Id, Text(entry.Source, entry.QuestionKey), Parts(entry, accountAvailable), entry.Essential);

    private static IReadOnlyList<HelpPart> Parts(HelpEntry entry, bool accountAvailable)
    {
        var parts = new List<HelpPart>();
        foreach (var block in entry.Blocks)
        {
            switch (block)
            {
                case HelpText text when Shown(text.When, accountAvailable):
                    parts.Add(new HelpParagraph(Text(entry.Source, text.Key), text.Markup));
                    break;

                case HelpFilled filled when Shown(filled.When, accountAvailable):
                    var variant = accountAvailable
                        ? Text(entry.Source, filled.VariantKey)
                        : filled.OtherwiseKey is null ? "" : Text(entry.Source, filled.OtherwiseKey);
                    parts.Add(new HelpParagraph(F(Text(entry.Source, filled.Key), variant), filled.Markup));
                    break;

                case HelpExplanation explanation:
                    parts.Add(new HelpParagraph(F(Text(entry.Source, explanation.Key), WebUtility.HtmlEncode(What(explanation))), true));
                    break;

                case HelpGuidesLink:
                    parts.Add(new HelpGuideLink(GuideLinks.Index, GuideLinks.Text("LinkAll")));
                    break;
            }
        }
        return parts;
    }

    // The tags in an answer are shown as they are, so what a medium is has to be encoded before it goes in one
    private static string What(HelpExplanation explanation) => explanation switch
    {
        { Medium: { } medium } => Labels.Explain(medium) ?? "",
        { Type: { } type } => Labels.Explain(type) ?? "",
        _ => ""
    };

    private static bool Shown(HelpWhen when, bool accountAvailable) => when switch
    {
        HelpWhen.AccountAvailable => accountAvailable,
        HelpWhen.NoAccount => !accountAvailable,
        _ => true
    };

    // A key with no text in this language shows in English, and a key with neither shows as it is,
    // which the tests catch rather than a reader having to guess
    private static string Text(string key) => Strings.Help.ResourceManager.GetString(key, CultureInfo.CurrentUICulture) ?? key;

    private static string Text(HelpSource source, string key) =>
        (source == HelpSource.Calendar ? Strings.Calendar.ResourceManager : Strings.Help.ResourceManager)
            .GetString(key, CultureInfo.CurrentUICulture) ?? key;
}
