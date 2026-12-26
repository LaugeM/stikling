using Stikling.Core.Edits;
using Stikling.Core.Models;

namespace Stikling.Core.Sellers;

/// <summary>
/// The "Where from" box of a form. Left as it was, the record keeps the seller it had, also when that one was given
/// another name while the form was open. A new name is only stored as a seller when the record is, so nothing is
/// left behind when the form stops to ask.
/// </summary>
/// <param name="text">What the box says when the form opens.</param>
/// <param name="sellerId">The seller the record has then.</param>
/// <param name="source">The name it has beside it.</param>
public sealed class TypedSeller(SellerService sellers, string? text, Guid? sellerId, string? source, SellerKind kindIfNew)
{
    private SellerChoice? choice;
    private Guid? typedId;
    private SellerChoice? stored;

    /// <summary>The seller for what the box says now, without storing anything.</summary>
    public async Task<SellerChoice> FindAsync(string? now)
    {
        if (SellerName.Clean(now) == SellerName.Clean(text))
            return new SellerChoice(sellerId, source);
        choice = await sellers.FindAsync(now, kindIfNew, sellerId, choice);
        (typedId, stored) = (choice.New?.Id, null);
        return choice;
    }

    /// <summary>A question can be about a seller that isn't stored yet.</summary>
    public void NameIn(RecordEdit? edit)
    {
        if (edit is not null && choice?.New is { } added)
            edit.NewNames[added.Id] = added.Name;
    }

    /// <summary>
    /// What the record about to be written gets. A new seller is stored now, one that was merged is followed to
    /// where it went, and a name with no seller gets one.
    /// </summary>
    public async Task<SellerChoice> StoreAsync(Guid? id, string? name)
    {
        // Also when the record is written again after a write that was turned down
        if (id is not null && id == typedId)
            return stored ??= await sellers.ChooseAsync(choice!.New!.Name, kindIfNew);
        if (id is null)
            return await sellers.ChooseAsync(name, kindIfNew);
        return (await sellers.GetSellersAsync()).Find(id) is { } seller ? new SellerChoice(seller.Id, seller.Name) : new SellerChoice(id, name);
    }
}
