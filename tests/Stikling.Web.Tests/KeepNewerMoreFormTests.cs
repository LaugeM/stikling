using System.Globalization;
using System.Text.Json.Nodes;
using AngleSharp.Dom;
using Bunit;
using Microsoft.AspNetCore.Components;
using Stikling.Core.Away;
using Stikling.Core.Care;
using Stikling.Core.Crosses;
using Stikling.Core.Leaves;
using Stikling.Core.Lights;
using Stikling.Core.Models;
using Stikling.Core.Orders;
using Stikling.Core.Pests;
using Stikling.Core.Plants;
using Stikling.Core.Pots;
using Stikling.Core.Problems;
using Stikling.Core.Readings;
using Stikling.Core.Rooms;
using Stikling.Core.Sellers;
using Stikling.Core.Stock;
using Stikling.Core.Sync;
using Stikling.Web.Components;
using Stikling.Web.Services;
using AwayEditPage = Stikling.Web.Pages.AwayEdit;
using CareIntervalEditPage = Stikling.Web.Pages.CareIntervalEdit;
using CrossEditPage = Stikling.Web.Pages.CrossEdit;
using OrderEditPage = Stikling.Web.Pages.OrderEdit;
using PestCaseEditPage = Stikling.Web.Pages.PestCaseEdit;
using PollenEditPage = Stikling.Web.Pages.PollenEdit;
using PotsPage = Stikling.Web.Pages.Pots;
using RoomPage = Stikling.Web.Pages.RoomPage;
using SeedLotEditPage = Stikling.Web.Pages.SeedLotEdit;
using SellerPage = Stikling.Web.Pages.SellerDetail;
using ShoppingListPage = Stikling.Web.Pages.ShoppingList;
using SitterSheetPage = Stikling.Web.Pages.SitterSheet;
using StockPage = Stikling.Web.Pages.Stock;

namespace Stikling.Web.Tests;

// The forms with a page of their own

public class KeepNewerCareIntervalTests : KeepNewerFormTests<CareInterval>
{
    protected override RecordKind<CareInterval> Kind => RecordKinds.CareIntervals;
    protected override string Mine => "notes";
    protected override string Other => "every";
    protected override string OtherBefore => "2";
    protected override string OtherChanged => "5";
    protected override JsonNode OtherChangedStored => 5;

    protected override async Task<(Guid, IRenderedComponent<IComponent>)> OpenFormAsync()
    {
        var item = await SeedAsync(Get<ICareIntervalRepository>(), new CareInterval { Notes = "Before", StartsOn = Today });
        var page = Render<CareIntervalEditPage>(p => p.Add(x => x.Id, item.Id));
        page.WaitForAssertion(() => page.Find("form textarea"));
        return (item.Id, page);
    }

    protected override void AssertClosed(IRenderedComponent<IComponent> page) => AssertAt("care-intervals");

    protected override void Type(IRenderedComponent<IComponent> page, string text) => page.Find("form textarea").Change(text);
}

public class KeepNewerCrossTests : KeepNewerFormTests<Cross>
{
    [Fact]
    public async Task An_amount_with_three_decimals_does_not_stop_a_save_when_it_is_left_as_it_was()
    {
        var (id, page) = await OpenFormAsync();
        page.Find("#cross-amount").Change("1.1250");
        Save(page);
        page.WaitForAssertion(() => Assert.Equal(1.125m, Stored.Record(Kind, id)["seedAmount"]?.GetValue<decimal>()));

        page = Reopen(id);
        page.WaitForAssertion(() => Assert.Equal("1.125", page.Find("#cross-amount").GetAttribute("value")));
        Type(page, "Updated");
        Save(page);
        page.WaitForAssertion(() => Assert.Equal("Updated", Stored.Text(Kind, id, Mine)));

        page = Reopen(id);
        page.WaitForAssertion(() => page.Find("#cross-amount"));
        page.Find("#cross-amount").Change("2.125");
        Save(page);
        Assert.NotEmpty(page.FindAll("[role=alert]"));
    }

    [Fact]
    public async Task A_weight_changed_to_seeds_after_a_failed_save_is_still_asked_about()
    {
        var (id, page) = await OpenFormAsync();
        page.Find("#cross-amount").Change("1.125");
        page.Find("#cross-amount ~ select").Change("Grams");
        page.Find("#cross-ripe").Change("2000-01-01");
        Save(page);
        Assert.NotEmpty(page.FindAll("[role=alert]"));

        page.Find("#cross-ripe").Change("");
        page.Find("#cross-amount ~ select").Change("Seeds");
        Save(page);
        page.WaitForAssertion(() => Assert.Contains("for thousands", page.Find("[role=alert]").TextContent));
        Assert.Null(Stored.Record(Kind, id)["seedAmount"]?.GetValue<decimal?>());
    }

    private IRenderedComponent<IComponent> Reopen(Guid id) =>
        Render<CrossEditPage>(p => p.Add(x => x.Id, id));

    [Theory]
    [InlineData("7,5", true)]
    [InlineData("7,5,,", false)]
    public async Task The_seed_amount_accepts_a_comma_but_invalid_typing_does_not_submit(string typed, bool valid)
    {
        var (id, page) = await OpenFormAsync();
        Type(page, "Updated");
        page.Find("#cross-amount").Change(typed);
        Save(page);
        if (valid)
        {
            page.WaitForAssertion(() => Assert.Equal(7.5m, Stored.Record(Kind, id)["seedAmount"]?.GetValue<decimal>()));
            AssertAt($"crosses/{id}");
        }
        else
        {
            Assert.Equal("Before", Stored.Text(Kind, id, Mine));
            Assert.NotEmpty(page.FindAll("[role=alert]"));
        }
    }

    [Theory]
    [InlineData("cross-pods")]
    [InlineData("cross-flowers")]
    public async Task An_unreadable_count_does_not_save_other_changes_or_clear_the_count(string input)
    {
        var (id, page) = await OpenFormAsync();
        Type(page, "Updated");
        page.Find("#" + input).Change("7,5,,");
        Save(page);
        Assert.Equal("Before", Stored.Text(Kind, id, Mine));
        Assert.NotEmpty(page.FindAll("[role=alert]"));
    }

    protected override RecordKind<Cross> Kind => RecordKinds.Crosses;
    protected override string Mine => "name";
    protected override string Other => "note";

    protected override async Task<(Guid, IRenderedComponent<IComponent>)> OpenFormAsync()
    {
        var cross = await SeedAsync(Get<ICrossRepository>(), new Cross
        {
            Name = "Before", Note = "Before", PodParentName = "One", PollenParentName = "Two", PollinatedOn = Today
        });
        var page = Render<CrossEditPage>(p => p.Add(x => x.Id, cross.Id));
        page.WaitForAssertion(() => page.Find("#cross-name"));
        return (cross.Id, page);
    }

    protected override void AssertClosed(IRenderedComponent<IComponent> page) => AssertAt("crosses");

    protected override void Type(IRenderedComponent<IComponent> page, string text) => page.Find("#cross-name").Change(text);
}

public class KeepNewerSeedLotTests : KeepNewerFormTests<SeedLot>
{
    [Fact]
    public async Task An_amount_with_three_decimals_does_not_stop_a_save_when_it_is_left_as_it_was()
    {
        var (id, page) = await OpenFormAsync();
        page.Find("#lot-amount").Change("1.1250");
        Save(page);
        page.WaitForAssertion(() => Assert.Equal(1.125m, Stored.Record(Kind, id)["amount"]?.GetValue<decimal>()));

        page = Reopen(id);
        page.WaitForAssertion(() => Assert.Equal("1.125", page.Find("#lot-amount").GetAttribute("value")));
        Type(page, "Updated");
        Save(page);
        page.WaitForAssertion(() => Assert.Equal("Updated", Stored.Text(Kind, id, Mine)));

        page = Reopen(id);
        page.WaitForAssertion(() => page.Find("#lot-amount"));
        page.Find("#lot-amount").Change("2.125");
        Save(page);
        Assert.NotEmpty(page.FindAll("[role=alert]"));
    }

    [Fact]
    public async Task A_weight_changed_to_seeds_after_a_failed_save_is_still_asked_about()
    {
        var (id, page) = await OpenFormAsync();
        page.Find("#lot-amount").Change("1.125");
        page.Find("#lot-amount ~ select").Change("Grams");
        page.Find("#lot-collected").Change("2099-01-01");
        Save(page);
        Assert.NotEmpty(page.FindAll("[role=alert]"));

        page.Find("#lot-collected").Change("2026-06-01");
        page.Find("#lot-amount ~ select").Change("Seeds");
        Save(page);
        page.WaitForAssertion(() => Assert.Contains("for thousands", page.Find("[role=alert]").TextContent));
        Assert.Null(Stored.Record(Kind, id)["amount"]?.GetValue<decimal?>());
    }

    private IRenderedComponent<IComponent> Reopen(Guid id) =>
        Render<SeedLotEditPage>(p => p.Add(x => x.Id, id));

    [Theory]
    [InlineData("7,5", true)]
    [InlineData("7,5,,", false)]
    public async Task The_seed_amount_accepts_a_comma_but_invalid_typing_does_not_submit(string typed, bool valid)
    {
        var (id, page) = await OpenFormAsync();
        Type(page, "Updated");
        page.Find("#lot-amount").Change(typed);
        Save(page);
        if (valid)
        {
            page.WaitForAssertion(() => Assert.Equal(7.5m, Stored.Record(Kind, id)["amount"]?.GetValue<decimal>()));
            AssertAt($"seedlots/{id}");
        }
        else
        {
            Assert.Equal("Before", Stored.Text(Kind, id, Mine));
            Assert.NotEmpty(page.FindAll("[role=alert]"));
        }
    }

    protected override RecordKind<SeedLot> Kind => RecordKinds.SeedLots;
    protected override string Mine => "note";
    protected override string Other => "collectedOn";
    protected override string OtherBefore => "2026-06-01";
    protected override string OtherChanged => "2026-05-01";

    protected override async Task<(Guid, IRenderedComponent<IComponent>)> OpenFormAsync()
    {
        var lot = await SeedAsync(Get<ISeedLotRepository>(), new SeedLot { Note = "Before", Genus = "Monstera", CollectedOn = new(2026, 6, 1) });
        var page = Render<SeedLotEditPage>(p => p.Add(x => x.Id, lot.Id));
        page.WaitForAssertion(() => page.Find("#lot-note"));
        return (lot.Id, page);
    }

    protected override void AssertClosed(IRenderedComponent<IComponent> page) => AssertAt("seedlots");

    protected override void Type(IRenderedComponent<IComponent> page, string text) => page.Find("#lot-note").Change(text);

    [Fact]
    public async Task A_new_seller_is_not_stored_until_the_question_is_answered()
    {
        var (id, page) = await OpenFormAsync();
        page.Find("#lot-source").Change("Oak Nursery");
        Stored.ChangeElsewhere(Kind, id, "source", "Elm Nursery");

        Save(page);

        page.WaitForAssertion(() => Assert.Contains("Oak Nursery", page.Find(".newer-version").TextContent));
        Assert.Empty(Stored.All(RecordKinds.Sellers));

        page.Find(".newer-version input[value=mine]").Change("mine");
        Save(page);

        page.WaitForAssertion(() => Assert.Equal("Oak Nursery", Stored.Text(Kind, id, "source")));
        Assert.Equal(Stored.Text(Kind, id, "sellerId"), Assert.Single(Stored.All(RecordKinds.Sellers))["id"]!.ToString());
    }
}

public class KeepNewerPollenTests : KeepNewerFormTests<Pollen>
{
    protected override RecordKind<Pollen> Kind => RecordKinds.Pollen;
    protected override string Mine => "amount";
    protected override string Other => "note";

    protected override async Task<(Guid, IRenderedComponent<IComponent>)> OpenFormAsync()
    {
        var pollen = await SeedAsync(Get<IPollenRepository>(), new Pollen { Amount = "Before", Note = "Before", FromName = "One", CollectedOn = Today });
        var page = Render<PollenEditPage>(p => p.Add(x => x.Id, pollen.Id));
        page.WaitForAssertion(() => page.Find("#pollen-amount"));
        return (pollen.Id, page);
    }

    protected override void AssertClosed(IRenderedComponent<IComponent> page) => AssertAt("pollen");

    protected override void Type(IRenderedComponent<IComponent> page, string text) => page.Find("#pollen-amount").Change(text);
}

public class KeepNewerPestCaseTests : KeepNewerFormTests<PestCase>
{
    protected override RecordKind<PestCase> Kind => RecordKinds.PestCases;
    protected override string Mine => "notes";
    protected override string Other => "intervalDays";
    protected override string OtherBefore => "4";
    protected override string OtherChanged => "7";
    protected override JsonNode OtherChangedStored => 7;

    protected override async Task<(Guid, IRenderedComponent<IComponent>)> OpenFormAsync()
    {
        var item = await SeedAsync(Get<IPestCaseRepository>(), new PestCase { Notes = "Before", StartedOn = Today.AddDays(-5) });
        var page = Render<PestCaseEditPage>(p => p.Add(x => x.Id, item.Id));
        page.WaitForAssertion(() => page.Find("form textarea"));
        return (item.Id, page);
    }

    protected override void AssertClosed(IRenderedComponent<IComponent> page) => AssertAt("pests");

    protected override void Type(IRenderedComponent<IComponent> page, string text) => page.Find("form textarea").Change(text);

    [Fact]
    public async Task A_case_closed_elsewhere_stays_closed_when_only_the_notes_are_typed()
    {
        var (id, page) = await OpenFormAsync();
        Type(page, Typed);
        Stored.ChangeElsewhere(Kind, id, "status", "Resolved");
        Stored.ChangeElsewhere(Kind, id, "resolvedOn", "2026-06-14");

        Save(page);

        page.WaitForAssertion(() => Assert.Equal(Typed, Stored.Text(Kind, id, Mine)));
        Assert.Equal("Resolved", Stored.Text(Kind, id, "status"));
        Assert.Equal("2026-06-14", Stored.Text(Kind, id, "resolvedOn"));
    }
}

/// <summary>A stretch away has only its dates, which mean something together, so any other date is a question.</summary>
public class KeepNewerAwayTests : KeepNewerTestSupport
{
    private static readonly RecordKind<AwayStretch> Kind = RecordKinds.AwayStretches;

    private async Task<(Guid, IRenderedComponent<AwayEditPage>)> OpenAsync()
    {
        var stretch = await SeedAsync(Get<IAwayStretchRepository>(), new AwayStretch { From = Today.AddDays(5), Until = Today.AddDays(12) });
        var page = Render<AwayEditPage>(p => p.Add(x => x.Id, stretch.Id));
        page.WaitForAssertion(() => page.Find("#until"));
        page.Find("#until").Change(Day(20));
        return (stretch.Id, page);
    }

    private static string Day(int days) => Today.AddDays(days).ToString("yyyy-MM-dd", CultureInfo.InvariantCulture);

    [Fact]
    public async Task Dates_changed_elsewhere_are_asked_about_as_one_answer()
    {
        var (id, page) = await OpenAsync();
        Stored.ChangeElsewhere(Kind, id, "from", Day(7));

        page.Find("form").Submit();

        page.WaitForAssertion(() => Assert.Single(page.FindAll(".newer-version fieldset")));
        Assert.Equal(Day(12), Stored.Text(Kind, id, "until"));

        page.Find(".newer-version input[value=mine]").Change("mine");
        page.Find("form").Submit();

        page.WaitForAssertion(() => Assert.Equal(Day(20), Stored.Text(Kind, id, "until")));
        Assert.Equal(Day(5), Stored.Text(Kind, id, "from"));
    }

    [Fact]
    public async Task A_stretch_deleted_elsewhere_stays_deleted_until_it_is_brought_back()
    {
        var (id, page) = await OpenAsync();
        Stored.DeleteElsewhere(Kind, id);

        page.Find("form").Submit();

        page.WaitForAssertion(() => page.Find(".newer-version"));
        Assert.NotNull(Stored.Record(Kind, id)["deletedAt"]);

        page.Find(".newer-version .btn-outline-primary").Click();

        page.WaitForAssertion(() => Assert.Null(Stored.Record(Kind, id)["deletedAt"]));
        Assert.Equal(Day(20), Stored.Text(Kind, id, "until"));
    }

    [Fact]
    public async Task What_a_newer_version_of_the_app_wrote_is_kept()
    {
        var (id, page) = await OpenAsync();
        Stored.ChangeElsewhere(Kind, id, "addedByANewerVersion", "kept");

        page.Find("form").Submit();

        page.WaitForAssertion(() => Assert.Equal(Day(20), Stored.Text(Kind, id, "until")));
        Assert.Equal("kept", Stored.Text(Kind, id, "addedByANewerVersion"));
        Assert.Empty(page.FindAll(".newer-version"));
    }
}

public class KeepNewerOrderTests : KeepNewerFormTests<Order>
{
    protected override RecordKind<Order> Kind => RecordKinds.Orders;
    protected override string Mine => "notes";
    protected override string Other => "expectedOn";
    protected override string OtherBefore => "2026-06-20";
    protected override string OtherChanged => "2026-06-25";

    private OrderItem First { get; } = new() { Name = "First" };

    private OrderItem Second { get; } = new() { Name = "Second" };

    private static readonly RecordKind<OrderItem> Items = RecordKinds.OrderItems;

    protected override async Task<(Guid, IRenderedComponent<IComponent>)> OpenFormAsync()
    {
        var order = await SeedAsync(Get<IOrderRepository>(), new Order { SellerName = "Nursery", Notes = "Before", OrderedOn = Today.AddDays(-3), ExpectedOn = new(2026, 6, 20) });
        foreach (var item in new[] { First, Second })
        {
            item.OrderId = order.Id;
            await SeedAsync(Get<IOrderItemRepository>(), item);
        }
        var page = Render<OrderEditPage>(p => p.Add(x => x.Id, order.Id));
        page.WaitForAssertion(() => page.Find("#order-notes"));
        return (order.Id, page);
    }

    protected override void AssertClosed(IRenderedComponent<IComponent> page) => AssertAt("orders");

    protected override void Type(IRenderedComponent<IComponent> page, string text) => page.Find("#order-notes").Change(text);

    private static IElement Price(IRenderedComponent<IComponent> page, OrderItem item) =>
        page.FindAll(".order-form-item").Single(row => row.QuerySelector($"#item-{item.Id:N}") is not null).QuerySelector(".order-form-price input")!;

    [Fact]
    public async Task A_price_written_elsewhere_is_kept_beside_the_price_typed_for_another_item()
    {
        var (_, page) = await OpenFormAsync();
        Price(page, First).Change("30");
        Stored.ChangeElsewhere(Items, Second.Id, "price", 45);

        Save(page);

        page.WaitForAssertion(() => Assert.Equal("30", Stored.Text(Items, First.Id, "price")));
        Assert.Equal("45", Stored.Text(Items, Second.Id, "price"));
        Assert.Empty(page.FindAll(".newer-version"));
    }

    [Fact]
    public async Task Nothing_is_written_while_an_item_has_something_to_ask()
    {
        var (id, page) = await OpenFormAsync();
        Type(page, Typed);
        Price(page, First).Change("30");
        Stored.ChangeElsewhere(Items, First.Id, "price", 45);

        Save(page);

        page.WaitForAssertion(() => page.Find(".newer-version"));
        Assert.Contains("First", page.Find(".newer-version").TextContent);
        Assert.Equal("Before", Stored.Text(Kind, id, "notes"));

        page.Find(".newer-version input[value=mine]").Change("mine");
        Save(page);

        page.WaitForAssertion(() => Assert.Equal("30", Stored.Text(Items, First.Id, "price")));
        Assert.Equal(Typed, Stored.Text(Kind, id, "notes"));
    }

    [Fact]
    public async Task An_item_deleted_elsewhere_with_nothing_typed_for_it_stays_deleted()
    {
        var (id, page) = await OpenFormAsync();
        Type(page, Typed);
        Stored.DeleteElsewhere(Items, Second.Id);

        Save(page);

        page.WaitForAssertion(() => Assert.Equal(Typed, Stored.Text(Kind, id, "notes")));
        Assert.NotNull(Stored.Record(Items, Second.Id)["deletedAt"]);
    }

    [Fact]
    public async Task An_order_brought_back_has_its_items_with_it()
    {
        var (id, page) = await OpenFormAsync();
        Type(page, Typed);
        Stored.DeleteElsewhere(Kind, id);
        Stored.DeleteElsewhere(Items, First.Id);
        Stored.DeleteElsewhere(Items, Second.Id);
        Save(page);
        page.WaitForAssertion(() => page.Find(".newer-version"));

        page.Find(".newer-version .btn-outline-primary").Click();

        page.WaitForAssertion(() => Assert.Null(Stored.Record(Kind, id)["deletedAt"]));
        page.WaitForAssertion(() => Assert.Null(Stored.Record(Items, Second.Id)["deletedAt"]));
        Assert.Null(Stored.Record(Items, First.Id)["deletedAt"]);
    }
}

// The lists

public class KeepNewerSupplyTests : KeepNewerListFormTests<Supply, StockPage>
{
    protected override RecordKind<Supply> Kind => RecordKinds.Supplies;
    protected override Supply Before => new() { Name = "Before", Notes = "Before", Kind = SupplyKind.Mixing };
    protected override string NameId => "supply-name";
}

public class KeepNewerPotTests : KeepNewerFormTests<Pot>
{
    protected override RecordKind<Pot> Kind => RecordKinds.Pots;
    protected override string Mine => "name";
    protected override string Other => "notes";

    protected override async Task<(Guid, IRenderedComponent<IComponent>)> OpenFormAsync()
    {
        var pot = await SeedAsync(Get<IPotRepository>(), new Pot { Name = "Before", Notes = "Before", TopCm = 9 });
        var page = Open<PotsPage>();
        page.WaitForAssertion(() => page.Find("button.pot-row"));
        page.Find("button.pot-row").Click();
        page.WaitForAssertion(() => Row(page));
        Row(page).Click();
        page.WaitForAssertion(() => page.Find("#pot-name"));
        return (pot.Id, page);
    }

    private static IElement Row(IRenderedComponent<IComponent> page) =>
        page.FindAll("button.sheet-action").First(b => b.TextContent.Trim() == "Edit");

    protected override void Type(IRenderedComponent<IComponent> page, string text) => page.Find("#pot-name").Input(text);

    protected override void Save(IRenderedComponent<IComponent> page) => Button(page, "Save").Click();
}

public class KeepNewerShoppingItemTests : KeepNewerFormTests<ShoppingItem>
{
    protected override RecordKind<ShoppingItem> Kind => RecordKinds.ShoppingItems;
    protected override string Mine => "amount";
    protected override string MineBefore => "2";
    protected override string Typed => "3";
    protected override string MineChanged => "4";
    protected override JsonNode MineChangedStored => 4;
    protected override string Other => "price";
    protected override string OtherBefore => "10";
    protected override string OtherChanged => "20";
    protected override JsonNode OtherChangedStored => 20;

    protected override async Task<(Guid, IRenderedComponent<IComponent>)> OpenFormAsync()
    {
        var item = await SeedAsync(Get<IShoppingItemRepository>(), new ShoppingItem { Text = "Bark", BoughtAt = Clock.GetLocalNow(), Amount = 2, Price = 10 });
        var page = Open<ShoppingListPage>();
        page.WaitForAssertion(() => page.Find("button.shop-edit"));
        page.Find("button.shop-edit").Click();
        page.WaitForAssertion(() => page.Find("dialog input[inputmode=decimal]"));
        return (item.Id, page);
    }

    protected override void Type(IRenderedComponent<IComponent> page, string text) => page.Find("dialog input[inputmode=decimal]").Change(text);

    protected override void Save(IRenderedComponent<IComponent> page) => Button(page, "Save").Click();
}

public class KeepNewerSupplyEntryTests : KeepNewerFormTests<SupplyEntry>
{
    protected override RecordKind<SupplyEntry> Kind => RecordKinds.SupplyEntries;
    protected override string Mine => "amount";
    protected override string MineBefore => "2";
    protected override string Typed => "3";
    protected override string MineChanged => "4";
    protected override JsonNode MineChangedStored => 4;
    protected override string Other => "price";
    protected override string OtherBefore => "10";
    protected override string OtherChanged => "20";
    protected override JsonNode OtherChangedStored => 20;

    protected override async Task<(Guid, IRenderedComponent<IComponent>)> OpenFormAsync()
    {
        var supply = await SeedAsync(Get<ISupplyRepository>(), new Supply { Name = "Bark", Kind = SupplyKind.Mixing });
        await SeedAsync(Get<ISupplyEntryRepository>(), new SupplyEntry { SupplyId = supply.Id, Kind = SupplyEntryKind.Out, At = Clock.GetLocalNow().AddDays(-1) });
        var entry = await SeedAsync(Get<ISupplyEntryRepository>(),
            new SupplyEntry { SupplyId = supply.Id, Kind = SupplyEntryKind.Bought, At = Clock.GetLocalNow(), Amount = 2, Price = 10 });
        var page = Open<ShoppingListPage>();
        page.WaitForAssertion(() => page.Find("button.shop-edit"));
        page.Find("button.shop-edit").Click();
        page.WaitForAssertion(() => page.Find("dialog input[inputmode=decimal]"));
        return (entry.Id, page);
    }

    protected override void Type(IRenderedComponent<IComponent> page, string text) => page.Find("dialog input[inputmode=decimal]").Change(text);

    protected override void Save(IRenderedComponent<IComponent> page) => Button(page, "Save").Click();
}

// The sheets, which the page around them closes

public abstract class KeepNewerSheetTests<T> : KeepNewerFormTests<T> where T : Stikling.Core.Models.Entity
{
    protected int Done { get; private set; }

    protected EventCallback WhenDone => EventCallback.Factory.Create(this, () => Done++);

    protected override void AssertClosed(IRenderedComponent<IComponent> page) => Assert.Equal(1, Done);

    protected override void Save(IRenderedComponent<IComponent> page) => Button(page, "Save").Click();
}

public class KeepNewerGrowLightTests : KeepNewerSheetTests<GrowLight>
{
    [Fact]
    public async Task Changing_a_lamp_note_does_not_trim_its_untouched_stored_name()
    {
        var lamp = await SeedAsync(Get<IGrowLightRepository>(), new GrowLight { Name = "  Kitchen  ", Notes = "old" });
        var page = Render<GrowLightSheet>(p => p.Add(x => x.Light, lamp).Add(x => x.Open, true).Add(x => x.OnSaved, WhenDone));
        page.Find("textarea").Input("new");
        Save(page);
        Assert.Equal(1, Done);
        Assert.Equal("  Kitchen  ", Stored.Text(Kind, lamp.Id, "name"));
    }

    [Theory]
    [InlineData("7,5", true)]
    [InlineData("7,5,,", false)]
    [InlineData("-", false)]
    public async Task Hours_are_read_with_either_decimal_separator_and_bad_input_does_not_clear_them(string typed, bool valid)
    {
        var lamp = await SeedAsync(Get<IGrowLightRepository>(), new GrowLight { Name = "Kitchen", HoursPerDay = 9 });
        var page = Render<GrowLightSheet>(p => p.Add(x => x.Light, lamp).Add(x => x.Open, true).Add(x => x.OnSaved, WhenDone));
        page.Find("input[id^=lamp-hours]").Input(typed);
        Save(page);
        Assert.Equal(valid ? 1 : 0, Done);
        Assert.Equal(valid ? 7.5m : 9m, Stored.Record(Kind, lamp.Id)["hoursPerDay"]!.GetValue<decimal>());
        if (!valid)
            Assert.NotEmpty(page.FindAll("[role=alert]"));
    }

    protected override RecordKind<GrowLight> Kind => RecordKinds.GrowLights;
    protected override string Mine => "name";
    protected override string Other => "notes";

    protected override async Task<(Guid, IRenderedComponent<IComponent>)> OpenFormAsync()
    {
        var light = await SeedAsync(Get<IGrowLightRepository>(), new GrowLight { Name = "Before", Notes = "Before" });
        var page = Render<GrowLightSheet>(p => p.Add(x => x.Light, light).Add(x => x.Open, true).Add(x => x.OnSaved, WhenDone));
        page.WaitForAssertion(() => Assert.Equal("Before", page.Find("input[type=text]").GetAttribute("value")));
        return (light.Id, page);
    }

    protected override void Type(IRenderedComponent<IComponent> page, string text) => page.Find("input[type=text]").Input(text);
}

public class KeepNewerReadingTests : KeepNewerSheetTests<PlaceReading>
{
    protected override RecordKind<PlaceReading> Kind => RecordKinds.PlaceReadings;
    protected override string Mine => "notes";
    protected override string Other => "window";

    protected override async Task<(Guid, IRenderedComponent<IComponent>)> OpenFormAsync()
    {
        var place = new Place { Name = "Kitchen" };
        await Get<IPlaceRepository>().SaveAsync(place);
        var reading = await SeedAsync(Get<IPlaceReadingRepository>(),
            new PlaceReading { PlaceId = place.Id, Day = Today, Lux = 5000, TemperatureC = 21.37m, Notes = "Before", Window = "Before" });
        var page = Render<ReadingSheet>(p => p.Add(x => x.Reading, reading).Add(x => x.PlaceId, place.Id).Add(x => x.PlaceName, "Kitchen")
            .Add(x => x.Open, true).Add(x => x.OnSaved, WhenDone));
        page.WaitForAssertion(() => page.Find("textarea"));
        return (reading.Id, page);
    }

    protected override void Type(IRenderedComponent<IComponent> page, string text) => page.Find("textarea").Input(text);

    [Theory]
    [InlineData(false)]
    [InlineData(true)]
    public async Task Changing_only_the_note_preserves_precise_measurements(bool synced)
    {
        var (id, page) = await OpenFormAsync();
        if (synced)
        {
            Stored.ChangeElsewhere(Kind, id, "temperatureC", 18.375m);
            Stored.ChangeElsewhere(Kind, id, "window", "  East  ");
        }
        Type(page, "New note");
        Save(page);
        page.WaitForAssertion(() => AssertClosed(page));
        Assert.Equal(synced ? 18.375m : 21.37m, Stored.Record(Kind, id)["temperatureC"]!.GetValue<decimal>());
        Assert.Equal(synced ? "  East  " : "Before", Stored.Text(Kind, id, "window"));
    }

    [Theory]
    [InlineData("7,5", "7.5")]
    [InlineData("7.5", "7.5")]
    [InlineData("", null)]
    [InlineData("7,5,,", "invalid")]
    [InlineData("-", "invalid")]
    public async Task Typed_temperature_never_confuses_unreadable_with_empty(string typed, string? expected)
    {
        var (id, page) = await OpenFormAsync();
        page.Find("input[id^=reading-temp]").Input(typed);
        Type(page, "Updated");
        Save(page);
        if (expected == "invalid")
        {
            Assert.Equal(0, Done);
            Assert.Equal("Before", Stored.Text(Kind, id, "notes"));
            Assert.NotEmpty(page.FindAll("[role=alert]"));
        }
        else
        {
            page.WaitForAssertion(() => AssertClosed(page));
            Assert.Equal(expected, Stored.Text(Kind, id, "temperatureC"));
        }
    }
}

public class KeepNewerLeafTests : KeepNewerSheetTests<Leaf>
{
    protected override RecordKind<Leaf> Kind => RecordKinds.Leaves;
    protected override string Mine => "note";
    protected override string Other => "on";
    protected override string OtherBefore => "2026-06-10";
    protected override string OtherChanged => "2026-06-08";

    protected override async Task<(Guid, IRenderedComponent<IComponent>)> OpenFormAsync()
    {
        var plant = await SeedAsync(Get<IPlantRepository>(), new Plant { Nickname = "Plant" });
        var leaf = await SeedAsync(Get<ILeafRepository>(),
            new Leaf { SubjectId = plant.Id, On = new(2026, 6, 10), Rating = Variegation.Medium, Note = "Before" });
        var page = Render<LeafSheet>(p => p.Add(x => x.Leaf, leaf).Add(x => x.SubjectType, SubjectType.Plant).Add(x => x.SubjectId, plant.Id)
            .Add(x => x.OnSaved, WhenDone));
        page.WaitForAssertion(() => page.Find("textarea"));
        return (leaf.Id, page);
    }

    protected override void Type(IRenderedComponent<IComponent> page, string text) => page.Find("textarea").Input(text);
}

public class KeepNewerCareEntryTests : KeepNewerSheetTests<CareLog>
{
    protected override RecordKind<CareLog> Kind => RecordKinds.CareLogs;
    protected override string Mine => "notes";
    protected override string Other => "moisture";
    protected override string OtherBefore => "3";
    protected override string OtherChanged => "6";
    protected override JsonNode OtherChangedStored => 6;

    protected override async Task<(Guid, IRenderedComponent<IComponent>)> OpenFormAsync()
    {
        var entry = await SeedAsync(Get<ICareLogRepository>(),
            new CareLog { PlantId = Guid.NewGuid(), Kind = CareKind.MoistureReading, OccurredOn = Today, Moisture = 3, Notes = "Before" });
        var page = Render<CareEntryEditor>(p => p.Add(x => x.Entry, entry).Add(x => x.OnDone, WhenDone).AddCascadingValue(Editor));
        page.WaitForAssertion(() => page.Find("#care-edit-notes"));
        return (entry.Id, page);
    }

    protected override void Type(IRenderedComponent<IComponent> page, string text) => page.Find("#care-edit-notes").Input(text);
}

public class KeepNewerProblemTests : KeepNewerSheetTests<Problem>
{
    protected override RecordKind<Problem> Kind => RecordKinds.Problems;
    protected override string Mine => "note";
    protected override string Other => "startedOn";
    protected override string OtherBefore => "2026-06-10";
    protected override string OtherChanged => "2026-06-08";

    protected override async Task<(Guid, IRenderedComponent<IComponent>)> OpenFormAsync()
    {
        var plant = await SeedAsync(Get<IPlantRepository>(), new Plant { Nickname = "Plant" });
        var problem = await Get<ProblemService>().OpenAsync(plant, new Problem { StartedOn = new(2026, 6, 10), Signs = ["Spots"], Note = "Before" }, []);
        var page = Render<ProblemSheet>(p => p.Add(x => x.Plant, plant).Add(x => x.Problem, problem).Add(x => x.Mode, ProblemSheetMode.Open)
            .Add(x => x.OnSaved, WhenDone));
        page.WaitForAssertion(() => page.Find("textarea"));
        return (problem.Id, page);
    }

    protected override void Type(IRenderedComponent<IComponent> page, string text) => page.Find("textarea").Input(text);

    [Fact]
    public async Task The_line_in_the_history_says_what_was_stored()
    {
        var (_, page) = await OpenFormAsync();
        Type(page, Typed);
        Save(page);

        page.WaitForAssertion(() => Assert.Contains(Typed, Assert.Single(Stored.All(RecordKinds.Timeline))["text"]!.ToString()));
    }
}

public class KeepNewerProblemUpdateTests : KeepNewerSheetTests<ProblemUpdate>
{
    protected override RecordKind<ProblemUpdate> Kind => RecordKinds.ProblemUpdates;
    protected override string Mine => "note";
    protected override string Other => "occurredOn";
    protected override string OtherBefore => "2026-06-12";
    protected override string OtherChanged => "2026-06-11";

    protected override async Task<(Guid, IRenderedComponent<IComponent>)> OpenFormAsync()
    {
        var plant = await SeedAsync(Get<IPlantRepository>(), new Plant { Nickname = "Plant" });
        var problem = await Get<ProblemService>().OpenAsync(plant, new Problem { StartedOn = new(2026, 6, 10), Signs = ["Spots"] }, []);
        var update = await Get<ProblemService>().AddUpdateAsync(problem,
            new ProblemUpdate { OccurredOn = new(2026, 6, 12), Trend = ProblemTrend.Same, Note = "Before" }, []);
        var page = Render<ProblemSheet>(p => p.Add(x => x.Plant, plant).Add(x => x.Problem, problem).Add(x => x.Existing, update)
            .Add(x => x.Mode, ProblemSheetMode.Update).Add(x => x.OnSaved, WhenDone));
        page.WaitForAssertion(() => page.Find("textarea"));
        return (update.Id, page);
    }

    protected override void Type(IRenderedComponent<IComponent> page, string text) => page.Find("textarea").Input(text);
}

// The pages that show the record with the form on them

public class KeepNewerSellerTests : KeepNewerFormTests<Seller>
{
    protected override RecordKind<Seller> Kind => RecordKinds.Sellers;
    protected override string Mine => "name";
    protected override string Other => "notes";

    protected override async Task<(Guid, IRenderedComponent<IComponent>)> OpenFormAsync()
    {
        var seller = new Seller { Name = "Before", Notes = "Before" };
        await Get<ISellerRepository>().SaveAsync(seller);
        var page = Render<SellerPage>(p => p.Add(x => x.Id, seller.Id).AddCascadingValue(Editor));
        page.WaitForAssertion(() => page.Find("#seller-name"));
        return (seller.Id, page);
    }

    protected override void Type(IRenderedComponent<IComponent> page, string text) => page.Find("#seller-name").Input(text);

    protected override void Save(IRenderedComponent<IComponent> page) => Button(page, "Save changes").Click();

    [Fact]
    public async Task A_seller_merged_elsewhere_stays_merged_and_what_was_typed_goes_to_the_other_one()
    {
        var (id, page) = await OpenFormAsync();
        page.Find("#seller-notes").Change(Typed);
        var other = new Seller { Name = "The other one" };
        await Get<ISellerRepository>().SaveAsync(other);
        Stored.DeleteElsewhere(Kind, id);
        Stored.ChangeElsewhere(Kind, id, "mergedIntoId", other.Id.ToString());

        Save(page);

        page.WaitForAssertion(() => Assert.Equal(Typed, Stored.Text(Kind, other.Id, "notes")));
        Assert.Equal("The other one", Stored.Text(Kind, other.Id, "name"));
        Assert.NotNull(Stored.Record(Kind, id)["deletedAt"]);
        Assert.Equal("Before", Stored.Text(Kind, id, "notes"));
    }
}

public class KeepNewerRoomNoteTests : KeepNewerFormTests<Place>
{
    protected override RecordKind<Place> Kind => RecordKinds.Places;
    protected override string Mine => "notes";
    protected override string Other => "name";

    protected override async Task<(Guid, IRenderedComponent<IComponent>)> OpenFormAsync()
    {
        var place = new Place { Name = "Before", Notes = "Before" };
        await Get<IPlaceRepository>().SaveAsync(place);
        var page = Render<RoomPage>(p => p.Add(x => x.Id, place.Id).AddCascadingValue(Editor));
        page.WaitForAssertion(() => page.Find("#room-about button.room-edit"));
        page.Find("#room-about button.room-edit").Click();
        page.WaitForAssertion(() => page.Find("#room-about textarea"));
        return (place.Id, page);
    }

    protected override void Type(IRenderedComponent<IComponent> page, string text) => page.Find("#room-about textarea").Input(text);

    protected override void Save(IRenderedComponent<IComponent> page) => page.Find("#room-about .add-actions .btn-primary").Click();

    [Fact]
    public async Task A_room_merged_elsewhere_stays_merged_and_the_note_goes_to_the_other_one()
    {
        var (id, page) = await OpenFormAsync();
        Type(page, Typed);
        var other = new Place { Name = "The other one" };
        await Get<IPlaceRepository>().SaveAsync(other);
        Stored.DeleteElsewhere(Kind, id);
        Stored.ChangeElsewhere(Kind, id, "mergedIntoId", other.Id.ToString());

        Save(page);

        page.WaitForAssertion(() => Assert.Equal(Typed, Stored.Text(Kind, other.Id, "notes")));
        Assert.Equal("The other one", Stored.Text(Kind, other.Id, "name"));
        Assert.NotNull(Stored.Record(Kind, id)["deletedAt"]);
    }
}

public class KeepNewerRoomNameTests : KeepNewerFormTests<Place>
{
    protected override RecordKind<Place> Kind => RecordKinds.Places;
    protected override string Mine => "name";
    protected override string Other => "notes";

    protected override async Task<(Guid, IRenderedComponent<IComponent>)> OpenFormAsync()
    {
        var place = new Place { Name = "Before", Notes = "Before" };
        await Get<IPlaceRepository>().SaveAsync(place);
        var page = Render<RoomPage>(p => p.Add(x => x.Id, place.Id).AddCascadingValue(Editor));
        page.WaitForAssertion(() => page.Find("button.room-head-more"));
        page.Find("button.room-head-more").Click();
        page.WaitForAssertion(() => page.Find("dialog button.sheet-action"));
        page.FindAll("dialog button.sheet-action").First(b => b.TextContent.Contains("Rename", StringComparison.Ordinal)).Click();
        page.WaitForAssertion(() => page.Find(".room-rename input"));
        return (place.Id, page);
    }

    protected override void Type(IRenderedComponent<IComponent> page, string text) => page.Find(".room-rename input").Input(text);

    protected override void Save(IRenderedComponent<IComponent> page) => page.Find(".room-rename .btn-primary").Click();
}

/// <summary>The sheet saves each choice as it is made, so only its texts can have something to ask.</summary>
public class KeepNewerSitterSheetTests : KeepNewerTestSupport
{
    private static readonly RecordKind<SitterSheet> Kind = RecordKinds.SitterSheets;

    private async Task<IRenderedComponent<SitterSheetPage>> OpenAsync()
    {
        await SeedAsync(Get<ISitterSheetRepository>(), new SitterSheet { Id = SitterSheet.SheetId, GeneralNote = "Before", HasMeter = true, MeterWhere = "Before" });
        var page = Open<SitterSheetPage>();
        page.WaitForAssertion(() => page.Find("#general-note"));
        return page;
    }

    [Fact]
    public async Task A_choice_keeps_the_note_written_elsewhere()
    {
        var page = await OpenAsync();
        Stored.ChangeElsewhere(Kind, SitterSheet.SheetId, "generalNote", "From the other device");

        page.Find("#visits").Change("Weekly");

        page.WaitForAssertion(() => Assert.NotEqual("TwiceAWeek", Stored.Text(Kind, SitterSheet.SheetId, "visits")));
        Assert.Equal("From the other device", Stored.Text(Kind, SitterSheet.SheetId, "generalNote"));
        Assert.Empty(page.FindAll(".newer-version"));
    }

    [Fact]
    public async Task A_note_keeps_the_other_text_written_elsewhere()
    {
        var page = await OpenAsync();
        Stored.ChangeElsewhere(Kind, SitterSheet.SheetId, "meterWhere", "From the other device");

        page.Find("#general-note").Change("Typed");

        page.WaitForAssertion(() => Assert.Equal("Typed", Stored.Text(Kind, SitterSheet.SheetId, "generalNote")));
        Assert.Equal("From the other device", Stored.Text(Kind, SitterSheet.SheetId, "meterWhere"));
    }

    [Fact]
    public async Task A_note_written_in_both_places_is_asked_about()
    {
        var page = await OpenAsync();
        Stored.ChangeElsewhere(Kind, SitterSheet.SheetId, "generalNote", "From the other device");

        page.Find("#general-note").Change("Typed");

        page.WaitForAssertion(() => page.Find(".newer-version"));
        Assert.Equal("From the other device", Stored.Text(Kind, SitterSheet.SheetId, "generalNote"));
        Assert.Equal("Typed", page.Find("#general-note").GetAttribute("value"));

        page.Find(".newer-version input[value=mine]").Change("mine");
        Button(page, "Save").Click();

        page.WaitForAssertion(() => Assert.Equal("Typed", Stored.Text(Kind, SitterSheet.SheetId, "generalNote")));
    }
}
