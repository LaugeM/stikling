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
        module.Setup<bool>("put", _ => true).SetResult(true);
        var db = new IndexedDb(JSInterop.JSRuntime);
        var now = new DateTimeOffset(2026, 12, 1, 12, 0, 0, TimeSpan.Zero);
        var clock = new FixedTimeProvider(now);
        var sellers = new IndexedDbSellerRepository(db, clock);
        var seller = new Seller { Name = "Oak", CreatedAt = Adoption.InferredAt, UpdatedAt = Adoption.InferredAt };

        Assert.True(await sellers.AddAdoptedAsync(seller));
        Assert.All(module.Invocations.Where(call => call.Identifier == "put"),
            call => Assert.Equal(true, call.Arguments[2]));
        Assert.Equal(Adoption.InferredAt, seller.UpdatedAt);

        seller.Name = "Elm";
        await sellers.SaveAsync(seller);
        Assert.Equal(now, seller.UpdatedAt);
        Assert.Equal(Adoption.InferredAt, seller.CreatedAt);
    }

    [Fact]
    public async Task An_automatic_pot_insert_keeps_the_inferred_dates()
    {
        var module = JSInterop.SetupModule("./js/db.js");
        module.Mode = JSRuntimeMode.Loose;
        module.Setup<bool>("put", _ => true).SetResult(true);
        var db = new IndexedDb(JSInterop.JSRuntime);
        var now = new DateTimeOffset(2026, 12, 1, 12, 0, 0, TimeSpan.Zero);
        var pots = new IndexedDbPotRepository(db, new FixedTimeProvider(now));
        var pot = new Pot
        {
            Name = "Jar", Group = PotGroup.Standalone, ForPropagation = true,
            CreatedAt = Adoption.InferredAt, UpdatedAt = Adoption.InferredAt
        };

        Assert.True(await pots.AddAdoptedAsync(pot));
        Assert.Equal(true, Assert.Single(module.Invocations).Arguments[2]);
        Assert.Equal(Adoption.InferredAt, pot.UpdatedAt);

        pot.Owned = 7;
        await pots.SaveAsync(pot);
        Assert.Equal(now, pot.UpdatedAt);
        Assert.Equal(Adoption.InferredAt, pot.CreatedAt);
    }

    [Fact]
    public async Task A_skipped_insert_does_not_report_a_change()
    {
        var module = JSInterop.SetupModule("./js/db.js");
        module.Mode = JSRuntimeMode.Loose;
        module.Setup<bool>("put", _ => true).SetResult(false);
        var db = new IndexedDb(JSInterop.JSRuntime);
        var sellers = new IndexedDbSellerRepository(db, new FixedTimeProvider(DateTimeOffset.UnixEpoch));
        var changed = false;
        db.Changed += () => changed = true;

        var inserted = await sellers.AddAdoptedAsync(new Seller { Name = "Oak" });

        Assert.False(inserted);
        Assert.False(changed);
    }
}
