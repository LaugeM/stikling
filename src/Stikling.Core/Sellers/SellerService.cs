using Stikling.Core.Edits;
using Stikling.Core.Models;
using Stikling.Core.Sync;
using Stikling.Core.Plants;
using Stikling.Core.Propagations;
using Strings = Stikling.Core.Resources;
using static Stikling.Core.Text.Format;

namespace Stikling.Core.Sellers;

/// <summary>The seller a form's "Where from" text came to, and the text to keep in Source beside it.</summary>
public sealed record SellerChoice(Guid? SellerId, string? Source)
{
    /// <summary>The seller, when there was none with that name. It is not stored until <see cref="SellerService.AddAsync"/>.</summary>
    public Seller? New { get; init; }
}

/// <summary>
/// Sellers: finding or making the one a form typed in, renaming, merging and deleting, and
/// turning the Source text of older plants into sellers. A plant keeps the seller's name in its
/// Source text as well, so older versions and the CSV show it.
/// </summary>
public sealed class SellerService(ISellerRepository sellers, IPlantRepository plants, IPropagationRepository propagations)
{
    // Start-up, a restore and a sync can all ask at once, and two runs shouldn't both make a seller
    private readonly SemaphoreSlim gate = new(1, 1);

    public Task<SellerList> GetSellersAsync() => sellers.GetSellersAsync();

    /// <summary>
    /// The seller for the text in a "Where from" field, made if there is none with that name.
    /// Nothing typed gives no seller and no Source. The seller the record has already counts when
    /// its name is what was typed.
    /// </summary>
    public async Task<SellerChoice> ChooseAsync(string? text, SellerKind kindIfNew, Guid? currentId = null)
    {
        var choice = await FindAsync(text, kindIfNew, currentId);
        if (choice.New is { } seller)
            await AddAsync(seller);
        return choice;
    }

    /// <summary>
    /// The same as <see cref="ChooseAsync"/> without storing anything, for a form that may still be left. A seller
    /// there is none of yet comes in <see cref="SellerChoice.New"/>.
    /// </summary>
    /// <param name="earlier">What this gave the last time, so the same name keeps the id it got while no stored seller has it.</param>
    public async Task<SellerChoice> FindAsync(string? text, SellerKind kindIfNew, Guid? currentId = null, SellerChoice? earlier = null)
    {
        if (SellerName.Clean(text) is not { } name)
            return new SellerChoice(null, null);

        var all = await sellers.GetSellersAsync();
        if ((all.Find(currentId) is { } current && SellerName.Same(current.Name, name) ? current : all.Named(name)) is { } seller)
            return new SellerChoice(seller.Id, seller.Name);
        if (earlier?.New is { } made && SellerName.Same(made.Name, name) && !all.Has(made.Id))
            return earlier;

        // The same id on every device, unless that id is taken by a seller that was renamed or deleted
        var id = SellerName.IdFor(name);
        var added = new Seller { Id = all.Has(id) ? Guid.NewGuid() : id, Name = name, Kind = kindIfNew };
        return new SellerChoice(added.Id, added.Name) { New = added };
    }

    /// <summary>Stores a seller that <see cref="FindAsync"/> found no other for.</summary>
    public Task AddAsync(Seller seller) => sellers.SaveAsync(seller);

    /// <summary>
    /// Makes sure a seller exists for each name written in the Source of plants and propagations
    /// that have no seller. It only makes sellers: no plant or propagation is saved, since two
    /// devices doing that would overwrite each other's edits. A seller made from a name gets the id
    /// the name makes, so every device makes the same one. A name that already has a live seller,
    /// or whose id belongs to a deleted seller, is left alone. Safe to run again, and cheap when
    /// there is nothing to do. Returns how many sellers it made.
    /// </summary>
    public async Task<int> AdoptSourcesAsync()
    {
        await gate.WaitAsync();
        try
        {
            var plantList = (await plants.GetAllAsync()).Where(p => p.SellerId is null && SellerName.Clean(p.Source) is not null).ToList();
            var propagationList = (await propagations.GetAllAsync()).Where(p => p.SellerId is null && SellerName.Clean(p.Source) is not null).ToList();
            if (plantList.Count == 0 && propagationList.Count == 0)
                return 0;

            var all = await sellers.GetSellersAsync();
            // Plants first, so a name used by both gets the kind a plant's origin suggests
            var names = new Dictionary<string, SellerKind>(StringComparer.OrdinalIgnoreCase);
            foreach (var plant in plantList)
                names.TryAdd(SellerName.Clean(plant.Source)!, SellerName.Guess(plant.Origin));
            foreach (var propagation in propagationList)
                names.TryAdd(SellerName.Clean(propagation.Source)!, SellerKind.Other);

            var made = 0;
            foreach (var (name, kind) in names)
            {
                var id = SellerName.IdFor(name);
                if (all.For(null, name) is not null || all.Has(id))
                    continue;
                if (await sellers.AddAdoptedAsync(new Seller
                {
                    Id = id, Name = name, Kind = kind,
                    CreatedAt = Adoption.InferredAt, UpdatedAt = Adoption.InferredAt
                }))
                    made++;
            }
            return made;
        }
        finally
        {
            gate.Release();
        }
    }

    // A record that no longer validates (old data) is left as it was, and tried again next time
    private static async Task<bool> TrySaveAsync(Func<Task> save)
    {
        try
        {
            await save();
            return true;
        }
        catch (InvalidOperationException)
        {
            return false;
        }
    }

    /// <summary>
    /// Changes a seller, or stops to ask when it was changed or deleted elsewhere. When it was merged into another
    /// one meanwhile, what was typed goes to that one. A new name goes into the Source text of everything from it.
    /// </summary>
    /// <param name="edit">The seller as the form opened it.</param>
    public Task<EditOutcome> SaveAsync(Seller draft, RecordEdit<Seller> edit)
    {
        Tidy(draft);
        return edit.SaveAsync(draft, ReadAsync, async (_, record) =>
        {
            // Worked out before the name changes, since a record that only has the old name as text counts by it
            var all = await sellers.GetSellersAsync();
            var renamed = all.Find(record.Id) is { } stored && stored.Name != record.Name;
            var (fromPlants, fromPropagations) = renamed ? await FromAsync(all, record.Id) : ([], []);
            await sellers.SaveAsync(record);

            if (renamed)
                await PointAtAsync(fromPlants, fromPropagations, record.Id, record.Name);
        }, s => s.Validate());
    }

    /// <summary>What saving does to a seller by itself.</summary>
    public static void Tidy(Seller seller)
    {
        seller.Name = SellerName.Clean(seller.Name) ?? "";
        seller.Notes = Clean(seller.Notes);
    }

    // A merged seller is followed to where it went
    private async Task<Seller?> ReadAsync(Guid id) =>
        (await sellers.GetSellersAsync()).Find(id) is { } live ? live : await sellers.GetWithDeletedAsync(id);

    /// <summary>
    /// Merges a seller into another: everything from it now comes from the other, with its name in
    /// Source, and this one is deleted but kept, pointing at where it went.
    /// </summary>
    public async Task MergeAsync(Guid fromId, Guid intoId)
    {
        var all = await sellers.GetSellersAsync();
        if (all.Find(fromId) is not { } from || from.Id != fromId)
            throw new ArgumentException(Strings.Supplies.SellerGone, nameof(fromId));
        if (all.Find(intoId) is not { } into || into.Id != intoId)
            throw new ArgumentException(Strings.Supplies.SellerGone, nameof(intoId));
        if (from.Id == into.Id)
            throw new ArgumentException(Strings.Supplies.SellerPickAnother, nameof(intoId));

        // What points at it (or at one merged into it) is worked out before it stops being live
        var (fromPlants, fromPropagations) = await FromAsync(all, from.Id);
        await PointAtAsync(fromPlants, fromPropagations, into.Id, into.Name);

        from.MergedIntoId = into.Id;
        await sellers.SaveAsync(from);
        await sellers.DeleteAsync(from.Id);
    }

    /// <summary>Deletes a seller without a merge. Plants from it lose the link and keep their Source text.</summary>
    public async Task DeleteAsync(Guid id)
    {
        var all = await sellers.GetSellersAsync();
        if (all.Find(id) is not { } seller || seller.Id != id)
            return;

        foreach (var plant in (await plants.GetAllAsync()).Where(p => all.Find(p.SellerId)?.Id == id))
        {
            plant.SellerId = null;
            await TrySaveAsync(() => plants.SaveAsync(plant));
        }
        foreach (var propagation in (await propagations.GetAllAsync()).Where(p => all.Find(p.SellerId)?.Id == id))
        {
            propagation.SellerId = null;
            await TrySaveAsync(() => propagations.SaveAsync(propagation));
        }

        await sellers.DeleteAsync(id);

        // Adopting looks for a seller by the id its Source text makes. When this one has another
        // id (it was renamed), a deleted stand-in there keeps the text from making it again.
        var standIn = SellerName.IdFor(seller.Name);
        if (standIn != id && !all.Has(standIn))
        {
            await sellers.SaveAsync(new Seller { Id = standIn, Name = seller.Name });
            await sellers.DeleteAsync(standIn);
        }
    }

    // The plants and propagations that come from the seller, by its id or by its name written in Source
    private async Task<(List<Plant>, List<Propagation>)> FromAsync(SellerList all, Guid id) =>
        ((await plants.GetAllAsync()).Where(p => all.For(p.SellerId, p.Source)?.Id == id).ToList(),
         (await propagations.GetAllAsync()).Where(p => all.For(p.SellerId, p.Source)?.Id == id).ToList());

    // They get the seller's id and name. This is the person's own change, so saving them is fine.
    private async Task PointAtAsync(List<Plant> fromPlants, List<Propagation> fromPropagations, Guid toId, string name)
    {
        foreach (var plant in fromPlants)
        {
            await TrySaveAsync(() => plants.ChangeAsync(plant, p =>
            {
                if (p.SellerId == toId && p.Source == name)
                    return false;
                (p.SellerId, p.Source) = (toId, name);
                return true;
            }));
        }
        foreach (var propagation in fromPropagations)
        {
            await TrySaveAsync(() => propagations.ChangeAsync(propagation, p =>
            {
                if (p.SellerId == toId && p.Source == name)
                    return false;
                (p.SellerId, p.Source) = (toId, name);
                return true;
            }));
        }
    }
}
