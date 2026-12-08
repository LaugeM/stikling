using Stikling.Core.Models;

namespace Stikling.Core.Plants;

/// <summary>
/// What the Plants page does with saved views. Everything goes through the repository, so dates are
/// set. A view is named the same as another one (ignoring case and surrounding spaces) when it is
/// saved again, so a name is never on two views.
/// </summary>
public sealed class SavedViewService(ISavedViewRepository views)
{
    /// <summary>Every view that isn't deleted, in name order.</summary>
    public async Task<IReadOnlyList<SavedView>> GetAllAsync() =>
        [.. (await views.GetAllAsync()).OrderBy(v => v.Name, StringComparer.CurrentCultureIgnoreCase)];

    /// <summary>The view with this name, whatever the case and surrounding spaces, or null.</summary>
    public async Task<SavedView?> FindByNameAsync(string name)
    {
        var wanted = name.Trim();
        return (await views.GetAllAsync())
            .FirstOrDefault(v => string.Equals(v.Name.Trim(), wanted, StringComparison.CurrentCultureIgnoreCase));
    }

    /// <summary>
    /// Saves a view of the list as it stands now. A view with the same name (trimmed, ignoring case)
    /// is updated, keeping its id, otherwise a new one is made. The name is stored trimmed, and passed
    /// on as it is, so a blank one throws from the repository's validation.
    /// </summary>
    public async Task<SavedView> SaveAsync(string name, PlantListFilters filters, string? sort, string? layout, string? columns, string? tableSort)
    {
        var view = await FindByNameAsync(name) is { } existing ? existing.Copy() : new SavedView();
        view.Name = name.Trim();
        view.Filters = PlantListFilters.Write(filters);
        view.Sort = sort;
        view.Layout = layout;
        view.Columns = columns;
        view.TableSort = tableSort;
        await views.SaveAsync(view);
        return view;
    }

    /// <summary>Soft-deletes the view.</summary>
    public Task DeleteAsync(Guid id) => views.DeleteAsync(id);
}
