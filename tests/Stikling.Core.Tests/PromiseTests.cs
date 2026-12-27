using System.Text.Json;
using Stikling.Core.Models;
using Stikling.Core.Plants;
using Stikling.Core.Promises;
using Stikling.Core.Propagations;
using Stikling.Core.Settings;
using Stikling.Core.Sharing;
using Stikling.Core.Spending;

namespace Stikling.Core.Tests;

public class PromiseTests
{
    private static readonly DateTimeOffset Now = new(2026, 10, 14, 18, 0, 0, TimeSpan.Zero);
    private static readonly DateOnly Today = new(2026, 10, 14);

    private readonly FakePromiseRepository promises = new();
    private readonly FakePlantRepository plants = new();
    private readonly FakePropagationRepository propagations = new();
    private readonly FakeTimelineRepository timeline = new();
    private readonly FakePropagationCareLogRepository propagationCare = new();
    private readonly FakeCareLogRepository plantCare = new();
    private readonly FakePhotoRepository photos = new();
    private readonly FakeSettingsRepository settings = new();
    private readonly FakeSeedLotRepository seedLots = new();
    private readonly FakePollenRepository pollen = new();
    private readonly PromiseService service;

    public PromiseTests() =>
        service = new PromiseService(promises, propagations, plants, seedLots, pollen, timeline, propagationCare, plantCare, photos,
            new SettingsService(settings), new FixedTime(Now));

    private static string Label(Enum value) => value.ToString();

    private static DateOnly Day(DateTimeOffset moment) => DateOnly.FromDateTime(moment.DateTime);

    private static string Lines(params string[] lines) => string.Join(Environment.NewLine, lines);

    private static string? Everyday(string? genus, string? species, string? cultivar) => null;

    private static Promise Promised(PromiseOf of, Guid subjectId, string? to = "Anna", int? count = null, decimal? price = null) => new()
    {
        Of = of,
        SubjectId = subjectId,
        To = to,
        Count = count,
        Price = price,
        MadeOn = Today
    };

    private async Task<Guid> SeedLotAsync(decimal? amount = null, SeedUnit? unit = null, bool about = false)
    {
        var lot = new SeedLot { Genus = "Capsicum", Amount = amount, AmountUnit = unit, AmountIsAbout = about };
        await seedLots.SaveAsync(lot);
        return lot.Id;
    }

    private static Propagation Cutting(int count = 5, int? spare = null) => new()
    {
        Nickname = "Pothos",
        InitialCount = count,
        Stage = PropagationStage.Rooted,
        SpareCount = spare,
        StartedOn = new DateOnly(2026, 9, 1)
    };

    private MoneyYear Year(int year, IEnumerable<Promise>? fromPromises = null, string? nameOf = null) =>
        Money.ByYear(plants.Plants.Values, [], [], [], [], timeline.Entries, propagations.Propagations.Values, Today, Day,
            promises: fromPromises, promiseName: _ => nameOf).Single(y => y.Year == year);

    // What a promise needs

    [Fact]
    public void A_promise_with_who_how_many_and_a_day_that_has_come_is_fine() =>
        Assert.Empty(Promised(PromiseOf.Propagation, Guid.NewGuid(), count: 2, price: 40).Validate(Today));

    [Fact]
    public void A_promise_has_to_be_of_a_plant_a_cutting_a_seed_lot_or_some_pollen()
    {
        var error = Assert.Single(new Promise { To = "Anna", MadeOn = Today }.Validate(Today));

        Assert.Equal("A promise has to be of a plant, a cutting, a seed lot or some pollen.", error);
    }

    [Fact]
    public void A_promise_has_to_say_who_it_is_for()
    {
        var error = Assert.Single(Promised(PromiseOf.Plant, Guid.NewGuid(), to: "  ").Validate(Today));

        Assert.Equal("Write who it is promised to.", error);
    }

    [Theory]
    [InlineData(0)]
    [InlineData(-2)]
    public void How_many_has_to_be_at_least_one(int count)
    {
        var promise = Promised(PromiseOf.Propagation, Guid.NewGuid(), count: count);

        Assert.Equal("How many has to be at least 1.", Assert.Single(promise.Validate(Today)));
    }

    [Fact]
    public void The_price_can_not_be_negative()
    {
        var promise = Promised(PromiseOf.Propagation, Guid.NewGuid(), price: -1);

        Assert.Equal("The price can't be negative.", Assert.Single(promise.Validate(Today)));
    }

    [Fact]
    public void The_day_can_not_be_in_the_future()
    {
        var promise = Promised(PromiseOf.SeedLot, Guid.NewGuid());
        promise.MadeOn = Today.AddDays(1);

        Assert.Equal("The day can't be in the future.", Assert.Single(promise.Validate(Today)));
    }

    // What an older or a later version of the app wrote

    [Fact]
    public void A_kind_and_a_state_a_later_version_wrote_are_kept_but_count_as_neither()
    {
        const string json = """
            {"id":"2f1c9a54-6b0f-4a5d-9c39-3a7f0b2d8e11","of":"Bulb","to":"Anna","count":2,
             "state":"Lent","madeOn":"2026-10-01","stateSince":null}
            """;

        var promise = JsonSerializer.Deserialize<Promise>(json, new JsonSerializerOptions(JsonSerializerDefaults.Web))!;

        Assert.Null(promise.Of);
        Assert.Null(promise.State);
        Assert.Equal("Anna", promise.To);
        Assert.False(promise.IsOpen);
        Assert.False(promise.IsReserved);
    }

    [Fact]
    public void Every_state_has_a_word_of_its_own()
    {
        Assert.Equal("Asked", PromiseRules.StateText(PromiseState.Asked));
        Assert.Equal("Reserved", PromiseRules.StateText(PromiseState.Reserved));
        Assert.Equal("Handed over", PromiseRules.StateText(PromiseState.HandedOver));
        Assert.Equal("Sold", PromiseRules.StateText(PromiseState.Sold));
        Assert.Equal("Owed back", PromiseRules.StateText(PromiseState.OwedBack));
        Assert.Equal("Dropped", PromiseRules.StateText(PromiseState.Dropped));
        Assert.Equal("Unknown", PromiseRules.StateText(null));
    }

    // Saving

    [Fact]
    public async Task Saving_trims_who_it_is_for_and_drops_an_empty_note()
    {
        var promise = Promised(PromiseOf.SeedLot, await SeedLotAsync(), to: "  Anna  ");
        promise.Note = "   ";

        await service.SaveAsync(promise);

        Assert.Equal("Anna", promise.To);
        Assert.Null(promise.Note);
    }

    [Fact]
    public async Task The_first_promise_turns_the_promises_line_on()
    {
        await service.SaveAsync(Promised(PromiseOf.SeedLot, await SeedLotAsync()));

        Assert.True((await new SettingsService(settings).GetAsync()).PromisesOnToday is true);
    }

    [Fact]
    public async Task Promises_turned_off_by_hand_stay_off()
    {
        var settingsService = new SettingsService(settings);
        await settingsService.SetPromisesOnTodayAsync(false);

        await service.SaveAsync(Promised(PromiseOf.SeedLot, await SeedLotAsync()));

        Assert.False((await settingsService.GetAsync()).PromisesOnToday is true);
    }

    [Fact]
    public async Task A_state_that_changes_is_dated_today()
    {
        var promise = Promised(PromiseOf.SeedLot, await SeedLotAsync());
        await service.SaveAsync(promise);
        Assert.Null(promise.StateSince);

        await service.SetStateAsync(promise, PromiseState.Asked);

        Assert.Equal(PromiseState.Asked, promise.State);
        Assert.Equal(Today, promise.StateSince);
    }

    [Fact]
    public async Task A_state_changed_on_a_copy_of_the_saved_promise_is_dated_today()
    {
        var saved = Promised(PromiseOf.SeedLot, await SeedLotAsync());
        await service.SaveAsync(saved);

        var edited = saved.Copy();
        edited.State = PromiseState.Dropped;
        await service.SaveAsync(edited);

        Assert.Equal(Today, edited.StateSince);
    }

    [Theory]
    [InlineData(PromiseState.HandedOver)]
    [InlineData(PromiseState.Sold)]
    public async Task Handing_over_is_not_set_by_hand(PromiseState state)
    {
        var promise = Promised(PromiseOf.SeedLot, await SeedLotAsync());
        await service.SaveAsync(promise);

        await Assert.ThrowsAsync<ArgumentException>(() => service.SetStateAsync(promise, state));

        Assert.Equal(PromiseState.Reserved, promise.State);
    }

    // Handing a promise over

    [Fact]
    public async Task Handing_over_a_sold_cutting_takes_them_off_the_batch_and_counts_the_money_once()
    {
        var cutting = Cutting(5, spare: 5);
        await propagations.SaveAsync(cutting);
        var promise = Promised(PromiseOf.Propagation, cutting.Id, count: 2, price: 40);
        await service.SaveAsync(promise);

        await service.HandOverAsync(promise, sold: true, Label);

        Assert.Equal(3, cutting.RemainingCount);
        Assert.Equal(2, cutting.GivenAwayCount);
        var sale = Assert.Single(timeline.Entries, e => e.Event == TimelineEvent.GaveAway);
        Assert.Equal<decimal?>(40, sale.Price);

        var line = Assert.Single(Year(2026, fromPromises: [promise]).Of(MoneyPart.BroughtIn));
        Assert.Equal(40, line.Amount);
        Assert.Equal(MoneyLink.Propagation, line.Link);
        Assert.Equal(cutting.Id, line.LinkId);

        Assert.Equal(PromiseState.Sold, promise.State);
        Assert.Equal(Today, promise.StateSince);
    }

    [Fact]
    public async Task A_promise_of_more_than_is_left_is_refused_when_handed_over()
    {
        var cutting = Cutting(5, spare: 5);
        await propagations.SaveAsync(cutting);
        var promise = Promised(PromiseOf.Propagation, cutting.Id, count: 4);
        await service.SaveAsync(promise);
        // Some were given away from the batch's own page after the promise was made
        cutting.GivenAwayCount = 3;

        var error = await Assert.ThrowsAsync<InvalidOperationException>(() => service.HandOverAsync(promise, sold: false, Label));

        Assert.Equal("Only 2 are left that aren't reserved for someone else.", error.Message);
        Assert.Equal(3, cutting.GivenAwayCount);
        Assert.Equal(PromiseState.Reserved, promises.Promises[promise.Id].State);
    }

    [Fact]
    public async Task With_nothing_left_it_is_refused_and_the_promise_stays_reserved()
    {
        var cutting = Cutting(2, spare: 2);
        await propagations.SaveAsync(cutting);
        var promise = Promised(PromiseOf.Propagation, cutting.Id, count: 2);
        await service.SaveAsync(promise);
        cutting.GivenAwayCount = 2;

        await Assert.ThrowsAsync<InvalidOperationException>(() => service.HandOverAsync(promise, sold: false, Label));

        Assert.Equal(PromiseState.Reserved, promise.State);
        Assert.DoesNotContain(timeline.Entries, e => e.Event == TimelineEvent.GaveAway);
    }

    [Fact]
    public async Task A_plant_promised_and_given_away_leaves_with_who_took_it()
    {
        var plant = new Plant { Nickname = "Monstera" };
        await plants.SaveAsync(plant);
        var promise = Promised(PromiseOf.Plant, plant.Id);
        await service.SaveAsync(promise);

        await service.HandOverAsync(promise, sold: false, Label);

        Assert.Equal(PlantStatus.GivenAway, plant.Status);
        Assert.Equal("Anna", plant.LeftTo);
        Assert.Null(plant.SoldPrice);
        Assert.Equal(Today, plant.StatusSince);
        Assert.Equal(PromiseState.HandedOver, promise.State);
    }

    [Fact]
    public async Task A_plant_sold_keeps_what_it_went_for()
    {
        var plant = new Plant { Nickname = "Aloe" };
        await plants.SaveAsync(plant);
        var promise = Promised(PromiseOf.Plant, plant.Id, price: 75);
        await service.SaveAsync(promise);

        await service.HandOverAsync(promise, sold: true, Label);

        Assert.Equal(PlantStatus.Sold, plant.Status);
        Assert.Equal<decimal?>(75, plant.SoldPrice);
        Assert.Equal(PromiseState.Sold, promise.State);
    }

    [Fact]
    public async Task A_sold_plant_promised_to_someone_is_counted_from_its_status_only()
    {
        var plant = new Plant { Nickname = "Aloe" };
        await plants.SaveAsync(plant);
        var promise = Promised(PromiseOf.Plant, plant.Id, price: 75);
        await service.SaveAsync(promise);

        await service.HandOverAsync(promise, sold: true, Label);

        var line = Assert.Single(Year(2026, fromPromises: [promise]).Of(MoneyPart.BroughtIn));
        Assert.Equal(75, line.Amount);
        Assert.Equal(MoneyLink.Plant, line.Link);
    }

    [Fact]
    public async Task A_promise_that_is_not_open_can_not_be_handed_over()
    {
        var promise = Promised(PromiseOf.SeedLot, Guid.NewGuid(), price: 25);
        promise.State = PromiseState.Dropped;

        await Assert.ThrowsAsync<InvalidOperationException>(() => service.HandOverAsync(promise, sold: true, Label));
    }

    // What is left to promise

    [Fact]
    public async Task Two_people_can_not_reserve_more_cuttings_than_the_batch_has()
    {
        var cutting = Cutting(3);
        await propagations.SaveAsync(cutting);
        await service.SaveAsync(Promised(PromiseOf.Propagation, cutting.Id, to: "Anna", count: 2));

        var error = await Assert.ThrowsAsync<InvalidOperationException>(() =>
            service.SaveAsync(Promised(PromiseOf.Propagation, cutting.Id, to: "Bo", count: 2)));
        await service.SaveAsync(Promised(PromiseOf.Propagation, cutting.Id, to: "Bo", count: 1));

        Assert.Equal("Only 1 is left that isn't reserved for someone else.", error.Message);
        Assert.Equal(2, promises.Promises.Count);
        Assert.Equal(3, cutting.RemainingCount);
    }

    [Fact]
    public async Task An_ask_holds_nothing_back_but_can_not_take_someone_elses_reservation_when_handed_over()
    {
        var cutting = Cutting(3);
        await propagations.SaveAsync(cutting);
        var asked = Promised(PromiseOf.Propagation, cutting.Id, to: "Bo", count: 2);
        asked.State = PromiseState.Asked;
        await service.SaveAsync(asked);
        await service.SaveAsync(Promised(PromiseOf.Propagation, cutting.Id, to: "Anna", count: 2));

        var error = await Assert.ThrowsAsync<InvalidOperationException>(() => service.HandOverAsync(asked, sold: false, Label));

        Assert.Equal("Only 1 is left that isn't reserved for someone else.", error.Message);
        Assert.Equal(PromiseState.Asked, promises.Promises[asked.Id].State);
        Assert.Equal(0, cutting.GivenAwayCount);
    }

    [Fact]
    public async Task A_whole_plant_is_reserved_for_one_person_at_a_time()
    {
        var plant = new Plant { Nickname = "Monstera" };
        await plants.SaveAsync(plant);
        var anna = Promised(PromiseOf.Plant, plant.Id, to: "Anna");
        await service.SaveAsync(anna);

        var error = await Assert.ThrowsAsync<InvalidOperationException>(() => service.SaveAsync(Promised(PromiseOf.Plant, plant.Id, to: "Bo")));
        Assert.Equal("Everything left is reserved for someone else.", error.Message);

        // Once Anna's is dropped, Bo can have it
        await service.SetStateAsync(anna, PromiseState.Dropped);
        await service.SaveAsync(Promised(PromiseOf.Plant, plant.Id, to: "Bo"));
    }

    [Fact]
    public async Task Counted_seeds_are_checked_and_seeds_counted_about_are_not()
    {
        var counted = await SeedLotAsync(10, SeedUnit.Seeds);
        var about = await SeedLotAsync(10, SeedUnit.Seeds, about: true);
        await service.SaveAsync(Promised(PromiseOf.SeedLot, counted, to: "Anna", count: 8));

        await Assert.ThrowsAsync<InvalidOperationException>(() => service.SaveAsync(Promised(PromiseOf.SeedLot, counted, to: "Bo", count: 3)));
        await service.SaveAsync(Promised(PromiseOf.SeedLot, about, to: "Anna", count: 8));
        await service.SaveAsync(Promised(PromiseOf.SeedLot, about, to: "Bo", count: 8));
    }

    [Fact]
    public async Task Pollen_is_never_counted_but_has_to_be_there()
    {
        var kept = new Pollen { FromName = "Hoya carnosa", CollectedOn = new DateOnly(2026, 9, 1) };
        await pollen.SaveAsync(kept);
        await service.SaveAsync(Promised(PromiseOf.Pollen, kept.Id, to: "Anna", count: 50));
        await service.SaveAsync(Promised(PromiseOf.Pollen, kept.Id, to: "Bo", count: 50));

        kept.UsedUpOn = new DateOnly(2026, 10, 1);
        var error = await Assert.ThrowsAsync<InvalidOperationException>(() => service.SaveAsync(Promised(PromiseOf.Pollen, kept.Id, to: "Clara")));
        Assert.Equal("There is nothing left of it.", error.Message);
    }

    [Fact]
    public async Task Nothing_is_promised_off_what_is_gone_or_has_left()
    {
        var gone = await Assert.ThrowsAsync<InvalidOperationException>(() => service.SaveAsync(Promised(PromiseOf.Propagation, Guid.NewGuid())));
        Assert.Equal("What was promised is gone.", gone.Message);

        var plant = new Plant { Nickname = "Monstera", Status = PlantStatus.GivenAway };
        await plants.SaveAsync(plant);
        var left = await Assert.ThrowsAsync<InvalidOperationException>(() => service.SaveAsync(Promised(PromiseOf.Plant, plant.Id)));
        Assert.Equal("There is nothing left of it.", left.Message);
        Assert.Empty(promises.Promises);
    }

    [Fact]
    public async Task A_note_can_still_be_written_on_a_promise_of_something_used_up_since()
    {
        var lot = await SeedLotAsync();
        var promise = Promised(PromiseOf.SeedLot, lot);
        await service.SaveAsync(promise);
        seedLots.Lots[lot].UsedUpOn = Today;

        var edited = promise.Copy();
        edited.Note = "Ask again in spring";
        await service.SaveAsync(edited);

        Assert.Equal("Ask again in spring", promises.Promises[promise.Id].Note);
    }

    // Copies that went stale, and promises that are settled

    [Fact]
    public async Task The_same_promise_is_never_handed_over_twice_from_two_copies()
    {
        var cutting = Cutting(5);
        await propagations.SaveAsync(cutting);
        var promise = Promised(PromiseOf.Propagation, cutting.Id, count: 2);
        await service.SaveAsync(promise);
        var first = promise.Copy();
        var second = promise.Copy();

        await service.HandOverAsync(first, sold: false, Label);
        var error = await Assert.ThrowsAsync<InvalidOperationException>(() => service.HandOverAsync(second, sold: false, Label));

        Assert.Equal("Only a promise that is still open can be handed over.", error.Message);
        Assert.Equal(2, cutting.GivenAwayCount);
        Assert.Single(timeline.Entries, e => e.Event == TimelineEvent.GaveAway);
    }

    [Fact]
    public async Task An_edit_of_a_copy_older_than_what_is_stored_is_turned_down()
    {
        var lot = await SeedLotAsync();
        var promise = Promised(PromiseOf.SeedLot, lot);
        await service.SaveAsync(promise);
        var old = promise.Copy();
        var newer = promise.Copy();
        newer.Note = "Saved somewhere else first";
        await service.SaveAsync(newer);

        old.Note = "Written over";
        var error = await Assert.ThrowsAsync<InvalidOperationException>(() => service.SaveAsync(old));

        Assert.Equal("This promise was changed somewhere else. Open it again.", error.Message);
        Assert.Equal("Saved somewhere else first", promises.Promises[promise.Id].Note);
    }

    [Theory]
    [InlineData(true)]
    [InlineData(false)]
    public async Task A_sold_promise_can_not_be_edited_or_opened_again(bool edit)
    {
        var plant = new Plant { Nickname = "Aloe" };
        await plants.SaveAsync(plant);
        var promise = Promised(PromiseOf.Plant, plant.Id, price: 75);
        await service.SaveAsync(promise);
        await service.HandOverAsync(promise, sold: true, Label);

        var reopened = promise.Copy();
        reopened.State = PromiseState.Reserved;
        var error = await Assert.ThrowsAsync<InvalidOperationException>(() =>
            edit ? service.SaveAsync(reopened) : service.SetStateAsync(promise, PromiseState.Reserved));

        Assert.Equal("This promise is already settled.", error.Message);
        Assert.Equal(PromiseState.Sold, promises.Promises[promise.Id].State);
    }

    [Fact]
    public async Task A_dropped_promise_stays_dropped()
    {
        var lot = await SeedLotAsync();
        var promise = Promised(PromiseOf.SeedLot, lot);
        await service.SaveAsync(promise);
        await service.SetStateAsync(promise, PromiseState.Dropped);

        await Assert.ThrowsAsync<InvalidOperationException>(() => service.SetStateAsync(promise, PromiseState.Asked));
        await Assert.ThrowsAsync<InvalidOperationException>(() => service.HandOverAsync(promise, sold: false, Label));

        Assert.Equal(PromiseState.Dropped, promises.Promises[promise.Id].State);
    }

    [Fact]
    public async Task A_handover_that_fails_after_the_promise_is_saved_says_it_was_partly_saved()
    {
        var cutting = Cutting(5);
        await propagations.SaveAsync(cutting);
        var failing = new PromiseService(promises, new SavesFail(propagations), plants, seedLots, pollen, timeline, propagationCare,
            plantCare, photos, new SettingsService(settings), new FixedTime(Now));
        var promise = Promised(PromiseOf.Propagation, cutting.Id, count: 2);
        await failing.SaveAsync(promise);

        await Assert.ThrowsAsync<PartlySavedException>(() => failing.HandOverAsync(promise, sold: false, Label));

        // The promise was kept first, so trying again can't give the cuttings away twice
        Assert.Equal(PromiseState.HandedOver, promises.Promises[promise.Id].State);
        Assert.Equal(PromiseState.HandedOver, promise.State);
        await Assert.ThrowsAsync<InvalidOperationException>(() => failing.HandOverAsync(promise, sold: false, Label));
        Assert.Equal(0, cutting.GivenAwayCount);
    }

    /// <summary>Reads the cuttings as they are, but turns down every save.</summary>
    private sealed class SavesFail(IPropagationRepository inner) : IPropagationRepository
    {
        public Task<IReadOnlyList<Propagation>> GetAllAsync() => inner.GetAllAsync();

        public Task<Propagation?> GetAsync(Guid id) => inner.GetAsync(id);

        public Task SaveAsync(Propagation item) => throw new InvalidOperationException("The disk is full");

        public Task DeleteAsync(Guid id) => inner.DeleteAsync(id);

        public Task<bool> IsDeletedAsync(Guid id) => inner.IsDeletedAsync(id);
    }

    // Money

    [Fact]
    public void A_seed_lot_sold_through_a_promise_brings_money_in_once()
    {
        var sold = Promised(PromiseOf.SeedLot, Guid.NewGuid(), price: 25);
        sold.State = PromiseState.Sold;
        sold.StateSince = new DateOnly(2026, 9, 20);
        var handed = Promised(PromiseOf.SeedLot, Guid.NewGuid(), price: 40);
        handed.State = PromiseState.HandedOver;
        var reserved = Promised(PromiseOf.SeedLot, Guid.NewGuid(), price: 60);
        var dropped = Promised(PromiseOf.SeedLot, Guid.NewGuid(), price: 80);
        dropped.State = PromiseState.Dropped;

        var line = Assert.Single(Year(2026, fromPromises: [sold, handed, reserved, dropped], nameOf: "Tomato").Of(MoneyPart.BroughtIn));

        Assert.Equal(25, line.Amount);
        Assert.Equal(new DateOnly(2026, 9, 20), line.Date);
        Assert.Equal(MoneyLink.SeedLot, line.Link);
        Assert.Equal(sold.SubjectId, line.LinkId);
        Assert.Equal("Tomato", line.Name);
    }

    [Fact]
    public void Pollen_sold_through_a_promise_links_to_the_pollen()
    {
        var promise = Promised(PromiseOf.Pollen, Guid.NewGuid(), price: 12);
        promise.State = PromiseState.Sold;

        var line = Assert.Single(Year(2026, fromPromises: [promise]).Of(MoneyPart.BroughtIn));

        Assert.Equal(MoneyLink.Pollen, line.Link);
        Assert.Equal(promise.SubjectId, line.LinkId);
    }

    // Reading the promises of one thing

    [Fact]
    public async Task The_promises_of_one_thing_come_open_ones_first_then_newest_first()
    {
        var subject = Guid.NewGuid();
        var older = Promised(PromiseOf.Plant, subject, to: "Anna");
        older.MadeOn = new DateOnly(2026, 9, 1);
        var newest = Promised(PromiseOf.Plant, subject, to: "Bo");
        var done = Promised(PromiseOf.Plant, subject, to: "Clara");
        done.MadeOn = new DateOnly(2026, 10, 10);
        done.State = PromiseState.HandedOver;
        var elsewhere = Promised(PromiseOf.Plant, Guid.NewGuid(), to: "Dorthe");

        // Straight into the store, since two people can't both have the same plant reserved through the service
        foreach (var promise in new[] { older, newest, done, elsewhere })
            await promises.SaveAsync(promise);

        var found = await service.GetForAsync(PromiseOf.Plant, subject);

        Assert.Equal(["Bo", "Anna", "Clara"], found.Select(p => p.To));
    }

    [Fact]
    public void Who_reserved_promises_are_for_is_listed_once_however_it_is_written()
    {
        var subject = Guid.NewGuid();
        var anna = Promised(PromiseOf.Propagation, subject, to: "Anna");
        anna.MadeOn = new DateOnly(2026, 10, 1);
        var again = Promised(PromiseOf.Propagation, subject, to: " anna ");
        again.MadeOn = new DateOnly(2026, 10, 5);
        var bo = Promised(PromiseOf.Propagation, subject, to: "Bo");
        bo.MadeOn = new DateOnly(2026, 10, 3);

        Assert.Equal(["Anna", "Bo"], PromiseRules.ReservedNames([anna, again, bo], PromiseOf.Propagation, subject));
        Assert.Equal(3, PromiseRules.ReservedCount([anna, again, bo], subject));
    }

    [Fact]
    public void Only_a_rooted_batch_with_something_left_and_a_reserved_promise_is_ready()
    {
        var ready = Cutting(5, spare: 3);
        var rooting = Cutting(5, spare: 3);
        rooting.Stage = PropagationStage.Rooting;
        var allGiven = Cutting(3, spare: 3);
        allGiven.GivenAwayCount = 3;
        var asked = Cutting(5, spare: 3);
        var deleted = Cutting(5, spare: 3);
        deleted.DeletedAt = Now;

        var forReady = Promised(PromiseOf.Propagation, ready.Id, count: 2);
        var forRooting = Promised(PromiseOf.Propagation, rooting.Id, count: 2);
        var forGiven = Promised(PromiseOf.Propagation, allGiven.Id, count: 2);
        var forAsked = Promised(PromiseOf.Propagation, asked.Id, count: 2);
        forAsked.State = PromiseState.Asked;
        var forDeleted = Promised(PromiseOf.Propagation, deleted.Id, count: 2);

        var reservations = PromiseRules.RootedReservations(
            [ready, rooting, allGiven, asked, deleted],
            [forReady, forRooting, forGiven, forAsked, forDeleted]);

        var reservation = Assert.Single(reservations);
        Assert.Equal(ready.Id, reservation.Propagation.Id);
        Assert.Equal([forReady], reservation.Promises);
    }

    // The swap list

    [Fact]
    public void Reserved_cuttings_come_off_the_count_the_swap_list_shows()
    {
        var cutting = Cutting(5, spare: 5);
        var reserved = Promised(PromiseOf.Propagation, cutting.Id, count: 2);
        var asked = Promised(PromiseOf.Propagation, cutting.Id, to: "Bo", count: 1);
        asked.State = PromiseState.Asked;

        var line = Assert.Single(SwapLists.Build([], [cutting], [reserved, asked]).Cuttings);

        Assert.Equal(3, line.Count);
        Assert.Equal(["Anna"], line.ReservedFor ?? []);
        Assert.Equal(5, cutting.SpareCount);
    }

    [Fact]
    public void A_line_everything_is_reserved_from_stays_with_nothing_left_on_it()
    {
        var cutting = Cutting(5, spare: 5);
        var reserved = Promised(PromiseOf.Propagation, cutting.Id, count: 5);

        var line = Assert.Single(SwapLists.Build([], [cutting], [reserved]).Cuttings);

        Assert.Equal(0, line.Count);
        Assert.Equal(["Anna"], line.ReservedFor ?? []);
    }

    [Fact]
    public void A_plant_reserved_for_someone_says_who_it_is_for()
    {
        var plant = new Plant { Nickname = "Fern", Spare = SpareMark.UpForSwap };
        var reserved = Promised(PromiseOf.Plant, plant.Id);

        Assert.Equal(["Anna"], Assert.Single(SwapLists.Build([plant], [], [reserved]).Plants).ReservedFor ?? []);
    }

    [Fact]
    public void Promises_that_are_handed_over_or_dropped_take_nothing_off_the_swap_list()
    {
        var cutting = Cutting(5, spare: 5);
        var handed = Promised(PromiseOf.Propagation, cutting.Id, count: 2);
        handed.State = PromiseState.HandedOver;
        var dropped = Promised(PromiseOf.Propagation, cutting.Id, count: 2);
        dropped.State = PromiseState.Dropped;

        var line = Assert.Single(SwapLists.Build([], [cutting], [handed, dropped]).Cuttings);

        Assert.Equal(5, line.Count);
        Assert.Empty(line.ReservedFor ?? []);
    }

    [Fact]
    public void The_swap_text_never_says_who_a_cutting_is_reserved_for_unless_details_are_on()
    {
        var cutting = Cutting(5, spare: 5);
        var reserved = Promised(PromiseOf.Propagation, cutting.Id, count: 2, price: 50);

        var plain = SwapLists.WriteSwap([], [cutting], Everyday, nicknames: false, footer: false, promises: [reserved]);
        var detailed = SwapLists.WriteSwap([], [cutting], Everyday, nicknames: false, footer: false, promises: [reserved], details: true);

        Assert.Equal(Lines("Available for swap", "", "Cuttings", "Pothos ×3, rooted"), plain);
        Assert.Equal(Lines("Available for swap", "", "Cuttings", "Pothos ×3, rooted, reserved for Anna (50)"), detailed);
    }

    [Fact]
    public void A_cutting_group_with_nothing_left_is_left_out_of_the_text()
    {
        var cutting = Cutting(2, spare: 2);
        var reserved = Promised(PromiseOf.Propagation, cutting.Id, count: 2);

        var text = SwapLists.WriteSwap([], [cutting], Everyday, nicknames: false, footer: false, promises: [reserved], details: true);

        Assert.Equal("Available for swap", text);
    }

    [Fact]
    public void A_plant_reserved_for_someone_is_left_out_of_the_text_unless_details_are_on()
    {
        var plant = new Plant { Nickname = "Fern", Spare = SpareMark.UpForSwap };
        var other = new Plant { Nickname = "Aloe", Spare = SpareMark.UpForSwap };
        var reserved = Promised(PromiseOf.Plant, plant.Id, price: 30);

        var plain = SwapLists.WriteSwap([plant, other], [], Everyday, nicknames: false, footer: false, promises: [reserved]);
        var detailed = SwapLists.WriteSwap([plant], [], Everyday, nicknames: false, footer: false, promises: [reserved], details: true);

        Assert.Equal(Lines("Available for swap", "", "Plants", "Aloe"), plain);
        Assert.DoesNotContain("Anna", plain);
        Assert.DoesNotContain("30", plain);
        Assert.Equal(Lines("Available for swap", "", "Plants", "Fern, reserved for Anna (30)"), detailed);
    }
}
