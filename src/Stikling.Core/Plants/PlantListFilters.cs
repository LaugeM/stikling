using System.Globalization;
using System.Text.Unicode;
using Stikling.Core.Models;

namespace Stikling.Core.Plants;

/// <summary>
/// The Plants list's search and filters as one record, written to text so a saved view can hold them
/// and read them back on any device. Written as key=value pairs joined with &amp;, each value escaped,
/// with the keys in a fixed order and a key left out when it has its default value, so writing what was
/// read is stable and two filter sets are compared by their written text. A key or value this version
/// doesn't know is skipped when reading, never an error, so a newer version can add filters.
/// </summary>
public sealed record PlantListFilters
{
    public string? Search { get; init; }
    public StatusFilter Status { get; init; } = StatusFilter.Active;
    public PlantStatus? GoneAs { get; init; }
    public Guid? Room { get; init; }
    public Guid? Spot { get; init; }
    public string? Genus { get; init; }
    public bool NoGenus { get; init; }
    public LikesFilter? Likes { get; init; }
    public IReadOnlyList<string> Tags { get; init; } = [];
    public IReadOnlyList<FieldPick> Picks { get; init; } = [];
    public bool Quarantine { get; init; }
    public bool Dormant { get; init; }
    public bool Problem { get; init; }
    public bool UnderGrowLight { get; init; }
    public LightLevel? LightAt { get; init; }
    public GoodMonthKind? GoodFor { get; init; }

    /// <summary>The filters as text: key=value pairs joined with &amp;, each value escaped, keys in a fixed order.</summary>
    public static string Write(PlantListFilters filters)
    {
        var pairs = new List<string>();

        var search = filters.Search?.Trim();
        if (!string.IsNullOrEmpty(search))
            pairs.Add($"q={Uri.EscapeDataString(search)}");
        if (filters.Status != StatusFilter.Active)
            pairs.Add($"status={filters.Status}");
        if (filters.GoneAs is { } goneAs)
            pairs.Add($"gone={goneAs}");
        if (filters.Room is { } room)
            pairs.Add($"room={room:D}");
        if (filters.Spot is { } spot)
            pairs.Add($"spot={spot:D}");
        if (!string.IsNullOrWhiteSpace(filters.Genus))
            pairs.Add($"genus={Uri.EscapeDataString(filters.Genus.Trim())}");
        if (filters.NoGenus)
            pairs.Add("nogenus=1");
        if (filters.Likes is { } likes)
            pairs.Add($"likes={likes}");
        foreach (var tag in filters.Tags.Select(PlantTags.Clean).OfType<string>().OrderBy(t => t, StringComparer.OrdinalIgnoreCase))
            pairs.Add($"tag={Uri.EscapeDataString(tag)}");
        foreach (var pair in filters.Picks.Select(WritePick).OrderBy(p => p, StringComparer.Ordinal))
            pairs.Add(pair);
        if (filters.Quarantine)
            pairs.Add("quarantine=1");
        if (filters.Dormant)
            pairs.Add("dormant=1");
        if (filters.Problem)
            pairs.Add("problem=1");
        if (filters.UnderGrowLight)
            pairs.Add("growlight=1");
        if (filters.LightAt is { } lightAt)
            pairs.Add($"light={lightAt}");
        if (filters.GoodFor is { } goodFor)
            pairs.Add($"goodfor={goodFor}");

        return string.Join('&', pairs);
    }

    /// <summary>Reads filters written by <see cref="Write"/>. Null or blank gives the defaults, and anything unknown is skipped.</summary>
    public static PlantListFilters Parse(string? text)
    {
        if (string.IsNullOrWhiteSpace(text))
            return new PlantListFilters();

        string? search = null;
        var status = StatusFilter.Active;
        PlantStatus? goneAs = null;
        Guid? room = null;
        Guid? spot = null;
        string? genus = null;
        var noGenus = false;
        LikesFilter? likes = null;
        var tags = new List<string>();
        var picks = new List<FieldPick>();
        var quarantine = false;
        var dormant = false;
        var problem = false;
        var growLight = false;
        LightLevel? lightAt = null;
        GoodMonthKind? goodFor = null;

        foreach (var part in text.Split('&'))
        {
            var at = part.IndexOf('=');
            if (at < 0)
                continue;
            var key = part[..at];
            var value = Uri.UnescapeDataString(part[(at + 1)..]);
            switch (key)
            {
                case "q":
                    var q = value.Trim();
                    if (q.Length > 0)
                        search = q;
                    break;
                case "status":
                    if (TryEnum<StatusFilter>(value, out var statusValue))
                        status = statusValue;
                    break;
                case "gone":
                    if (TryEnum<PlantStatus>(value, out var goneValue))
                        goneAs = goneValue;
                    break;
                case "room":
                    if (Guid.TryParse(value, out var roomId))
                        room = roomId;
                    break;
                case "spot":
                    if (Guid.TryParse(value, out var spotId))
                        spot = spotId;
                    break;
                case "genus":
                    var genusText = value.Trim();
                    if (genusText.Length > 0)
                        genus = genusText;
                    break;
                case "nogenus":
                    if (value == "1")
                        noGenus = true;
                    break;
                case "likes":
                    if (TryEnum<LikesFilter>(value, out var likesValue))
                        likes = likesValue;
                    break;
                case "tag":
                    if (PlantTags.Clean(value) is { } tag)
                        tags.Add(tag);
                    break;
                case "raised":
                    AddPick(picks, new FieldPick(null, value.Length == 0 ? null : value));
                    break;
                case "field":
                    var colon = value.IndexOf(':');
                    if (Guid.TryParse(colon < 0 ? value : value[..colon], out var fieldId))
                        AddPick(picks, new FieldPick(fieldId, colon < 0 ? null : value[(colon + 1)..]));
                    break;
                case "quarantine":
                    if (value == "1")
                        quarantine = true;
                    break;
                case "dormant":
                    if (value == "1")
                        dormant = true;
                    break;
                case "problem":
                    if (value == "1")
                        problem = true;
                    break;
                case "growlight":
                    if (value == "1")
                        growLight = true;
                    break;
                case "light":
                    if (TryEnum<LightLevel>(value, out var lightValue))
                        lightAt = lightValue;
                    break;
                case "goodfor":
                    if (TryEnum<GoodMonthKind>(value, out var goodForValue))
                        goodFor = goodForValue;
                    break;
            }
        }

        return new PlantListFilters
        {
            Search = search,
            Status = status,
            GoneAs = goneAs,
            Room = room,
            Spot = spot,
            Genus = genus,
            NoGenus = noGenus,
            Likes = likes,
            Tags = [.. tags],
            Picks = [.. picks],
            Quarantine = quarantine,
            Dormant = dormant,
            Problem = problem,
            UnderGrowLight = growLight,
            LightAt = lightAt,
            GoodFor = goodFor
        };
    }

    /// <summary>
    /// The tags a written filter names. False when one of them can't be read, like a broken escape,
    /// which <see cref="Parse"/> would pass through as it stands. The Android app's rule is the same.
    /// </summary>
    public static bool TryReadTags(string? text, out IReadOnlyList<string> tags)
    {
        var read = new List<string>();
        tags = read;
        foreach (var part in (text ?? "").Split('&'))
        {
            if (!part.StartsWith("tag=", StringComparison.Ordinal))
                continue;
            var written = part[4..];
            var value = Uri.UnescapeDataString(written);
            if (!EscapesAreWhole(written) || value.Contains('\uFFFD'))
                return false;
            if (PlantTags.Clean(value) is { } tag)
                read.Add(tag);
        }
        return true;
    }

    // Every % starts two hex digits, and each run of escaped bytes is whole UTF-8 characters
    private static bool EscapesAreWhole(string written)
    {
        var bytes = new List<byte>();
        for (var i = 0; i < written.Length; i++)
        {
            if (written[i] != '%')
            {
                if (!Utf8.IsValid([.. bytes]))
                    return false;
                bytes.Clear();
                continue;
            }
            if (i + 2 >= written.Length
                || !byte.TryParse(written.AsSpan(i + 1, 2), NumberStyles.AllowHexSpecifier, CultureInfo.InvariantCulture, out var escaped))
                return false;
            bytes.Add(escaped);
            i += 2;
        }
        return Utf8.IsValid([.. bytes]);
    }

    // A pick as one written pair: "raised=&lt;value&gt;", "field=&lt;guid&gt;:&lt;value&gt;", or the same with no value for "not set"
    private static string WritePick(FieldPick pick) =>
        pick.FieldId is { } id
            ? pick.Value is null
                ? $"field={Uri.EscapeDataString(id.ToString("D"))}"
                : $"field={Uri.EscapeDataString($"{id:D}:{pick.Value}")}"
            : $"raised={Uri.EscapeDataString(pick.Value ?? "")}";

    // A second pick for the same field replaces the first
    private static void AddPick(List<FieldPick> picks, FieldPick pick)
    {
        picks.RemoveAll(p => p.FieldId == pick.FieldId);
        picks.Add(pick);
    }

    // An enum name that doesn't parse, or a number that isn't a defined value, is skipped
    private static bool TryEnum<T>(string text, out T value) where T : struct, Enum =>
        Enum.TryParse(text, ignoreCase: true, out value) && Enum.IsDefined(value);
}
