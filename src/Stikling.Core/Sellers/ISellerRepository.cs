using Stikling.Core.Models;

namespace Stikling.Core.Sellers;

public interface ISellerRepository
{
    /// <summary>
    /// Every seller stored, with the merged and deleted ones kept so that whatever still points at
    /// them can be followed to where they went.
    /// </summary>
    Task<SellerList> GetSellersAsync();

    /// <summary>Adds or updates a seller. Throws if it isn't valid.</summary>
    Task SaveAsync(Seller seller);

    /// <summary>Soft-deletes a seller.</summary>
    Task DeleteAsync(Guid id);

    /// <summary>Inserts a record made from text with its original dates, only if the id is free.</summary>
    Task<bool> AddAdoptedAsync(Seller item);

    /// <summary>The record with this id as it is stored, also when it was deleted. A store that doesn't say answers with null.</summary>
    Task<Seller?> GetWithDeletedAsync(Guid id) => Task.FromResult<Seller?>(null);
}
