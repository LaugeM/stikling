using System.Globalization;
using System.Net;
using System.Security.Cryptography;
using System.Text;
using System.Text.Encodings.Web;
using System.Text.Json;
using System.Text.Json.Nodes;
using System.Text.RegularExpressions;
using System.Xml.Linq;

namespace Stikling.Core.Tests.AppText;

/// <summary>A text in the two languages of the app.</summary>
internal sealed record Both(string En, string Da)
{
    public string In(string language) => language == "da" ? Da : En;

    public Both Select(Func<string, string> change) => new(change(En), change(Da));
}

/// <summary>
/// Reads the web's guides, help answers and what's new, and the decisions in tools/app-text/decisions on what the
/// Android app does with them, and writes the files the app is built with. tools/app-text/README.md has the rest.
/// </summary>
internal sealed partial class AppTextSource
{
    private readonly Dictionary<string, Dictionary<string, string>> resources = [];

    /// <summary>Everything that has to be decided or put right, so one run of the tests shows all of it.</summary>
    public List<string> Problems { get; } = [];

    public static string Root { get; } = FindRoot();

    private static string FindRoot()
    {
        var root = new DirectoryInfo(AppContext.BaseDirectory);
        while (root is not null && !File.Exists(Path.Combine(root.FullName, "Stikling.slnx")))
            root = root.Parent;
        return root?.FullName ?? throw new InvalidOperationException("Stikling.slnx was not found above the tests.");
    }

    public static readonly JsonSerializerOptions Format = new()
    {
        WriteIndented = true,
        NewLine = "\n",
        Encoder = JavaScriptEncoder.UnsafeRelaxedJsonEscaping
    };

    public static JsonObject Decisions(string file) =>
        JsonNode.Parse(File.ReadAllText(Path.Combine(Root, "tools", "app-text", "decisions", file)))!.AsObject();

    /// <summary>A text of one of the web's resource files, in both languages.</summary>
    public Both Text(string file, string key) => new(Read(file, key), Read(file + ".da", key));

    public bool Has(string file, string key) => Resource(file).ContainsKey(key);

    private string Read(string file, string key) =>
        Resource(file).TryGetValue(key, out var text) ? text : throw new InvalidOperationException($"{file}.resx has no {key}.");

    private Dictionary<string, string> Resource(string file)
    {
        if (!resources.TryGetValue(file, out var texts))
        {
            texts = XDocument.Load(Path.Combine(Root, "src", "Stikling.Web", "Resources", file + ".resx")).Root!
                .Elements("data")
                .ToDictionary(d => d.Attribute("name")!.Value, d => d.Element("value")!.Value.ReplaceLineEndings("\n").Trim());
            resources[file] = texts;
        }
        return texts;
    }

    /// <summary>
    /// A short name for the web's text a decision was made on. When the text is changed it no longer fits, and
    /// someone has to look at whether the app's own text should change too.
    /// </summary>
    public static string Fingerprint(IEnumerable<Both> texts)
    {
        var all = string.Join('\n', texts.SelectMany(t => new[] { t.En, t.Da }));
        return Convert.ToHexStringLower(SHA256.HashData(Encoding.UTF8.GetBytes(all)))[..12];
    }

    /// <summary>Checks that a decision was made on the text the web has now.</summary>
    private void CheckFingerprint(string name, JsonObject decision, IEnumerable<Both> web)
    {
        var now = Fingerprint(web);
        if (decision["web"]?.GetValue<string>() is var decided && decided != now)
            Problems.Add($"{name}: the web's text has changed since this was decided. See if the app's text still fits, then set \"web\" to \"{now}\".");
    }

    /// <summary>The app's own text for one text of the web, or null when the app leaves it out.</summary>
    private Both? Decided(string name, JsonNode? decision, Both web)
    {
        if (IsSame(decision))
            return web;
        if (decision is not JsonObject own)
        {
            Problems.Add($"{name}: not decided. Write \"same\", the app's own text or why it is left out, with \"web\": \"{Fingerprint([web])}\".");
            return web;
        }

        CheckFingerprint(name, own, [web]);
        if (LeftOut(name, own))
            return null;
        return own.ContainsKey("en") && own["en"] is JsonArray ? Edited(name, own, web) : Written(name, own);
    }

    private static bool IsSame(JsonNode? decision) =>
        decision is JsonValue value && value.TryGetValue<string>(out var word) && word == "same";

    private bool LeftOut(string name, JsonObject decision)
    {
        if (decision["leave"]?.GetValue<string>() is not { } why)
            return false;
        if (string.IsNullOrWhiteSpace(why))
            Problems.Add($"{name}: say why it is left out.");
        return true;
    }

    private Both Written(string name, JsonObject own)
    {
        var en = own["en"]?.GetValue<string>();
        var da = own["da"]?.GetValue<string>();
        if (string.IsNullOrWhiteSpace(en) || string.IsNullOrWhiteSpace(da))
            Problems.Add($"{name}: the app's own text has to be in English and Danish.");
        return new(en ?? "", da ?? "");
    }

    /// <summary>The web's text with a few words changed, given as pairs of what to find and what to put there.</summary>
    private Both Edited(string name, JsonObject edits, Both web, Func<string, string>? asShown = null)
    {
        return new(Edit(web.En, "en"), Edit(web.Da, "da"));

        string Edit(string text, string language)
        {
            foreach (var pair in edits[language]?.AsArray() ?? [])
            {
                var from = Shown(pair![0]!);
                var at = text.IndexOf(from, StringComparison.Ordinal);
                if (from.Length == 0 || at < 0 || text.IndexOf(from, at + 1, StringComparison.Ordinal) >= 0)
                    Problems.Add($"{name}: \"{from}\" is not in the {language} text exactly once.");
                else
                    text = text[..at] + Shown(pair[1]!) + text[(at + from.Length)..];
            }
            return text.Trim();
        }

        string Shown(JsonNode written) =>
            asShown is null ? written.GetValue<string>() : asShown(written.GetValue<string>());
    }

    /// <summary>Decisions about something the web no longer has.</summary>
    private void CheckUnused(string name, JsonObject decisions, IEnumerable<string> known)
    {
        foreach (var key in decisions.Select(d => d.Key).Except(known))
            Problems.Add($"{name}{key}: the web no longer has this, so take the decision out.");
    }

    /// <summary>
    /// A paragraph as the app reads it: HTML with nothing but bold words and links. The web marks what is on a button
    /// with em and what matters with strong, and the app shows both in bold.
    /// </summary>
    private string Paragraph(string name, string text, bool markup)
    {
        if (!markup)
            return Escape(text);
        var html = Emphasis().Replace(text, "<$1b>").Replace("&nbsp;", "\u00a0");
        var bare = Allowed().Replace(html, "");
        if (bare.Contains('<') || Entity().Replace(bare, "").Contains('&'))
            Problems.Add($"{name}: the app shows only bold words and links, and this has something else in it: {text}");
        return html;
    }

    private static string Escape(string text) =>
        text.Replace("&", "&amp;").Replace("<", "&lt;").Replace(">", "&gt;");

    private static string Fill(string format, string value) =>
        string.Format(CultureInfo.InvariantCulture, format, value);

    private static JsonArray Array(IEnumerable<JsonNode?> items) => new([.. items]);

    [GeneratedRegex("<(/?)(?:em|strong|b)>")]
    private static partial Regex Emphasis();

    [GeneratedRegex("</?b>|<a href=\"[^\"<>]+\">|</a>")]
    private static partial Regex Allowed();

    [GeneratedRegex("&(?:amp|lt|gt|quot|#39);")]
    private static partial Regex Entity();
}
