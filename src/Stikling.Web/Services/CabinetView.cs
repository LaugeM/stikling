using Microsoft.JSInterop;

namespace Stikling.Web.Services;

/// <summary>Runs the plant cabinet planner, which only the browser can do. The work is in wwwroot/js/cabinet/cabinet-view.js.</summary>
public sealed class CabinetView(IJSRuntime js) : MountedModule(js, "./js/cabinet/cabinet-view.js")
{
    /// <summary>The page's own text, for the script.</summary>
    public static IReadOnlyDictionary<string, string> ScriptTexts() => TextsOf(typeof(Resources.Cabinet));
}
