using Microsoft.AspNetCore.Components;

namespace Stikling.Web.Services;

/// <summary>
/// What a list was searched and filtered to, kept while the app is open, so opening a plant and going back
/// doesn't start the list over. A list is named by its address, like "plants". Nothing is stored on the
/// device: opening another collection loads the app again, and a new start shows the whole list.
/// </summary>
public sealed class ListFilterMemory(NavigationManager navigation)
{
    private readonly Dictionary<string, object> kept = [];

    /// <summary>
    /// Keeps the filters a list shows now, and takes a filter out of the address when it was opened with one, like
    /// a tag. The list has read it by then, and left there it would come back with Back after it was cleared.
    /// A list that finishes loading after it was left keeps nothing.
    /// </summary>
    public void Keep(string list, object filters)
    {
        if (Address.Split('?')[0] != list)
            return;
        kept[list] = filters;
        if (Address.Contains('?'))
            navigation.NavigateTo(OpenBeside is { } open ? $"{list}?{open}" : list, replace: true);
    }

    /// <summary>
    /// The filters the list had when it was left, or null when it should start from its address: it wasn't open
    /// before, or a link asks for a filter by name.
    /// </summary>
    public T? Recall<T>(string list) where T : class =>
        !Address.Contains('?') && kept.TryGetValue(list, out var last) ? (T)last : null;

    /// <summary>Whether the list was open before, so a link back to it needs no filter of its own.</summary>
    public bool Has(string list) => kept.ContainsKey(list);

    /// <summary>The lists start whole again, for when new plants or cuttings should be seen in them.</summary>
    public void Forget() => kept.Clear();

    private string? OpenBeside =>
        new Uri(navigation.Uri).Query.TrimStart('?').Split('&').FirstOrDefault(part => part.StartsWith("open=", StringComparison.Ordinal));

    // The plant open beside the list is in the address too, but says nothing about the filters
    private string Address => navigation.ToBaseRelativePath(navigation.GetUriWithQueryParameter("open", (string?)null));
}
