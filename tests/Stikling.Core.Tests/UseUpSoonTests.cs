using System.Text.Json;
using Stikling.Core.Backup;
using Stikling.Core.Feeds;
using Stikling.Core.Models;
using Stikling.Core.Stock;

namespace Stikling.Core.Tests;

public class UseUpSoonTests
{
    private static readonly DateOnly Today = new(2026, 12, 1);
    private static readonly JsonSerializerOptions Web = new(JsonSerializerDefaults.Web);

    private static SupplyStatus Status(Supply supply, SupplyLevel level = SupplyLevel.Have) =>
        new(supply, supply.Name ?? "", level, null, null, null);

    private static Supply Opened(string name, DateOnly openedOn, int months) =>
        new() { Name = name, OpenedOn = openedOn, KeepsMonths = months };

    private static IReadOnlyList<UseUpLine> Build(
        IEnumerable<SupplyStatus>? supplies = null, IEnumerable<Feed>? feeds = null,
        IEnumerable<TreatmentRecipe>? recipes = null, IEnumerable<FeedMixing>? mixings = null) =>
        UseUpSoon.Build(supplies ?? [], feeds ?? [], recipes ?? [], mixings ?? [], Today);

    [Fact]
    public void Use_by_is_the_opened_day_plus_the_months()
    {
        Assert.Equal(new DateOnly(2026, 3, 3), Opened("Neem", new DateOnly(2025, 12, 3), 3).UseBy);
        Assert.Equal(new DateOnly(2026, 2, 28), Opened("Neem", new DateOnly(2026, 1, 31), 1).UseBy);
    }

    [Fact]
    public void Use_by_needs_both_the_day_and_the_months()
    {
        Assert.Null(new Supply { Name = "Neem", OpenedOn = Today }.UseBy);
        Assert.Null(new Supply { Name = "Neem", KeepsMonths = 6 }.UseBy);
    }

    [Fact]
    public void A_supply_within_two_weeks_is_listed()
    {
        var soon = Opened("Neem", new DateOnly(2026, 6, 15), 6);
        var far = Opened("Fertiliser", new DateOnly(2026, 6, 16), 6);

        var lines = Build([Status(soon), Status(far)]);

        var line = Assert.Single(lines);
        Assert.Equal(new UseUpLine(UseUpKind.Supply, soon.Id, "Neem", new DateOnly(2026, 12, 15), false), line);
    }

    [Fact]
    public void A_supply_past_its_day_is_listed_as_past_and_today_is_not_past()
    {
        var past = Opened("Neem", new DateOnly(2026, 5, 30), 6);
        var today = Opened("Oil", new DateOnly(2026, 6, 1), 6);

        var lines = Build([Status(today), Status(past)]);

        Assert.Equal(["Neem", "Oil"], lines.Select(l => l.Name));
        Assert.True(lines[0].IsPast);
        Assert.False(lines[1].IsPast);
    }

    [Fact]
    public void Past_comes_first_then_the_soonest_day()
    {
        var later = Opened("Later", new DateOnly(2026, 6, 10), 6);
        var sooner = Opened("Sooner", new DateOnly(2026, 6, 5), 6);
        var past = Opened("Past", new DateOnly(2026, 1, 1), 6);

        var lines = Build([Status(later), Status(sooner), Status(past)]);

        Assert.Equal(["Past", "Sooner", "Later"], lines.Select(l => l.Name));
    }

    [Fact]
    public void A_supply_that_is_out_or_deleted_is_left_out()
    {
        var gone = Opened("Gone", new DateOnly(2026, 1, 1), 6);
        var deleted = Opened("Deleted", new DateOnly(2026, 1, 1), 6);
        deleted.DeletedAt = DateTimeOffset.UtcNow;

        Assert.Empty(Build([Status(gone, SupplyLevel.Out), Status(deleted)]));
    }

    [Fact]
    public void A_feed_counts_from_its_newest_can()
    {
        var feed = new Feed { Name = "Weekly", KeepsMonths = 1 };
        var cans = new[]
        {
            new FeedMixing { FeedId = feed.Id, MixedOn = new DateOnly(2026, 10, 1), Litres = 2 },
            new FeedMixing { FeedId = feed.Id, MixedOn = new DateOnly(2026, 11, 10), Litres = 2 }
        };

        var line = Assert.Single(Build(feeds: [feed], mixings: cans));

        Assert.Equal(UseUpKind.Feed, line.Kind);
        Assert.Equal(new DateOnly(2026, 12, 10), line.Day);
        Assert.False(line.IsPast);
    }

    [Fact]
    public void A_feed_with_no_can_or_no_months_is_left_out()
    {
        var noCan = new Feed { Name = "No can", KeepsMonths = 1 };
        var noMonths = new Feed { Name = "Untracked" };
        var can = new FeedMixing { FeedId = noMonths.Id, MixedOn = new DateOnly(2026, 1, 1), Litres = 2 };

        Assert.Empty(Build(feeds: [noCan, noMonths], mixings: [can]));
    }

    [Fact]
    public void A_deleted_can_does_not_count()
    {
        var feed = new Feed { Name = "Weekly", KeepsMonths = 1 };
        var can = new FeedMixing { FeedId = feed.Id, MixedOn = new DateOnly(2026, 11, 1), Litres = 2, DeletedAt = DateTimeOffset.UtcNow };

        Assert.Empty(Build(feeds: [feed], mixings: [can]));
    }

    [Fact]
    public void A_recipe_counts_from_its_newest_bottle()
    {
        var recipe = new TreatmentRecipe { Name = "Alcohol spray", KeepsMonths = 3 };
        var bottle = new FeedMixing { RecipeId = recipe.Id, FeedName = "Alcohol spray", MixedOn = new DateOnly(2026, 9, 5), Litres = 0.5m };

        var line = Assert.Single(Build(recipes: [recipe], mixings: [bottle]));

        Assert.Equal(UseUpKind.Recipe, line.Kind);
        Assert.Equal(new DateOnly(2026, 12, 5), line.Day);
        Assert.Equal(recipe.Id, line.Id);
    }

    [Fact]
    public void A_bottle_is_not_a_can_of_any_feed()
    {
        var recipe = new TreatmentRecipe { Name = "Spray", KeepsMonths = 1 };
        var feed = new Feed { Name = "Weekly", KeepsMonths = 1 };
        var bottle = new FeedMixing { RecipeId = recipe.Id, MixedOn = new DateOnly(2026, 11, 10), Litres = 1 };

        Assert.Empty(FeedMixingService.LastMixed([bottle]));
        Assert.Equal(new DateOnly(2026, 11, 10), FeedMixingService.LastBottle([bottle])[recipe.Id]);
        Assert.Single(Build(feeds: [feed], recipes: [recipe], mixings: [bottle]));
    }

    [Fact]
    public async Task A_bottle_is_saved_with_the_recipe_and_takes_nothing_off_stock()
    {
        var cans = new FakeFeedMixingRepository();
        var entries = new FakeSupplyEntryRepository();
        var supplies = new FakeSupplyRepository();
        var products = new FakeProductRepository();
        var stock = new StockService(supplies, entries, new FakeShoppingItemRepository(), products, new FakePotRepository(),
            new FixedTime(new DateTimeOffset(2026, 12, 1, 12, 0, 0, TimeSpan.Zero)), null, cans);
        var service = new FeedMixingService(cans, products, supplies, stock);
        var recipe = new TreatmentRecipe { Name = " Neem drench ", KeepsMonths = 2 };

        var bottle = await service.MixBottleAsync(recipe, 0.5m, Today);

        Assert.Equal(recipe.Id, bottle.RecipeId);
        Assert.Equal(Guid.Empty, bottle.FeedId);
        Assert.Equal("Neem drench", bottle.FeedName);
        Assert.Empty(bottle.Doses);
        Assert.Empty(await entries.GetAllAsync());
        Assert.Empty(await service.GetForFeedAsync(Guid.Empty));
        Assert.Equal([bottle.Id], (await service.GetForRecipeAsync(recipe.Id)).Select(b => b.Id));

        await service.DeleteAsync(bottle.Id);
        Assert.Empty(await service.GetForRecipeAsync(recipe.Id));
    }

    [Fact]
    public void Months_have_to_be_from_1_to_120_when_set()
    {
        Assert.Empty(new Feed { Name = "F", Products = [new ProductDose { Name = "A", Amount = 1 }], KeepsMonths = 120 }.Validate());
        Assert.NotEmpty(new Feed { Name = "F", Products = [new ProductDose { Name = "A", Amount = 1 }], KeepsMonths = 0 }.Validate());
        Assert.Empty(new Supply { Name = "S", KeepsMonths = 1 }.Validate());
        Assert.NotEmpty(new Supply { Name = "S", KeepsMonths = 121 }.Validate());
        Assert.Empty(new TreatmentRecipe { Name = "R", KeepsMonths = 12 }.Validate());
        Assert.NotEmpty(new TreatmentRecipe { Name = "R", KeepsMonths = -1 }.Validate());
    }

    [Fact]
    public void An_opened_day_after_today_is_refused()
    {
        Assert.NotEmpty(new Supply { Name = "S", OpenedOn = Today.AddDays(1) }.Validate(Today));
        Assert.Empty(new Supply { Name = "S", OpenedOn = Today }.Validate(Today));
    }

    [Fact]
    public void Records_stored_before_read_with_none_of_the_fields()
    {
        var supply = JsonSerializer.Deserialize<Supply>("""{"name":"LECA","kind":"Mixing"}""", Web)!;
        var feed = JsonSerializer.Deserialize<Feed>("""{"name":"Weekly"}""", Web)!;
        var recipe = JsonSerializer.Deserialize<TreatmentRecipe>("""{"name":"Spray"}""", Web)!;
        var can = JsonSerializer.Deserialize<FeedMixing>("""{"litres":2}""", Web)!;

        Assert.Null(supply.OpenedOn);
        Assert.Null(supply.KeepsMonths);
        Assert.Null(feed.KeepsMonths);
        Assert.Null(recipe.KeepsMonths);
        Assert.Null(can.RecipeId);
    }

    [Fact]
    public void The_fields_survive_a_backup_round_trip()
    {
        var recipeId = Guid.NewGuid();
        var data = new BackupData
        {
            Supplies = [new Supply { Name = "Neem", OpenedOn = new DateOnly(2026, 11, 3), KeepsMonths = 3 }],
            Feeds = [new Feed { Name = "Weekly", KeepsMonths = 1 }],
            TreatmentRecipes = [new TreatmentRecipe { Name = "Spray", KeepsMonths = 6 }],
            FeedMixings = [new FeedMixing { RecipeId = recipeId, FeedName = "Spray", MixedOn = Today, Litres = 0.5m }]
        };

        var back = JsonSerializer.Deserialize<BackupData>(JsonSerializer.Serialize(data, Web), Web)!;

        Assert.Equal(new DateOnly(2026, 11, 3), back.Supplies[0].OpenedOn);
        Assert.Equal(3, back.Supplies[0].KeepsMonths);
        Assert.Equal(1, back.Feeds[0].KeepsMonths);
        Assert.Equal(6, back.TreatmentRecipes[0].KeepsMonths);
        Assert.Equal(recipeId, back.FeedMixings[0].RecipeId);
    }
}
