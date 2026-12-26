using Stikling.Core.Edits;
using Stikling.Core.Propagations;

namespace Stikling.Core.Plants;

/// <summary>Numbering the whole collection in one go, when the person asks for it.</summary>
public sealed class CollectionNumberService(IPlantRepository plants, IPropagationRepository propagations)
{
    /// <summary>What numbering would do now. Nothing is saved.</summary>
    public async Task<NumberAllPlan> PlanAsync() =>
        CollectionNumbers.Plan(await plants.GetAllAsync(), await propagations.GetAllAsync());

    /// <summary>
    /// Saves the plan through the repositories, so each record gets a new UpdatedAt. One that was given a number
    /// or deleted since the plan was made is left as it is.
    /// </summary>
    public async Task ApplyAsync(NumberAllPlan plan)
    {
        foreach (var item in plan.Plants)
        {
            await plants.ChangeAsync(item.Plant, p =>
            {
                if (!string.IsNullOrWhiteSpace(p.CollectionNumber))
                    return false;
                p.CollectionNumber = item.Code;
                return true;
            });
        }
        foreach (var item in plan.Cuttings)
        {
            await propagations.ChangeAsync(item.Propagation, p =>
            {
                if (!string.IsNullOrWhiteSpace(p.CollectionNumber))
                    return false;
                p.CollectionNumber = item.Code;
                return true;
            });
        }
    }
}
