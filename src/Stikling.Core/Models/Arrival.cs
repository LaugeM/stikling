using Strings = Stikling.Core.Resources;
using static Stikling.Core.Text.Format;

namespace Stikling.Core.Models;

/// <summary>How a plant was when it arrived.</summary>
public enum ArrivalRating
{
    Good,
    Ok,
    Poor
}

/// <summary>What was wrong when a plant arrived. More than one can apply.</summary>
public enum ArrivalProblem
{
    Pests,
    Damaged,
    RootRot,
    WrongPlant,
    SmallerThanShown
}

/// <summary>How a plant or propagation arrived, said in a few words.</summary>
public static class Arrival
{
    public static string Text(ArrivalProblem problem) => problem switch
    {
        ArrivalProblem.Pests => Strings.Plants.ProblemPests,
        ArrivalProblem.Damaged => Strings.Plants.ProblemDamaged,
        ArrivalProblem.RootRot => Strings.Plants.ProblemRootRot,
        ArrivalProblem.WrongPlant => Strings.Plants.ProblemWrongPlant,
        ArrivalProblem.SmallerThanShown => Strings.Plants.ProblemSmaller,
        _ => problem.ToString()
    };

    /// <summary>"Arrived in poor shape: pests, root rot" when it was rated Poor, else null.</summary>
    public static string? PoorText(ArrivalRating? rating, IEnumerable<ArrivalProblem> problems)
    {
        if (rating != ArrivalRating.Poor)
            return null;
        var list = problems.Select(Text).ToList();
        return list.Count == 0 ? Strings.Plants.ArrivedPoor : F(Strings.Plants.ArrivedPoorWith, string.Join(", ", list));
    }
}
