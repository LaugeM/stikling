using Stikling.Core.Edits;
using Stikling.Core.Models;
using Stikling.Core.Sellers;
using Stikling.Core.Pots;
using Stikling.Core.Products;
using static Stikling.Core.Text.Format;

namespace Stikling.Core.Stock;

/// <summary>What the bought sheet asks for. Everything but the day is optional.</summary>
/// <param name="Seller">The seller that was typed, when it isn't stored until the details are.</param>
public sealed record BoughtDetails(DateOnly Day, decimal? Amount, decimal? Price, Guid? SellerId, bool RaisePot, TypedSeller? Seller = null)
{
    internal async Task<Guid?> StoreSellerAsync(Guid? sellerId) =>
        Seller is null ? sellerId : (await Seller.StoreAsync(sellerId, null)).SellerId;
}

/// <summary>Whether a pot still has to be raised by the pots that were bought. See <see cref="StockService"/>.</summary>
public sealed class PotRaise
{
    internal bool IsOwed { get; set; }
}

/// <summary>
/// The stock of loose supplies and the shopping list. Stock is never a number that gets changed: every
/// change is an entry of its own, so two devices can't overwrite each other, and the level is worked
/// out from the entries by <see cref="StockView"/>.
/// </summary>
public sealed class StockService(
    ISupplyRepository supplies,
    ISupplyEntryRepository entries,
    IShoppingItemRepository items,
    IProductRepository products,
    IPotRepository pots,
    TimeProvider time,
    SoilMixes.IBatchMixingRepository? batchMixings = null,
    Feeds.IFeedMixingRepository? feedMixings = null,
    SoilMixes.ISoilBatchRepository? batches = null)
{
    /// <summary>Whether a supply has been bought or counted. Those entries are deleted with it.</summary>
    public async Task<bool> HasMarksAsync(Guid supplyId) =>
        (await entries.GetAllAsync()).Any(e => e.SupplyId == supplyId && e.Kind is SupplyEntryKind.Bought or SupplyEntryKind.Counted);

    public async Task<StockView> GetAsync()
    {
        var entriesTask = entries.GetAllAsync();
        var goneTask = GoneSourcesAsync(entriesTask);
        var suppliesTask = supplies.GetAllAsync();
        var itemsTask = items.GetAllAsync();
        var productsTask = products.GetAllAsync();
        var potsTask = pots.GetAllAsync();
        await Task.WhenAll(entriesTask, goneTask, suppliesTask, itemsTask, productsTask, potsTask);

        return StockView.Build(
            suppliesTask.Result,
            entriesTask.Result,
            itemsTask.Result,
            productsTask.Result,
            potsTask.Result,
            time.LocalDay,
            time.Today(),
            goneTask.Result);
    }

    /// <summary>
    /// Takes what a batch or a can used off the supplies: one Used entry for each line that has an amount,
    /// pointing at the mixing it was for. A line with no amount, or none left after unticking, adds
    /// nothing. Taking off again for the same mixing replaces the earlier entries, so confirming twice
    /// doesn't count it twice. The entries are dated on the day it was mixed, so a count made between
    /// mixing and saving it, which already shows what was used, isn't lowered again.
    /// </summary>
    public async Task<IReadOnlyList<SupplyEntry>> TakeOffAsync(Guid sourceId, IEnumerable<TakeoffLine> lines, DateOnly? mixedOn = null)
    {
        await ReturnAsync(sourceId);

        var at = mixedOn is { } day ? time.MomentOn(day) : time.GetLocalNow();
        var saved = new List<SupplyEntry>();
        foreach (var line in lines.Where(l => l.Amount is > 0))
        {
            var entry = new SupplyEntry
            {
                SupplyId = line.SupplyId,
                At = at,
                Kind = SupplyEntryKind.Used,
                Amount = line.Amount,
                UsedForId = sourceId
            };
            await entries.SaveAsync(entry);
            saved.Add(entry);
        }
        return saved;
    }

    /// <summary>Takes back everything a mixing took off, so the levels go back up. The entries are soft deleted.</summary>
    public async Task ReturnAsync(Guid sourceId)
    {
        foreach (var entry in (await entries.GetAllAsync()).Where(e => e.UsedForId == sourceId && !e.IsDeleted))
            await entries.DeleteAsync(entry.Id);
    }

    /// <summary>
    /// The batch mixings and cans of feed that are deleted. Their Used entries are ignored too, which
    /// covers an entry that arrives from another device after the mixing was deleted here. A mixing of a
    /// batch that is deleted counts as gone too: deleting a batch gives back what its mixings took, and a
    /// top-up saved on another device while the batch was being deleted is given back the same way.
    /// </summary>
    private async Task<HashSet<Guid>> GoneSourcesAsync(Task<IReadOnlyList<SupplyEntry>> entriesTask)
    {
        var all = await entriesTask;
        var mixingsTask = batchMixings is not null ? batchMixings.GetAllAsync() : null;
        var batchesTask = batches is not null ? batches.GetAllAsync() : null;
        var feedMixingsTask = feedMixings is not null ? feedMixings.GetAllAsync() : null;
        var loads = new List<Task>();
        if (mixingsTask is not null) loads.Add(mixingsTask);
        if (batchesTask is not null) loads.Add(batchesTask);
        if (feedMixingsTask is not null) loads.Add(feedMixingsTask);
        await Task.WhenAll(loads);

        var live = new HashSet<Guid>();
        var known = false;
        if (mixingsTask is not null)
        {
            var mixings = mixingsTask.Result;
            if (batchesTask is not null)
            {
                var liveBatches = batchesTask.Result.Select(b => b.Id).ToHashSet();
                mixings = [.. mixings.Where(m => liveBatches.Contains(m.BatchId))];
            }
            live.UnionWith(mixings.Select(m => m.Id));
            known = true;
        }
        if (feedMixingsTask is not null)
        {
            live.UnionWith(feedMixingsTask.Result.Select(m => m.Id));
            known = true;
        }

        // The repositories only list what isn't deleted, so a source that isn't live is gone or never
        // seen. Both mean the entry should not count.
        return known
            ? [.. all.Where(e => e.UsedForId is { } id && !live.Contains(id)).Select(e => e.UsedForId!.Value)]
            : [];
    }

    /// <summary>
    /// Saves a supply. One for a product always gets the product's fixed id, so a second device making
    /// one for the same product makes the same record, and one that was deleted is brought back. Its
    /// kind is Water and its name is copied from the product as a fallback.
    /// </summary>
    /// <param name="edit">The supply as the form opened it, to ask first when it was changed or deleted elsewhere. Null for a new one.</param>
    public async Task<EditOutcome> SaveSupplyAsync(Supply supply, RecordEdit<Supply>? edit = null)
    {
        if (supply.ProductId is { } productId)
        {
            supply.Id = Supply.IdForProduct(productId);
            supply.Kind = SupplyKind.Water;
            if (await products.GetAsync(productId) is { } product)
                supply.Name = Clean(product.Name);
        }

        supply.Name = Clean(supply.Name);
        supply.Notes = Clean(supply.Notes);
        return await supplies.SaveAsync(supply, edit, s => s.Validate(time.Today()));
    }

    /// <summary>
    /// A product's supply that another device made while the form for a new one was open. The two have the same id,
    /// so the form is saved as a change of an empty one. Null when there is none.
    /// </summary>
    public async Task<RecordEdit<Supply>?> MadeElsewhereAsync(Supply draft)
    {
        if (draft.ProductId is not { } productId || await supplies.GetAsync(Supply.IdForProduct(productId)) is null)
            return null;
        var name = (await products.GetAsync(productId))?.Name;
        return new(new Supply
        {
            Id = Supply.IdForProduct(productId), ProductId = productId, Kind = SupplyKind.Water, Name = Clean(name),
            Unit = Supply.DefaultUnit(SupplyKind.Water)
        });
    }

    /// <summary>
    /// Deletes a supply and its entries. A product's supply keeps its fixed id, so without this a supply
    /// made again for the same product would pick up the old counts and purchases.
    /// </summary>
    public async Task DeleteSupplyAsync(Guid supplyId)
    {
        foreach (var entry in (await entries.GetAllAsync()).Where(e => e.SupplyId == supplyId && !e.IsDeleted))
            await entries.DeleteAsync(entry.Id);
        await supplies.DeleteAsync(supplyId);
    }

    /// <summary>Adds an entry for a supply: it was bought, is running low or out, or was counted.</summary>
    public async Task<SupplyEntry> MarkAsync(
        Guid supplyId, SupplyEntryKind kind, decimal? amount, decimal? price, Guid? sellerId, DateTimeOffset at)
    {
        var bought = kind == SupplyEntryKind.Bought;
        var entry = new SupplyEntry
        {
            SupplyId = supplyId,
            At = at,
            Kind = kind,
            Amount = kind is SupplyEntryKind.Bought or SupplyEntryKind.Counted ? amount : null,
            Price = bought ? price : null,
            SellerId = bought ? sellerId : null
        };
        await entries.SaveAsync(entry);
        return entry;
    }

    /// <summary>Takes an entry back, e.g. a tick on the shopping list. The entry is soft deleted.</summary>
    public Task UndoAsync(Guid entryId) => entries.DeleteAsync(entryId);

    /// <summary>
    /// Adds the amount, price and seller to a Bought entry that was ticked without them, and the day it
    /// was bought on. Asks first when the entry was changed or deleted elsewhere.
    /// </summary>
    /// <param name="edit">The entry as it was when the details were opened.</param>
    public Task<EditOutcome> UpdateBoughtAsync(SupplyEntry entry, BoughtDetails details, RecordEdit<SupplyEntry> edit)
    {
        var draft = entry.Copy();
        draft.Amount = details.Amount;
        draft.Price = details.Price;
        draft.SellerId = details.SellerId;
        draft.At = MomentOn(details.Day, entry.At);
        return entries.SaveAsync(draft, edit, e => e.Validate(), async e => e.SellerId = await details.StoreSellerAsync(e.SellerId));
    }

    /// <summary>
    /// Marks a product as running low. Its supply is made if there is none, with a fixed id, and
    /// brought back if it was deleted.
    /// </summary>
    public async Task<SupplyEntry> RunningLowForProductAsync(Product product)
    {
        var id = Supply.IdForProduct(product.Id);
        if (await supplies.GetAsync(id) is null)
            await SaveSupplyAsync(new Supply { Id = id, ProductId = product.Id, Kind = SupplyKind.Water, Unit = Supply.DefaultUnit(SupplyKind.Water) });
        return await MarkAsync(id, SupplyEntryKind.RunningLow, null, null, null, time.GetLocalNow());
    }

    /// <summary>Puts something typed on the shopping list.</summary>
    public async Task<ShoppingItem?> AddLineAsync(string? text)
    {
        if (Clean(text) is not { } clean)
            return null;
        var item = new ShoppingItem { Text = clean };
        await items.SaveAsync(item);
        return item;
    }

    /// <summary>
    /// Puts a pot on the shopping list, unless it is already there waiting to be bought. Returns the
    /// line that was made, or null when there already was one.
    /// </summary>
    public async Task<ShoppingItem?> AddPotAsync(Pot pot)
    {
        if ((await items.GetAllAsync()).Any(i => i.PotId == pot.Id && i.BoughtAt is null))
            return null;
        var item = new ShoppingItem { Text = pot.StoredName, PotId = pot.Id };
        await items.SaveAsync(item);
        return item;
    }

    /// <summary>Ticks off a loose line as bought, now.</summary>
    public Task TickAsync(ShoppingItem item) => items.ChangeAsync(item.Copy(), i =>
    {
        i.BoughtAt = time.GetLocalNow();
        return true;
    });

    /// <summary>Takes a tick off a loose line.</summary>
    public Task UntickAsync(ShoppingItem item) => items.ChangeAsync(item.Copy(), i =>
    {
        i.BoughtAt = null;
        return true;
    });

    /// <summary>
    /// Adds what was paid and bought to a line that was ticked off. For a pot line with an amount, the
    /// pot's Owned can go up by it, once: only the first time an amount is given, so editing the line
    /// again can't count the same pots twice. Asks first when the line was changed or deleted elsewhere.
    /// </summary>
    /// <param name="edit">The line as it was when the details were opened.</param>
    /// <param name="raise">Kept while the details are open, so a raise that fails is done when they are saved again.</param>
    public async Task<EditOutcome> UpdateBoughtAsync(ShoppingItem item, BoughtDetails details, RecordEdit<ShoppingItem> edit, PotRaise? raise = null)
    {
        var draft = item.Copy();
        draft.Amount = details.Amount;
        draft.Price = details.Price;
        draft.SellerId = details.SellerId;
        draft.BoughtAt = MomentOn(details.Day, item.BoughtAt ?? time.GetLocalNow());
        var firstAmount = item.Amount is null;
        var outcome = await edit.SaveAsync(draft, items.GetWithDeletedAsync, async (before, record) =>
        {
            firstAmount = before is null ? item.Amount is null : before.Amount is null;
            record.SellerId = await details.StoreSellerAsync(record.SellerId);
            await items.SaveAsync(record);
        }, i => i.Validate());

        raise ??= new();
        raise.IsOwed |= outcome.Saved && firstAmount;
        if (outcome.Saved && details.RaisePot && raise.IsOwed && edit.Written is { Amount: { } amount and > 0, PotId: { } potId }
            && await pots.GetAsync(potId) is { } pot)
        {
            await pots.ChangeAsync(pot, p =>
            {
                p.Owned += (int)Math.Floor(amount);
                return true;
            });
            raise.IsOwed = false;
        }
        return outcome;
    }

    public Task DeleteLineAsync(Guid itemId) => items.DeleteAsync(itemId);

    /// <summary>The day picked, at the time of day the entry already had, or now when it is today.</summary>
    private DateTimeOffset MomentOn(DateOnly day, DateTimeOffset current) =>
        time.LocalDay(current) == day ? current : time.MomentOn(day);
}
