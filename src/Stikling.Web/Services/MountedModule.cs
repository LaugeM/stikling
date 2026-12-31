using System.Reflection;
using Microsoft.AspNetCore.Components;
using Microsoft.JSInterop;
using Stikling.Core.Text;

namespace Stikling.Web.Services;

/// <summary>
/// Runs a page that a script draws and moves, like the plant cabinet planner. The script has a mount function that gets the page's
/// element and "cm" or "in", and gives back something with a dispose.
/// </summary>
public abstract class MountedModule(IJSRuntime js, string path) : JsModule(js, path)
{
    private IJSObjectReference? mounted;
    private int visit;

    public async Task StartAsync(ElementReference root)
    {
        var mine = ++visit;
        var started = await (await Module).InvokeAsync<IJSObjectReference>("mount", root, Lengths.IsInches ? "in" : "cm");
        // Someone can leave the page before a slow line has brought the script
        if (mine == visit)
            mounted = started;
        else
            await EndAsync(started);
    }

    public async Task StopAsync()
    {
        visit++;
        if (mounted is not { } running)
            return;
        mounted = null;
        await EndAsync(running);
    }

    private static async Task EndAsync(IJSObjectReference running)
    {
        try
        {
            await running.InvokeVoidAsync("dispose");
            await running.DisposeAsync();
        }
        catch (JSDisconnectedException)
        {
            // The page is going away
        }
    }

    /// <summary>A page's text by its key with a small first letter, for the script that writes most of it.</summary>
    protected static IReadOnlyDictionary<string, string> TextsOf(Type resource) => resource
        .GetProperties(BindingFlags.Static | BindingFlags.Public | BindingFlags.NonPublic)
        .Where(property => property.PropertyType == typeof(string))
        .ToDictionary(property => char.ToLowerInvariant(property.Name[0]) + property.Name[1..], property => (string)property.GetValue(null)!);
}
