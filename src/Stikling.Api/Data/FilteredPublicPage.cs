using Stikling.Core.Sharing;

namespace Stikling.Api.Data;

/// <summary>
/// A public page for part of a collection: one genus, one tag or what is up for swap.
/// Kept in its own table so an older API can never serve a filtered token without its filter.
/// Only kept on the server and not a synced record. A page that is turned off keeps its row,
/// so its token answers "turned off" for good.
/// </summary>
public class FilteredPublicPage
{
    public Guid Id { get; set; } = Guid.NewGuid();

    /// <summary>The secret in the address: 16 random bytes, as base64url without padding.</summary>
    public required string Token { get; set; }

    public Guid CollectionId { get; set; }

    /// <summary>Who turned it on. Null when that person has since been deleted from a collection that lives on.</summary>
    public Guid? CreatedBy { get; set; }

    public DateTimeOffset CreatedAt { get; set; }
    public DateTimeOffset UpdatedAt { get; set; }

    /// <summary>When it was turned off, or null while it is on.</summary>
    public DateTimeOffset? TurnedOffAt { get; set; }

    /// <summary>Which part of the collection this page shows: Genus, Tag or Swap.</summary>
    public PublicPageFilterKind FilterKind { get; set; }

    /// <summary>The genus or tag name, or null for Swap.</summary>
    public string? FilterValue { get; set; }

    /// <summary>The filter as Core reads it.</summary>
    public PublicPageFilter Filter => new(FilterKind, FilterValue);

    /// <summary>A title, or null to use the filter name or default wording.</summary>
    public string? Title { get; set; }

    /// <summary>A sentence under the title, or null.</summary>
    public string? Line { get; set; }

    public PublicPageLayout Layout { get; set; } = PublicPageLayout.Shelves;
    public PublicPageOrder Order { get; set; } = PublicPageOrder.Newest;

    public bool ShowPropagations { get; set; } = true;
    public bool ShowStories { get; set; }

    /// <summary>Whether search engines may list the page.</summary>
    public bool Searchable { get; set; }

    /// <summary>en or da, the language the page is written in.</summary>
    public string Language { get; set; } = "en";

    /// <summary>The device's IANA time zone, so the page counts days the way the device does.</summary>
    public string? TimeZone { get; set; }
}
