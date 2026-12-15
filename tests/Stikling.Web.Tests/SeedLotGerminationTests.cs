using Bunit;
using Microsoft.Extensions.DependencyInjection;
using Stikling.Core.Crosses;
using Stikling.Core.Models;
using Stikling.Core.People;
using Stikling.Web.Components;
using SeedLotPage = Stikling.Web.Pages.SeedLotDetail;

namespace Stikling.Web.Tests;

/// <summary>Germination tests on a seed lot's page and on its card in a list.</summary>
public class SeedLotGerminationTests : PropagationPageTestSupport
{
    private static readonly MemberAccess Viewer = new(Guid.NewGuid(), CollectionRole.Viewer, ManagesPeople: false, IsOwner: false);

    // The tile services register the system clock after the test's fixed one, so the fixed day is put back
    // here: the form's default day and the check for a day that hasn't come both read it
    public SeedLotGerminationTests() => Services.AddSingleton(Clock);

    private async Task<SeedLot> AddLotAsync()
    {
        var lot = new SeedLot { Source = "Seed swap", Genus = "Capsicum", SowBy = new DateOnly(2027, 3, 1), Amount = 40 };
        await SeedLotStore.SaveAsync(lot);
        return lot;
    }

    private async Task<GerminationTest> AddTestAsync(SeedLot lot, DateOnly on, int sown, int up, string? note = null)
    {
        var test = new GerminationTest { SeedLotId = lot.Id, TestedOn = on, Sown = sown, CameUp = up, Note = note };
        await GerminationTestStore.SaveAsync(test);
        return test;
    }

    private IRenderedComponent<SeedLotPage> LotPage(Guid id, MemberAccess? access = null) =>
        Render<SeedLotPage>(parameters =>
        {
            parameters.Add(page => page.Id, id);
            parameters.AddCascadingValue(access ?? Editor);
        });

    [Fact]
    public async Task A_lot_with_no_tests_says_what_a_test_is_and_shows_no_result()
    {
        var lot = await AddLotAsync();

        var page = LotPage(lot.Id);

        page.WaitForAssertion(() => Assert.Contains("No germination tests yet.", page.Find("#lot-tests").TextContent));
        Assert.Empty(page.FindAll(".germination-summary"));
        Assert.Empty(page.FindAll(".germination-tests li"));
    }

    [Fact]
    public async Task Logging_a_test_saves_a_new_record_and_shows_it_on_the_lot()
    {
        var lot = await AddLotAsync();
        var page = LotPage(lot.Id);
        page.WaitForAssertion(() => page.Find(".add-test"));

        page.Find(".add-test").Click();
        Assert.Equal(Today.ToString("yyyy-MM-dd"), page.Find("#test-on").GetAttribute("value"));
        page.Find("#test-sown").Change("25");
        page.Find("#test-up").Change("12");
        page.Find("#test-note").Change("  On kitchen paper  ");
        page.Find("form.germination-form").Submit();

        page.WaitForAssertion(() => Assert.Single(page.FindAll(".germination-tests li")));
        var saved = Assert.Single(GerminationTestStore.Tests.Values);
        Assert.Equal(lot.Id, saved.SeedLotId);
        Assert.Equal(Today, saved.TestedOn);
        Assert.Equal(25, saved.Sown);
        Assert.Equal(12, saved.CameUp);
        Assert.Equal("On kitchen paper", saved.Note);
        Assert.Contains("12 of 25 came up (48%)", page.Find(".germination-tests").TextContent);
        Assert.Contains("On kitchen paper", page.Find(".germination-tests").TextContent);
        Assert.Equal("48% on 15 Jun 2026", page.Find(".germination-summary").TextContent.Trim());
        // The form closes once it is saved
        Assert.Empty(page.FindAll("form.germination-form"));
        // The lot itself is left as it was
        Assert.Equal(new DateOnly(2027, 3, 1), lot.SowBy);
        Assert.Equal(40, lot.Amount);
    }

    [Fact]
    public async Task A_retest_adds_a_line_and_leaves_the_earlier_test_alone()
    {
        var lot = await AddLotAsync();
        var first = await AddTestAsync(lot, new DateOnly(2024, 4, 1), 50, 31);
        var page = LotPage(lot.Id);
        page.WaitForAssertion(() => page.Find(".add-test"));

        page.Find(".add-test").Click();
        page.Find("#test-sown").Change("25");
        page.Find("#test-up").Change("12");
        page.Find("form.germination-form").Submit();

        page.WaitForAssertion(() => Assert.Equal(2, page.FindAll(".germination-tests li").Count));
        Assert.Equal(2, GerminationTestStore.Tests.Count);
        Assert.Equal(31, GerminationTestStore.Tests[first.Id].CameUp);
        Assert.Equal(50, GerminationTestStore.Tests[first.Id].Sown);
    }

    [Fact]
    public async Task A_test_that_does_not_add_up_shows_what_is_wrong_and_saves_nothing()
    {
        var lot = await AddLotAsync();
        var page = LotPage(lot.Id);
        page.WaitForAssertion(() => page.Find(".add-test"));

        page.Find(".add-test").Click();
        page.Find("#test-sown").Change("5");
        page.Find("#test-up").Change("8");
        page.Find("form.germination-form").Submit();

        var alert = page.Find("#test-errors");
        Assert.Equal("alert", alert.GetAttribute("role"));
        Assert.Contains("The seeds that came up can be from none up to the number sown.", alert.TextContent);
        Assert.Empty(GerminationTestStore.Tests);
        // The form stays open with what was typed, so it can be put right
        Assert.Equal("5", page.Find("#test-sown").GetAttribute("value"));
    }

    [Fact]
    public async Task An_empty_form_asks_for_the_seeds_sown_and_how_many_came_up()
    {
        var lot = await AddLotAsync();
        var page = LotPage(lot.Id);
        page.WaitForAssertion(() => page.Find(".add-test"));

        page.Find(".add-test").Click();
        page.Find("form.germination-form").Submit();

        var alert = page.Find("#test-errors").TextContent;
        Assert.Contains("Sow at least one seed for the test.", alert);
        Assert.Contains("The seeds that came up can be from none up to the number sown.", alert);
        Assert.Empty(GerminationTestStore.Tests);
    }

    [Fact]
    public async Task A_test_from_a_day_that_has_not_come_is_refused()
    {
        var lot = await AddLotAsync();
        var page = LotPage(lot.Id);
        page.WaitForAssertion(() => page.Find(".add-test"));

        page.Find(".add-test").Click();
        page.Find("#test-on").Change(Today.AddDays(2).ToString("yyyy-MM-dd"));
        page.Find("#test-sown").Change("10");
        page.Find("#test-up").Change("4");
        page.Find("form.germination-form").Submit();

        Assert.Contains("That day hasn't come yet.", page.Find("#test-errors").TextContent);
        Assert.Empty(GerminationTestStore.Tests);
    }

    [Fact]
    public async Task Several_tests_show_newest_first_with_their_dates()
    {
        var lot = await AddLotAsync();
        await AddTestAsync(lot, new DateOnly(2024, 4, 12), 50, 31, "Damp paper");
        await AddTestAsync(lot, new DateOnly(2026, 3, 3), 25, 12);

        var page = LotPage(lot.Id);

        page.WaitForAssertion(() => Assert.Equal(2, page.FindAll(".germination-tests li").Count));
        var rows = page.FindAll(".germination-tests li");
        Assert.Contains("12 of 25 came up (48%)", rows[0].TextContent);
        Assert.Contains("3 Mar 2026", rows[0].TextContent);
        Assert.Contains("31 of 50 came up (62%)", rows[1].TextContent);
        Assert.Contains("12 Apr 2024", rows[1].TextContent);
        Assert.Contains("Damp paper", rows[1].TextContent);
        Assert.Equal("48% on 3 Mar 2026, 62% on 12 Apr 2024", page.Find(".germination-summary").TextContent.Trim());
    }

    [Fact]
    public async Task Deleting_a_test_asks_first_and_keeps_the_others()
    {
        var lot = await AddLotAsync();
        var keep = await AddTestAsync(lot, new DateOnly(2024, 4, 12), 50, 31);
        var drop = await AddTestAsync(lot, new DateOnly(2026, 3, 3), 25, 12);
        var page = LotPage(lot.Id);
        page.WaitForAssertion(() => Assert.Equal(2, page.FindAll(".delete-test").Count));

        page.Find($"#test-{drop.Id} .delete-test").Click();
        Assert.Contains("Delete this test?", page.Find($"#test-{drop.Id}").TextContent);
        Assert.Null(GerminationTestStore.Tests[drop.Id].DeletedAt);
        page.Find($"#test-{drop.Id} .btn-danger").Click();

        page.WaitForAssertion(() => Assert.Single(page.FindAll(".germination-tests li")));
        Assert.NotNull(GerminationTestStore.Tests[drop.Id].DeletedAt);
        Assert.Null(GerminationTestStore.Tests[keep.Id].DeletedAt);
        Assert.Equal("62% on 12 Apr 2024", page.Find(".germination-summary").TextContent.Trim());
    }

    [Fact]
    public async Task A_save_that_fails_says_so_and_keeps_what_was_typed()
    {
        var lot = await AddLotAsync();
        var page = LotPage(lot.Id);
        page.WaitForAssertion(() => page.Find(".add-test"));
        GerminationTestStore.FailNextWith = "Storage is full";

        page.Find(".add-test").Click();
        page.Find("#test-sown").Change("25");
        page.Find("#test-up").Change("12");
        page.Find("form.germination-form").Submit();

        page.WaitForAssertion(() => Assert.Contains("Could not save: Storage is full", page.Find("#test-errors").TextContent));
        Assert.Empty(GerminationTestStore.Tests);
        Assert.Equal("25", page.Find("#test-sown").GetAttribute("value"));
        Assert.Null(page.Find("form.germination-form fieldset").GetAttribute("disabled"));
    }

    [Fact]
    public async Task A_delete_that_fails_says_so_and_keeps_the_test()
    {
        var lot = await AddLotAsync();
        var test = await AddTestAsync(lot, new DateOnly(2026, 3, 3), 25, 12);
        var page = LotPage(lot.Id);
        page.WaitForAssertion(() => page.Find(".delete-test"));
        GerminationTestStore.FailNextWith = "Storage is locked";

        page.Find(".delete-test").Click();
        page.Find($"#test-{test.Id} .btn-danger").Click();

        page.WaitForAssertion(() => Assert.Contains("The test could not be deleted: Storage is locked", page.Find("#test-errors").TextContent));
        Assert.Null(GerminationTestStore.Tests[test.Id].DeletedAt);
        Assert.Single(page.FindAll(".germination-tests li"));
    }

    [Fact]
    public async Task Going_to_another_lot_drops_the_open_form_and_the_delete_question()
    {
        var first = await AddLotAsync();
        var second = await AddLotAsync();
        var test = await AddTestAsync(first, new DateOnly(2026, 3, 3), 25, 12);
        var page = LotPage(first.Id);
        page.WaitForAssertion(() => page.Find(".add-test"));
        page.Find(".add-test").Click();
        page.Find("#test-sown").Change("25");
        page.Find(".delete-test").Click();
        Assert.Single(page.FindAll(".problem-confirm"));

        page.Render(parameters => parameters.Add(p => p.Id, second.Id));

        page.WaitForAssertion(() => Assert.Contains("No germination tests yet.", page.Find("#lot-tests").TextContent));
        Assert.Empty(page.FindAll("form.germination-form"));
        Assert.Empty(page.FindAll(".problem-confirm"));
        Assert.Empty(page.FindAll("#test-errors"));
        Assert.Single(page.FindAll(".add-test"));
        Assert.Null(GerminationTestStore.Tests[test.Id].DeletedAt);
    }

    [Fact]
    public async Task Someone_who_can_only_read_sees_the_tests_but_cannot_add_or_delete_them()
    {
        var lot = await AddLotAsync();
        await AddTestAsync(lot, new DateOnly(2026, 3, 3), 25, 12);

        var page = LotPage(lot.Id, Viewer);

        page.WaitForAssertion(() => Assert.Single(page.FindAll(".germination-tests li")));
        Assert.Empty(page.FindAll(".add-test"));
        Assert.Empty(page.FindAll(".delete-test"));
        Assert.Empty(page.FindAll("form.germination-form"));
        Assert.Equal("48% on 3 Mar 2026", page.Find(".germination-summary").TextContent.Trim());
    }

    [Fact]
    public async Task A_card_shows_the_newest_test_result()
    {
        var lot = await AddLotAsync();
        var old = new GerminationTest { SeedLotId = lot.Id, TestedOn = new DateOnly(2024, 4, 12), Sown = 50, CameUp = 31 };
        var newest = new GerminationTest { SeedLotId = lot.Id, TestedOn = new DateOnly(2026, 3, 3), Sown = 25, CameUp = 12 };
        var view = new CrossBook([], [lot], [], [], [old, newest]).LotView(lot);

        var card = Render<SeedLotCard>(parameters => parameters.Add(c => c.Lot, view));

        var meta = card.FindAll(".item-meta span").Select(s => s.TextContent.Trim()).ToList();
        Assert.Contains("tested 48%", meta);
        Assert.DoesNotContain("tested 62%", meta);
    }

    [Fact]
    public async Task A_card_of_an_untested_lot_says_nothing_about_tests()
    {
        var lot = await AddLotAsync();
        var view = new CrossBook([], [lot], [], []).LotView(lot);

        var card = Render<SeedLotCard>(parameters => parameters.Add(c => c.Lot, view));

        Assert.DoesNotContain("tested", card.Find(".item-meta").TextContent);
    }
}
