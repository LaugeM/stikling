using Bunit;
using Stikling.Core.Models;
using Stikling.Core.Sync;
using Stikling.Web.Services;

namespace Stikling.Web.Tests;

public class AdoptionWriteTests : BunitContext
{
    [Fact]
    public async Task Only_the_automatic_insert_keeps_the_inferred_dates()
    {
        var module = JSInterop.SetupModule("./js/db.js");
        module.Mode = JSRuntimeMode.Loose;
        var db = new IndexedDb(JSInterop.JSRuntime);
        var now = new DateTimeOffset(2026, 12, 1, 12, 0, 0, TimeSpan.Zero);
        var clock = new FixedTimeProvider(now);
        var sellers = new IndexedDbSellerRepository(db, clock);
        var pots = new IndexedDbPotRepository(db, clock);
        var seller = new Seller { Name = "Oak", CreatedAt = Adoption.InferredAt, UpdatedAt = Adoption.InferredAt };
        var pot = new Pot
        {
            Name = "Jar", Group = PotGroup.Standalone, ForPropagation = true,
            CreatedAt = Adoption.InferredAt, UpdatedAt = Adoption.InferredAt
        };

        await sellers.AddAdoptedAsync(seller);
        await pots.AddAdoptedAsync(pot);
        Assert.Equal(Adoption.InferredAt, seller.UpdatedAt);
        Assert.Equal(Adoption.InferredAt, pot.UpdatedAt);

        seller.Name = "Elm";
        pot.Owned = 7;
        await sellers.SaveAsync(seller);
        await pots.SaveAsync(pot);
        Assert.Equal(now, seller.UpdatedAt);
        Assert.Equal(now, pot.UpdatedAt);
        Assert.Equal(Adoption.InferredAt, seller.CreatedAt);
        Assert.Equal(Adoption.InferredAt, pot.CreatedAt);
    }
}
