using Stikling.Core.Models;

namespace Stikling.Core.Care;

public interface ICareLogRepository : IRepository<CareLog>
{
    /// <summary>The live entries for one plant. The server can read just these rows.</summary>
    async Task<IReadOnlyList<CareLog>> GetForPlantAsync(Guid plantId) =>
        (await GetAllAsync()).Where(l => l.PlantId == plantId).ToList();
}
