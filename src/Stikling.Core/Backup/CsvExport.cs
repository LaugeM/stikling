using System.Globalization;
using System.Text;
using System.Text.RegularExpressions;
using Stikling.Core.Models;
using Stikling.Core.Rooms;

namespace Stikling.Core.Backup;

/// <summary>
/// Plants and propagations as CSV text for a spreadsheet. This is a one-way copy and not a backup,
/// so it only holds what is worth reading in a table.
/// </summary>
public static class CsvExport
{
    // The columns before the name columns were added, which an older export still has
    internal static readonly string[] PlantHeaderBeforeNameSure =
        ["Name", "Number", "Nickname", "Genus", "Species", "Cultivar", "Status", "Room", "Acquired", "Origin", "Source", "Price paid", "Tags", "Notes", "Added"];

    // The columns before Number was added, which an older export still has
    internal static readonly string[] PlantHeaderBeforeNumber =
        ["Name", "Nickname", "Genus", "Species", "Cultivar", "Status", "Room", "Acquired", "Origin", "Source", "Price paid", "Tags", "Notes", "Added"];

    // The columns before Raised was added, which an older export still has
    internal static readonly string[] PlantHeaderBeforeRaised =
        ["Name", "Number", "Nickname", "Genus", "Species", "Cultivar", "Name sure", "Locality or code", "Status", "Room", "Acquired", "Origin", "Source", "Price paid", "Tags", "Notes", "Added"];

    // The columns before How many was added, which an older export still has. Own fields can follow it.
    internal static readonly string[] PlantHeaderBeforeHowMany =
        ["Name", "Number", "Nickname", "Genus", "Species", "Cultivar", "Name sure", "Locality or code", "Status", "Room", "Acquired", "Origin", "Raised", "Source", "Price paid", "Tags", "Notes", "Added"];

    // The columns before Potted with was added, which an older export still has. Own fields can follow it.
    internal static readonly string[] PlantHeaderBeforePottedWith =
        ["Name", "Number", "Nickname", "Genus", "Species", "Cultivar", "Name sure", "Locality or code", "Status", "Room", "Acquired", "Origin", "Raised", "Source", "Price paid", "How many", "Tags", "Notes", "Added"];

    /// <summary>The fixed columns. The person's own fields follow, one column each, headed with the field's name.</summary>
    internal static readonly string[] PlantHeader =
        ["Name", "Number", "Nickname", "Genus", "Species", "Cultivar", "Name sure", "Locality or code", "Status", "Room", "Acquired", "Origin", "Raised", "Source", "Price paid", "How many", "Potted with", "Tags", "Notes", "Added"];

    private static readonly string[] PropagationHeader =
        ["Name", "Number", "Parent plant", "Stage", "Medium", "Started", "Room", "Notes"];

    /// <param name="fields">The own fields that aren't deleted, each a column after Added holding the stored value.</param>
    /// <param name="time">The clock whose time zone the day each plant was added is given in.</param>
    public static string Plants(IEnumerable<Plant> plants, Places places, IReadOnlyList<OwnField> fields, TimeProvider time)
    {
        var all = plants.ToList();
        var byId = new Dictionary<Guid, Plant>(all.Count);
        foreach (var plant in all.Where(p => !p.IsDeleted))
            byId.TryAdd(plant.Id, plant);

        // Only the name, one step: the import keeps it as text
        string? PottedWith(Plant p) => p.PottedWithPlantId is { } id && id != p.Id
            ? byId.GetValueOrDefault(id)?.DisplayName
            : null;
        // A plant that lives with someone else isn't in the collection, which is what this lists
        var rows = all
            .Where(p => !p.IsDeleted && !p.LivesElsewhere)
            .OrderBy(p => p.DisplayName, StringComparer.CurrentCultureIgnoreCase)
            .Select(p => (new[]
            {
                p.DisplayName,
                p.CollectionNumber,
                p.Nickname,
                p.Genus,
                p.KnownSpecies,
                p.Cultivar,
                PlantNames.QualifierText(p.NameQualifier),
                p.NameNote,
                p.Status.ToString(),
                places.NameOf(p.PlaceId),
                p.AcquiredOn?.ToString(),
                p.Origin.ToString(),
                p.Raised?.ToString(),
                p.Source,
                p.PricePaid?.ToString("0.##", CultureInfo.InvariantCulture),
                p.HowMany.ToString(CultureInfo.InvariantCulture),
                PottedWith(p),
                string.Join("; ", p.Tags),
                p.Notes,
                time.LocalDay(p.CreatedAt).ToString("yyyy-MM-dd", CultureInfo.InvariantCulture)
            }).Concat(fields.Select(f => p.OwnFields.TryGetValue(f.Id, out var value) ? value : null)).ToArray());
        return Write([.. PlantHeader, .. fields.Select(f => f.Name)], rows);
    }

    public static string Propagations(IEnumerable<Propagation> propagations, IEnumerable<Plant> plants, Places places)
    {
        var parents = plants.GroupBy(p => p.Id).ToDictionary(g => g.Key, g => g.First().DisplayName);
        var rows = propagations
            .Where(p => !p.IsDeleted)
            .OrderBy(p => p.DisplayName, StringComparer.CurrentCultureIgnoreCase)
            .Select(p => new[]
            {
                p.DisplayName,
                p.CollectionNumber,
                p.ParentPlantId is { } parent && parents.TryGetValue(parent, out var name) ? name : null,
                p.Stage.ToString(),
                p.Medium.ToString(),
                p.StartedOn.ToString("yyyy-MM-dd", CultureInfo.InvariantCulture),
                places.NameOf(p.PlaceId),
                p.Notes
            });
        return Write(PropagationHeader, rows);
    }

    /// <summary>The bytes to save: UTF-8 with a byte order mark, so Excel reads æøå properly.</summary>
    public static byte[] Encode(string csv) =>
        [.. Encoding.UTF8.GetPreamble(), .. Encoding.UTF8.GetBytes(csv)];

    private static string Write(string[] header, IEnumerable<string?[]> rows)
    {
        var text = new StringBuilder();
        AppendRow(text, header);
        foreach (var row in rows)
            AppendRow(text, row);
        return text.ToString();
    }

    private static void AppendRow(StringBuilder text, IEnumerable<string?> fields) =>
        text.AppendJoin(',', fields.Select(Quote)).Append("\r\n");

    private static string Quote(string? field)
    {
        if (string.IsNullOrEmpty(field))
            return "";
        field = Neutralised(field);
        return field.AsSpan().IndexOfAny(",\"\r\n") >= 0 ? $"\"{field.Replace("\"", "\"\"")}\"" : field;
    }

    /// <summary>The characters a spreadsheet reads as the start of a formula.</summary>
    internal const string FormulaStarts = "=+-@\t\r";

    /// <summary>
    /// A cell a spreadsheet would run as a formula, like a note that starts with "=" or "@", gets a
    /// ' in front, so it is shown as the text it is. A plain number like -5 is left alone. Reading the
    /// file back takes the ' off again (<see cref="Import.SheetReader.WithoutFormulaGuard"/>).
    /// </summary>
    public static string Neutralised(string field) =>
        field.Length > 0 && FormulaStarts.Contains(field[0]) && !PlainNumber.IsMatch(field) ? "'" + field : field;

    private static readonly Regex PlainNumber = new("^[+-]?[0-9]+([.,][0-9]+)?$", RegexOptions.ECMAScript);
}
