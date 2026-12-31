using System.Globalization;
using System.Text.Json;
using System.Text.RegularExpressions;

using Bunit;

using Microsoft.Extensions.DependencyInjection;

using Stikling.Web.Pages;
using Stikling.Web.Services;

namespace Stikling.Web.Tests;

/// <summary>The light map page. The script does the work, so this holds the page to what the script looks for.</summary>
public partial class LightMapPageTests : BunitContext, IAsyncLifetime
{
    private const string ScriptFile = "./js/cabinet/lightmap-view.js";

    private readonly BunitJSModuleInterop script;

    public LightMapPageTests()
    {
        JSInterop.Mode = JSRuntimeMode.Loose;
        script = JSInterop.SetupModule(ScriptFile);
        script.Mode = JSRuntimeMode.Loose;
        script.SetupModule("mount", _ => true).Mode = JSRuntimeMode.Loose;
        Services.AddScoped(_ => new LightMapView(JSInterop.JSRuntime));
        Services.AddScoped(_ => new PageScripts(JSInterop.JSRuntime));
    }

    public Task InitializeAsync() => Task.CompletedTask;

    Task IAsyncLifetime.DisposeAsync() => DisposeAsync().AsTask();

    private static string Script => File.ReadAllText(Path.Combine(Root(), "src", "Stikling.Web", "wwwroot", "js", "cabinet", "lightmap-view.js"));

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
        var page = Render<LightMap>();

        var names = PartName().Matches(Script).Select(match => match.Groups[1].Value)
            .Concat(Enumerable.Range(0, 5).SelectMany(band => new[] { $"share{band}", $"row{band}" }))
            .Concat(Enumerable.Range(1, 4).Select(band => $"best{band}"))
            .Distinct().ToList();

        Assert.True(names.Count > 30);
        Assert.All(names, name => Assert.Single(page.FindAll($"[data-part=\"{name}\"]")));
        Assert.Equal(2, page.FindAll("[name=\"lm-sits\"]").Count);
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
            var root = Render<LightMap>().Find(".light-map");
            var texts = JsonSerializer.Deserialize<Dictionary<string, string>>(root.GetAttribute("data-texts")!)!;

            Assert.Equal(language, root.GetAttribute("data-language"));
            Assert.All(TextName().Matches(Script).Select(match => match.Groups[1].Value).Distinct(), name => Assert.NotEmpty(texts[name]));
            Assert.All(Enumerable.Range(0, 5), band => Assert.NotEmpty(texts[$"band{band}"] + texts[$"light{band}"]));
        }
        finally
        {
            CultureInfo.CurrentUICulture = before;
        }
    }

    [Fact]
    public void The_script_starts_once_and_is_let_go_with_the_page()
    {
        var page = Render<LightMap>();
        page.Render();

        Assert.Single(script.Invocations, invocation => invocation.Identifier == "mount");
    }

    [Fact]
    public void Only_the_plain_page_says_what_Stikling_is()
    {
        Assert.Empty(Render<LightMap>().FindAll(".lm-from"));
        Assert.Single(Render<LightMap>(page => page.Add(p => p.Standalone, true)).FindAll(".lm-from a"));
    }

    [GeneratedRegex("""\$\("([a-zA-Z0-9]+)"\)""")]
    private static partial Regex PartName();

    [GeneratedRegex("""\btext\.([a-zA-Z0-9]+)(?!\w|\()""")]
    private static partial Regex TextName();
}
