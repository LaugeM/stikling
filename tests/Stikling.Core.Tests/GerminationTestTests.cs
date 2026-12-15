using Stikling.Core.Crosses;
using Stikling.Core.Models;

namespace Stikling.Core.Tests;

public class GerminationTestTests
{
    private static readonly DateOnly Today = new(2026, 11, 19);

    private static GerminationTest Test(Guid lotId, DateOnly on, int sown, int up) =>
        new() { SeedLotId = lotId, TestedOn = on, Sown = sown, CameUp = up };

    [Fact]
    public void A_test_with_a_lot_a_day_and_sensible_counts_is_fine()
    {
        Assert.Empty(Test(Guid.NewGuid(), Today, 10, 6).Validate(Today));
        Assert.Empty(Test(Guid.NewGuid(), Today, 10, 0).Validate(Today));
        Assert.Empty(Test(Guid.NewGuid(), Today, 10, 10).Validate(Today));
    }

    [Fact]
    public void A_test_has_to_belong_to_a_lot()
    {
        var error = Assert.Single(Test(Guid.Empty, Today, 10, 6).Validate(Today));
        Assert.Equal("A germination test has to belong to a seed lot.", error);
    }

    [Fact]
    public void A_test_can_not_be_from_a_day_that_has_not_come()
    {
        var error = Assert.Single(Test(Guid.NewGuid(), Today.AddDays(1), 10, 6).Validate(Today));
        Assert.Equal("That day hasn't come yet.", error);
    }

    [Theory]
    [InlineData(0)]
    [InlineData(-3)]
    public void A_test_needs_at_least_one_seed_sown(int sown)
    {
        var errors = Test(Guid.NewGuid(), Today, sown, 0).Validate(Today);
        Assert.Contains("Sow at least one seed for the test.", errors);
    }

    [Theory]
    [InlineData(-1)]
    [InlineData(11)]
    public void More_came_up_than_were_sown_or_fewer_than_none_is_refused(int up)
    {
        var error = Assert.Single(Test(Guid.NewGuid(), Today, 10, up).Validate(Today));
        Assert.Equal("The seeds that came up can be from none up to the number sown.", error);
    }

    [Theory]
    [InlineData(10, 6, 60)]
    [InlineData(3, 1, 33)]
    [InlineData(3, 2, 67)]
    [InlineData(8, 5, 63)] // 62.5 rounds up, away from zero
    [InlineData(40, 1, 3)] // 2.5 rounds up too
    [InlineData(10, 0, 0)]
    [InlineData(7, 7, 100)]
    [InlineData(0, 0, 0)] // nothing sown is no share, not a division by zero
    public void The_percent_is_rounded_to_a_whole_number(int sown, int up, int percent) =>
        Assert.Equal(percent, Test(Guid.NewGuid(), Today, sown, up).Percent);

    [Fact]
    public void The_percent_is_not_written_to_the_record()
    {
        var json = System.Text.Json.JsonSerializer.Serialize(Test(Guid.NewGuid(), Today, 10, 6));
        Assert.DoesNotContain("Percent", json);
    }

    [Fact]
    public void A_copy_is_a_record_of_its_own()
    {
        var test = Test(Guid.NewGuid(), Today, 10, 6);
        var copy = test.Copy();
        copy.CameUp = 2;

        Assert.Equal(6, test.CameUp);
        Assert.Equal(test.Id, copy.Id);
    }

    [Fact]
    public void A_lot_lists_its_tests_newest_first_and_leaves_out_deleted_ones_and_other_lots()
    {
        var lot = new SeedLot { Source = "Swap" };
        var other = new SeedLot { Source = "Shop" };
        var old = Test(lot.Id, new DateOnly(2024, 4, 1), 50, 31);
        var newest = Test(lot.Id, new DateOnly(2026, 3, 1), 25, 12);
        var middle = Test(lot.Id, new DateOnly(2025, 5, 1), 10, 5);
        var deleted = Test(lot.Id, new DateOnly(2026, 6, 1), 10, 1);
        deleted.DeletedAt = DateTimeOffset.UnixEpoch;
        var elsewhere = Test(other.Id, new DateOnly(2026, 7, 1), 10, 9);

        var book = new CrossBook([], [lot, other], [], [], [old, newest, deleted, middle, elsewhere]);

        Assert.Equal([newest.Id, middle.Id, old.Id], book.GerminationTestsOf(lot).Select(t => t.Id));
        var view = book.LotView(lot);
        Assert.Equal([newest.Id, middle.Id, old.Id], view.Tests.Select(t => t.Id));
        Assert.Equal(newest.Id, view.LatestTest?.Id);
        Assert.Equal([elsewhere.Id], book.GerminationTestsOf(other).Select(t => t.Id));
        Assert.Empty(book.GerminationTestsOf(new SeedLot { Source = "Untested" }));
    }

    [Fact]
    public void Two_tests_on_the_same_day_put_the_one_made_last_first()
    {
        var lot = new SeedLot { Source = "Swap" };
        var first = Test(lot.Id, Today, 10, 3);
        first.CreatedAt = new DateTimeOffset(2026, 11, 19, 8, 0, 0, TimeSpan.Zero);
        var second = Test(lot.Id, Today, 10, 7);
        second.CreatedAt = new DateTimeOffset(2026, 11, 19, 9, 0, 0, TimeSpan.Zero);

        var book = new CrossBook([], [lot], [], [], [first, second]);

        Assert.Equal([second.Id, first.Id], book.GerminationTestsOf(lot).Select(t => t.Id));
    }

    [Fact]
    public void A_lot_with_no_tests_has_no_latest_test()
    {
        var lot = new SeedLot { Source = "Swap" };

        var view = new CrossBook([], [lot], [], []).LotView(lot);

        Assert.Empty(view.Tests);
        Assert.Null(view.LatestTest);
    }

    [Fact]
    public void Tests_do_not_count_as_sowings()
    {
        var lot = new SeedLot { Source = "Swap" };
        var sowing = new Propagation { Type = PropagationType.Seed, SeedLotId = lot.Id, StartedOn = Today, InitialCount = 20 };

        var book = new CrossBook([], [lot], [sowing], [], [Test(lot.Id, Today, 10, 6)]);

        var sowings = book.SowingsOf(lot);
        Assert.Equal([sowing.Id], sowings.Propagations.Select(p => p.Id));
        Assert.Equal(20, sowings.SeedsSown);
    }
}

public class GerminationTestServiceTests
{
    private static readonly DateOnly Today = new(2026, 11, 19);

    private readonly FakePlantRepository plants = new();
    private readonly FakePropagationRepository propagations = new();
    private readonly FakeCrossRepository crosses = new();
    private readonly FakeSeedLotRepository lots = new();
    private readonly FakeGerminationTestRepository tests = new();

    private CrossService Service => new(crosses, lots, tests, plants, propagations);

    private async Task<SeedLot> LotAsync()
    {
        var lot = new SeedLot
        {
            Source = "Seed swap",
            Genus = "Capsicum",
            SowBy = new DateOnly(2027, 3, 1),
            Amount = 40,
            AmountUnit = SeedUnit.Seeds
        };
        await Service.SaveLotAsync(lot);
        return lot;
    }

    [Fact]
    public async Task A_saved_test_shows_on_its_lot()
    {
        var lot = await LotAsync();

        await Service.SaveGerminationTestAsync(new GerminationTest { SeedLotId = lot.Id, TestedOn = Today, Sown = 10, CameUp = 6 });

        var view = (await Service.GetBookAsync()).LotView(lot);
        var test = Assert.Single(view.Tests);
        Assert.Equal(60, test.Percent);
        Assert.Same(test, view.LatestTest);
    }

    [Fact]
    public async Task A_retest_adds_a_line_and_leaves_the_earlier_one_as_it_was()
    {
        var lot = await LotAsync();
        var first = new GerminationTest { SeedLotId = lot.Id, TestedOn = new DateOnly(2024, 4, 1), Sown = 50, CameUp = 31 };
        await Service.SaveGerminationTestAsync(first);
        var firstUpdated = tests.Tests[first.Id].UpdatedAt;

        await Service.SaveGerminationTestAsync(new GerminationTest { SeedLotId = lot.Id, TestedOn = Today, Sown = 25, CameUp = 12 });

        var view = (await Service.GetBookAsync()).LotView(lot);
        Assert.Equal([48, 62], view.Tests.Select(t => t.Percent));
        Assert.Equal(2, tests.Tests.Count);
        Assert.Equal(31, tests.Tests[first.Id].CameUp);
        Assert.Equal(firstUpdated, tests.Tests[first.Id].UpdatedAt);
    }

    [Fact]
    public async Task Deleting_a_test_takes_it_off_the_lot_and_keeps_the_others()
    {
        var lot = await LotAsync();
        var keep = new GerminationTest { SeedLotId = lot.Id, TestedOn = new DateOnly(2025, 1, 1), Sown = 10, CameUp = 8 };
        var drop = new GerminationTest { SeedLotId = lot.Id, TestedOn = Today, Sown = 10, CameUp = 2 };
        await Service.SaveGerminationTestAsync(keep);
        await Service.SaveGerminationTestAsync(drop);

        await Service.DeleteGerminationTestAsync(drop.Id);

        var view = (await Service.GetBookAsync()).LotView(lot);
        Assert.Equal([keep.Id], view.Tests.Select(t => t.Id));
        Assert.Equal(keep.Id, view.LatestTest?.Id);
        // Soft deleted, so the delete reaches the other devices
        Assert.NotNull(tests.Tests[drop.Id].DeletedAt);
    }

    [Fact]
    public async Task A_test_that_does_not_check_out_is_not_saved()
    {
        var lot = await LotAsync();

        await Assert.ThrowsAsync<InvalidOperationException>(() =>
            Service.SaveGerminationTestAsync(new GerminationTest { SeedLotId = lot.Id, TestedOn = Today, Sown = 5, CameUp = 6 }));

        Assert.Empty(tests.Tests);
    }

    [Fact]
    public async Task A_test_leaves_the_lots_sow_by_day_and_amount_alone()
    {
        var lot = await LotAsync();
        var savesBefore = lots.Saves;

        await Service.SaveGerminationTestAsync(new GerminationTest { SeedLotId = lot.Id, TestedOn = Today, Sown = 10, CameUp = 1 });

        var stored = await Service.GetLotAsync(lot.Id);
        Assert.Equal(new DateOnly(2027, 3, 1), stored!.SowBy);
        Assert.Equal(40, stored.Amount);
        Assert.Equal(SeedUnit.Seeds, stored.AmountUnit);
        Assert.Equal(savesBefore, lots.Saves);
    }

    [Fact]
    public async Task Sowing_from_a_tested_lot_works_as_before()
    {
        var lot = await LotAsync();
        var untested = await Service.SowingFromAsync(lot, Today);
        await Service.SaveGerminationTestAsync(new GerminationTest { SeedLotId = lot.Id, TestedOn = Today, Sown = 10, CameUp = 1 });

        var sowing = await Service.SowingFromAsync(lot, Today);

        // A poor test says nothing about how thickly to sow: the sowing still starts with the lot's amount
        Assert.Equal(40, sowing.InitialCount);
        Assert.Equal(untested.InitialCount, sowing.InitialCount);
        Assert.Equal(lot.Id, sowing.SeedLotId);
        Assert.Equal("Capsicum", sowing.Genus);
        Assert.Empty((await Service.GetBookAsync()).SowingsOf(lot).Propagations);
    }
}
