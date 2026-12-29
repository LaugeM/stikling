using AngleSharp.Dom;
using Bunit;
using Microsoft.AspNetCore.Components;
using Stikling.Core.Crosses;
using Stikling.Core.Leaves;
using Stikling.Core.Models;
using Stikling.Core.Orders;
using Stikling.Core.Pests;
using Stikling.Core.Plants;
using Stikling.Core.Pots;
using Stikling.Core.Products;
using Stikling.Core.Rooms;
using Stikling.Core.Stock;
using Stikling.Core.Sync;
using Stikling.Web.Components;
using OrderEditPage = Stikling.Web.Pages.OrderEdit;
using PestCaseEditPage = Stikling.Web.Pages.PestCaseEdit;
using RoomPage = Stikling.Web.Pages.RoomPage;
using SeedLotEditPage = Stikling.Web.Pages.SeedLotEdit;
using ShoppingListPage = Stikling.Web.Pages.ShoppingList;
using StockPage = Stikling.Web.Pages.Stock;

namespace Stikling.Web.Tests;

/// <summary>Saving again: after a write that failed halfway, after a question, and with another kind or product.</summary>
public class KeepNewerRetryTests : KeepNewerTestSupport
{
    private static IElement Containing(IRenderedComponent<IComponent> page, string selector, string text) =>
        page.WaitForElements(selector).First(e => e.TextContent.Contains(text, StringComparison.Ordinal));

    private static void BringBack(IRenderedComponent<IComponent> page) =>
        page.WaitForElement(".newer-version .btn-outline-primary").Click();

    // A new supply of a product

    private async Task<(Product A, Product B, IRenderedComponent<IComponent> Page)> OpenNewSupplyAsync()
    {
        var a = await SeedAsync(Get<IProductRepository>(), new Product { Name = "Grow" });
        var b = await SeedAsync(Get<IProductRepository>(), new Product { Name = "Bloom" });
        var page = Open<StockPage>();
        Containing(page, "button", "Add a supply").Click();
        Containing(page, ".supply-form button.chip", "For the water").Click();
        Containing(page, ".supply-form button.name-chip", "Grow").Click();
        page.Find("#supply-notes").Change("Typed");
        await SeedAsync(Get<ISupplyRepository>(),
            new Supply { Id = Supply.IdForProduct(a.Id), ProductId = a.Id, Name = "Grow", Kind = SupplyKind.Water, Notes = "From the other device" });
        page.Find(".supply-form .form-actions .btn-primary").Click();
        page.WaitForElement(".newer-version");
        return (a, b, page);
    }

    [Fact]
    public async Task A_supply_of_another_kind_is_not_written_over_the_product_another_device_added()
    {
        var (a, _, page) = await OpenNewSupplyAsync();

        page.FindAll(".supply-form .chip").First(c => c.TextContent.Trim() == "For pests").Click();
        page.Find("#supply-name").Input("Soap");
        page.Find(".supply-form .form-actions .btn-primary").Click();

        page.WaitForAssertion(() => Assert.Equal(2, Stored.All(RecordKinds.Supplies).Count));
        var kept = Stored.Record(RecordKinds.Supplies, Supply.IdForProduct(a.Id));
        Assert.Equal("Grow", kept["name"]!.ToString());
        Assert.Equal("From the other device", kept["notes"]!.ToString());
        Assert.Contains(Stored.All(RecordKinds.Supplies), s => s["name"]!.ToString() == "Soap");
    }

    [Fact]
    public async Task Another_product_is_not_said_to_be_deleted()
    {
        var (_, b, page) = await OpenNewSupplyAsync();

        page.FindAll(".supply-form .chip").First(c => c.TextContent.Trim() == "For pests").Click();
        Containing(page, ".supply-form button.chip", "For the water").Click();
        Containing(page, ".supply-form button.name-chip", "Bloom").Click();
        page.Find(".supply-form .form-actions .btn-primary").Click();

        page.WaitForAssertion(() => Assert.Equal("Bloom", Stored.Text(RecordKinds.Supplies, Supply.IdForProduct(b.Id), "name")));
        Assert.Empty(page.FindAll(".newer-version"));
    }

    [Theory]
    [InlineData(SupplyEntryKind.Bought, true)]
    [InlineData(SupplyEntryKind.Counted, true)]
    [InlineData(SupplyEntryKind.RunningLow, false)]
    [InlineData(null, false)]
    public async Task A_supply_brought_back_says_its_purchases_stay_gone_when_it_had_some(SupplyEntryKind? kind, bool says)
    {
        var supply = await SeedAsync(Get<ISupplyRepository>(), new Supply { Name = "Bark", Kind = SupplyKind.Mixing });
        if (kind is not null)
            await SeedAsync(Get<ISupplyEntryRepository>(), new SupplyEntry { SupplyId = supply.Id, Kind = kind, Amount = 5, At = Clock.GetLocalNow() });
        var page = Open<StockPage>();
        Containing(page, "button", "Edit").Click();
        page.WaitForElement("#supply-name").Input("Typed");
        Stored.DeleteElsewhere(RecordKinds.Supplies, supply.Id);

        page.Find(".form-actions .btn-primary").Click();

        var asked = page.WaitForElement(".newer-version").TextContent;
        Assert.Equal(says, asked.Contains("Its purchases and counts were deleted with it", StringComparison.Ordinal));
    }

    // Writes that fail halfway

    [Fact]
    public async Task An_order_brought_back_gets_its_items_when_the_first_try_failed_halfway()
    {
        var order = await SeedAsync(Get<IOrderRepository>(), new Order { SellerName = "Nursery", OrderedOn = Today.AddDays(-3) });
        OrderItem[] items = [new() { OrderId = order.Id, Name = "First" }, new() { OrderId = order.Id, Name = "Second" }];
        foreach (var item in items)
            await SeedAsync(Get<IOrderItemRepository>(), item);
        var page = Render<OrderEditPage>(p => p.Add(x => x.Id, order.Id));
        page.WaitForElement("#order-notes").Change("Typed");
        Stored.DeleteElsewhere(RecordKinds.Orders, order.Id);
        foreach (var item in items)
            Stored.DeleteElsewhere(RecordKinds.OrderItems, item.Id);
        page.Find("form").Submit();
        page.WaitForElement(".newer-version");
        Stored.FailNextWriteOf(RecordKinds.OrderItems);

        BringBack(page);
        page.WaitForAssertion(() => Assert.Null(Stored.Record(RecordKinds.Orders, order.Id)["deletedAt"]));
        page.WaitForElement("[role=alert]");
        page.Find("form").Submit();

        page.WaitForAssertion(() => Assert.All(items, i => Assert.Null(Stored.Record(RecordKinds.OrderItems, i.Id)["deletedAt"])));
    }

    [Fact]
    public async Task What_is_typed_on_a_pest_case_after_a_line_failed_is_saved_with_it()
    {
        var plant = await SeedAsync(Get<IPlantRepository>(), new Plant { Nickname = "Plant" });
        var item = await SeedAsync(Get<IPestCaseRepository>(), new PestCase
        {
            StartedOn = Today.AddDays(-5), Scope = PestScope.PickedPlants, PlantIds = [plant.Id],
        });
        var page = Render<PestCaseEditPage>(p => p.Add(x => x.Id, item.Id));
        // Seen on a plant now, so the plant gets a line after the case is saved
        page.WaitForElement("#status").Change("Resolved");
        page.Find(".seen-toggle").Click();
        Stored.FailNextWriteOf(RecordKinds.Timeline);
        page.Find("form").Submit();
        page.WaitForAssertion(() => Assert.Equal("Resolved", Stored.Text(RecordKinds.PestCases, item.Id, "status")));
        page.WaitForElement("[role=alert]");

        page.Find("form textarea").Change("Typed");
        page.Find("form").Submit();

        page.WaitForAssertion(() => Assert.Equal("Typed", Stored.Text(RecordKinds.PestCases, item.Id, "notes")));
        page.WaitForAssertion(() => Assert.Single(Stored.All(RecordKinds.Timeline)));
    }

    [Fact]
    public async Task A_pest_case_brought_back_says_its_treatments_stay_gone()
    {
        var item = await SeedAsync(Get<IPestCaseRepository>(), new PestCase { StartedOn = Today.AddDays(-5) });
        await SeedAsync(Get<IPestTreatmentRepository>(), new PestTreatment { CaseId = item.Id, OccurredOn = Today });
        var page = Render<PestCaseEditPage>(p => p.Add(x => x.Id, item.Id));
        page.WaitForElement("form textarea").Change("Typed");
        Stored.DeleteElsewhere(RecordKinds.PestCases, item.Id);

        page.Find("form").Submit();

        Assert.Contains("Its treatments and checks were deleted with it", page.WaitForElement(".newer-version").TextContent);
    }

    [Fact]
    public async Task A_leaf_brought_back_on_the_second_try_has_one_line_in_the_history()
    {
        var plant = await SeedAsync(Get<IPlantRepository>(), new Plant { Nickname = "Plant" });
        var leaf = await Get<LeafService>().AddAsync(SubjectType.Plant, plant.Id, Variegation.Medium, Today.AddDays(-2), "Before", []);
        var page = Render<LeafSheet>(p => p.Add(x => x.Leaf, leaf.Copy()).Add(x => x.SubjectType, SubjectType.Plant).Add(x => x.SubjectId, plant.Id));
        page.WaitForElement("textarea").Input("Typed");
        Stored.DeleteElsewhere(RecordKinds.Leaves, leaf.Id);
        foreach (var line in Stored.All(RecordKinds.Timeline))
            Stored.DeleteElsewhere(RecordKinds.Timeline, Guid.Parse(line["id"]!.ToString()));
        Button(page, "Save").Click();
        page.WaitForElement(".newer-version");
        Stored.FailNextWriteOf(RecordKinds.Leaves);

        BringBack(page);
        page.WaitForElement("[role=alert]");
        Button(page, "Save").Click();

        page.WaitForAssertion(() => Assert.Null(Stored.Record(RecordKinds.Leaves, leaf.Id)["deletedAt"]));
        Assert.Single(Stored.All(RecordKinds.Timeline), line => line["deletedAt"] is null);
    }

    [Fact]
    public async Task A_leaf_changed_after_its_line_failed_doesnt_ask_about_what_was_typed()
    {
        var plant = await SeedAsync(Get<IPlantRepository>(), new Plant { Nickname = "Plant" });
        var leaf = await Get<LeafService>().AddAsync(SubjectType.Plant, plant.Id, Variegation.Medium, Today.AddDays(-2), "Before", []);
        var page = Render<LeafSheet>(p => p.Add(x => x.Leaf, leaf.Copy()).Add(x => x.SubjectType, SubjectType.Plant).Add(x => x.SubjectId, plant.Id));
        page.WaitForElement("textarea").Input("First");
        Stored.DeleteElsewhere(RecordKinds.Leaves, leaf.Id);
        foreach (var line in Stored.All(RecordKinds.Timeline))
            Stored.DeleteElsewhere(RecordKinds.Timeline, Guid.Parse(line["id"]!.ToString()));
        Button(page, "Save").Click();
        page.WaitForElement(".newer-version");
        Stored.FailNextWriteOf(RecordKinds.Timeline);
        BringBack(page);
        page.WaitForElement("[role=alert]");

        page.Find("textarea").Input("Second");
        Button(page, "Save").Click();

        page.WaitForAssertion(() => Assert.Equal("Second", Stored.Text(RecordKinds.Leaves, leaf.Id, "note")));
        page.WaitForAssertion(() => Assert.Single(Stored.All(RecordKinds.Timeline), line => line["deletedAt"] is null));
        Assert.Empty(page.FindAll(".newer-version"));
    }

    [Fact]
    public async Task A_new_pest_case_starts_its_plan_on_the_day_that_was_picked_after_the_first_try_failed()
    {
        await SeedAsync(Get<ITreatmentPlanRepository>(), new TreatmentPlan { Name = "Plan", Steps = [new() { What = "Shower" }] });
        var page = await OpenNewCaseAsync();
        Containing(page, "button.chip", "Plan").Click();
        Stored.FailNextWriteOf(RecordKinds.PestCases);
        page.Find("form").Submit();
        page.WaitForElement("[role=alert]");
        Assert.Empty(Stored.All(RecordKinds.PestCases));

        page.Find("#started").Change("2026-06-10");
        page.Find("form").Submit();

        page.WaitForAssertion(() => Assert.Single(Stored.All(RecordKinds.PestCases)));
        var stored = Stored.All(RecordKinds.PestCases)[0];
        Assert.Equal("2026-06-10", stored["startedOn"]!.ToString());
        Assert.Equal("2026-06-10", stored["planStartedOn"]!.ToString());
    }

    [Fact]
    public async Task What_is_typed_on_a_new_pest_case_after_its_line_failed_is_saved_on_the_same_case()
    {
        var page = await OpenNewCaseAsync();
        page.Find(".seen-toggle").Click();
        Stored.FailNextWriteOf(RecordKinds.Timeline);
        page.Find("form").Submit();
        page.WaitForElement("[role=alert]");
        Assert.Single(Stored.All(RecordKinds.PestCases));

        page.Find("form textarea").Change("Typed");
        page.Find("form").Submit();

        page.WaitForAssertion(() => Assert.Equal("Typed", Assert.Single(Stored.All(RecordKinds.PestCases))["notes"]?.ToString()));
        page.WaitForAssertion(() => Assert.Single(Stored.All(RecordKinds.Timeline)));
        Assert.Empty(page.FindAll(".newer-version"));
    }

    private async Task<IRenderedComponent<IComponent>> OpenNewCaseAsync()
    {
        await SeedAsync(Get<IPlantRepository>(), new Plant { Nickname = "Plant" });
        var page = Render<PestCaseEditPage>();
        page.WaitForElement(".plant-check").Change(true);
        return page;
    }

    [Fact]
    public async Task A_pot_is_raised_when_the_details_are_saved_again_after_raising_it_failed()
    {
        var pot = await SeedAsync(Get<IPotRepository>(), new Pot { Name = "Pot", TopCm = 9, Owned = 1 });
        var item = await SeedAsync(Get<IShoppingItemRepository>(), new ShoppingItem { Text = "Pot", PotId = pot.Id, BoughtAt = Clock.GetLocalNow() });
        var page = Open<ShoppingListPage>();
        page.WaitForElement("button.shop-edit").Click();
        page.WaitForElement("dialog input[inputmode=decimal]").Change("3");
        // Something else was changed elsewhere, so what is stored after the first try isn't only what was typed
        Stored.ChangeElsewhere(RecordKinds.ShoppingItems, item.Id, "price", 20);
        Stored.FailNextWriteOf(RecordKinds.Pots);

        Button(page, "Save").Click();
        page.WaitForAssertion(() => Assert.Equal("3", Stored.Text(RecordKinds.ShoppingItems, item.Id, "amount")));
        page.WaitForElement("dialog [role=alert]");
        Button(page, "Save").Click();

        page.WaitForAssertion(() => Assert.Equal("4", Stored.Text(RecordKinds.Pots, pot.Id, "owned")));
        Assert.Equal("20", Stored.Text(RecordKinds.ShoppingItems, item.Id, "price"));
    }

    // The rest

    [Theory]
    [InlineData(true)]
    [InlineData(false)]
    public async Task A_new_seed_lot_asks_only_when_it_was_deleted_after_the_form_was_opened(bool meanwhile)
    {
        var cross = await SeedAsync(Get<ICrossRepository>(), new Cross { PodParentName = "One", PollenParentName = "Two", PollinatedOn = Today });
        var lot = await Get<CrossService>().LotFromCrossAsync(cross);
        if (!meanwhile)
            await MakeAndDeleteAsync();
        var navigation = Get<NavigationManager>();
        navigation.NavigateTo(navigation.GetUriWithQueryParameter("cross", cross.Id));
        var page = Render<SeedLotEditPage>();
        page.WaitForElement("#lot-note").Change("Typed");
        if (meanwhile)
            await MakeAndDeleteAsync();

        page.Find("form").Submit();

        if (meanwhile)
        {
            page.WaitForElement(".newer-version");
            Assert.NotNull(Stored.Record(RecordKinds.SeedLots, lot.Id)["deletedAt"]);
            BringBack(page);
        }
        page.WaitForAssertion(() => Assert.Null(Stored.Record(RecordKinds.SeedLots, lot.Id)["deletedAt"]));
        Assert.Equal("Typed", Stored.Text(RecordKinds.SeedLots, lot.Id, "note"));

        async Task MakeAndDeleteAsync()
        {
            await SeedAsync(Get<ISeedLotRepository>(), lot.Copy());
            Stored.DeleteElsewhere(RecordKinds.SeedLots, lot.Id);
        }
    }

    [Fact]
    public async Task A_room_brought_back_by_its_note_says_its_spots_stay_gone()
    {
        var room = new Place { Name = "Room" };
        await Get<IPlaceRepository>().SaveAsync(room);
        await Get<IPlaceRepository>().SaveAsync(new Place { Name = "Shelf", RoomId = room.Id });
        var page = Render<RoomPage>(p => p.Add(x => x.Id, room.Id).AddCascadingValue(Editor));
        page.WaitForElement("#room-about button.room-edit").Click();
        page.WaitForElement("#room-about textarea").Input("Typed");
        Stored.DeleteElsewhere(RecordKinds.Places, room.Id);

        page.Find("#room-about .add-actions .btn-primary").Click();

        Assert.Contains("Its spots were deleted with it", page.WaitForElement("#room-about .newer-version").TextContent);
    }

    [Fact]
    public async Task A_room_brought_back_gets_the_name_that_is_in_the_box()
    {
        var room = new Place { Name = "Before" };
        await Get<IPlaceRepository>().SaveAsync(room);
        await Get<IPlaceRepository>().SaveAsync(new Place { Name = "Shelf", RoomId = room.Id });
        var page = Render<RoomPage>(p => p.Add(x => x.Id, room.Id).AddCascadingValue(Editor));
        page.WaitForElement("button.room-head-more").Click();
        Containing(page, "dialog button.sheet-action", "Rename").Click();
        page.WaitForElement(".room-rename input").Input("First try");
        Stored.DeleteElsewhere(RecordKinds.Places, room.Id);
        page.Find(".room-rename .btn-primary").Click();
        Assert.Contains("Its spots were deleted with it", page.WaitForElement(".newer-version").TextContent);

        page.Find(".room-rename input").Input("Typed since");
        BringBack(page);

        page.WaitForAssertion(() => Assert.Null(Stored.Record(RecordKinds.Places, room.Id)["deletedAt"]));
        Assert.Equal("Typed since", Stored.Text(RecordKinds.Places, room.Id, "name"));
    }
}
