using System.Text.Json.Nodes;
using System.Text.RegularExpressions;

namespace Stikling.Core.Tests.AppText;

internal sealed partial class AppTextSource
{
    /// <summary>
    /// What's new in the app in both languages. The web's lines are in the list in Pages/WhatsNew.razor. The older ones
    /// that are only in English are from before the app, so it has none of them.
    /// </summary>
    public (JsonObject En, JsonObject Da) WhatsNew()
    {
        var decisions = Decisions("whats-new.json");
        var lines = decisions["lines"]!.AsObject();
        var own = decisions["only in the app"]!.AsObject();
        var links = decisions["pages the app doesn't have"]!.AsObject();
        var months = Months();
        CheckUnused("whats-new.json lines ", lines, months.SelectMany(m => m.Lines).Select(l => l.Key));
        CheckUnused("whats-new.json only in the app ", own, months.Select(m => m.Month));

        var shown = months.Select(month => (month.Month, Lines: OwnLines(month.Month)
            .Concat(month.Lines.Select(line => (Text: Decided($"whats-new.json lines {line.Key}", lines[line.Key], Text("WhatsNew", line.Key)), Href: Href(line))))
            .Where(line => line.Text is not null)
            .ToList())).Where(m => m.Lines.Count > 0).ToList();
        return (Build("en"), Build("da"));

        // A decision can open another page than the web's line does
        string? Href((string Key, string? Href) line) => (lines[line.Key] as JsonObject)?["page"]?.GetValue<string>() ?? line.Href;

        IEnumerable<(Both? Text, string? Href)> OwnLines(string month) =>
            (own[month]?.AsArray() ?? []).Select(line => ((Both?)Written($"whats-new.json only in the app {month}", line!.AsObject()), line["page"]?.GetValue<string>()));

        JsonObject Build(string language) => new()
        {
            ["months"] = Array(shown.Select(month => new JsonObject
            {
                ["month"] = month.Month,
                ["lines"] = Array(month.Lines.Select(line =>
                {
                    var json = new JsonObject { ["text"] = line.Text!.In(language) };
                    if (line.Href is { } href && !links.ContainsKey(href))
                        json["page"] = href;
                    return json;
                }))
            }))
        };
    }

    /// <summary>Reads the list of lines out of the page, and stops at anything it doesn't know.</summary>
    private static List<(string Month, List<(string Key, string? Href)> Lines)> Months()
    {
        var page = File.ReadAllText(Path.Combine(Root, "src", "Stikling.Web", "Pages", "WhatsNew.razor")).ReplaceLineEndings("\n");
        var start = page.IndexOf("Month[] Months() =>", StringComparison.Ordinal);
        Assert.True(start > 0, "WhatsNew.razor no longer has its lines in Months().");
        var months = new List<(string Month, List<(string Key, string? Href)> Lines)>();
        foreach (var line in page[start..].Split('\n').Skip(1).Select(l => l.Trim()))
        {
            if (line is "];")
                return months;
            if (MonthLine().Match(line) is { Success: true } month)
                months.Add(($"{month.Groups[1].Value}-{int.Parse(month.Groups[2].Value):00}", []));
            else if (TranslatedLine().Match(line) is { Success: true } translated)
                months[^1].Lines.Add((translated.Groups[1].Value, translated.Groups[2] is { Success: true } href ? href.Value : null));
            else if (line is not ("" or "[" or "])" or "]),") && !line.StartsWith("//", StringComparison.Ordinal) && !EnglishLine().IsMatch(line))
                Assert.Fail($"AppTextSource.WhatsNew.cs can't read this line of WhatsNew.razor: {line}");
        }
        throw new InvalidOperationException("Months() in WhatsNew.razor has no end.");
    }

    [GeneratedRegex(@"^new\(LooseDate\.Of\((\d{4}), (\d{1,2})\),$")]
    private static partial Regex MonthLine();

    [GeneratedRegex("""^Translated\(Strings\.WhatsNew\.(\w+)(?:, "([^"]+)")?\),?$""")]
    private static partial Regex TranslatedLine();

    [GeneratedRegex("""^(?:Linked\(".*", "[^"]+"\)|".*"),?$""")]
    private static partial Regex EnglishLine();
}
