using Stikling.Core.Care;
using Stikling.Core.Models;
using Stikling.Core.Rooms;

namespace Stikling.Core.Propagations;

/// <summary>The words a batch's row label is built from, so the label follows the language of the app.</summary>
/// <param name="Drying">How long the cut end dried, from the hours it is stored as. Null when it didn't dry.</param>
public sealed record ExperimentWords(
    Func<GrowingMedium, string> Medium,
    Func<PropagationType, string> Type,
    Func<RootingAid, string> Aid,
    Func<int?, string> Drying);

/// <summary>
/// What to call each batch of an experiment on its row. Batches in a medium of their own are told apart by
/// the medium. When two of them share a medium, what else differs between them comes along, so two rows
/// never read the same while the batches differ.
/// </summary>
public static class ExperimentLabels
{
    /// <summary>The order the things that tell two batches apart are tried in: what is most plainly seen first.</summary>
    private static readonly ComparedThing[] Order =
    [
        ComparedThing.Place,
        ComparedThing.Type,
        ComparedThing.Plant,
        ComparedThing.RootingAids,
        ComparedThing.Drying,
        ComparedThing.StartMonth
    ];

    /// <summary>The label of every batch of the experiment, by the id of the propagation.</summary>
    public static IReadOnlyDictionary<Guid, string> For(ExperimentGroup group, Places places, ExperimentWords words)
    {
        var labels = new Dictionary<Guid, string>();
        foreach (var entry in group.Entries)
            labels[entry.Propagation.Id] = For(group, entry, places, words);
        return labels;
    }

    /// <summary>The label of one batch, for the row it is shown on.</summary>
    public static string For(ExperimentGroup group, ExperimentEntry entry, Places places, ExperimentWords words)
    {
        var batches = group.Entries.Where(e => !e.Propagation.IsDeleted).ToList();
        var medium = words.Medium(entry.Propagation.Medium);

        // Every batch in a medium of its own: the medium is all a row needs, as it always was
        if (batches.Select(e => e.Propagation.Medium).Distinct().Count() == batches.Count)
            return medium;

        // Two in the same medium are told apart by what else differs, against the ones they share it with
        var sharing = batches.Where(e => e.Propagation.Medium == entry.Propagation.Medium).ToList();
        var compared = sharing.Count > 1 ? sharing : batches;
        var difference = Difference(entry, compared, places, words) ?? entry.Propagation.DisplayName;
        if (string.IsNullOrWhiteSpace(difference))
            return medium;

        // A whole experiment in one medium leads with what differs, so the rows don't read as one repeated word
        var oneMedium = batches.Select(e => e.Propagation.Medium).Distinct().Count() == 1;
        return oneMedium ? $"{difference} · {medium}" : $"{medium} · {difference}";
    }

    /// <summary>The first thing that sets the batch apart from another one, as it is shown, or null when nothing does.</summary>
    private static string? Difference(ExperimentEntry entry, IReadOnlyList<ExperimentEntry> compared, Places places, ExperimentWords words)
    {
        foreach (var thing in Order)
        {
            if (FairComparison.KeyOf(thing, entry.Propagation, places) is not { } key)
                continue;
            if (!compared.Any(other => other.Propagation.Id != entry.Propagation.Id
                    && FairComparison.KeyOf(thing, other.Propagation, places) != key))
                continue;
            if (Shown(thing, entry.Propagation, places, words) is { } shown)
                return shown;
        }
        return null;
    }

    /// <summary>How a batch's value of the thing is written out, or null when it wrote nothing down.</summary>
    private static string? Shown(ComparedThing thing, Propagation propagation, Places places, ExperimentWords words)
    {
        var shown = thing switch
        {
            ComparedThing.Place => places.NameOf(propagation.PlaceId),
            ComparedThing.Type => words.Type(propagation.Type),
            ComparedThing.Plant => propagation.DisplayName,
            ComparedThing.RootingAids => string.Join(", ", propagation.RootingAids.Distinct().Order().Select(words.Aid)),
            ComparedThing.Drying => words.Drying(propagation.DriedForHours),
            ComparedThing.StartMonth => CareIntervals.MonthName(propagation.StartedOn.Month),
            _ => null
        };
        return string.IsNullOrWhiteSpace(shown) ? null : shown;
    }
}
