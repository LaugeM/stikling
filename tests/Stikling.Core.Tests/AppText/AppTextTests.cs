using System.Text.Json;
using System.Text.Json.Nodes;
using Stikling.Core.Guides;

namespace Stikling.Core.Tests.AppText;

/// <summary>
/// Keeps the guides, the help answers and what's new in the Android app up with the web's. A change to the web's text
/// makes one of these fail until the app's files are written again, and until someone has looked at each text the app
/// words in its own way. tools/app-text/README.md says what to do.
/// </summary>
public class AppTextTests
{
    [Fact]
    public void Guides_are_up_to_date() => Check("guides", s => s.Guides());

    [Fact]
    public void Help_is_up_to_date() => Check("help", s => s.Help());

    [Fact]
    public void Whats_new_is_up_to_date() => Check("whats-new", s => s.WhatsNew());

    [Fact]
    public void Every_guide_photo_is_there() =>
        Assert.All(GuideBook.All.SelectMany(g => g.Photos), photo =>
        {
            // The app's build copies the webp files
            Assert.EndsWith(".webp", photo.File, StringComparison.Ordinal);
            Assert.True(File.Exists(Path.Combine(AppTextSource.Root, "src", "Stikling.Web", "wwwroot", "img", "guides", photo.File)), photo.File);
        });

    private static void Check(string name, Func<AppTextSource, (JsonObject En, JsonObject Da)> read)
    {
        var source = new AppTextSource();
        var (en, da) = read(source);
        Assert.True(source.Problems.Count == 0,
            "The Android app has these texts too, see tools/app-text/README.md.\n" + string.Join('\n', source.Problems.Distinct()));

        foreach (var (language, json) in new[] { ("en", en), ("da", da) })
        {
            var file = $"{name}.{language}.json";
            var path = Path.Combine(AppTextSource.Root, "tools", "app-text", "generated", file);
            var text = json.ToJsonString(AppTextSource.Format) + "\n";
            // A link in a text opens the browser, so an address inside the web app can't be in one
            Assert.DoesNotMatch("""href=\\?(?:"|\\u0022)(?!https://)""", text);
            if (Environment.GetEnvironmentVariable("UPDATE_APP_TEXT") == "1")
                File.WriteAllText(path, text);
            else
                Assert.True(File.Exists(path) && File.ReadAllText(path).ReplaceLineEndings("\n") == text,
                    $"tools/app-text/generated/{file} is missing or stale. Write it again with " +
                    "dotnet test tests/Stikling.Core.Tests --filter FullyQualifiedName~AppText --environment UPDATE_APP_TEXT=1");
        }
    }
}
