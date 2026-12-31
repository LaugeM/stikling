using Microsoft.JSInterop;

namespace Stikling.Web.Services;

/// <summary>Runs the light map, which only the browser can do. The work is in wwwroot/js/cabinet/lightmap-view.js.</summary>
public sealed class LightMapView(IJSRuntime js) : MountedModule(js, "./js/cabinet/lightmap-view.js")
{
    public static IReadOnlyDictionary<string, string> ScriptTexts() => TextsOf(typeof(Resources.LightMap));
}
