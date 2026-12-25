using System.Text;

namespace Stikling.Core.Names;

/// <summary>A name to offer while typing, and what picking it fills in.</summary>
/// <param name="Formerly">
/// The old name this replaces, e.g. "Scindapsus aureus" for Epipremnum aureum. Set when the name
/// matched is one that has changed, so picking it puts in the name it goes by now.
/// </param>
/// <param name="Everyday">
/// What people call it, e.g. "Snake plant" for Dracaena trifasciata. Only set on what the search box
/// finds: the everyday name that matched, or the one the app shows for the plant.
/// </param>
public sealed record NameSuggestion(string Genus, string? Species = null, string? Cultivar = null, string? Formerly = null, string? Everyday = null);

/// <summary>
/// The names that come with the app, laid out for looking up while typing. Built once from
/// <see cref="PlantNameData"/> and the everyday names, since that is tens of thousands of names.
/// </summary>
public sealed class PlantDictionary
{
    public static readonly PlantDictionary Empty = new(PlantNameData.Empty);

    private readonly IReadOnlyList<EverydayNameData> everyday;
    private readonly Lazy<Dictionary<char, List<SearchEntry>>> searchIndex;
    private readonly Dictionary<string, string> renamedGenera = [];
    private readonly Dictionary<(string Genus, string Species), (string Genus, string Species)> renamedSpecies = [];

    public PlantDictionary(PlantNameData data) : this(data, [], "en")
    {
    }

    /// <param name="everyday">The everyday names of each language this device uses.</param>
    /// <param name="shownLanguage">The language whose everyday names the app shows, "en" or "da".</param>
    public PlantDictionary(PlantNameData data, IReadOnlyList<EverydayNameData> everyday, string shownLanguage)
    {
        this.everyday = everyday;
        Sources = [.. data.Sources, .. everyday.SelectMany(e => e.Sources).Distinct()];
        EverydayNames = new EverydayNameBook(everyday, shownLanguage);

        var genera = new List<NameEntry>();
        var species = new List<NameEntry>();
        var cultivars = new List<NameEntry>();

        foreach (var genus in data.Genera)
        {
            var genusKey = NameKey.Of(genus.Name);
            if (genus.Now is { } renamed)
                renamedGenera[genusKey] = renamed;

            genera.Add(genus.Now is { } nowGenus
                ? new NameEntry(new NameSuggestion(nowGenus, Formerly: genus.Name), genus.Name, genus.Name, null)
                : new NameEntry(new NameSuggestion(genus.Name), genus.Name, genus.Name, null));

            foreach (var name in genus.Species)
                species.Add(new NameEntry(new NameSuggestion(genus.Name, name), name, genus.Name, name));

            // An old name is listed under the genus it had, which is the one someone would type
            foreach (var (old, now) in genus.Synonyms)
            {
                var parts = now.Split(' ', 2);
                if (parts.Length != 2)
                    continue;
                var entry = new NameEntry(new NameSuggestion(parts[0], parts[1], Formerly: $"{genus.Name} {old}"), old, genus.Name, old);
                renamedSpecies[(genusKey, entry.Key)] = (parts[0], parts[1]);
                species.Add(entry);
            }

            foreach (var cultivar in genus.Cultivars)
                cultivars.Add(new NameEntry(new NameSuggestion(genus.Name, cultivar.Species, cultivar.Name), cultivar.Name, genus.Name, cultivar.Species));
        }

        var called = new List<NameEntry>();
        foreach (var plant in everyday.SelectMany(e => e.Plants))
        {
            foreach (var name in plant.Names)
                called.Add(new NameEntry(new NameSuggestion(plant.Genus, plant.Species, plant.Cultivar, Everyday: name), name, plant.Genus, plant.Species));
        }

        Genera = genera;
        AllSpecies = species;
        AllCultivars = cultivars;
        SpeciesByGenus = species.ToLookup(e => e.Genus, StringComparer.OrdinalIgnoreCase);
        CultivarsByGenus = cultivars.ToLookup(e => e.Genus, StringComparer.OrdinalIgnoreCase);
        EverydayByKey = called.ToLookup(e => e.Key);
        searchIndex = new(BuildSearchIndex);
    }

    /// <summary>
    /// The genus and species a plant goes by now, when the name typed is an old one. Names the
    /// dictionary doesn't know as old come back as they were typed.
    /// </summary>
    public (string? Genus, string? Species) Current(string? genus, string? species)
    {
        var g = NameKey.Of(genus);
        if (g.Length == 0)
            return (genus, species);
        if (renamedSpecies.TryGetValue((g, NameKey.Of(species)), out var now))
            return now;
        return renamedGenera.TryGetValue(g, out var nowGenus) ? (nowGenus, species) : (genus, species);
    }

    /// <summary>Where the names come from, to credit them.</summary>
    public IReadOnlyList<NameSource> Sources { get; }

    /// <summary>The everyday name to show for a plant.</summary>
    public EverydayNameBook EverydayNames { get; }

    public bool IsEmpty => Genera.Count == 0;

    internal IReadOnlyList<NameEntry> Genera { get; }
    internal IReadOnlyList<NameEntry> AllSpecies { get; }
    internal IReadOnlyList<NameEntry> AllCultivars { get; }
    internal ILookup<string, NameEntry> SpeciesByGenus { get; }
    internal ILookup<string, NameEntry> CultivarsByGenus { get; }
    internal ILookup<string, NameEntry> EverydayByKey { get; }

    /// <summary>
    /// What the search box looks through, listed under the first letter of each word in it, so typing
    /// "plant" only goes through the names with a word starting with p. Built the first time it's needed.
    /// </summary>
    internal IEnumerable<SearchEntry> SearchEntriesFor(char initial) => 
        searchIndex.Value.TryGetValue(initial, out var entries) ? entries : [];

    private Dictionary<char, List<SearchEntry>> BuildSearchIndex()
    {
        var index = new Dictionary<char, List<SearchEntry>>();

        // The same genus comes up for every species and cultivar in it
        var genusKeys = new Dictionary<string, string>();
        string GenusKey(string genus)
        {
            if (!genusKeys.TryGetValue(genus, out var key))
                genusKeys[genus] = key = NameKey.Of(genus);
            return key;
        }

        // Listed once under each letter a word in it starts with
        void Add(SearchEntry entry)
        {
            var key = entry.Key;
            for (var i = 0; i < key.Length; i++)
            {
                if (key[i] == ' ' || (i > 0 && key[i - 1] != ' ') || StartsEarlierWord(key, i))
                    continue;
                if (!index.TryGetValue(key[i], out var list))
                    index[key[i]] = list = [];
                list.Add(entry);
            }
        }

        // The plants on the lists kept by hand, and the genera they're in
        var common = everyday.SelectMany(e => e.Plants).Where(p => p.Common).ToList();
        var commonGenera = common.Select(p => GenusKey(p.Genus)).ToHashSet();
        var commonSpecies = common.Where(p => p.Species is not null).Select(p => (GenusKey(p.Genus), NameKey.Of(p.Species))).ToHashSet();

        // A botanical name carries the everyday name it's shown with, so it says what it is
        void Botanical(NameSuggestion name, string speciesKey, string cultivarKey, string key, bool known = false)
        {
            var genusKey = GenusKey(name.Genus);
            var called = EverydayNames.For(genusKey, speciesKey, cultivarKey);
            var isCommon = name.Species is null
                ? name.Cultivar is null && commonGenera.Contains(genusKey)
                : commonSpecies.Contains((genusKey, speciesKey));
            Add(new SearchEntry(called is null ? name : name with { Everyday = called }, key, isCommon, Old: name.Formerly is not null, Known: known || called is not null));
        }

        foreach (var genus in Genera)
            Botanical(genus.Name, "", "", genus.Key, known: true);
        foreach (var species in AllSpecies)
        {
            // An old name is found by itself, and goes by the name it has now
            var now = species.Name.Formerly is null ? species.Key : NameKey.Of(species.Name.Species);
            Botanical(species.Name, now, "", NameKey.Join(GenusKey(species.Genus), species.Key));
        }
        foreach (var cultivar in AllCultivars)
        {
            var of = NameKey.Of(cultivar.Name.Species);
            Botanical(cultivar.Name, of, cultivar.Key, NameKey.Join(NameKey.Join(GenusKey(cultivar.Genus), of), cultivar.Key));
        }
        foreach (var plant in everyday.SelectMany(e => e.Plants))
        {
            for (var i = 0; i < plant.Names.Count; i++)
            {
                var name = new NameSuggestion(plant.Genus, plant.Species, plant.Cultivar, Everyday: plant.Names[i]);
                Add(new SearchEntry(name, NameKey.Of(plant.Names[i]), plant.Common, Old: false, Known: true, Rank: i, IsEveryday: true));
            }
        }

        return index;
    }

    private static bool StartsEarlierWord(string key, int at)
    {
        for (var i = 0; i < at; i++)
        {
            if (key[i] == key[at] && (i == 0 || key[i - 1] == ' '))
                return true;
        }
        return false;
    }
}

/// <summary>
/// A name that can be suggested, with the text typing is matched against and where it's listed:
/// an old species name is listed under its old genus, a cultivar under its species.
/// </summary>
internal sealed record NameEntry(NameSuggestion Name, string Key, string Genus, string? Species)
{
    public string Key { get; } = NameKey.Of(Key);
}

/// <summary>
/// A name the search box can find. <paramref name="Key"/> is the whole name, like "monstera deliciosa"
/// or "snake plant". <paramref name="Common"/> is a plant on the lists kept by hand, or a genus with
/// one in it, which is what most people are looking for. <paramref name="Known"/> is a genus, or a plant
/// with an everyday name, which people are more likely to mean than a species nobody grows.
/// <paramref name="Rank"/> is where an everyday name comes in its plant's list, the one shown first.
/// </summary>
internal sealed record SearchEntry(NameSuggestion Name, string Key, bool Common, bool Old, bool Known, int Rank = 0, bool IsEveryday = false);

/// <summary>How names and typing are compared: case, spaces, hyphens, quotes and the hybrid sign don't count.</summary>
internal static class NameKey
{
    private const int OnStack = 128;

    private static bool IsLeftOut(char c) => c is ' ' or '×' or '\'' or '‘' or '’' or '"' or '“' or '”' or '-';

    public static string Of(string? text)
    {
        if (string.IsNullOrWhiteSpace(text))
            return "";
        if (IsKey(text))
            return text;

        // Letters outside ASCII are left to .NET, the rest are made lower case on the way through
        var lower = Ascii.IsValid(text) ? text : text.ToLowerInvariant();
        var key = lower.Length <= OnStack ? stackalloc char[OnStack] : new char[lower.Length];
        var length = 0;
        var gap = false;
        foreach (var c in lower)
        {
            if (IsLeftOut(c))
            {
                gap = length > 0;
                continue;
            }
            if (gap)
                key[length++] = ' ';
            gap = false;
            key[length++] = char.IsAsciiLetterUpper(c) ? (char)(c | 0x20) : c;
        }
        return new string(key[..length]);
    }

    /// <summary>Two keys as the key of both names written after each other.</summary>
    public static string Join(string first, string second) =>
        first.Length == 0 ? second : second.Length == 0 ? first : $"{first} {second}";

    // Already a key: ASCII with no capitals, and nothing left out but single spaces between words
    private static bool IsKey(string text)
    {
        for (var i = 0; i < text.Length; i++)
        {
            var c = text[i];
            if (c == ' ' ? i == 0 || i == text.Length - 1 || text[i - 1] == ' '
                : !char.IsAscii(c) || char.IsAsciiLetterUpper(c) || IsLeftOut(c))
                return false;
        }
        return true;
    }

    /// <summary>0 when the name starts with what's typed, 1 when a later word does, null when it doesn't match.</summary>
    public static int? Match(string key, string typed) =>
        key.StartsWith(typed, StringComparison.Ordinal) ? 0
        : key.Contains(' ' + typed, StringComparison.Ordinal) ? 1
        : null;
}
