using Strings = Stikling.Core.Resources;

namespace Stikling.Core.Models;

/// <summary>
/// A named way of looking at the Plants list, like "frost tender" or "for swap in the hall": its search
/// and filters, its sort, and the table's columns. It belongs to the collection, so it syncs and is in
/// backups, and two devices that each save a view make two records instead of overwriting one.
/// </summary>
public sealed class SavedView : Entity
{
    public string Name { get; set; } = "";

    /// <summary>
    /// The search and filters as text, written and read by <c>Plants.PlantListFilters</c>. A filter this
    /// version doesn't know is skipped when the view is opened, so a newer version can add filters.
    /// </summary>
    public string Filters { get; set; } = "";

    /// <summary>The list and grid's sort, a <c>PlantSort</c> name. Null keeps the one the device has.</summary>
    public string? Sort { get; set; }

    /// <summary>List, Grid or Table. Null keeps the one the device has.</summary>
    public string? Layout { get; set; }

    /// <summary>The table's columns as <c>PlantTable.Write</c> writes them. Null keeps the device's columns.</summary>
    public string? Columns { get; set; }

    /// <summary>The table's sort as <c>PlantTable.WriteSort</c> writes it. Null keeps the device's.</summary>
    public string? TableSort { get; set; }

    public SavedView Copy() => (SavedView)MemberwiseClone();

    public IReadOnlyList<string> Validate() =>
        string.IsNullOrWhiteSpace(Name) ? [Strings.Plants.ErrViewNeedsName] : [];
}
