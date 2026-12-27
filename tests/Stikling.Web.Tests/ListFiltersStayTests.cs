using Bunit;
using Microsoft.AspNetCore.Components;
using Microsoft.Extensions.DependencyInjection;
using Stikling.Core;
using Stikling.Core.Care;
using Stikling.Core.Products;
using Stikling.Web.Components;
using Stikling.Core.Crosses;
using Stikling.Core.Flowering;
using Stikling.Core.Models;
using Stikling.Core.Plants;
using Stikling.Core.Propagations;
using Stikling.Core.Wishlist;
using Stikling.Web.Services;
using PlantsPage = Stikling.Web.Pages.Plants;
using PropagationsPage = Stikling.Web.Pages.Propagations;

namespace Stikling.Web.Tests;

/// <summary>The Plants and Propagations lists keep their search and filters when they are left and opened again.</summary>
public class ListFiltersStayTests : PlantPageTestSupport
{
    // The pages read many stores before they show the list, which takes longer than a second on a busy computer
    private static readonly TimeSpan Patience = TimeSpan.FromSeconds(10);

    public ListFiltersStayTests()
    {
        Services.AddSingleton(new Announcer());
        Services.AddSingleton(EmptyRepository.Of<IFloweringMarkRepository>());
        Services.AddSingleton(new SavedViewService(EmptyRepository.Of<ISavedViewRepository>()));
        Services.AddSingleton(new WishService(EmptyRepository.Of<IWishRepository>(), PhotoStore, Clock));
        Services.AddSingleton(new PollenService(EmptyRepository.Of<IPollenRepository>(), PlantStore));
        Services.AddSingleton(new SitterSheetActions(JSInterop.JSRuntime));
        Services.AddSingleton(new ExperimentCardService(JSInterop.JSRuntime));
    }

    [Fact]
    public async Task List_and_detail_keep_separate_notices_and_saved_care_closes_before_a_failed_reload()
    {
        JSInterop.SetupModule("./js/sidepane.js").Setup<bool>("isWide").SetResult(true);
        var fail = false;
        var logs = new InMemoryCareLogs();
        Services.AddSingleton(StubRepository.Of<ICareLogRepository>(
            new Dictionary<(Type, string), Func<object?[]?, object?>>
            {
                [(typeof(IRepository<CareLog>), "GetAllAsync")] = _ => fail
                    ? Task.FromException<IReadOnlyList<CareLog>>(new UnreadableRecordException("careLogs"))
                    : logs.GetAllAsync()
            }));
        Services.AddSingleton(EmptyRepository.Of<IProductRepository>());
        Services.AddSingleton<OwnCareKindService>();
        Services.AddSingleton(provider => new CareService(logs, TimelineStore, PlantStore,
            provider.GetRequiredService<Stikling.Core.Feeds.IFeedRepository>(),
            provider.GetRequiredService<IProductRepository>(), provider.GetRequiredService<IOwnCareKindRepository>(), Clock));
        var plant = await AddPlantAsync("Ada");
        Services.GetRequiredService<NavigationManager>().NavigateTo($"plants?open={plant.Id}");
        var page = Render<RecordBoundary>(p => p
            .AddCascadingValue(new RouteData(typeof(PlantsPage), new Dictionary<string, object?>()))
            .AddCascadingValue(Editor)
            .AddChildContent<PlantsPage>());
        var list = page.FindComponent<PlantsPage>();
        list.WaitForAssertion(() => Assert.NotEmpty(list.FindAll(".side-pane")), Patience);
        var detail = list.FindComponent<Pages.PlantDetail>();
        await detail.WaitForElementAsync("[data-shortcut=water]", Patience);
        page.Find("input[type=search]").Input("Ada");
        page.Find(".side-pane [data-shortcut=water]").Click();
        var sheet = await detail.WaitForElementAsync(".care-sheet button.btn-primary", Patience);

        page.Find("#care-date").Change(Today.ToString("yyyy-MM-dd"));
        fail = true;
        await sheet.ClickAsync(new());
        Assert.Single(logs.Records);
        page.WaitForAssertion(() =>
        {
            Assert.Empty(page.FindAll(".care-sheet"));
            Assert.Contains("page isn't up to date", page.Find(".side-pane .record-notice.in-pane").TextContent);
        }, Patience);
        await page.InvokeAsync(Services.GetRequiredService<SyncRunner>().NotifyChanged);
        page.WaitForAssertion(() =>
        {
            Assert.Single(page.FindAll(".record-notice.in-pane"));
            Assert.Single(page.FindAll(".record-notice:not(.in-pane)"));
        }, Patience);
    }

    [Fact]
    public async Task Plants_opens_with_the_search_and_the_filters_it_was_left_with()
    {
        await AddAsync("Ada", "big");
        await AddAsync("Anna", null);
        await AddAsync("Bo", "big");
        await AddAsync("Abe", "big", PlantStatus.Died);
        var list = await OpenAsync<PlantsPage>("plants");
        Shows(list, "Ada", "Anna", "Bo");

        list.Find("input[type=search]").Input("a");
        list.Find("#status-All").Change(true);
        TagChip(list).Click();
        Shows(list, "Abe", "Ada");

        await LeaveAsync();
        list = await OpenAsync<PlantsPage>("plants");

        Shows(list, "Abe", "Ada");
        Assert.Equal("a", list.Find("input[type=search]").GetAttribute("value"));
        Assert.True(list.Find("#status-All").HasAttribute("checked"));
    }

    [Fact]
    public async Task A_filter_from_the_address_leaves_it_so_Back_does_not_bring_it_back()
    {
        await AddAsync("Ada", "big");
        await AddAsync("Bo", null);
        var list = await OpenAsync<PlantsPage>("plants?tag=big");
        Shows(list, "Ada");
        Assert.EndsWith("/plants", Services.GetRequiredService<NavigationManager>().Uri);

        TagChip(list).Click();
        Shows(list, "Ada", "Bo");
        await LeaveAsync();
        list = await OpenAsync<PlantsPage>("plants");

        Shows(list, "Ada", "Bo");
    }

    [Fact]
    public async Task A_link_to_a_tag_starts_over_from_that_tag()
    {
        await AddAsync("Ada", "big");
        await AddAsync("Bo", "big", PlantStatus.Died);
        await AddAsync("Carl", null);
        var list = await OpenAsync<PlantsPage>("plants");
        list.Find("input[type=search]").Input("carl");
        Shows(list, "Carl");

        await LeaveAsync();
        list = await OpenAsync<PlantsPage>("plants?tag=big");

        Shows(list, "Ada", "Bo");
    }

    [Fact]
    public async Task A_link_to_a_tag_works_while_the_list_is_open_too()
    {
        await AddAsync("Ada", "big");
        await AddAsync("Bo", null);
        var list = await OpenAsync<PlantsPage>("plants");
        list.Find("input[type=search]").Input("bo");
        Shows(list, "Bo");

        // Twice, since the first time takes the tag out of the address again
        for (var i = 0; i < 2; i++)
        {
            Services.GetRequiredService<NavigationManager>().NavigateTo("plants?tag=big");
            Shows(list, "Ada");
            TagChip(list).Click();
            Shows(list, "Ada", "Bo");
        }
    }

    [Fact]
    public async Task A_tag_that_is_gone_since_is_left_out()
    {
        var ada = await AddAsync("Ada", "big");
        await AddAsync("Bo", null);
        var list = await OpenAsync<PlantsPage>("plants");
        TagChip(list).Click();
        Shows(list, "Ada");

        await LeaveAsync();
        ada.Tags = [];
        await PlantStore.SaveAsync(ada);
        list = await OpenAsync<PlantsPage>("plants");

        Shows(list, "Ada", "Bo");
    }

    [Fact]
    public async Task Propagations_opens_with_the_search_and_the_status_it_was_left_with()
    {
        var cuttings = Services.GetRequiredService<IPropagationRepository>();
        await cuttings.SaveAsync(new Propagation { Nickname = "Ada", StartedOn = Today });
        await cuttings.SaveAsync(new Propagation { Nickname = "Bo", StartedOn = Today });
        var list = await OpenAsync<PropagationsPage>("propagations");
        Shows(list, "Ada", "Bo");

        list.Find("input[type=search]").Input("ad");
        list.Find("#progress-All").Change(true);
        await LeaveAsync();
        list = await OpenAsync<PropagationsPage>("propagations");

        Shows(list, "Ada");
        Assert.True(list.Find("#progress-All").HasAttribute("checked"));
    }

    private async Task<Plant> AddAsync(string name, string? tag, PlantStatus status = PlantStatus.Active)
    {
        var plant = new Plant { Nickname = name, Tags = tag is null ? [] : [tag], Status = status };
        await PlantStore.SaveAsync(plant);
        return plant;
    }

    private async Task<IRenderedComponent<T>> OpenAsync<T>(string address) where T : IComponent
    {
        Services.GetRequiredService<NavigationManager>().NavigateTo(address);
        var page = Render<T>();
        await page.WaitForElementAsync("input[type=search]", Patience);
        return page;
    }

    // Opening a plant puts the list away
    private async Task LeaveAsync()
    {
        await DisposeComponentsAsync();
        Services.GetRequiredService<NavigationManager>().NavigateTo("plants/1");
    }

    private static AngleSharp.Dom.IElement TagChip(IRenderedComponent<PlantsPage> page) =>
        page.FindAll("button").Single(b => b.TextContent.Trim() == "big");

    private static void Shows<T>(IRenderedComponent<T> page, params string[] names) where T : IComponent =>
        page.WaitForAssertion(() => Assert.Equal(names, page.FindAll(".item-name").Select(n => n.TextContent.Trim())), Patience);
}
