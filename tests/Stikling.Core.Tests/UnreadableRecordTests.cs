using Stikling.Core.Care;
using Stikling.Core.Crosses;
using Stikling.Core.Examples;
using Stikling.Core.Fields;
using Stikling.Core.Lights;
using Stikling.Core.Measurements;
using Stikling.Core.Models;
using Stikling.Core.Moving;
using Stikling.Core.Names;
using Stikling.Core.Orders;
using Stikling.Core.Pests;
using Stikling.Core.Plants;
using Stikling.Core.Pots;
using Stikling.Core.Problems;
using Stikling.Core.Promises;
using Stikling.Core.Propagations;
using Stikling.Core.Rooms;
using Stikling.Core.Sellers;
using Stikling.Core.Settings;
using Stikling.Core.SoilMixes;
using Stikling.Core.Stock;
using Stikling.Core.Sync;
using Stikling.Core.Tidy;
using Stikling.Core.Timeline;
using Stikling.Core.Wishlist;

namespace Stikling.Core.Tests;

/// <summary>
/// What happens when one record of a kind can't be read: whatever decides what to write from all of
/// them fails before it writes anything, and the rest goes on with the records that can be read.
/// </summary>
public class UnreadableRecordTests
{
    private static readonly DateTimeOffset Now = new(2026, 12, 1, 12, 0, 0, TimeSpan.Zero);
    private static readonly DateOnly Today = DateOnly.FromDateTime(Now.UtcDateTime);

    private readonly FixedTime time = new(Now);
    private readonly FakePlantRepository plants = new(stampsDates: true);
    private readonly FakePropagationRepository propagations = new();
    private readonly FakePlaceRepository places = new();
    private readonly FakePhotoRepository photos = new();
    private readonly FakeTimelineRepository timeline = new();
    private readonly FakeCareLogRepository careLogs = new();
    private readonly FakeMeasurementRepository measurements = new();
    private readonly FakeSellerRepository sellers = new();
    private readonly FakePotRepository pots = new();
    private readonly FakeProductRepository products = new();
    private readonly FakeFeedRepository feeds = new();
    private readonly FakeSoilMixRepository mixes = new();
    private readonly FakeSupplyRepository supplies = new();
    private readonly FakeSupplyEntryRepository supplyEntries = new();
    private readonly FakeShoppingItemRepository shopping = new();
    private readonly FakeOrderRepository orders = new();
    private readonly FakeOrderItemRepository orderItems = new();
    private readonly FakeWishRepository wishes = new();

    private static Task Fails(Func<Task> what) => Assert.ThrowsAsync<UnreadableRecordException>(what);

    private async Task<Guid> Seller(string name) =>
        (await Sellers().ChooseAsync(name, SellerKind.Shop)).SellerId!.Value;

    private async Task<Plant> StoredPlant(Action<Plant>? change = null)
    {
        var plant = new Plant { Nickname = "Monstera" };
        change?.Invoke(plant);
        await plants.SaveAsync(plant);
        return plant;
    }

    private async Task<Propagation> StoredPropagation(Action<Propagation>? change = null)
    {
        var propagation = new Propagation { Nickname = "Cutting", StartedOn = Today, InitialCount = 3 };
        change?.Invoke(propagation);
        await propagations.SaveAsync(propagation);
        return propagation;
    }

    private RoomService Rooms() => new(places, plants, propagations, pots);
    private SellerService Sellers() => new(sellers, plants, propagations);
    private PotService Pots() => new(pots, plants, photos, propagations);
    private StockService Stock() => new(supplies, supplyEntries, shopping, products, pots, time);
    private TimelineService Timeline() => new(timeline, photos, measurements, time);
    private WishService Wishes() => new(wishes, photos, time);
    private PlantService Plants() => new(plants, timeline, time);

    private PropagationService Propagations() =>
        new(propagations, plants, timeline, new FakePropagationCareLogRepository(), careLogs, photos, time);

    private OrderService Orders() =>
        new(orders, orderItems, sellers, plants, propagations, Plants(), Propagations(), wishes, Wishes());

    [Fact]
    public async Task A_problem_and_its_updates_stay_when_the_history_cant_be_read()
    {
        var problems = new FakeProblemRepository();
        var updates = new FakeProblemUpdateRepository();
        var problem = new Problem { SubjectId = Guid.NewGuid(), StartedOn = Today, Signs = [nameof(ProblemSign.YellowLeaves)] };
        await problems.SaveAsync(problem);
        var update = new ProblemUpdate { ProblemId = problem.Id, OccurredOn = Today, Note = "Worse" };
        await updates.SaveAsync(update);
        var service = new ProblemService(problems, updates, timeline, time);
        timeline.HasUnreadable = true;

        await Fails(() => service.RemoveAsync(problem));
        await Fails(() => service.RemoveUpdateAsync(update));

        Assert.False(problem.IsDeleted);
        Assert.False(update.IsDeleted);
    }

    [Fact]
    public async Task An_entry_is_not_taken_apart_when_one_of_its_photos_cant_be_read()
    {
        var photoId = Guid.NewGuid();
        var entry = new TimelineEntry { Kind = TimelineKind.Photo, PhotoIds = [photoId] };
        photos.CantRead.Add(photoId);

        await Fails(() => Timeline().CheckRemovableAsync(entry, measurementsToo: false));
    }

    [Fact]
    public async Task A_photo_gets_no_second_entry_because_the_one_listing_it_cant_be_read()
    {
        var photo = new Photo { SubjectType = SubjectType.Plant, SubjectId = Guid.NewGuid() };
        var entry = new TimelineEntry
        {
            SubjectType = SubjectType.Plant, SubjectId = photo.SubjectId, Kind = TimelineKind.Photo, PhotoIds = [photo.Id]
        };
        await timeline.AddAsync(entry);
        timeline.CantRead.Add(entry.Id);

        await Fails(() => Timeline().EnsureOnHistoryAsync(photo));

        Assert.Single(timeline.Entries);
    }

    [Fact]
    public async Task No_plant_is_potted_up_into_one_when_the_plants_cant_all_be_read()
    {
        var into = await StoredPlant();
        var propagation = await StoredPropagation();
        plants.HasUnreadable = true;

        await Fails(() => Propagations().PotUpAsync(propagation, new PotUpRequest(1, Today, IntoPlantId: into.Id)));

        plants.HasUnreadable = false;
        Assert.Single(await plants.GetAllAsync());
    }

    [Fact]
    public async Task A_pot_is_not_counted_free_from_part_of_the_plants()
    {
        plants.HasUnreadable = true;

        await Fails(() => Pots().InUseAsync(Guid.NewGuid()));
    }

    [Fact]
    public async Task A_list_read_goes_on_without_it()
    {
        await StoredPlant();
        plants.HasUnreadable = true;

        Assert.Single(await plants.GetAllAsync());
    }

    [Fact]
    public async Task A_watering_is_logged_but_no_feed_is_added_from_part_of_the_log()
    {
        var feed = new Feed { Name = "Grow", Products = [new() { Name = "Grow", Amount = 1 }] };
        await feeds.SaveAsync(feed);
        var plant = await StoredPlant(p => (p.WateringFeedId, p.WateringFeedEvery) = (feed.Id, 1));
        var care = new CareService(careLogs, timeline, plants, feeds, products, new FakeOwnCareKindRepository(), time);
        Assert.NotNull(await care.FeedDueWithWateringAsync(plant.Id));
        careLogs.HasUnreadable = true;

        Assert.Null(await care.FeedDueWithWateringAsync(plant.Id));
        await care.LogManyAsync([plant.Id], CareKind.Watered, Today, notes: null, value => value.ToString());

        Assert.Equal(CareKind.Watered, Assert.Single(careLogs.Logs).Kind);
    }

    [Fact]
    public async Task No_own_kind_of_care_is_added_renamed_or_recounted()
    {
        var kinds = new FakeOwnCareKindRepository();
        var service = new OwnCareKindService(kinds, careLogs);
        var kind = await service.AddAsync("Shower", CareKind.Watered, onHistory: false);

        kinds.HasUnreadable = true;
        await Fails(() => service.AddAsync("Polish", null, onHistory: false));
        await Fails(() => service.RenameAsync(kind.Id, "Rinse"));

        kinds.HasUnreadable = false;
        careLogs.HasUnreadable = true;
        await Fails(() => service.SetCountsAsAsync(kind.Id, null, alsoChangeEntries: true));

        var stored = Assert.Single(kinds.Kinds.Values);
        Assert.Equal("Shower", stored.Name);
        Assert.Equal(CareKind.Watered, stored.CountsAs);
    }

    [Fact]
    public async Task The_example_is_not_removed()
    {
        var entry = new TimelineEntry { SubjectType = SubjectType.Plant, SubjectId = ExampleFamily.PlantIds[0], OccurredAt = Now };
        await timeline.AddAsync(entry);
        var service = new ExampleService(plants, propagations, photos, timeline, careLogs,
            new FakePropagationCareLogRepository(), new NoExamplePhotos(), time);
        careLogs.HasUnreadable = true;

        await Fails(service.RemoveAsync);

        Assert.False(entry.IsDeleted);
    }

    [Fact]
    public async Task No_own_field_is_added_or_renamed()
    {
        var fields = new FakeOwnFieldRepository();
        var service = new OwnFieldService(fields, plants);
        var field = await service.AddAsync("Smell", OwnFieldKind.Choice, ["Sweet"]);

        fields.HasUnreadable = true;
        await Fails(() => service.AddAsync("Height", OwnFieldKind.Text));
        await Fails(() => service.RenameAsync(field.Id, "Scent"));

        fields.HasUnreadable = false;
        plants.HasUnreadable = true;
        await Fails(() => service.RenameChoiceAsync(field.Id, "Sweet", "Sour"));

        var stored = Assert.Single(fields.Fields.Values);
        Assert.Equal("Smell", stored.Name);
        Assert.Equal(["Sweet"], stored.Choices);
    }

    [Fact]
    public async Task Nothing_is_moved()
    {
        var room = places.Add("Living room");
        await StoredPlant(p => p.PlaceId = room.Id);
        var service = new MovingService(places, plants, propagations, timeline, time);
        propagations.HasUnreadable = true;

        await Fails(() => service.MoveAsync(new MovePlan(Today, [new RoomPlan(room.Id, RoomMove.GoesTo, "Lounge")])));

        Assert.Single(places.Places);
        Assert.Empty(timeline.Entries);
    }

    [Fact]
    public async Task No_place_is_made_renamed_or_removed_but_one_that_is_there_can_be_picked()
    {
        var room = places.Add("Living room");
        places.HasUnreadable = true;

        Assert.Equal(room.Id, await Rooms().PlaceIdAsync("Living room"));
        await Fails(() => Rooms().PlaceIdAsync("Kitchen"));
        await Fails(() => Rooms().RenameAsync(room.Id, "Lounge"));
        await Fails(() => Rooms().RemoveAsync(room.Id));

        var stored = Assert.Single(places.Places.Values);
        Assert.Equal("Living room", stored.Name);
        Assert.False(stored.IsDeleted);
    }

    [Fact]
    public async Task A_place_with_something_unreadable_in_it_stays()
    {
        var room = places.Add("Living room");
        plants.HasUnreadable = true;

        await Fails(() => Rooms().RemoveAsync(room.Id));

        Assert.False(room.IsDeleted);
    }

    [Fact]
    public async Task No_seller_is_made_changed_merged_or_deleted()
    {
        var one = await Seller("Fair");
        var other = await Seller("Market");
        var plant = await StoredPlant(p => p.SellerId = one);
        await StoredPlant(p => p.Source = "A stall");
        sellers.HasUnreadable = true;

        Assert.Equal(one, await Seller("Fair"));
        await Fails(() => Seller("Nursery"));
        await Fails(() => Sellers().AdoptSourcesAsync());
        await Fails(() => Sellers().UpdateAsync(one, "Fairground", SellerKind.Shop, null));
        await Fails(() => Sellers().MergeAsync(one, other));
        await Fails(() => Sellers().DeleteAsync(one));

        Assert.Equal(2, sellers.Sellers.Values.Count(s => !s.IsDeleted));
        Assert.Equal(one, plant.SellerId);
    }

    [Fact]
    public async Task No_seller_is_taken_off_some_records_and_not_others()
    {
        var seller = await Seller("Fair");
        var plant = await StoredPlant(p => p.SellerId = seller);
        propagations.HasUnreadable = true;

        await Fails(() => Sellers().DeleteAsync(seller));

        Assert.Equal(seller, plant.SellerId);
        Assert.False(sellers.Sellers[seller].IsDeleted);
    }

    [Fact]
    public async Task No_pot_is_made_from_text_or_deleted()
    {
        var pot = new Pot { Name = "Blue" };
        await pots.SaveAsync(pot);
        await StoredPropagation(p => p.Container = "Terracotta");
        pots.HasUnreadable = true;

        await Fails(() => Pots().ChooseContainerAsync("White"));
        await Fails(() => Pots().AdoptContainersAsync());

        pots.HasUnreadable = false;
        photos.HasUnreadable = true;
        await Fails(() => Pots().DeleteAsync(pot.Id));

        Assert.False(Assert.Single(pots.Pots.Values).IsDeleted);
    }

    [Fact]
    public async Task Stock_is_not_given_back_thrown_away_or_listed_twice()
    {
        var supply = new Supply { Name = "Bark" };
        await supplies.SaveAsync(supply);
        var pot = new Pot { Name = "Blue" };
        supplyEntries.HasUnreadable = true;
        shopping.HasUnreadable = true;

        await Fails(() => Stock().ReturnAsync(Guid.NewGuid()));
        await Fails(() => Stock().DeleteSupplyAsync(supply.Id));
        await Fails(() => Stock().AddPotAsync(pot));

        Assert.False(supply.IsDeleted);
        Assert.Equal(0, shopping.Saves);
    }

    [Fact]
    public async Task A_batch_is_not_deleted()
    {
        var batches = new FakeSoilBatchRepository();
        var batch = new SoilBatch();
        await batches.SaveAsync(batch);
        var mixings = new FakeBatchMixingRepository { HasUnreadable = true };
        var service = new SoilBatchService(batches, mixings, mixes, supplies, Stock(), time);

        await Fails(() => service.DeleteBatchAsync(batch.Id));

        Assert.False(batch.IsDeleted);
    }

    [Fact]
    public async Task Nothing_is_tidied_away()
    {
        var product = new Product { Name = "Soap" };
        await products.SaveAsync(product);
        var mix = new SoilMix { Name = "Chunky", Ingredients = [new() { Name = "Bark", Amount = 100 }] };
        var plant = await StoredPlant(p => p.Tags = ["Rare"]);
        var putOffs = new FakePutOffRepository();
        var service = new TidyService(plants, propagations, photos, places, products, careLogs,
            new FakePropagationCareLogRepository(), feeds, supplies, mixes, putOffs);
        plants.HasUnreadable = true;
        careLogs.HasUnreadable = true;

        await Fails(() => service.RemoveTagAsync("Rare"));
        await Fails(() => service.RemoveProductAsync(product.Id));
        await Fails(() => service.RemoveMixAsync(mix.Id));
        await Fails(() => Plants().RenameTagAsync("Rare", "Common"));

        Assert.Equal(["Rare"], plant.Tags);
        Assert.False(product.IsDeleted);
    }

    [Fact]
    public async Task No_measurement_is_removed_and_no_own_measure_made()
    {
        var ownKinds = new FakeOwnMeasureKindRepository();
        var service = new MeasurementService(measurements, ownKinds, timeline, time);
        var kind = await service.AddOwnKindAsync("Span", isLength: true);
        var entry = new TimelineEntry { SubjectType = SubjectType.Plant, SubjectId = Guid.NewGuid() };
        var measurement = new Measurement { EntryId = entry.Id, Kind = MeasureKind.Height, Value = 4 };
        measurements.Measurements[measurement.Id] = measurement;

        measurements.HasUnreadable = true;
        ownKinds.HasUnreadable = true;
        await Fails(() => service.RemoveForEntryAsync(entry.Id));
        await Fails(() => service.AddOwnKindAsync("Girth", isLength: true));
        await Fails(() => service.RenameOwnKindAsync(kind.Id, "Reach"));

        Assert.False(measurement.IsDeleted);
        Assert.Equal("Span", Assert.Single(ownKinds.Kinds.Values).Name);
    }

    [Fact]
    public async Task An_order_is_not_added_to_or_deleted()
    {
        var order = new Order { SellerName = "Fair", OrderedOn = Today };
        await orders.SaveAsync(order);
        var plant = await StoredPlant();
        var wish = new Wish { Genus = "Hoya" };
        await wishes.SaveAsync(wish);
        orderItems.HasUnreadable = true;

        await Fails(() => Orders().AddPlantAsync(order.Id, plant.Id));
        await Fails(() => Orders().AddWishAsync(order.Id, wish.Id));
        await Fails(() => Orders().DeleteAsync(order.Id));

        Assert.False(order.IsDeleted);
        Assert.Empty(orderItems.Items);
    }

    [Fact]
    public async Task A_shelf_is_not_marked_lit()
    {
        var lights = new FakeGrowLightRepository { HasUnreadable = true };

        await Fails(() => new GrowLightService(lights).SetLitAsync(Guid.NewGuid(), lit: true));

        Assert.Equal(0, lights.Saves);
    }

    [Fact]
    public async Task A_name_note_is_not_written()
    {
        var notes = new FakeNameNoteRepository { HasUnreadable = true };
        var names = new PlantNameService(new FakePlantNameSource(PlantNameData.Empty), plants, propagations,
            new SettingsService(new FakeSettingsRepository()), new FakeDeviceLanguages());

        await Fails(() => new NameNoteService(notes, names).SaveAsync(NameLevel.Genus, "Hoya", null, null, "Likes it dry"));

        Assert.Equal(0, notes.Saves);
    }

    [Fact]
    public async Task No_seed_lot_is_made_from_a_cross()
    {
        var lots = new FakeSeedLotRepository { HasUnreadable = true };
        var service = new CrossService(new FakeCrossRepository(), lots, new FakeGerminationTestRepository(), plants, propagations);

        await Fails(() => service.LotFromCrossAsync(new Cross()));
    }

    [Fact]
    public async Task Nothing_is_reserved_when_the_other_reservations_cant_all_be_counted()
    {
        var propagation = await StoredPropagation();
        var promises = new FakePromiseRepository { HasUnreadable = true };
        var service = new PromiseService(promises, propagations, plants, new FakeSeedLotRepository(), new FakePollenRepository(),
            timeline, new FakePropagationCareLogRepository(), careLogs, photos, new SettingsService(new FakeSettingsRepository()), time);

        await Fails(() => service.SaveAsync(new Promise
        {
            Of = PromiseOf.Propagation, SubjectId = propagation.Id, To = "A friend", Count = 1, MadeOn = Today
        }));

        Assert.Equal(0, promises.Saves);
    }

    [Fact]
    public async Task A_pest_treatment_or_case_is_not_deleted()
    {
        var treatments = new FakePestTreatmentRepository();
        var cases = new FakePestCaseRepository();
        var service = new PestPhotoService(timeline, treatments, cases, time);
        var treatment = new PestTreatment { CaseId = Guid.NewGuid() };
        timeline.HasUnreadable = true;

        await Fails(() => service.RemoveTreatmentAsync(treatment));

        treatments.HasUnreadable = true;
        await Fails(() => service.DeleteCaseAsync(new PestCase()));
    }

    [Fact]
    public async Task A_problem_is_not_removed()
    {
        var problems = new FakeProblemRepository();
        var updates = new FakeProblemUpdateRepository { HasUnreadable = true };
        var problem = new Problem();
        var service = new ProblemService(problems, updates, timeline, time);

        await Fails(() => service.RemoveAsync(problem));

        Assert.False(problem.IsDeleted);
    }

    [Fact]
    public async Task An_entry_stays_with_its_measurements()
    {
        var entry = new TimelineEntry
        {
            SubjectType = SubjectType.Plant, SubjectId = Guid.NewGuid(), Kind = TimelineKind.Note, Text = "New leaf",
            OccurredAt = Now.AddDays(-1)
        };
        await timeline.AddAsync(entry);
        measurements.HasUnreadable = true;

        await Fails(() => Timeline().RemoveAsync(entry.Id));
        await Fails(() => Timeline().CorrectAsync(entry, "New leaf", Today.AddDays(-3)));

        Assert.False(entry.IsDeleted);
        Assert.Equal(Now.AddDays(-1), entry.OccurredAt);
        Assert.Empty(timeline.Updated);
    }

    [Fact]
    public async Task An_entry_emptied_of_photos_stays_when_its_measurements_cant_be_read()
    {
        var subject = Guid.NewGuid();
        var photoId = Guid.NewGuid();
        var entry = new TimelineEntry
        {
            SubjectType = SubjectType.Plant, SubjectId = subject, Kind = TimelineKind.Photo, PhotoIds = [photoId], OccurredAt = Now
        };
        await timeline.AddAsync(entry);
        measurements.HasUnreadable = true;

        await Timeline().RemoveEmptiedEntriesAsync(subject, photoId);

        Assert.False(entry.IsDeleted);
    }

    [Fact]
    public async Task A_photo_is_not_put_back_without_its_line()
    {
        var store = new NoTimelineStore();
        var plant = await StoredPlant();
        var removedAt = Now.AddDays(-1);
        var photo = new Photo { SubjectId = plant.Id, CreatedAt = removedAt, UpdatedAt = removedAt, DeletedAt = removedAt };
        await store.PutAsync(RecordKinds.Photos, photo);
        var service = new RecentlyRemovedService(store, plants, propagations, photos, timeline, new ImagesHere(), time);

        await Fails(() => service.PutBackAsync(new RemovedItem(RemovedKind.Photo, photo.Id, removedAt, "", null, null, null)));

        Assert.Empty(photos.Photos);
    }

    [Fact]
    public async Task A_wish_is_not_deleted()
    {
        var wish = new Wish { Genus = "Hoya" };
        await wishes.SaveAsync(wish);
        photos.HasUnreadable = true;

        await Fails(() => Wishes().DeleteAsync(wish.Id));

        Assert.False(wish.IsDeleted);
    }

    [Fact]
    public async Task No_numbers_are_planned_for_everything()
    {
        await StoredPlant();
        propagations.HasUnreadable = true;

        await Fails(() => new CollectionNumberService(plants, propagations).PlanAsync());
    }

    [Fact]
    public async Task A_plant_is_not_deleted_or_potted_with_another()
    {
        var plant = await StoredPlant();
        var into = await StoredPlant();
        plants.HasUnreadable = true;

        await Fails(() => Plants().DeleteAsync(plant, value => value.ToString()));
        await Fails(() => Plants().PotTogetherAsync(plant, into, Today, value => value.ToString()));

        Assert.False(plant.IsDeleted);
        Assert.Null(plant.PottedWithPlantId);
    }

    [Fact]
    public async Task The_covers_are_not_carried_over_from_part_of_the_plants()
    {
        await StoredPlant();
        plants.HasUnreadable = true;

        await Fails(() => Propagations().CarryCoversAsync());
    }

    private sealed class NoExamplePhotos : IExamplePhotos
    {
        public Task<(int Width, int Height)> StoreAsync(Guid photoId, string fileName) => Task.FromResult((1, 1));

        public Task RemoveBytesAsync(Guid photoId) => Task.CompletedTask;
    }

    private sealed class ImagesHere : IRemovedPhotoImages
    {
        public Task<bool> HasBytesAsync(Guid id) => Task.FromResult(true);

        public Task QueueUploadAsync(Guid id) => Task.CompletedTask;
    }

    private sealed class NoTimelineStore : IRecordStore
    {
        private readonly InMemoryRecordStore stored = new();

        public Task<List<T>> GetAllAsync<T>(RecordKind<T> kind) where T : Entity =>
            kind.Name == RecordKinds.Timeline.Name && EveryRecord.IsRequired
                ? Task.FromException<List<T>>(new UnreadableRecordException(kind.Name))
                : stored.GetAllAsync(kind);

        public Task<T?> GetAsync<T>(RecordKind<T> kind, Guid id) where T : Entity => stored.GetAsync(kind, id);

        public Task<long> CountAsync<T>(RecordKind<T> kind) where T : Entity => stored.CountAsync(kind);

        public Task PutAsync<T>(RecordKind<T> kind, T value) where T : Entity => stored.PutAsync(kind, value);
    }
}
