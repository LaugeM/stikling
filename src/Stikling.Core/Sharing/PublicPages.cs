using System.Security.Cryptography;
using System.Text;
using System.Text.Json.Serialization;

namespace Stikling.Core.Sharing;

/// <summary>How the front of the public collection page is laid out.</summary>
[JsonConverter(typeof(JsonStringEnumConverter<PublicPageLayout>))]
public enum PublicPageLayout
{
    /// <summary>A row for each part, swiped sideways.</summary>
    Shelves,

    /// <summary>Everything in one column.</summary>
    LongPage,

    /// <summary>Photos edge to edge, with the names on them.</summary>
    PhotoWall
}

/// <summary>The order the plants, cuttings and wishes come in on the public collection page.</summary>
[JsonConverter(typeof(JsonStringEnumConverter<PublicPageOrder>))]
public enum PublicPageOrder
{
    /// <summary>The newest first, by when it was added.</summary>
    Newest,

    /// <summary>By name, A to Z.</summary>
    Name
}

/// <summary>What a page for part of the collection shows.</summary>
[JsonConverter(typeof(JsonStringEnumConverter<PublicPageFilterKind>))]
public enum PublicPageFilterKind
{
    /// <summary>The plants and cuttings of one genus.</summary>
    Genus,

    /// <summary>The plants with one tag.</summary>
    Tag,

    /// <summary>What is up for swap: plants marked for it and cuttings to spare.</summary>
    Swap
}

/// <summary>
/// The part of the collection a page shows. A genus or a tag is kept by its name, tidied, and matched
/// without regard to case. Up for swap has no value.
/// </summary>
public sealed record PublicPageFilter(PublicPageFilterKind Kind, string? Value = null)
{
    /// <summary>The longest genus or tag a filter can hold.</summary>
    public const int MaxValueLength = 100;

    /// <summary>
    /// The filter with its value tidied the way the app keeps the name, or null when it can't be used:
    /// an unknown kind, a genus or tag with no name or a name over <see cref="MaxValueLength"/>.
    /// </summary>
    public static PublicPageFilter? Clean(PublicPageFilterKind kind, string? value)
    {
        if (!Enum.IsDefined(kind))
            return null;
        if (kind == PublicPageFilterKind.Swap)
            return new PublicPageFilter(kind);

        var clean = kind == PublicPageFilterKind.Tag ? Plants.PlantTags.Clean(value) : Models.PlantNames.Genus(value);
        return clean is null || clean.Length > MaxValueLength ? null : new PublicPageFilter(kind, clean);
    }

    /// <summary>Whether two filters pick the same plants: the same kind and the same name, whatever the case.</summary>
    public bool SameAs(PublicPageFilter? other) =>
        other is not null && other.Kind == Kind && string.Equals(other.Value ?? "", Value ?? "", StringComparison.OrdinalIgnoreCase);

    /// <summary>Whether the page has cuttings to show. A tag is only on plants, so a tag page has none.</summary>
    public bool HasCuttings => Kind != PublicPageFilterKind.Tag;
}

/// <summary>
/// The public page of a whole collection as the app sees it, or a page for part of it when
/// <paramref name="Filter"/> is set. A page for part of the collection has no name, no swap or wishlist
/// part and no swap requests.
/// </summary>
/// <param name="Url">The random address, like https://share.stikling.app/{token}.</param>
/// <param name="NamedUrl">The address with the page's own name, like https://share.stikling.app/@name, or null without a name.</param>
/// <param name="Name">The page's own name without the @, or null.</param>
/// <param name="Title">The title, or null to use the app's own words.</param>
/// <param name="Line">A sentence under the title, or null.</param>
/// <param name="Searchable">Whether search engines may list the page. Off unless the person turns it on.</param>
/// <param name="Language">en or da, the language the page is written in.</param>
/// <param name="SwapRequests">Whether the page says its owner is open to swap requests.</param>
/// <param name="SwapContact">The link or address a swap request goes to, or null.</param>
public sealed record PublicPageInfo(
    Guid Id,
    string Url,
    string? NamedUrl,
    string? Name,
    string? Title,
    string? Line,
    PublicPageLayout Layout,
    PublicPageOrder Order,
    bool ShowPropagations,
    bool ShowSwap,
    bool ShowWishlist,
    bool ShowStories,
    bool Searchable,
    string Language,
    DateTimeOffset CreatedAt,
    bool SwapRequests = false,
    string? SwapContact = null,
    PublicPageFilter? Filter = null);

/// <summary>Turns on the public page of a collection.</summary>
/// <param name="TimeZone">The device's IANA time zone id, so the page counts days the way the device does.</param>
/// <param name="Language">The app's language, which the page is written in.</param>
public sealed record TurnOnPublicPageRequest(string? TimeZone, string? Language);

/// <summary>
/// Replaces the settings of the page whole, so anything left out here goes back to its default. The
/// exception is <paramref name="SwapRequests"/> and <paramref name="SwapContact"/>, which older versions of
/// the app don't send: null leaves them as they are, and an empty contact clears it.
/// </summary>
public sealed record UpdatePublicPageRequest(
    string? Title,
    string? Line,
    PublicPageLayout Layout,
    PublicPageOrder Order,
    bool ShowPropagations,
    bool ShowSwap,
    bool ShowWishlist,
    bool ShowStories,
    bool Searchable,
    string? Language,
    string? TimeZone,
    bool? SwapRequests = null,
    string? SwapContact = null);

/// <summary>Turns on a page for part of the collection.</summary>
/// <param name="TimeZone">The device's IANA time zone id.</param>
/// <param name="Language">The app's language, which the page is written in.</param>
public sealed record TurnOnFilteredPageRequest(PublicPageFilterKind Kind, string? Value, string? TimeZone, string? Language);

/// <summary>A tag was renamed on the plants, so the pages for it follow. Pages for <paramref name="From"/> show <paramref name="To"/> from then on. When <paramref name="At"/> is set, only pages turned on by then follow, so a late offline rename never changes a newer page.</summary>
public sealed record RenamePageTagRequest(string From, string To, DateTimeOffset? At = null);

/// <summary>Gives the page a name, or null to give its name up.</summary>
public sealed record SetPublicPageNameRequest(string? Name);

/// <summary>Why a name can't be used.</summary>
[JsonConverter(typeof(JsonStringEnumConverter<NameProblem>))]
public enum NameProblem
{
    TooShort,
    TooLong,
    Characters,
    Hyphens,
    Reserved
}

/// <summary>The limits the server and the app both follow, so they always agree.</summary>
public static class PublicPageRules
{
    public const int MaxTitleLength = 80;
    public const int MaxLineLength = 200;
    public const int MinNameLength = 3;
    public const int MaxNameLength = 30;

    /// <summary>The longest contact link or address a page can carry.</summary>
    public const int MaxContactLength = 200;

    /// <summary>The most times one page can change its name in a day.</summary>
    public const int MaxNamesPerPagePerDay = 3;

    /// <summary>The most public pages of a whole collection one person can turn on in a day.</summary>
    public const int MaxTurnedOnPerPersonPerDay = 5;

    /// <summary>How many tiles a part page holds.</summary>
    public const int TilesPerPage = 48;

    /// <summary>How many wishlist lines a part page holds.</summary>
    public const int LinesPerPage = 100;

    /// <summary>How many tiles a part has on the front page in the Shelves layout, and for the other parts in the long page.</summary>
    public const int ShelfTiles = 12;

    /// <summary>How many plants the front page carries in the long page layout.</summary>
    public const int LongPageTiles = 24;

    private static readonly HashSet<string> Reserved = new(
        "admin administrator support help about api app www share s static assets photos plants cuttings swap wishlist sitemap robots login signin sign-in signup sign-up account settings privacy terms security official team staff moderator mod root system null undefined contact abuse report mail email status blog news docs dev test"
            .Split(' '),
        StringComparer.Ordinal);

    /// <summary>The contact trimmed, or null when nothing is left.</summary>
    public static string? CleanContact(string? contact) =>
        string.IsNullOrWhiteSpace(contact) ? null : contact.Trim();

    /// <summary>Whether a contact is something a visitor can use: an https link with a host, or an email address.</summary>
    public static bool IsContact(string contact)
    {
        if (contact.Length == 0 || contact.Length > MaxContactLength || contact.Any(c => char.IsWhiteSpace(c) || char.IsControl(c)))
            return false;

        if (contact.StartsWith("https://", StringComparison.OrdinalIgnoreCase))
            return Uri.TryCreate(contact, UriKind.Absolute, out var uri) && uri.Scheme == Uri.UriSchemeHttps && uri.Host.Length > 0;

        return IsEmailAddress(contact);
    }

    // The characters an address may have before the @ besides letters and digits. Anything that means
    // something in a mailto: link, like ? & # % or a comma, is left out, so the link can only ever open
    // a message to that one address with nothing filled in.
    private const string LocalPartSymbols = ".!$'*+-/=^_`{|}~";

    /// <summary>
    /// An email address that is safe to put after mailto:. One @, a local part of letters, digits and
    /// <see cref="LocalPartSymbols"/>, and a domain of letters, digits and hyphens in parts split by
    /// dots, with at least one dot.
    /// </summary>
    private static bool IsEmailAddress(string contact)
    {
        var at = contact.IndexOf('@');
        if (at <= 0 || at != contact.LastIndexOf('@'))
            return false;

        var local = contact[..at];
        var domain = contact[(at + 1)..];
        if (!local.All(c => char.IsLetterOrDigit(c) || LocalPartSymbols.Contains(c)))
            return false;

        var labels = domain.Split('.');
        return labels.Length >= 2 && labels.All(label =>
            label.Length > 0
            && !label.StartsWith('-') && !label.EndsWith('-')
            && label.All(c => char.IsLetterOrDigit(c) || c == '-'));
    }

    /// <summary>The name trimmed, in lower case and without a leading @, or null when nothing is left.</summary>
    public static string? NormalizeName(string? name)
    {
        var trimmed = name?.Trim().ToLowerInvariant();
        if (trimmed is not null && trimmed.StartsWith('@'))
            trimmed = trimmed[1..].Trim();
        return string.IsNullOrEmpty(trimmed) ? null : trimmed;
    }

    /// <summary>Null when the (normalized) name can be used, else what is wrong with it.</summary>
    public static NameProblem? CheckName(string normalized)
    {
        if (normalized.Length < MinNameLength)
            return NameProblem.TooShort;
        if (normalized.Length > MaxNameLength)
            return NameProblem.TooLong;
        if (!normalized.All(c => c is >= 'a' and <= 'z' or >= '0' and <= '9' or '-'))
            return NameProblem.Characters;
        if (normalized.StartsWith('-') || normalized.EndsWith('-') || normalized.Contains("--", StringComparison.Ordinal))
            return NameProblem.Hyphens;
        if (normalized.StartsWith("stikling", StringComparison.Ordinal) || Reserved.Contains(normalized))
            return NameProblem.Reserved;
        return null;
    }

    /// <summary>
    /// What is kept of a name that was given up: SHA-256 of it as 64 lowercase hex characters, so the
    /// name can't be taken again while nothing points back at who had it.
    /// </summary>
    public static string NameHash(string normalized) =>
        Convert.ToHexStringLower(SHA256.HashData(Encoding.UTF8.GetBytes(normalized)));
}

/// <summary>The languages a public page can be written in.</summary>
public static class PublicPageLanguages
{
    /// <summary>da for anything that starts with da, else en.</summary>
    public static string Normalize(string? language) =>
        language?.Trim().StartsWith("da", StringComparison.OrdinalIgnoreCase) == true ? "da" : "en";
}
