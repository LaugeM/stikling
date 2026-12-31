using Microsoft.JSInterop;

namespace Stikling.Web.Services;

/// <summary>Runs the plant cabinet planner, which only the browser can do. The work is in wwwroot/js/cabinet/cabinet-view.js.</summary>
public sealed class CabinetView(IJSRuntime js) : MountedModule(js, "./js/cabinet/cabinet-view.js")
{
    /// <summary>The page's own text, and the words for light that it shares with the light map.</summary>
    public static IReadOnlyDictionary<string, string> ScriptTexts()
    {
        var texts = new Dictionary<string, string>(TextsOf(typeof(Resources.Cabinet)));
        foreach (var (name, text) in TextsOf(typeof(Resources.LightMap)))
            if (IsAboutLight(name))
                texts.Add(name, text);
        return texts;
    }

    private static bool IsAboutLight(string name) =>
        name == "hoursADay" || (char.IsAsciiDigit(name[^1]) && (name.StartsWith("band", StringComparison.Ordinal)
            || name.StartsWith("light", StringComparison.Ordinal) || name.StartsWith("suits", StringComparison.Ordinal)));
}
