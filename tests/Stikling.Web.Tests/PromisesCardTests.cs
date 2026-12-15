using Bunit;

using Microsoft.AspNetCore.Components;

using Microsoft.Extensions.DependencyInjection;

using Stikling.Core.Models;
using Stikling.Core.People;
using Stikling.Core.Promises;
using Stikling.Core.Propagations;
using Stikling.Web.Services;

using SeedLotPage = Stikling.Web.Pages.SeedLotDetail;
using SwapPage = Stikling.Web.Pages.Swap;

namespace Stikling.Web.Tests;

/// <summary>
/// Promised and reserved: the card on a plant, a cutting and a seed lot, and what a promise does to the
/// swap list. Today's line is in <see cref="TodayPromiseTests"/>.
/// </summary>
public class PromisesCardTests : PropagationPageTestSupport
{
    private static readonly MemberAccess Viewer = new(Guid.NewGuid(), CollectionRole.Viewer, ManagesPeople: false, IsOwner: false);

    public PromisesCardTests()
    {
        // The swap page shares its pictures and its text through these two, which never leave the browser in a test
        Services.AddSingleton(new SitterSheetActions(JSInterop.JSRuntime));
        Services.AddSingleton(new SwapCardService(JSInterop.JSRuntime));        // The tile services register the system clock after the fixed one, so the fixed day is put back here
        Services.AddSingleton(Clock);
    }

    /// <summary>The cuttings of the test, with the counts the page reads.</summary>
    private InMemoryPropagations Cuttings => (InMemoryPropagations)PropagationStore;

    /// <summary>Every sheet on the page, open or not, so a question or a switch can be found wherever it is.</summary>
    private static string Sheets(IRenderedComponent<IComponent> page) =>
        string.Join(" ", page.FindAll(".sheet").Select(sheet => sheet.TextContent));

    private async Task<Propagation> AddBatchAsync(int count = 4, PropagationStage stage = PropagationStage.Rooted)
    {
        var propagation = await AddCuttingAsync("Monstera cut", stage);
        propagation.InitialCount = count;
        await PropagationStore.SaveAsync(propagation);
        return propagation;
    }

    private async Task<Promise> AddPromiseAsync(Propagation propagation, string to, int? count = null,
        decimal? price = null, PromiseState state = PromiseState.Reserved, DateOnly? madeOn = null)
    {
        var promise = new Promise
        {
            Of = PromiseOf.Propagation,
            SubjectId = propagation.Id,
            To = to,
            Count = count,
            Price = price,
            State = state,
            MadeOn = madeOn ?? Today
        };
        await PromiseStore.SaveAsync(promise);
        return promise;
    }

    [Fact]
    public async Task A_cutting_with_no_promise_says_so()
    {
        var propagation = await AddBatchAsync();

        var page = PropagationPage(propagation.Id);

        page.WaitForAssertion(() => Assert.Contains("Nothing is promised yet.", page.Find(".promises-card").TextContent));
        Assert.Empty(page.FindAll(".promises li"));
    }

    [Fact]
    public async Task Promising_cuttings_saves_who_how_many_and_the_price()
    {
        var propagation = await AddBatchAsync();
        var page = PropagationPage(propagation.Id);
        page.WaitForAssertion(() => page.Find(".add-promise"));

        page.Find(".add-promise").Click();
        page.Find("#promise-to").Change("  Anna  ");
        page.Find("#promise-count").Change("3");
        page.Find("#promise-price").Change("50");
        page.Find("#promise-note").Change("Before Easter");
        // Reserved is where the form starts, so it is left as it is
        Assert.NotNull(page.Find("#promise-state-reserved").GetAttribute("checked"));
        page.Find("form").Submit();

        page.WaitForAssertion(() => Assert.Single(page.FindAll(".promises li")));
        var saved = Assert.Single(PromiseStore.Records.Values);
        Assert.Equal(PromiseOf.Propagation, saved.Of);
        Assert.Equal(propagation.Id, saved.SubjectId);
        Assert.Equal("Anna", saved.To);
        Assert.Equal(3, saved.Count);
        Assert.Equal(50m, saved.Price);
        Assert.Equal(PromiseState.Reserved, saved.State);
        Assert.Equal("Before Easter", saved.Note);
        Assert.Equal(Today, saved.MadeOn);

        var line = page.Find(".promises li").TextContent;
        Assert.Contains("Anna", line);
        Assert.Contains("3 cuttings", line);
        Assert.Contains("asked 50", line);
        Assert.Contains("Reserved", line);
        Assert.Contains("15 Jun 2026", line);
        Assert.Contains("Before Easter", line);
        // The form closes once it is saved
        Assert.Empty(page.FindAll("#promise-to"));
    }

    [Fact]
    public async Task A_promise_without_who_it_is_for_says_what_is_wrong_and_saves_nothing()
    {
        var propagation = await AddBatchAsync();
        var page = PropagationPage(propagation.Id);
        page.WaitForAssertion(() => page.Find(".add-promise"));

        page.Find(".add-promise").Click();
        page.Find("form").Submit();

        var alert = page.Find("#promise-errors");
        Assert.Equal("alert", alert.GetAttribute("role"));
        Assert.Contains("Write who it is promised to.", alert.TextContent);
        Assert.Empty(PromiseStore.Records);
        // The form stays open, so it can be put right
        Assert.Single(page.FindAll("#promise-to"));
    }

    [Fact]
    public async Task Handing_over_cuttings_takes_them_off_the_batch_and_marks_the_promise_handed_over()
    {
        var propagation = await AddBatchAsync(count: 5);
        var promise = await AddPromiseAsync(propagation, "Anna", count: 2);
        var page = PropagationPage(propagation.Id);
        page.WaitForAssertion(() => page.Find(".hand-over"));

        page.Find(".hand-over").Click();
        var sheets = Sheets(page);
        Assert.Contains("Hand it over to Anna?", sheets);
        Assert.Contains("This uses Gave some away: 2 come off what's left.", sheets);
        // A promise with no price never asks whether they paid
        Assert.Empty(page.FindAll("#promise-paid"));
        page.Find(".sheet .btn-primary").Click();

        page.WaitForAssertion(() => Assert.Equal(PromiseState.HandedOver, PromiseStore.Records[promise.Id].State));
        var saved = Cuttings.Records[propagation.Id];
        Assert.Equal(3, saved.RemainingCount);
        Assert.Equal(2, saved.GivenAwayCount);
    }

    [Fact]
    public async Task A_promise_with_a_price_asks_whether_they_paid_and_puts_it_in_the_history()
    {
        var propagation = await AddBatchAsync(count: 5);
        var promise = await AddPromiseAsync(propagation, "Anna", count: 2, price: 40m);
        var page = PropagationPage(propagation.Id);
        page.WaitForAssertion(() => page.Find(".hand-over"));

        page.Find(".hand-over").Click();
        Assert.Null(page.Find("#promise-paid").GetAttribute("checked"));
        Assert.Contains("They paid 40", Sheets(page));
        page.Find("#promise-paid").Change(true);
        page.Find(".sheet .btn-primary").Click();

        page.WaitForAssertion(() => Assert.Equal(PromiseState.Sold, PromiseStore.Records[promise.Id].State));
        Assert.Equal(3, Cuttings.Records[propagation.Id].RemainingCount);
        // The price goes on the line Gave some away writes, so Money counts it the one way it counts sales
        Assert.Contains(TimelineStore.Entries, entry => entry.Price == 40m && entry.Count == 2);
    }

    [Fact]
    public async Task Handing_over_with_nothing_left_says_so_and_leaves_the_promise_reserved()
    {
        // Everything in the batch was potted up elsewhere, so there is nothing to give
        var propagation = await AddBatchAsync(count: 1);
        propagation.PottedUpCount = 1;
        await PropagationStore.SaveAsync(propagation);
        var promise = await AddPromiseAsync(propagation, "Anna", count: 1);
        var page = PropagationPage(propagation.Id);
        page.WaitForAssertion(() => page.Find(".hand-over"));

        page.Find(".hand-over").Click();
        page.Find(".sheet .btn-primary").Click();

        page.WaitForAssertion(() => Assert.Contains("There is nothing left of it.", page.Find("#promise-hand-over-error").TextContent));
        Assert.Equal(PromiseState.Reserved, PromiseStore.Records[promise.Id].State);
        Assert.Equal(0, Cuttings.Records[propagation.Id].RemainingCount);
    }

    [Fact]
    public async Task Dropping_a_promise_changes_its_state_and_leaves_the_cuttings_alone()
    {
        var propagation = await AddBatchAsync(count: 4);
        var promise = await AddPromiseAsync(propagation, "Anna", count: 2);
        var page = PropagationPage(propagation.Id);
        page.WaitForAssertion(() => page.Find(".drop-promise"));

        page.Find(".drop-promise").Click();

        page.WaitForAssertion(() => Assert.Equal(PromiseState.Dropped, PromiseStore.Records[promise.Id].State));
        Assert.Contains("Dropped", page.Find(".promises li").TextContent);
        Assert.Equal(4, Cuttings.Records[propagation.Id].RemainingCount);
        // A dropped promise is done with, so it can no longer be handed over
        Assert.Empty(page.FindAll(".hand-over"));
    }

    [Fact]
    public async Task Deleting_a_promise_asks_first_and_keeps_the_others()
    {
        var propagation = await AddBatchAsync();
        var keep = await AddPromiseAsync(propagation, "Anna");
        var drop = await AddPromiseAsync(propagation, "Bo");
        var page = PropagationPage(propagation.Id);
        page.WaitForAssertion(() => Assert.Equal(2, page.FindAll(".delete-promise").Count));

        page.Find($"#promise-{drop.Id} .delete-promise").Click();
        Assert.Contains("Delete this promise?", page.Find($"#promise-{drop.Id}").TextContent);
        Assert.Null(PromiseStore.Records[drop.Id].DeletedAt);
        page.Find($"#promise-{drop.Id} .btn-danger").Click();

        page.WaitForAssertion(() => Assert.Single(page.FindAll(".promises li")));
        Assert.NotNull(PromiseStore.Records[drop.Id].DeletedAt);
        Assert.Null(PromiseStore.Records[keep.Id].DeletedAt);
    }

    [Fact]
    public async Task Editing_a_promise_keeps_the_day_it_was_made_on()
    {
        var propagation = await AddBatchAsync();
        var promise = await AddPromiseAsync(propagation, "Anna", madeOn: new DateOnly(2026, 6, 1));
        var page = PropagationPage(propagation.Id);
        page.WaitForAssertion(() => page.Find(".edit-promise"));

        page.Find(".edit-promise").Click();
        Assert.Equal("Anna", page.Find("#promise-to").GetAttribute("value"));
        page.Find("#promise-to").Change("Anna and Bo");
        page.Find("form").Submit();

        page.WaitForAssertion(() => Assert.Contains("Anna and Bo", page.Find(".promises li").TextContent));
        var saved = Assert.Single(PromiseStore.Records.Values);
        Assert.Equal(promise.Id, saved.Id);
        Assert.Equal("Anna and Bo", saved.To);
        // An edit corrects a promise, it doesn't make a new one
        Assert.Equal(new DateOnly(2026, 6, 1), saved.MadeOn);
    }

    [Fact]
    public async Task Someone_who_can_only_read_sees_the_promises_but_cannot_change_them()
    {
        var propagation = await AddBatchAsync(count: 4);
        await AddPromiseAsync(propagation, "Anna", count: 2);

        var page = PropagationPage(propagation.Id, Viewer);

        page.WaitForAssertion(() => Assert.Contains("Anna", page.Find(".promises-card").TextContent));
        Assert.Empty(page.FindAll(".add-promise"));
        Assert.Empty(page.FindAll(".hand-over"));
        Assert.Empty(page.FindAll(".drop-promise"));
        Assert.Empty(page.FindAll(".edit-promise"));
        Assert.Empty(page.FindAll(".delete-promise"));
    }

    [Fact]
    public async Task A_plant_that_is_not_offered_says_nothing_about_promises_until_one_is_made()
    {
        var plant = await AddPlantAsync("Big Monstera");
        var page = PlantPage(plant.Id);
        page.WaitForAssertion(() => Assert.Empty(page.FindAll(".promises-card")));

        plant.Spare = SpareMark.UpForSwap;
        await PlantStore.SaveAsync(plant);
        page = PlantPage(plant.Id);

        page.WaitForAssertion(() => page.Find(".add-promise"));
        page.Find(".add-promise").Click();
        // A whole plant is one thing, so it is not asked how many
        Assert.Empty(page.FindAll("#promise-count"));
        page.Find("#promise-to").Change("Anna");
        page.Find("form").Submit();

        page.WaitForAssertion(() => Assert.Single(page.FindAll(".promises li")));
        var saved = Assert.Single(PromiseStore.Records.Values);
        Assert.Equal(PromiseOf.Plant, saved.Of);
        Assert.Equal(plant.Id, saved.SubjectId);
        Assert.Null(saved.Count);
    }

    [Fact]
    public async Task Handing_over_a_whole_plant_marks_it_given_away_to_who_took_it()
    {
        var plant = await AddPlantAsync("Big Monstera");
        plant.Spare = SpareMark.UpForSwap;
        await PlantStore.SaveAsync(plant);
        var promise = new Promise
        {
            Of = PromiseOf.Plant,
            SubjectId = plant.Id,
            To = "Anna",
            State = PromiseState.Reserved,
            MadeOn = Today
        };
        await PromiseStore.SaveAsync(promise);
        var page = PlantPage(plant.Id);
        page.WaitForAssertion(() => page.Find(".hand-over"));

        page.Find(".hand-over").Click();
        Assert.Contains("The plant is marked given away or sold to Anna.", Sheets(page));
        page.Find(".sheet .btn-primary").Click();

        page.WaitForAssertion(() => Assert.Equal(PromiseState.HandedOver, PromiseStore.Records[promise.Id].State));
        var saved = PlantStore.Plants[plant.Id];
        Assert.Equal(PlantStatus.GivenAway, saved.Status);
        Assert.Equal("Anna", saved.LeftTo);
        Assert.Equal(Today, saved.StatusSince);
    }

    [Fact]
    public async Task The_swapping_row_of_a_plant_opens_the_form()
    {
        var plant = await AddPlantAsync("Big Monstera");
        var page = PlantPage(plant.Id);
        page.WaitForAssertion(() => page.Find(".dock-more"));

        page.Find(".dock-more").Click();
        page.FindAll(".sheet-action").First(row => row.TextContent.Contains("Crossing and swapping")).Click();
        page.WaitForAssertion(() => page.FindAll(".sheet-action").Any(row => row.TextContent.Contains("For swap")));
        page.FindAll(".sheet-action").First(row => row.TextContent.Contains("For swap")).Click();
        page.WaitForAssertion(() => page.Find(".promise-row"));
        page.Find(".promise-row").Click();

        page.WaitForAssertion(() => page.Find("#promise-to"));
        page.Find("#promise-to").Change("Anna");
        page.Find("form").Submit();

        page.WaitForAssertion(() => Assert.Single(PromiseStore.Records));
        // The card shows up on a plant that had nothing to say about promises before
        Assert.Single(page.FindAll(".promises li"));
    }

    [Fact]
    public async Task A_seed_lot_is_promised_and_can_be_owed_back()
    {
        var lot = new SeedLot { Source = "Seed swap", Genus = "Capsicum", Amount = 40 };
        await SeedLotStore.SaveAsync(lot);
        var page = Render<SeedLotPage>(parameters =>
        {
            parameters.Add(p => p.Id, lot.Id);
            parameters.AddCascadingValue(Editor);
        });

        page.WaitForAssertion(() => page.Find(".add-promise"));
        page.Find(".add-promise").Click();
        page.Find("#promise-to").Change("Anna");
        page.Find("#promise-count").Change("10");
        page.Find("#promise-state-owedback").Change(true);
        page.Find("form").Submit();

        page.WaitForAssertion(() => Assert.Single(PromiseStore.Records));
        var saved = Assert.Single(PromiseStore.Records.Values);
        Assert.Equal(PromiseOf.SeedLot, saved.Of);
        Assert.Equal(10, saved.Count);
        Assert.Equal(PromiseState.OwedBack, saved.State);
        Assert.Contains("10 seeds", page.Find(".promises li").TextContent);
        Assert.Contains("Owed back", page.Find(".promises li").TextContent);
    }

    [Fact]
    public async Task The_swap_page_says_who_a_cutting_is_reserved_for_and_shows_what_is_left()
    {
        var reserved = await AddCuttingAsync("Monstera cut", PropagationStage.Rooted);
        reserved.InitialCount = 4;
        reserved.SpareCount = 4;
        await PropagationStore.SaveAsync(reserved);
        await AddPromiseAsync(reserved, "Anna", count: 3);

        var all = await AddCuttingAsync("Pothos cut", PropagationStage.Rooted);
        all.InitialCount = 2;
        all.SpareCount = 2;
        await PropagationStore.SaveAsync(all);
        await AddPromiseAsync(all, "Bo", count: 2);

        var page = Render<SwapPage>();

        page.WaitForAssertion(() => Assert.Equal(2, page.FindAll(".swap-list .item-card").Count));
        var monstera = page.FindAll(".swap-list .item-card").First(card => card.TextContent.Contains("Monstera"));
        Assert.Contains("Reserved for Anna", monstera.TextContent);
        // Three of the four are held back, so one is left to offer
        Assert.Equal("1", monstera.QuerySelector(".item-thumb b")!.TextContent);
        // A line with nothing left stays, so who it is for can be seen
        Assert.Equal("All reserved", page.Find(".all-reserved").TextContent.Trim());
    }

    [Fact]
    public async Task The_shared_swap_text_says_who_it_is_reserved_for_only_when_that_is_switched_on()
    {
        var propagation = await AddCuttingAsync("Monstera cut", PropagationStage.Rooted);
        propagation.InitialCount = 4;
        propagation.SpareCount = 4;
        await PropagationStore.SaveAsync(propagation);
        await AddPromiseAsync(propagation, "Anna", count: 3, price: 50m);

        var page = Render<SwapPage>();
        page.WaitForAssertion(() => page.Find(".swap-share"));

        page.Find(".swap-share").Click();
        page.FindAll(".swap-tabs input").First(input => input.Id == "swap-tab-text").Change(true);

        page.WaitForAssertion(() => page.Find("#swap-details"));
        Assert.DoesNotContain("Anna", page.Find(".swap-preview").TextContent);
        page.Find("#swap-details").Change(true);

        page.WaitForAssertion(() => Assert.Contains("Anna", page.Find(".swap-preview").TextContent));
        Assert.Contains("reserved for Anna (50)", page.Find(".swap-preview").TextContent);

        // Opening the sheet again starts with the switch off, so names and prices are never shared by accident
        page.Find(".swap-share").Click();
        page.WaitForAssertion(() => Assert.Null(page.Find("#swap-details").GetAttribute("checked")));
        Assert.DoesNotContain("Anna", page.Find(".swap-preview").TextContent);
        Assert.DoesNotContain("50", page.Find(".swap-preview").TextContent);
    }

    [Fact]
    public async Task Reserving_more_than_is_left_after_someone_else_says_so_and_saves_nothing()
    {
        var propagation = await AddBatchAsync(count: 4);
        await AddPromiseAsync(propagation, "Anna", count: 3);
        var page = PropagationPage(propagation.Id);
        page.WaitForAssertion(() => page.Find(".add-promise"));

        page.Find(".add-promise").Click();
        page.Find("#promise-to").Change("Bo");
        page.Find("#promise-count").Change("2");
        page.Find("form").Submit();

        page.WaitForAssertion(() => Assert.Contains("Only 1 is left that isn't reserved for someone else.", page.Find("#promise-errors").TextContent));
        Assert.Single(PromiseStore.Records.Values);
        Assert.Single(page.FindAll("#promise-to"));
    }

    [Theory]
    [InlineData(PromiseState.HandedOver)]
    [InlineData(PromiseState.Sold)]
    [InlineData(PromiseState.Dropped)]
    public async Task A_settled_promise_can_be_deleted_but_not_edited(PromiseState state)
    {
        var propagation = await AddBatchAsync(count: 4);
        await AddPromiseAsync(propagation, "Anna", count: 1, state: state);
        var page = PropagationPage(propagation.Id);
        page.WaitForAssertion(() => page.Find(".promises li"));

        Assert.Empty(page.FindAll(".edit-promise"));
        Assert.Empty(page.FindAll(".hand-over"));
        Assert.Single(page.FindAll(".delete-promise"));
    }

    [Fact]
    public async Task A_handover_that_fails_after_the_promise_is_kept_says_so_on_the_card()
    {
        var propagation = await AddBatchAsync(count: 4);
        var promise = await AddPromiseAsync(propagation, "Anna", count: 2);
        var page = PropagationPage(propagation.Id);
        page.WaitForAssertion(() => page.Find(".hand-over"));

        page.Find(".hand-over").Click();
        // Writing the batch fails, so only the promise is saved
        Cuttings.FailNextSaveWith = "The disk is full";
        page.Find(".sheet .btn-primary").Click();

        page.WaitForAssertion(() => Assert.Contains(
            "The promise to Anna is marked handed over, but the cutting or the plant wasn't changed.",
            page.Find("#promise-warning").TextContent));
        Assert.Equal(PromiseState.HandedOver, PromiseStore.Records[promise.Id].State);
        Assert.Equal(4, Cuttings.Records[propagation.Id].RemainingCount);
        // Handed over now, so it can't be handed over a second time
        Assert.Empty(page.FindAll(".hand-over"));
        Assert.Empty(page.FindAll("#promise-hand-over-error"));
    }
}
