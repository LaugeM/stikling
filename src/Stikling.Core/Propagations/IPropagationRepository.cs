using Stikling.Core.Models;

namespace Stikling.Core.Propagations;

public interface IPropagationRepository : IRepository<Propagation>
{
    /// <summary>Living history subjects. A confirmed tombstone need not have readable old fields to be excluded.</summary>
    Task<IReadOnlyList<Propagation>> GetForLightHistoryAsync() => GetAllAsync();

    /// <summary>True when a propagation with this id is stored and soft-deleted.</summary>
    Task<bool> IsDeletedAsync(Guid id);
}
