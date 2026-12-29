using System.Text.Json;
using System.Text.RegularExpressions;
using System.Xml.Linq;
using Stikling.Core.Navigation;

namespace Stikling.Core.Tests;

/// <summary>
/// Rules that are easy to break without noticing and cheap to check by reading the source: what the Content
/// Security Policy allows, CSS tokens, which plants count as gone, code that can't be awaited or tested
/// against a fixed clock, the order of text keys, and links that open a new tab.
/// </summary>
public class GuardrailTests
{
    [Fact]
    public void The_content_security_policy_allows_every_outside_address_the_app_fetches()
    {
        var sources = PolicySources();
        var missing = OutsideAddresses()
            .Where(address => !sources.Any(source => Allows(source, address)))
            .ToList();

        Assert.True(missing.Count == 0,
            "Not allowed by img-src, connect-src, script-src or frame-src in .github/scripts/prepare-pages.py: " + string.Join(", ", missing));
    }

    [Fact]
    public void Every_pa_token_used_in_css_is_defined()
    {
        var css = SourceFiles("src/Stikling.Web", "*.css").Select(File.ReadAllText).ToList();
        var defined = css.SelectMany(text => Regex.Matches(text, @"(--pa-[\w-]+)\s*:").Select(m => m.Groups[1].Value)).ToHashSet();
        var used = css.SelectMany(text => Regex.Matches(text, @"var\(\s*(--pa-[\w-]+)").Select(m => m.Groups[1].Value)).ToHashSet();

        Assert.Empty(used.Except(defined).Order());
    }

    [Fact]
    public void Only_the_plant_itself_compares_its_status_with_active()
    {
        // Plant.InCollection and Plant.IsGone say what the status means. Anything else picks one of those, so a
        // plant potted in with another or living with someone else isn't counted by mistake.
        var allowed = new[] { Path.Combine("src", "Stikling.Core", "Models", "Plant.cs") };
        var pattern = new Regex(@"Status\s*[!=]=\s*PlantStatus\.Active|PlantStatus\.Active\s*[!=]=");

        var hits = Matches(SourceFiles("src", "*.cs", "*.razor"), pattern).Where(hit => !allowed.Any(hit.StartsWith)).ToList();

        Assert.Empty(hits);
    }

    [Fact]
    public void Nothing_in_src_is_async_void()
    {
        Assert.Empty(Matches(SourceFiles("src", "*.cs", "*.razor"), new Regex(@"\basync\s+void\b")));
    }

    [Fact]
    public void An_else_in_a_razor_file_follows_its_if_block_directly()
    {
        // With a closing tag between them, the page shows the word else and always draws what is in its block
        var stray = SourceFiles("src/Stikling.Web", "*.razor")
            .Where(path => Regex.IsMatch(File.ReadAllText(path), @">[ \t]*\r?\n\s*else\b[^\n]*\r?\n\s*\{"))
            .Select(path => Path.GetFileName(path));

        Assert.Empty(stray);
    }

    [Fact]
    public void Core_reads_the_time_from_a_time_provider()
    {
        Assert.Empty(Matches(SourceFiles("src/Stikling.Core", "*.cs"), new Regex(@"\bDateTime(Offset)?\.(Now|UtcNow)\b")));
    }

    [Fact]
    public void Each_danish_text_file_has_the_keys_in_the_english_order()
    {
        var pairs = SourceFiles("src", "*.resx")
            .Where(path => Path.GetFileName(path).Count(c => c == '.') == 1)
            .Select(english => (english, danish: Path.ChangeExtension(english, ".da.resx")))
            .Where(pair => File.Exists(pair.danish))
            .ToList();
        Assert.NotEmpty(pairs);

        foreach (var (english, danish) in pairs)
            Assert.True(Keys(english).SequenceEqual(Keys(danish)), $"{Path.GetFileName(danish)} has its keys in another order than {Path.GetFileName(english)}");
    }

    [Fact]
    public void A_link_that_opens_a_new_tab_says_so()
    {
        var links = new Regex(@"<a\b.*?</a>", RegexOptions.Singleline);
        var missing = SourceFiles("src/Stikling.Web", "*.razor")
            .SelectMany(path => links.Matches(File.ReadAllText(path))
                .Where(link => link.Value.Contains("_blank") && !link.Value.Contains("OpensInNewTab"))
                .Select(link => $"{Relative(path)}: {link.Value[..Math.Min(80, link.Value.Length)]}"))
            .ToList();

        Assert.Empty(missing);
    }

    [Fact]
    public void Sheets_use_the_dialog_element_instead_of_a_dialog_role()
    {
        Assert.Empty(Matches(SourceFiles("src/Stikling.Web", "*.razor", "*.html", "*.js", "*.cs"), new Regex(@"role\s*=\s*\\?[""']dialog")));
    }

    [Fact]
    public void Full_screen_dialogs_show_the_unreadable_record_notice_inside_them()
    {
        var dialogs = new[]
        {
            "src/Stikling.Web/Components/GhostCamera.razor",
            "src/Stikling.Web/Components/PhotoCompare.razor",
            "src/Stikling.Web/Components/PhotoViewer.razor",
            "src/Stikling.Web/Pages/ScanLabel.razor"
        };
        var missing = dialogs
            .Where(path => !Regex.IsMatch(File.ReadAllText(RepoFile(path.Split('/'))),
                @"<dialog\b[^>]*>[\s\S]*?<RecordNotice\s+InDialog=""true""\s*/>"))
            .ToList();

        Assert.Empty(missing);
    }

    [Fact]
    public void A_sheet_that_finishes_a_save_keeps_the_page_callback_out_of_its_save_error_handler()
    {
        // The parent can close the sheet before a failed read. A message on that sheet would be invisible.
        var direct = new Regex(@"await\s+(OnLogged|OnSaved|OnRemoved|Done)\.InvokeAsync\(");
        Assert.Empty(Matches(SourceFiles("src/Stikling.Web/Components", "*Sheet.razor"), direct));
    }

    [Fact]
    public void Notices_in_dark_dialogs_keep_contrast_and_the_camera_notice_sits_with_the_controls()
    {
        var notice = File.ReadAllText(RepoFile("src", "Stikling.Web", "Components", "RecordNotice.razor.css"));
        var camera = File.ReadAllText(RepoFile("src", "Stikling.Web", "Components", "GhostCamera.razor"));
        var markup = File.ReadAllText(RepoFile("src", "Stikling.Web", "Components", "RecordNotice.razor"));
        var app = File.ReadAllText(RepoFile("src", "Stikling.Web", "wwwroot", "css", "app.css"));

        Assert.Contains("background: transparent;", notice);
        Assert.Contains("color: inherit;", notice);
        Assert.Contains(".record-notice.in-dialog .link-action", notice);
        Assert.Matches(@"camera-panel"">\s*<RecordNotice", camera);
        Assert.Contains("link-action", markup);
        Assert.Contains(".record-notice:not(.in-dialog)", app);
    }

    [Fact]
    public void The_unreadable_notice_sits_above_a_fixed_detail_action_dock()
    {
        var boundary = File.ReadAllText(RepoFile("src", "Stikling.Web", "Components", "RecordBoundary.razor"));
        var notice = File.ReadAllText(RepoFile("src", "Stikling.Web", "Components", "RecordNotice.razor"));
        var css = File.ReadAllText(RepoFile("src", "Stikling.Web", "Components", "RecordNotice.razor.css"));

        Assert.Contains("<RecordNotice AboveDock=\"@HasDetailDock\" />", boundary);
        Assert.Contains("AboveDock ? \"above-dock\"", notice);
        Assert.Contains(".record-notice.above-dock", css);
        Assert.Contains("bottom: calc(var(--pa-nav-bottom) + 3.75rem)", css);
    }

    // Every page needs a row in the menu, or the More page leaves it out and nobody can find it
    [Fact]
    public void Every_page_is_in_a_row_of_the_menu()
    {
        var route = new Regex("@page \"([^\"]+)\"");
        var missing = SourceFiles("src/Stikling.Web/Pages", "*.razor")
            .SelectMany(path => route.Matches(File.ReadAllText(path))
                .Select(match => (Page: Relative(path), Address: match.Groups[1].Value)))
            .Where(page => page.Address != "/not-found" && MenuSections.Of(page.Address) == MenuSection.None)
            .Select(page => $"{page.Page}: {page.Address}")
            .ToList();

        Assert.True(missing.Count == 0,
            "Add the page to MenuSections, so the menu and the More page have a row for it: " + string.Join(", ", missing));
    }

    // The room map's colours are only used on the map, so a missing dark value would go unseen elsewhere
    [Fact]
    public void Every_map_colour_has_a_dark_value()
    {
        var css = File.ReadAllText(RepoFile("src", "Stikling.Web", "wwwroot", "css", "app.css"));
        static IReadOnlySet<string> TokensIn(string block) =>
            Regex.Matches(block, @"(--pa-map-[a-z0-9-]+)\s*:").Select(m => m.Groups[1].Value).ToHashSet();
        string Block(string selector) =>
            Regex.Match(css, Regex.Escape(selector) + @"\s*\{([^}]*)\}").Groups[1].Value;

        var light = TokensIn(Block(":root"));
        var dark = TokensIn(Block(":root[data-bs-theme=\"dark\"]"));
        Assert.NotEmpty(light);
        Assert.Empty(light.Except(dark));
    }

    // The sources the policy allows for what the app fetches or shows, with the script's constants filled in
    private static IReadOnlyList<string> PolicySources()
    {
        var script = File.ReadAllText(RepoFile(".github", "scripts", "prepare-pages.py"));
        var constants = Regex.Matches(script, @"^([A-Z_]+) = ""([^""]*)""", RegexOptions.Multiline)
            .ToDictionary(m => m.Groups[1].Value, m => m.Groups[2].Value);

        using var settings = JsonDocument.Parse(File.ReadAllText(RepoFile("src", "Stikling.Web", "wwwroot", "appsettings.Production.json")));
        constants["CLERK"] = Origin(settings.RootElement.GetProperty("Clerk").GetProperty("FrontendApi").GetString()!);
        constants["API"] = Origin(settings.RootElement.GetProperty("Api").GetProperty("Address").GetString()!);

        var sources = new List<string>();
        foreach (var directive in new[] { "img-src", "connect-src", "script-src", "frame-src" })
        {
            var line = Regex.Match(script, $@"f?""{directive} ([^""]*)""(?:\s*f?""([^""]*)"")?");
            Assert.True(line.Success, $"No {directive} directive found in prepare-pages.py");
            var text = Regex.Replace(line.Groups[1].Value + line.Groups[2].Value, @"\{([A-Z_]+)\}",
                m => constants.TryGetValue(m.Groups[1].Value, out var value) ? value : m.Value);
            sources.AddRange(text.Split(' ', StringSplitOptions.RemoveEmptyEntries).Where(s => s.StartsWith("https://")));
        }
        Assert.NotEmpty(sources);
        return sources;
    }

    // Every https address in the app's scripts and production settings. Links in pages open in the browser and
    // aren't fetched, so they don't need the policy.
    private static IEnumerable<string> OutsideAddresses()
    {
        var scripts = SourceFiles("src/Stikling.Web/wwwroot/js", "*.js", "*.mjs").Select(File.ReadAllText);
        var settings = File.ReadAllText(RepoFile("src", "Stikling.Web", "wwwroot", "appsettings.Production.json"));
        return scripts.Append(settings)
            .SelectMany(text => Regex.Matches(text, @"[""'`](https://[^""'`\s$]+)").Select(m => m.Groups[1].Value))
            .Select(address => Regex.Replace(address, @"^https://[^/@]*@", "https://"))
            .Distinct()
            .Order();
    }

    // CSP source matching for an https source: the host, with *. for any subdomain, and a path that is either
    // a folder (ending in /) the address is under or the exact path
    private static bool Allows(string source, string address)
    {
        var sourceUri = new Uri(source.Replace("*.", "wildcard."));
        var addressUri = new Uri(address);
        var hostMatches = source.Contains("://*.")
            ? addressUri.Host.EndsWith(sourceUri.Host["wildcard".Length..], StringComparison.OrdinalIgnoreCase)
            : string.Equals(addressUri.Host, sourceUri.Host, StringComparison.OrdinalIgnoreCase);
        if (!hostMatches)
            return false;
        var path = sourceUri.AbsolutePath;
        return path == "/" || (path.EndsWith('/') ? addressUri.AbsolutePath.StartsWith(path) : addressUri.AbsolutePath == path);
    }

    private static IReadOnlyList<string> Keys(string path) =>
        [.. XDocument.Load(path).Root!.Elements("data").Select(e => (string)e.Attribute("name")!)];

    // "path:line: text" for each line in the files that matches
    private static IEnumerable<string> Matches(IEnumerable<string> files, Regex pattern) =>
        files.SelectMany(path => File.ReadLines(path)
            .Select((line, index) => (line, index))
            .Where(x => pattern.IsMatch(x.line))
            .Select(x => $"{Relative(path)}:{x.index + 1}: {x.line.Trim()}"));

    private static IEnumerable<string> SourceFiles(string folder, params string[] patterns)
    {
        var root = RepoFile(folder.Split('/'));
        var skipped = new[] { "bin", "obj", "lib", "node_modules" };
        return patterns
            .SelectMany(pattern => Directory.EnumerateFiles(root, pattern, SearchOption.AllDirectories))
            .Where(path => !Path.GetRelativePath(root, path).Split(Path.DirectorySeparatorChar).Any(skipped.Contains))
            .Order();
    }

    private static string Relative(string path) => Path.GetRelativePath(RepoFile(), path);

    private static string Origin(string address) => "https://" + Regex.Match(address, @"^https://(?:[^@/]*@)?([^/]+)").Groups[1].Value;

    private static string RepoFile(params string[] path)
    {
        var folder = new DirectoryInfo(AppContext.BaseDirectory);
        while (folder is not null && !File.Exists(Path.Combine(folder.FullName, "Stikling.slnx")))
            folder = folder.Parent;
        return Path.Combine([folder?.FullName ?? throw new InvalidOperationException("Stikling.slnx not found."), .. path]);
    }
}
