// Renders the app's Help, Privacy, Deletion, Light map, Plant cabinet and Guides pages, each guide and the front page to plain HTML, so the live
// site can serve them as pages that search engines, AI tools and sign-in providers can read without running the app.
// It does so once for each language that is ready, into <output folder>/<code>/: help.html, privacy.html,
// deletion.html, light-map.html, cabinet.html, guides.html, guides/<id>.html for each guide and front.html, plus text.json with the titles,
// descriptions and the text around the app in index.html, and guides.json with each guide's title, description and
// first photo. It also
// writes <output folder>/languages.json, the ready languages in order. The deploy runs it before
// prepare-pages.py, which puts the HTML into the pages of the site, the sitemap and llms.txt.
// Run from the repository root: dotnet run tools/static-pages/render.cs -- <output folder>

#:project ../../src/Stikling.Web/Stikling.Web.csproj
#:property PublishAot=false

using System.Globalization;
using System.Reflection;
using System.Text.Json;
using Microsoft.AspNetCore.Components;
using Microsoft.AspNetCore.Components.Web;
using Microsoft.Extensions.Configuration;
using Microsoft.Extensions.DependencyInjection;
using Microsoft.Extensions.Logging.Abstractions;
using Microsoft.JSInterop;
using Stikling.Core.Guides;
using Stikling.Core.Pests;
using Stikling.Core.Plants;
using Stikling.Core.Propagations;
using Stikling.Core.Settings;
using Stikling.Web.Pages;
using Stikling.Web.StaticPages;
using Stikling.Web.Services;

if (args.Length != 1)
{
    Console.Error.WriteLine("Usage: dotnet run tools/static-pages/render.cs -- <output folder>");
    return 1;
}

// The live site's settings, so the answers about signing in read as they do there
var config = new ConfigurationBuilder()
    .AddJsonFile(Path.GetFullPath("src/Stikling.Web/wwwroot/appsettings.Production.json"), optional: false)
    .Build();

var services = new ServiceCollection();
services.AddSingleton<IJSRuntime, NoJSRuntime>();
services.AddSingleton<NavigationManager, StaticNavigationManager>();
services.AddSingleton<DeviceFiles>();
services.AddSingleton<PageScripts>();
services.AddSingleton<LightMapView>();
services.AddSingleton<CabinetView>();
services.AddSingleton(AccountSettings.From(config, isDevelopment: false));
services.AddSingleton<AccountService>();
// A guide only reads these when it was opened from a plant, a cutting or a pest case (?from=), which a plain
// page never is. A read arriving here is a mistake.
services.AddSingleton(NoRepository.Of<IPlantRepository>());
services.AddSingleton(NoRepository.Of<IPropagationRepository>());
services.AddSingleton(NoRepository.Of<IPestCaseRepository>());
await using var provider = services.BuildServiceProvider();

await using var renderer = new HtmlRenderer(provider, NullLoggerFactory.Instance);
Directory.CreateDirectory(args[0]);

// Each ready language, whatever language the machine running this is set to. Dates and numbers follow the
// language's culture, as in the app (see SetCulture in Program.cs).
var ready = AppLanguages.Offered(includeInProgress: false);
foreach (var language in ready)
{
    var culture = new CultureInfo(AppLanguages.CultureOf(language.Code));
    CultureInfo.DefaultThreadCurrentCulture = CultureInfo.DefaultThreadCurrentUICulture = CultureInfo.CurrentCulture = CultureInfo.CurrentUICulture = culture;

    var folder = Path.Combine(args[0], language.Code);
    Directory.CreateDirectory(folder);
    // Every answer at once, which the app shows a topic at a time
    await Render<Help>(folder, "help.html", new() { [nameof(Help.Complete)] = true });
    await Render<Privacy>(folder, "privacy.html");
    await Render<Deletion>(folder, "deletion.html");
    await Render<LightMap>(folder, "light-map.html", new() { [nameof(LightMap.Standalone)] = true });
    await Render<Cabinet>(folder, "cabinet.html", new() { [nameof(Cabinet.Standalone)] = true });
    await Render<FrontPage>(folder, "front.html");
    await Render<GuidesIndex>(folder, "guides.html");
    Directory.CreateDirectory(Path.Combine(folder, "guides"));
    foreach (var guide in GuideBook.All)
        await Render<GuidePage>(folder, $"guides/{guide.Id}.html", new() { [nameof(GuidePage.GuideId)] = guide.Id });
    File.WriteAllText(Path.Combine(folder, "guides.json"), JsonSerializer.Serialize(
        GuideBook.All.Select(guide => new
        {
            id = guide.Id,
            title = GuideLinks.Text(guide.StaticTitleKey),
            headline = GuideLinks.Text(guide.TitleKey),
            description = GuideLinks.Text(guide.StaticDescriptionKey),
            image = guide.Photos.FirstOrDefault() is { } photo
                ? new { file = $"img/guides/{photo.File}", width = photo.Width, height = photo.Height, alt = GuideLinks.Text(photo.CaptionKey) }
                : null
        }),
        new JsonSerializerOptions { WriteIndented = true }));
    File.WriteAllText(Path.Combine(folder, "text.json"), JsonSerializer.Serialize(StaticPageText.Current(), new JsonSerializerOptions { WriteIndented = true }));
}

File.WriteAllText(Path.Combine(args[0], "languages.json"),
    JsonSerializer.Serialize(ready.Select(l => new { code = l.Code, name = l.NativeName }), new JsonSerializerOptions { WriteIndented = true }));
return 0;

async Task Render<TPage>(string folder, string name, Dictionary<string, object?>? parameters = null) where TPage : IComponent
{
    var html = await renderer.Dispatcher.InvokeAsync(async () =>
        (await renderer.RenderComponentAsync<TPage>(ParameterView.FromDictionary(parameters ?? []))).ToHtmlString());
    var path = Path.Combine(folder, name);
    File.WriteAllText(path, html);
    Console.WriteLine($"Rendered {typeof(TPage).Name} to {path}");
}

// Nothing on the pages needs a browser to render. Calls into JavaScript happen after rendering, which
// HtmlRenderer never gets to, so one arriving here is a mistake.
sealed class NoJSRuntime : IJSRuntime
{
    public ValueTask<TValue> InvokeAsync<TValue>(string identifier, object?[]? args) =>
        throw new InvalidOperationException($"The static page called into JavaScript ({identifier})");

    public ValueTask<TValue> InvokeAsync<TValue>(string identifier, CancellationToken cancellationToken, object?[]? args) =>
        InvokeAsync<TValue>(identifier, args);
}

sealed class StaticNavigationManager : NavigationManager
{
    public StaticNavigationManager() => Initialize("https://stikling.app/", "https://stikling.app/");
}

// Stands in for a repository the pages ask for but never read on a plain page
class NoRepository : DispatchProxy
{
    public static T Of<T>() where T : class => Create<T, NoRepository>();

    protected override object? Invoke(MethodInfo? targetMethod, object?[]? args) =>
        throw new InvalidOperationException($"The static page read {targetMethod?.DeclaringType?.Name}.{targetMethod?.Name}");
}
