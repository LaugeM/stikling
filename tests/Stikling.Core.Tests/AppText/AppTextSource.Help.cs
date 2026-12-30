using System.Text.Json.Nodes;
using Stikling.Core.Help;

namespace Stikling.Core.Tests.AppText;

internal sealed partial class AppTextSource
{
    private sealed record AppEntry(HelpEntry Entry, Both Question, IReadOnlyList<Both> Answer);

    /// <summary>The help answers of the app in both languages, in the order of the web's Help page.</summary>
    public (JsonObject En, JsonObject Da) Help()
    {
        var decisions = Decisions("help.json");
        var entries = decisions["entries"]!.AsObject();
        var topics = decisions["topics"]!.AsObject();
        var links = decisions["pages the app doesn't have"]!.AsObject();
        CheckUnused("help.json entries ", entries, HelpBook.AllEntries.Select(e => e.Id));
        CheckUnused("help.json topics ", topics, HelpBook.Topics.Select(t => t.Id));

        var shown = HelpBook.AllEntries
            .Select(e => Entry(e, entries[e.Id]))
            .OfType<AppEntry>()
            .ToDictionary(e => e.Entry.Id);
        var leads = HelpBook.Topics.ToDictionary(t => t.Id, t => Decided($"help.json topics {t.Id}", topics[t.Id], Text("Help", t.LeadKey)));

        return (Build("en"), Build("da"));

        JsonObject Build(string language) => new()
        {
            ["topics"] = Array(HelpBook.Topics
                .Where(t => t.Entries.Any(e => shown.ContainsKey(e.Id)))
                .Select(topic => new JsonObject
                {
                    ["id"] = topic.Id,
                    ["band"] = topic.Band.ToString(),
                    ["title"] = Text("Help", topic.TitleKey).In(language),
                    ["lead"] = leads[topic.Id]?.In(language) ?? "",
                    ["groups"] = Array(topic.Groups
                        .Select(group => (group, entries: topic.Entries.Where(e => e.Group == group.Id && shown.ContainsKey(e.Id)).ToList()))
                        .Where(g => g.entries.Count > 0)
                        .Select(g => new JsonObject
                        {
                            ["title"] = Text("Help", g.group.TitleKey).In(language),
                            ["entries"] = Array(g.entries.Select(e => Json(shown[e.Id], language)))
                        }))
                }))
        };

        JsonObject Json(AppEntry entry, string language)
        {
            var json = new JsonObject
            {
                ["id"] = entry.Entry.Id,
                ["question"] = entry.Question.In(language)
            };
            if (entry.Entry.Essential)
                json["essential"] = true;
            json["answer"] = Array(entry.Answer.Select(a => JsonValue.Create(a.In(language))));
            var opens = (entry.Entry.Opens ?? []).Where(o => !links.ContainsKey(o.Href)).ToList();
            if (opens.Count > 0)
                json["opens"] = Array(opens.Select(o => new JsonObject { ["page"] = o.Href, ["label"] = Text("Help", o.LabelKey).In(language) }));
            if (entry.Entry.Guides is { Count: > 0 } guides)
                json["guides"] = Array(guides.Select(g => JsonValue.Create(g)));
            var related = (entry.Entry.Related ?? []).Where(shown.ContainsKey).ToList();
            if (related.Count > 0)
                json["related"] = Array(related.Select(r => JsonValue.Create(r)));
            return json;
        }
    }

    private AppEntry? Entry(HelpEntry entry, JsonNode? decision)
    {
        var name = $"help.json entries {entry.Id}";
        var file = entry.Source.ToString();
        var question = Text(file, entry.QuestionKey);
        var paragraphs = entry.Blocks.Select(b => Block(name, file, b)).OfType<(string Key, Both Text)>().ToList();
        List<Both> web = [question, .. paragraphs.Select(p => p.Text)];

        if (IsSame(decision))
            return new(entry, question, [.. paragraphs.Select(p => p.Text)]);
        if (decision is not JsonObject own)
        {
            Problems.Add($"{name}: not decided. Write \"same\", the app's own answer or why it is left out, with \"web\": \"{Fingerprint(web)}\".");
            return null;
        }

        CheckFingerprint(name, own, web);
        if (LeftOut(name, own))
            return null;

        if (own["question"] is JsonObject asked)
            question = Written(name, asked);
        var answer = new List<Both>();
        foreach (var part in own["answer"]!.AsArray())
        {
            var key = part is JsonObject edit ? edit["from"]?.GetValue<string>() : part!.GetValue<string>();
            if (key is null)
            {
                answer.Add(Written(name, part!.AsObject()).Select(t => Paragraph(name, t, true)));
                continue;
            }
            var found = paragraphs.FirstOrDefault(p => p.Key == entry.Key + key);
            if (found.Text is null)
                Problems.Add($"{name}: the web's answer has no {key}.");
            else
                answer.Add(part is JsonObject edits ? Edited(name, edits, found.Text, t => Paragraph(name, t, true)) : found.Text);
        }
        return new(entry, question, answer);
    }

    // The app has accounts, so it gets the answers the web gives where there are accounts
    private (string Key, Both Text)? Block(string name, string file, HelpBlock block)
    {
        switch (block)
        {
            case HelpText { When: not HelpWhen.NoAccount } text:
                return (text.Key, Text(file, text.Key).Select(t => Paragraph(name, t, text.Markup)));
            case HelpFilled { When: not HelpWhen.NoAccount } filled:
                var format = Text(file, filled.Key);
                var variant = Text(file, filled.VariantKey);
                return (filled.Key, new Both(Fill(format.En, variant.En), Fill(format.Da, variant.Da)).Select(t => Paragraph(name, t, filled.Markup)));
            case HelpExplanation explanation:
                var pattern = Text(file, explanation.Key);
                var what = Text("Labels", "Explain" + (explanation.Medium?.ToString() ?? explanation.Type?.ToString())).Select(Escape);
                return (explanation.Key, new Both(Fill(pattern.En, what.En), Fill(pattern.Da, what.Da)).Select(t => Paragraph(name, t, true)));
            case HelpGuidesLink:
                return ("Guides", Text("Guides", "LinkAll").Select(t => $"<a href=\"guides\">{Escape(t)}</a>"));
            case HelpText or HelpFilled:
                return null;
            default:
                throw new InvalidOperationException($"AppTextSource.Help.cs doesn't know {block.GetType().Name} in {name}.");
        }
    }
}
