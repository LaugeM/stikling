using Stikling.Core.Pests;
using Stikling.Core.Plants;
using Stikling.Core.Problems;

namespace Stikling.Web.Services;

/// <summary>
/// How many pest cases are open, and how many problems on plants still in the collection are. The menu's badge
/// and the More page both show this number, so it is worked out in one place rather than in two that can drift.
/// </summary>
public sealed class PestCount(IPestCaseRepository cases, IPlantRepository plants, ProblemService problems)
{
    public async Task<int> CountAsync()
    {
        var casesTask = cases.GetAllAsync();
        var plantsTask = plants.GetAllAsync();
        var problemsTask = problems.AllAsync();
        await Task.WhenAll(casesTask, plantsTask, problemsTask);

        // A problem on a plant that has left the collection is no longer anyone's to treat
        var inCollection = plantsTask.Result.Where(plant => plant.InCollection).Select(plant => plant.Id).ToHashSet();
        return casesTask.Result.Count(c => c.IsOpen)
            + problemsTask.Result.Count(p => p.IsOpen && inCollection.Contains(p.SubjectId));
    }
}
