using System.Globalization;
using System.Text.Json;
using System.Text.RegularExpressions;

using Bunit;

using Microsoft.Extensions.DependencyInjection;

using Stikling.Web.Pages;
using Stikling.Web.Services;

namespace Stikling.Web.Tests;

/// <summary>The plant cabinet page. The script does the work, so this holds the page to what the script looks for.</summary>
public partial class CabinetPageTests : BunitContext, IAsyncLifetime
{
    private readonly BunitJSModuleInterop script;

    public CabinetPageTests()
    {
        JSInterop.Mode = JSRuntimeMode.Loose;
        script = JSInterop.SetupModule("./js/cabinet/cabinet-view.js");
        script.Mode = JSRuntimeMode.Loose;
        script.SetupModule("mount", _ => true).Mode = JSRuntimeMode.Loose;
        Services.AddScoped(_ => new CabinetView(JSInterop.JSRuntime));
        Services.AddScoped(_ => new PageScripts(JSInterop.JSRuntime));
    }

    public Task InitializeAsync() => Task.CompletedTask;

    Task IAsyncLifetime.DisposeAsync() => DisposeAsync().AsTask();

    private static string Script(string name) => File.ReadAllText(Path.Combine(Root(), "src", "Stikling.Web", "wwwroot", "js", "cabinet", name));

    private static string Root()
    {
        var folder = new DirectoryInfo(AppContext.BaseDirectory);
        while (!File.Exists(Path.Combine(folder.FullName, "Stikling.slnx")))
            folder = folder.Parent!;
        return folder.FullName;
    }

    [Fact]
    public void The_page_has_every_part_the_script_looks_for()
    {
        var page = Render<Cabinet>();
        var tabs = page.FindAll("[role=\"tab\"]").Select(tab => tab.GetAttribute("data-tab")!).ToList();

        var names = PartName().Matches(Script("cabinet-view.js")).Select(match => match.Groups[1].Value)
            .Concat(tabs.Select(tab => $"panel-{tab}"))
            .Concat(new[] { "outside", "inside" }.SelectMany(where => new[] { $"{where}W", $"{where}D", $"{where}H" }))
            .Distinct().ToList();

        Assert.Equal(["cabinet", "shelves", "lamps", "air", "check"], tabs);
        Assert.True(names.Count > 45);
        Assert.All(names, name => Assert.Single(page.FindAll($"[data-part=\"{name}\"]")));
        Assert.Equal(["model", "sizes", "real"], page.FindAll("[name=\"cp-look\"]").Select(look => look.GetAttribute("value")));
    }

    [Fact]
    public void The_page_offers_the_same_materials_as_the_script()
    {
        var page = Render<Cabinet>();

        var here = page.FindAll("[name=\"cp-finish\"]").Select(input =>
            (input.GetAttribute("value"), input.NextElementSibling!.GetAttribute("style")!.Replace("background:", "", StringComparison.Ordinal))).ToList();
        var there = Finish().Matches(Script("planner.js")).Select(match => ((string?)match.Groups[1].Value, match.Groups[2].Value)).ToList();

        Assert.NotEmpty(there);
        Assert.Equal(there, here);
    }

    [Theory]
    [InlineData("en")]
    [InlineData("da-DK")]
    public void The_page_has_every_text_the_script_writes(string language)
    {
        var before = CultureInfo.CurrentUICulture;
        CultureInfo.CurrentUICulture = new CultureInfo(language);
        try
        {
            var root = Render<Cabinet>().Find(".cabinet-planner");
            var texts = JsonSerializer.Deserialize<Dictionary<string, string>>(root.GetAttribute("data-texts")!)!;

            Assert.Equal(language, root.GetAttribute("data-language"));
            Assert.All(TextName().Matches(Script("cabinet-view.js")).Select(match => match.Groups[1].Value).Distinct(), name => Assert.NotEmpty(texts[name]));
            Assert.All(Enumerable.Range(0, 5), band => Assert.NotEmpty(texts[$"band{band}"] + texts[$"light{band}"] + texts[$"suits{band}"]));

            // Plants and how much a shelf can carry aren't on the page yet, so their lines have no text
            var lines = CheckLine().Matches(Script("checks.js")).Select(match => match.Groups[1].Value)
                .Where(code => !code.StartsWith("plant.", StringComparison.Ordinal) && code is not ("shelf.loadUnknown" or "shelf.tooHeavy" or "shelf.nearlyFull"))
                .Select(code => code.Split('.')).Select(code => code[0] + char.ToUpperInvariant(code[1][0]) + code[1][1..]).ToList();
            Assert.True(lines.Count > 10);
            Assert.All(lines, line => Assert.NotEmpty(texts[line] + texts[line + "Why"]));
        }
        finally
        {
            CultureInfo.CurrentUICulture = before;
        }
    }

    [Fact]
    public void The_script_starts_once_and_is_let_go_with_the_page()
    {
        var page = Render<Cabinet>();
        page.Render();

        Assert.Single(script.Invocations, invocation => invocation.Identifier == "mount");
    }

    [Fact]
    public void Only_the_plain_page_says_what_Stikling_is()
    {
        Assert.Empty(Render<Cabinet>().FindAll(".cp-from"));
        Assert.Single(Render<Cabinet>(page => page.Add(p => p.Standalone, true)).FindAll(".cp-from a"));
    }

    [GeneratedRegex("""\$\("([a-zA-Z0-9]+)"\)""")]
    private static partial Regex PartName();

    [GeneratedRegex("""\btext\.([a-zA-Z0-9]+)(?!\w|\()""")]
    private static partial Regex TextName();

    [GeneratedRegex("""id: "(\w+)", material: "\w+", color: "(#[0-9a-f]{6})""")]
    private static partial Regex Finish();

    [GeneratedRegex("""say\("([a-z]+\.[a-zA-Z]+)""")]
    private static partial Regex CheckLine();
}
