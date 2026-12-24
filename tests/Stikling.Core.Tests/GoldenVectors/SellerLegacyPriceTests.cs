using System.Text.Json;
using Stikling.Core.Models;
using Stikling.Core.Sellers;

namespace Stikling.Core.Tests.GoldenVectors;

public partial class GoldenVectors
{
    [Fact]
    public async Task Renaming_a_seller_keeps_a_plant_with_a_quoted_price_linked()
    {
        var sellers = new FakeSellerRepository();
        var plants = new FakePlantRepository();
        var seller = new Seller { Id = Id(101), Name = "Oak" };
        await sellers.SaveAsync(seller);
        var plant = Read<Plant>(Json(new { id = Id(211), nickname = "P", source = "Oak", sellerId = seller.Id, pricePaid = "+2.50" }));
        plants.Plants.Add(plant.Id, plant);
        var service = new SellerService(sellers, plants, new FakePropagationRepository());

        await service.UpdateAsync(seller.Id, "New Oak", SellerKind.Shop, null);

        var updated = Assert.IsType<Plant>(await plants.GetAsync(plant.Id));
        Assert.Equal("New Oak", updated.Source);
        Assert.Equal(2.50m, updated.PricePaid);
    }

    [Theory]
    [InlineData("-2.50", "2.50", 1)]
    [InlineData("2.50", "-2.50", 0)]
    public async Task The_last_spelling_of_the_price_decides_whether_a_renamed_source_is_saved(
        string first, string last, int saves)
    {
        var sellers = new FakeSellerRepository();
        var plants = new FakePlantRepository();
        var seller = new Seller { Id = Id(101), Name = "Oak" };
        await sellers.SaveAsync(seller);
        using var doc = JsonDocument.Parse($$"""
            {"id":"{{Id(211)}}","nickname":"P","source":"Oak","sellerId":"{{seller.Id}}",
             "pricePaid":"{{first}}","PricePaid":"{{last}}"}
            """);
        var plant = Read<Plant>(doc.RootElement);
        plants.Plants.Add(plant.Id, plant);
        var service = new SellerService(sellers, plants, new FakePropagationRepository());

        await service.UpdateAsync(seller.Id, "New Oak", SellerKind.Shop, null);

        // This fake hands out live instances. Count successful saves, not changes to that instance.
        Assert.Equal(saves, plants.Saves);
        Assert.Equal(saves == 1 ? 2.50m : -2.50m, plant.PricePaid);
        if (saves == 1)
            Assert.Equal("New Oak", plant.Source);
    }
}
