using System.Globalization;
using System.Text;
using Stikling.Core.Models;
using Stikling.Core.Plants;
using Stikling.Core.Promises;
using Stikling.Core.Text;
using Strings = Stikling.Core.Resources;
using static Stikling.Core.Text.Format;

namespace Stikling.Core.Sharing;

/// <summary>One line of the swap list: a name, how many, and for a cutting its stage.</summary>
/// <param name="ReservedFor">Who some of them are already held back for. Null or empty when nothing is reserved.</param>
public sealed record SwapLine(string Name, int Count, PropagationStage? Stage = null, Guid? SubjectId = null,
    IReadOnlyList<string>? ReservedFor = null);

/// <summary>What is available for swap, in the three groups the page and the shared text use.</summary>
/// <param name="Cuttings">Cuttings that exist, from propagations still going.</param>
/// <param name="OnRequest">Plants that can spare cuttings, which aren't started yet.</param>
/// <param name="Plants">Plants that are up for swap themselves.</param>
public sealed record SwapList(IReadOnlyList<SwapLine> Cuttings, IReadOnlyList<SwapLine> OnRequest, IReadOnlyList<SwapLine> Plants)
{
    public bool IsEmpty => Cuttings.Count == 0 && OnRequest.Count == 0 && Plants.Count == 0;
}

/// <summary>Works out the swap list from the records, and writes lists of plants as text for sharing.</summary>
public static class SwapLists
{
    public static string Footer => Strings.Shared.KeptInStikling;

    /// <summary>
    /// Only plants still here and propagations still going with something left count, so marks on
    /// plants that have left are ignored rather than cleared. Units promised to someone are taken off the
    /// count a cutting line shows, never off what the propagation stores, and a line everything is reserved
    /// from stays so the person can see who it is for.
    /// </summary>
    public static SwapList Build(IEnumerable<Plant> plants, IEnumerable<Propagation> propagations, IEnumerable<Promise>? promises = null)
    {
        var reserved = (promises ?? []).Where(p => !p.IsDeleted).ToList();
        var byName = StringComparer.CurrentCultureIgnoreCase;
        var cuttings = new List<SwapLine>();
        foreach (var propagation in propagations.Where(p => p.SpareAvailable > 0).OrderBy(p => p.DisplayName, byName))
        {
            var forWhom = PromiseRules.ReservedNames(reserved, PromiseOf.Propagation, propagation.Id);
            var count = Math.Max(0, propagation.SpareAvailable - PromiseRules.ReservedCount(reserved, propagation.Id));
            if (count > 0 || forWhom.Count > 0)
                cuttings.Add(new SwapLine(propagation.DisplayName, count, propagation.Stage, propagation.Id, forWhom));
        }

        var offered = plants.Where(p => p.IsOffered).OrderBy(p => p.DisplayName, byName).ToList();
        SwapLine Line(Plant plant) => new(plant.DisplayName, 1, null, plant.Id, PromiseRules.ReservedNames(reserved, PromiseOf.Plant, plant.Id));

        return new SwapList(cuttings,
            [.. offered.Where(p => p.Spare == SpareMark.CuttingsToSpare).Select(Line)],
            [.. offered.Where(p => p.Spare == SpareMark.UpForSwap).Select(Line)]);
    }

    /// <summary>"Cuttings to spare" or "Up for swap".</summary>
    public static string MarkText(SpareMark mark) => mark == SpareMark.CuttingsToSpare ? Strings.Shared.SwapMarkCuttings : Strings.Shared.SwapMarkUpForSwap;

    /// <summary>The name shared for a plant: botanical with the everyday name, or the nickname when it has no botanical name.</summary>
    public static string ShareName(string? nickname, string? genus, string? species, string? cultivar, string? everyday, bool nicknames,
        NameQualifier? qualifier = null, string? note = null)
    {
        var botanical = PlantNames.Botanical(genus, species, cultivar, qualifier, note);
        var nick = Clean(nickname);
        if (botanical is null)
            return nick ?? Strings.Shared.SwapUnnamedPlant;

        var name = string.IsNullOrWhiteSpace(everyday) ? botanical : $"{botanical} ({everyday.Trim()})";
        return nicknames && nick is not null ? $"{name} \"{nick}\"" : name;
    }

    /// <summary>"#117 Big Monstera" for a plant with a number, else the name as it is.</summary>
    public static string WithNumber(string? number, string name) => number is null ? name : $"#{number} {name}";

    internal static string StageText(PropagationStage stage) => stage switch
    {
        PropagationStage.Rooted => Strings.Shared.SwapStageRooted,
        PropagationStage.Rooting => Strings.Shared.SwapStageRooting,
        _ => Strings.Shared.SwapStageStarted
    };

    /// <summary>
    /// The swap list as text: cuttings, cuttings on request and plants, with counts and stages.
    /// The same name and stage are added up into one line. Units promised to someone come off the counts, so a
    /// group with nothing left to offer is left out. With <paramref name="details"/> a line also says who it is
    /// reserved for, and what was asked for it: never someone's name or a price otherwise. A whole plant reserved
    /// for someone is left out unless <paramref name="details"/> is on, since it is no longer offered to anyone else.
    /// </summary>
    public static string WriteSwap(
        IEnumerable<Plant> plants,
        IEnumerable<Propagation> propagations,
        Func<string?, string?, string?, string?> everyday,
        bool nicknames,
        bool footer,
        IEnumerable<Promise>? promises = null,
        bool details = false)
    {
        string NameOf(string? nick, string? g, string? s, string? c, NameQualifier? q, string? n) =>
            ShareName(nick, g, s, c, everyday(g, PlantNames.SpeciesToLookUp(s, q), c), nicknames, q, n);
        var byName = StringComparer.CurrentCultureIgnoreCase;
        var reserved = (promises ?? []).Where(p => !p.IsDeleted).ToList();

        var cuttings = propagations.Where(p => p.SpareAvailable > 0)
            .Select(p => (Propagation: p, Left: Math.Max(0, p.SpareAvailable - PromiseRules.ReservedCount(reserved, p.Id))))
            .Where(c => c.Left > 0)
            .GroupBy(c => (Name: NameOf(c.Propagation.Nickname, c.Propagation.Genus, c.Propagation.Species, c.Propagation.Cultivar,
                c.Propagation.NameQualifier, c.Propagation.NameNote), c.Propagation.Stage))
            .OrderBy(g => g.Key.Name, byName).ThenBy(g => g.Key.Stage)
            .Select(g =>
            {
                var line = F(Strings.Shared.SwapCuttingLine, g.Key.Name, g.Sum(c => c.Left), StageText(g.Key.Stage));
                return details ? line + ReservedLine(g.SelectMany(c => Reserved(reserved, PromiseOf.Propagation, c.Propagation.Id))) : line;
            })
            .ToList();

        var offered = plants.Where(p => p.IsOffered && (details || !PromiseRules.AnyReserved(reserved, PromiseOf.Plant, p.Id))).ToList();
        // A plant with a number is listed on its own, with the number before its name
        List<string> Counted(SpareMark mark) => [.. offered.Where(p => p.Spare == mark)
            .GroupBy(p => (Number: CollectionNumbers.Normalize(p.CollectionNumber), Name: NameOf(p.Nickname, p.Genus, p.Species, p.Cultivar, p.NameQualifier, p.NameNote)))
            .OrderBy(g => g.Key.Name, byName).ThenBy(g => g.Key.Number, StringComparer.Ordinal)
            .Select(g =>
            {
                var line = WithNumber(g.Key.Number, g.Count() > 1 ? F(Strings.Shared.SwapPlantCount, g.Key.Name, g.Count()) : g.Key.Name);
                return details ? line + ReservedLine(g.SelectMany(p => Reserved(reserved, PromiseOf.Plant, p.Id))) : line;
            })];

        var text = new StringBuilder();
        text.AppendLine(Strings.Shared.SwapListHeading);
        foreach (var (heading, lines) in new[]
        {
            (Strings.Shared.SwapListCuttings, cuttings),
            (Strings.Shared.SwapListOnRequest, Counted(SpareMark.CuttingsToSpare)),
            (Strings.Shared.SwapListPlants, Counted(SpareMark.UpForSwap))
        })
        {
            if (lines.Count == 0)
                continue;
            text.AppendLine();
            text.AppendLine(heading);
            foreach (var line in lines)
                text.AppendLine(line);
        }

        if (footer)
        {
            text.AppendLine();
            text.AppendLine(Footer);
        }

        return text.ToString().TrimEnd();
    }

    // The promises held back from one thing, in the order they were made
    private static IReadOnlyList<Promise> Reserved(IEnumerable<Promise> promises, PromiseOf of, Guid subjectId) =>
        [.. promises.Where(p => p.IsReserved && p.Of == of && p.SubjectId == subjectId).OrderBy(p => p.MadeOn)];

    // ", reserved for Anna (50), Bo", each name once, with what was asked for it when there was a price.
    // Nothing at all when nothing is reserved, so a line without one reads as it always did
    private static string? ReservedLine(IEnumerable<Promise> promises)
    {
        var names = new List<string>();
        var seen = new HashSet<string>(StringComparer.CurrentCultureIgnoreCase);
        foreach (var promise in promises)
        {
            var name = promise.To?.Trim();
            if (string.IsNullOrEmpty(name) || !seen.Add(name))
                continue;
            names.Add(promise.Price is { } price && price > 0
                ? F(Strings.Shared.SwapReservedNamePrice, name, price.ToString("0.##", CultureInfo.CurrentCulture))
                : name);
        }

        return names.Count == 0 ? null : F(Strings.Shared.SwapReservedFor, string.Join(", ", names));
    }

    /// <summary>
    /// The plants shown as text: the botanical name with the everyday name, the same plants counted
    /// once, sorted by name. A plant with no botanical name uses its nickname. Never rooms, prices,
    /// where it came from or tags.
    /// </summary>
    public static string WritePlants(
        IEnumerable<Plant> plants,
        Func<string?, string?, string?, string?> everyday,
        bool nicknames,
        bool footer)
    {
        var lines = plants
            .Where(p => !p.IsDeleted)
            .GroupBy(p => (Number: CollectionNumbers.Normalize(p.CollectionNumber),
                           Name: ShareName(p.Nickname, p.Genus, p.Species, p.Cultivar, everyday(p.Genus, PlantNames.SpeciesToLookUp(p.Species, p.NameQualifier), p.Cultivar), nicknames, p.NameQualifier, p.NameNote),
                           Mark: p.IsOffered ? p.Spare : null))
            .OrderBy(g => g.Key.Name, StringComparer.CurrentCultureIgnoreCase)
            .ThenBy(g => g.Key.Number, StringComparer.Ordinal).ThenBy(g => g.Key.Mark)
            .Select(g =>
            {
                var line = WithNumber(g.Key.Number, g.Key.Name);
                if (g.Count() > 1)
                    line += $" ×{g.Count()}";
                return g.Key.Mark is { } mark ? $"{line}, {MarkText(mark).ToLowerInvariant()}" : line;
            })
            .ToList();

        var text = new StringBuilder();
        foreach (var line in lines)
            text.AppendLine(line);
        if (footer)
        {
            if (lines.Count > 0)
                text.AppendLine();
            text.AppendLine(Footer);
        }

        return text.ToString().TrimEnd();
    }
}
