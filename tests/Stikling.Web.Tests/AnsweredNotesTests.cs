using Bunit;
using Microsoft.AspNetCore.Components;
using Microsoft.Extensions.DependencyInjection;
using Microsoft.Extensions.Logging;
using Stikling.Core.Away;
using Stikling.Core.Care;
using Stikling.Core.Crosses;
using Stikling.Core.Examples;
using Stikling.Core.Feeds;
using Stikling.Core.Flowering;
using Stikling.Core.Lights;
using Stikling.Core.Models;
using Stikling.Core.Orders;
using Stikling.Core.People;
using Stikling.Core.Pests;
using Stikling.Core.Plants;
using Stikling.Core.Pots;
using Stikling.Core.Problems;
using Stikling.Core.Products;
using Stikling.Core.Promises;
using Stikling.Core.Propagations;
using Stikling.Core.Rooms;
using Stikling.Core.Sellers;
using Stikling.Core.Settings;
using Stikling.Core.Stocktake;
using Stikling.Core.Timeline;
using Stikling.Core.Today;
using Stikling.Core.Wishlist;
using Stikling.Web.Services;
using HomePage = Stikling.Web.Pages.Home;
using PlantPage = Stikling.Web.Pages.PlantDetail;

namespace Stikling.Web.Tests;

/// <summary>
/// A note that came back on Today and was ticked Done says so in the history, and the buttons on
/// Today name the note they are for. The stores and the day come from the plant page's tests, with
/// the services Today asks for added the way its own tests add them.
/// </summary>
public class AnsweredNotesTests : PlantPageTestSupport
{
    public AnsweredNotesTests()
    {
        // Everything is made when it is first asked for, since BUnit closes its provider once a service
        // has been read, and the tile services register the system clock after the fixed one
        var putOffs = new PutOffService(EmptyRepository.Of<IPutOffRepository>());

        Services.AddLogging(builder => builder.SetMinimumLevel(LogLevel.None));
        Services.AddSingleton(putOffs);
        Services.AddSingleton(new AppBadge(JSInterop.JSRuntime));
        Services.AddSingleton(provider => new ScreenAwake(JSInterop.JSRuntime, provider.GetRequiredService<SettingsService>()));
        Services.AddSingleton(provider => new YearCardService(JSInterop.JSRuntime, provider.GetRequiredService<DeviceFiles>()));
        Services.AddSingleton(new Announcer());
        Services.AddSingleton(EmptyRepository.Of<IFloweringMarkRepository>());
        Services.AddSingleton(new SitterSheetService(EmptyRepository.Of<ISitterSheetRepository>()));
        Services.AddSingleton(provider => new TourService(provider.GetRequiredService<NavigationManager>(), JSInterop.JSRuntime));
        Services.AddSingleton(provider => new OwnCareKindService(EmptyRepository.Of<IOwnCareKindRepository>(),
            provider.GetRequiredService<ICareLogRepository>()));
        Services.AddSingleton(provider => new ShareInbox(JSInterop.JSRuntime, provider.GetRequiredService<PhotoService>()));
        Services.AddSingleton(provider => new CareService(provider.GetRequiredService<ICareLogRepository>(),
            provider.GetRequiredService<ITimelineRepository>(), provider.GetRequiredService<IPlantRepository>(),
            EmptyRepository.Of<IFeedRepository>(), EmptyRepository.Of<IProductRepository>(),
            EmptyRepository.Of<IOwnCareKindRepository>(), Clock));
        Services.AddSingleton(provider => new CareIntervalService(provider.GetRequiredService<CareService>(),
            provider.GetRequiredService<ICareLogRepository>(), EmptyRepository.Of<IFeedRepository>(),
            EmptyRepository.Of<IProductRepository>(), EmptyRepository.Of<IOwnCareKindRepository>(), Clock));
        Services.AddSingleton(provider => new WateringAnswers(provider.GetRequiredService<CareService>(),
            provider.GetRequiredService<ICareLogRepository>(), putOffs, Clock));
        Services.AddSingleton(provider => new ExampleService(provider.GetRequiredService<IPlantRepository>(),
            provider.GetRequiredService<IPropagationRepository>(), provider.GetRequiredService<IPhotoRepository>(),
            provider.GetRequiredService<ITimelineRepository>(), provider.GetRequiredService<ICareLogRepository>(),
            EmptyRepository.Of<IPropagationCareLogRepository>(), EmptyRepository.Of<IExamplePhotos>(), Clock));
        Services.AddSingleton(provider => new OrderService(EmptyRepository.Of<IOrderRepository>(),
            EmptyRepository.Of<IOrderItemRepository>(), new NoSellers(), provider.GetRequiredService<IPlantRepository>(),
            provider.GetRequiredService<IPropagationRepository>(), provider.GetRequiredService<PlantService>(),
            provider.GetRequiredService<PropagationService>(), EmptyRepository.Of<IWishRepository>(),
            new WishService(EmptyRepository.Of<IWishRepository>(), provider.GetRequiredService<IPhotoRepository>(), Clock)));
        Services.AddSingleton(provider => new TodayService(provider.GetRequiredService<IPlantRepository>(),
            provider.GetRequiredService<IPropagationRepository>(), provider.GetRequiredService<ITimelineRepository>(),
            provider.GetRequiredService<IPhotoRepository>(), provider.GetRequiredService<IPestCaseRepository>(),
            provider.GetRequiredService<IPestTreatmentRepository>(), provider.GetRequiredService<ICareLogRepository>(),
            EmptyRepository.Of<IPropagationCareLogRepository>(), EmptyRepository.Of<IPotRepository>(),
            EmptyRepository.Of<ICareIntervalRepository>(), EmptyRepository.Of<IFeedRepository>(),
            provider.GetRequiredService<SettingsService>(), putOffs,
            provider.GetRequiredService<GrowLightService>(), provider.GetRequiredService<AwayService>(),
            provider.GetRequiredService<OwnCareKindService>(), provider.GetRequiredService<ProblemService>(),
            provider.GetRequiredService<RoomService>(), provider.GetRequiredService<OrderService>(),
            EmptyRepository.Of<IStocktakeRepository>(), Clock));
        Services.AddSingleton(new PropagationCareService(EmptyRepository.Of<IPropagationCareLogRepository>(), Clock));
        Services.AddSingleton(provider => new UnitForms(
            provider.GetRequiredService<PropagationService>(),
            provider.GetRequiredService<RoomService>(),
            provider.GetRequiredService<IPlantRepository>(),
            Clock));
        Services.AddSingleton(new PollenService(EmptyRepository.Of<IPollenRepository>(), EmptyRepository.Of<IPlantRepository>()));
        Services.AddSingleton(new ExperimentCardService(JSInterop.JSRuntime));
        Services.AddSingleton(Clock);
    }

    [Fact]
    public async Task A_note_ticked_done_on_today_says_it_came_back_in_the_history()
    {
        var plant = await AddPlantAsync("Basil");
        await AddComingBackNoteAsync(plant, "Smells of summer", doneOn: Today);

        var page = PlantPage(plant.Id);

        page.WaitForAssertion(() =>
            Assert.Contains("Came back on", page.Find(".entry-comes-back").TextContent));
    }

    [Fact]
    public async Task A_note_still_waiting_to_come_back_says_it_comes_back()
    {
        var plant = await AddPlantAsync("Basil");
        await AddComingBackNoteAsync(plant, "Smells of summer");

        var page = PlantPage(plant.Id);

        page.WaitForAssertion(() =>
        {
            var line = page.Find(".entry-comes-back").TextContent;
            Assert.Contains("Comes back on", line);
            Assert.DoesNotContain("Came back on", line);
        });
    }

    [Fact]
    public async Task Two_notes_on_the_same_plant_have_buttons_with_names_of_their_own()
    {
        var plant = await AddPlantAsync("Basil");
        await AddComingBackNoteAsync(plant, "Smells of summer");
        await AddComingBackNoteAsync(plant, "Needs more light");

        var page = Render<HomePage>();

        page.WaitForAssertion(() =>
        {
            var written = page.Find(".coming-back-written").TextContent.Trim();
            var labels = page.FindAll(".coming-back-actions button")
                .Select(button => button.GetAttribute("aria-label"))
                .ToList();
            Assert.Equal(4, labels.Count);
            Assert.Contains($"Done, Basil, Smells of summer, {written}", labels);
            Assert.Contains($"Done, Basil, Needs more light, {written}", labels);
            Assert.Contains($"Again next year, Basil, Smells of summer, {written}", labels);
            Assert.Contains($"Again next year, Basil, Needs more light, {written}", labels);
        });
    }

    [Fact]
    public async Task A_long_note_over_two_lines_is_joined_and_cut_in_the_buttons_name()
    {
        var plant = await AddPlantAsync("Basil");
        await AddComingBackNoteAsync(plant,
            "First line of the note and the second\nline carries on with more words here and even more after");

        var page = Render<HomePage>();

        page.WaitForAssertion(() =>
        {
            var written = page.Find(".coming-back-written").TextContent.Trim();
            var done = page.FindAll(".coming-back-actions button")[0];
            Assert.Equal($"Done, Basil, First line of the note and the second line carries on with m…, {written}",
                done.GetAttribute("aria-label"));
        });
    }

    [Fact]
    public async Task A_cut_never_goes_through_the_two_halves_of_an_emoji()
    {
        var plant = await AddPlantAsync("Basil");
        await AddComingBackNoteAsync(plant,
            "First line of the note and the second\nline carries on today🌱 words here and more after that");

        var page = Render<HomePage>();

        page.WaitForAssertion(() =>
        {
            var written = page.Find(".coming-back-written").TextContent.Trim();
            var done = page.FindAll(".coming-back-actions button")[0];
            Assert.Equal($"Done, Basil, First line of the note and the second line carries on today…, {written}",
                done.GetAttribute("aria-label"));
        });
    }

    [Fact]
    public async Task A_note_without_text_leaves_the_text_out_of_the_buttons_name()
    {
        var plant = await AddPlantAsync("Basil");
        await AddComingBackNoteAsync(plant, null);

        var page = Render<HomePage>();

        page.WaitForAssertion(() =>
        {
            var written = page.Find(".coming-back-written").TextContent.Trim();
            var done = page.FindAll(".coming-back-actions button")[0];
            Assert.Equal($"Done, Basil, {written}", done.GetAttribute("aria-label"));
        });
    }

    private async Task<TimelineEntry> AddComingBackNoteAsync(Plant plant, string? text, DateOnly? doneOn = null)
    {
        var entry = new TimelineEntry
        {
            SubjectType = SubjectType.Plant,
            SubjectId = plant.Id,
            Kind = TimelineKind.Note,
            OccurredAt = new DateTimeOffset(Today.ToDateTime(TimeOnly.MinValue), TimeSpan.Zero),
            Text = text,
            ComesBackOn = Today,
            CameBackDoneOn = doneOn
        };
        await TimelineStore.AddAsync(entry);
        return entry;
    }

    /// <summary>The sellers of a collection with none in it, which the orders service asks for while Today loads.</summary>
    private sealed class NoSellers : ISellerRepository
    {
        public Task<bool> AddAdoptedAsync(Seller item) => throw new NotSupportedException();

        public Task<SellerList> GetSellersAsync() => Task.FromResult(SellerList.None);

        public Task SaveAsync(Seller seller) => Task.CompletedTask;

        public Task DeleteAsync(Guid id) => Task.CompletedTask;
    }
}
