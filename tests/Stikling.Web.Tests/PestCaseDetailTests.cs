using Bunit;
using Microsoft.AspNetCore.Components;
using Microsoft.Extensions.DependencyInjection;
using Stikling.Core.Models;
using Stikling.Core.People;
using Stikling.Core.Pests;
using Stikling.Core.Photos;
using Stikling.Core.Pots;
using Stikling.Core.Timeline;
using Stikling.Core.Today;
using Stikling.Web.Components;
using Stikling.Web.Services;
using PestCaseDetailPage = Stikling.Web.Pages.PestCaseDetail;
using PestsPage = Stikling.Web.Pages.Pests;

namespace Stikling.Web.Tests;

public class PestCaseDetailTests : RoomMapTestSupport
{
    private readonly InMemoryTreatmentPlans planStore = new();
    private readonly InMemoryTreatmentRecipes recipeStore = new();

    public PestCaseDetailTests()
    {
        Services.AddLogging();
        Services.AddSingleton<ITreatmentPlanRepository>(planStore);
        Services.AddSingleton<ITreatmentRecipeRepository>(recipeStore);
        Services.AddSingleton(new PutOffService(EmptyRepository.Of<IPutOffRepository>()));
        Services.AddSingleton(new PestFoundService(PestCaseStore, TimelineStore, Clock));
        Services.AddSingleton(new PestPhotoService(TimelineStore, PestTreatmentStore, PestCaseStore, Clock));
        Services.AddSingleton(new MentionService(TimelineStore, PlantStore, PropagationStore, PestCaseStore,
            PestTreatmentStore, EmptyRepository.Of<IPotRepository>(), Clock));
        // The photo viewer on every case page asks these two
        Services.AddSingleton(new PhotoMarkupService(EmptyRepository.Of<IPhotoMarkupRepository>()));
        Services.AddSingleton(provider => new AccountService(JSInterop.JSRuntime,
            provider.GetRequiredService<NavigationManager>(), new DeviceFiles(JSInterop.JSRuntime),
            new AccountSettings(null, null, null)));
        Services.AddSingleton(provider => new CollectionsService(new DeviceFiles(JSInterop.JSRuntime),
            provider.GetRequiredService<AccountService>(), provider,
            new IndexedDbSyncStore(JSInterop.JSRuntime), provider.GetRequiredService<NavigationManager>(),
            JSInterop.JSRuntime));
    }

    /// <summary>The case page, as someone with full rights sees it.</summary>
    private IRenderedComponent<PestCaseDetailPage> CasePage(Guid id) =>
        Render<PestCaseDetailPage>(parameters =>
        {
            parameters.Add(page => page.Id, id);
            parameters.AddCascadingValue(MemberAccess.Full(Guid.NewGuid()));
        });

    /// <summary>The pests list page, as someone with full rights sees it.</summary>
    private IRenderedComponent<PestsPage> PestsPage() =>
        Render<PestsPage>(parameters => parameters.AddCascadingValue(MemberAccess.Full(Guid.NewGuid())));

    /// <summary>An active case on one picked plant that was seen on it, with a second plant in the same room.</summary>
    private async Task<(Plant Seen, Plant Neighbour, PestCase Case)> AddCaseWithNeighbourAsync()
    {
        var room = await AddRoomAsync("Living room");
        var seen = await AddPlantAsync(room, "Fig");
        var neighbour = await AddPlantAsync(room, "Monstera");
        var pestCase = await AddPestCaseAsync(Pest.SpiderMites, Today.AddDays(-3), PestScope.PickedPlants,
            plants: [seen.Id], foundOn: [seen.Id]);
        return (seen, neighbour, pestCase);
    }

    [Fact]
    public async Task A_treatment_saved_before_a_bad_record_stops_the_reload_is_reported_on_the_page()
    {
        var browser = new UnreadableRecordTests.Browser();
        var db = new IndexedDb(browser);
        Services.AddSingleton(EmptyRepository.Of<IPotRepository>());
        Services.AddSingleton<IPestTreatmentRepository>(new IndexedDbPestTreatmentRepository(db, Clock));
        Services.AddSingleton(new DeviceFiles(JSInterop.JSRuntime));
        Services.AddSingleton(new PhotoService(JSInterop.JSRuntime, new InMemoryPhotos(), Clock));
        var (_, _, item) = await AddCaseWithNeighbourAsync();
        var page = Render<RecordBoundary>(p => p
            .AddCascadingValue(new RouteData(typeof(PestCaseDetailPage), new Dictionary<string, object?>()))
            .AddCascadingValue(MemberAccess.Full(Guid.NewGuid()))
            .AddChildContent<PestCaseDetailPage>(c => c.Add(x => x.Id, item.Id)));
        page.FindAll(".detail-actions button").Single(b => b.TextContent.Trim() == "Log treatment").Click();
        var sheet = page.FindComponent<TreatmentSheet>();
        browser.Store("pestTreatments", """{"id":"22222222-2222-4222-8222-222222222222","occurredOn":"bad"}""");
        await sheet.Find("button.btn-primary").ClickAsync(new());

        Assert.Equal(["put"], browser.Written);
        Assert.Empty(page.FindComponents<TreatmentSheet>());
        Assert.Contains("Changes saved", page.Find(".record-notice").TextContent);
        Assert.DoesNotContain("couldn't be finished", page.Markup);
    }

    [Fact]
    public async Task Case_page_splits_the_header_column_from_the_wide_main_column()
    {
        var (_, _, pestCase) = await AddCaseWithNeighbourAsync();
        var cut = CasePage(pestCase.Id);
        cut.WaitForAssertion(() => cut.Find(".case-layout .case-main"));

        var overview = cut.Find(".case-layout .case-overview");
        var main = cut.Find(".case-layout .case-main");

        // The header and actions stay in the narrow overview column
        Assert.NotNull(overview.QuerySelector("header.detail-header"));
        Assert.NotNull(overview.QuerySelector(".detail-actions"));

        // The plants list and the neighbours card get the wide main column
        var headings = main.QuerySelectorAll("section.detail-card > h2").Select(h => h.TextContent.Trim()).ToList();
        Assert.Contains("Plants", headings);
        Assert.Contains("Check the neighbours", headings);
        Assert.NotNull(main.QuerySelector(".neighbour-list"));
        Assert.NotNull(main.QuerySelector(".fold-row"));
    }

    [Fact]
    public async Task Adding_a_neighbour_keeps_what_another_device_wrote_on_the_case()
    {
        var (_, neighbour, pestCase) = await AddCaseWithNeighbourAsync();
        var cut = CasePage(pestCase.Id);
        cut.WaitForAssertion(() => cut.Find(".case-main .fold-row"));
        cut.Find(".case-main .fold-row").Click();
        var elsewhere = pestCase.Copy();
        elsewhere.Notes = "From the other device";
        PestCaseStore.Records[pestCase.Id] = elsewhere;

        cut.FindAll(".neighbour-list button").Single(b => b.TextContent == "Add to case").Click();

        cut.WaitForAssertion(() => Assert.Contains(neighbour.Id, PestCaseStore.Records[pestCase.Id].PlantIds));
        Assert.Equal("From the other device", PestCaseStore.Records[pestCase.Id].Notes);
    }

    [Fact]
    public async Task Adding_a_neighbour_does_not_bring_a_deleted_case_back()
    {
        var (_, _, pestCase) = await AddCaseWithNeighbourAsync();
        var cut = CasePage(pestCase.Id);
        cut.WaitForAssertion(() => cut.Find(".case-main .fold-row"));
        cut.Find(".case-main .fold-row").Click();
        var elsewhere = pestCase.Copy();
        elsewhere.DeletedAt = Clock.GetUtcNow();
        PestCaseStore.Records[pestCase.Id] = elsewhere;

        cut.FindAll(".neighbour-list button").Single(b => b.TextContent == "Add to case").Click();

        cut.WaitForAssertion(() => Assert.Empty(cut.FindAll(".neighbour-list")));
        Assert.True(PestCaseStore.Records[pestCase.Id].IsDeleted);
    }

    [Fact]
    public async Task Neighbours_fold_behind_one_check_row_until_it_is_clicked()
    {
        var (_, _, pestCase) = await AddCaseWithNeighbourAsync();
        var cut = CasePage(pestCase.Id);
        cut.WaitForAssertion(() => cut.Find(".case-main .fold-row"));

        var fold = cut.Find(".case-main .fold-row");
        Assert.Equal("false", fold.GetAttribute("aria-expanded"));
        Assert.Contains("Check neighbours (1)", fold.TextContent);
        var card = fold.Closest("section");
        Assert.NotNull(card);
        Assert.Null(card!.QuerySelector(".neighbour-list"));

        fold.Click();

        cut.WaitForAssertion(() =>
        {
            var row = cut.Find(".case-main .fold-row");
            Assert.Equal("true", row.GetAttribute("aria-expanded"));
            var section = row.Closest("section")!;
            Assert.Single(section.QuerySelectorAll(".neighbour-list li"));
            Assert.Contains("None found", section.TextContent);
        });
    }

    [Fact]
    public async Task Seen_plant_shows_the_pest_seen_button_without_a_duplicate_badge()
    {
        var (_, _, pestCase) = await AddCaseWithNeighbourAsync();
        var cut = CasePage(pestCase.Id);
        cut.WaitForAssertion(() => cut.Find(".case-main .neighbour-list li button"));

        var row = cut.Find(".case-main .neighbour-list li");
        var button = row.QuerySelector("button[aria-pressed='true']");
        Assert.NotNull(button);
        Assert.Contains("btn-pest-seen", button!.ClassName);
        Assert.Contains("Seen here", button.TextContent);
        // The button says it, so no badge repeats it beside the plant name
        Assert.Null(row.QuerySelector(".pest-badge"));
    }

    [Fact]
    public async Task A_resolved_case_with_a_stopped_plan_only_says_when_it_stopped()
    {
        var (_, _, pestCase) = await AddCaseWithNeighbourAsync();
        pestCase.Status = PestCaseStatus.Resolved;
        pestCase.ResolvedOn = Today;
        pestCase.PlanName = "Spray twice";
        pestCase.PlanStartedOn = Today.AddDays(-10);
        pestCase.PlanStoppedOn = Today.AddDays(-3);
        pestCase.PlanSteps = [new PlanStep { What = "Alcohol spray" }];
        await PestCaseStore.SaveAsync(pestCase);

        var cut = CasePage(pestCase.Id);
        cut.WaitForAssertion(() =>
        {
            var note = cut.FindAll(".plan-progress-note").Single(n => n.TextContent.Contains("Stopped"));
            Assert.Equal($"Stopped {Labels.Date(pestCase.PlanStoppedOn!.Value)}.", note.TextContent.Trim());
            Assert.DoesNotContain("The case goes on at its interval.", note.TextContent);
        });
    }

    [Fact]
    public async Task Making_a_plan_on_the_case_opens_a_sheet_and_saving_starts_the_plan_on_the_case()
    {
        var (_, _, pestCase) = await AddCaseWithNeighbourAsync();
        var cut = CasePage(pestCase.Id);
        cut.WaitForAssertion(() => cut.Find(".detail-actions-secondary"));

        // No link away to the plans page: a button on the case opens the sheet
        Assert.Empty(cut.FindAll(".detail-actions a[href='treatment-plans']"));
        var makePlan = cut.FindAll(".detail-actions-secondary button")
            .Single(b => b.TextContent.Contains("Make a treatment plan"));
        makePlan.Click();

        cut.WaitForAssertion(() => cut.Find(".sheet #plan-name"));
        Assert.NotNull(cut.Find(".sheet #case-plan-start"));

        cut.Find(".sheet #plan-name").Input("Spray twice");
        cut.Find(".sheet #plan-what-0").Input("Alcohol spray");
        cut.Find(".sheet .form-actions .btn-primary").Click();

        cut.WaitForAssertion(() =>
        {
            var saved = planStore.Records.Values.Single();
            Assert.Equal("Spray twice", saved.Name);
            var reloaded = PestCaseStore.Records[pestCase.Id];
            Assert.True(reloaded.PlanRunning);
            Assert.Equal(Today, reloaded.PlanStartedOn);
            Assert.Equal("Spray twice", reloaded.PlanName);
        });

        // The sheet is closed again after saving
        Assert.Empty(cut.FindAll(".sheet #plan-name"));
    }

    [Fact]
    public async Task Pests_hides_the_fab_while_empty_and_the_active_badge_until_a_treatment_is_logged()
    {
        var empty = PestsPage();
        empty.WaitForAssertion(() => Assert.Single(empty.FindAll(".empty-state")));
        Assert.Empty(empty.FindAll(".fab"));

        var room = await AddRoomAsync("Living room");
        var plant = await AddPlantAsync(room, "Fig");
        var pestCase = await AddPestCaseAsync(Pest.SpiderMites, Today.AddDays(-2), PestScope.PickedPlants,
            plants: [plant.Id], foundOn: [plant.Id]);

        var withCase = PestsPage();
        withCase.WaitForAssertion(() => Assert.Single(withCase.FindAll(".pest-card")));
        Assert.Single(withCase.FindAll(".fab"));
        // Untreated and active: "In treatment" would contradict "no treatment yet" beside it
        Assert.Empty(withCase.FindAll(".pest-card .stage-badge"));

        await PestTreatmentStore.SaveAsync(new PestTreatment
        {
            CaseId = pestCase.Id,
            Kind = PestTreatmentKind.Treated,
            OccurredOn = Today,
            What = "Alcohol spray"
        });

        var treated = PestsPage();
        treated.WaitForAssertion(() => Assert.Single(treated.FindAll(".pest-card")));
        Assert.Single(treated.FindAll(".pest-card .stage-badge"));
    }

    private sealed class InMemoryTreatmentPlans : InMemoryRecords<TreatmentPlan>, ITreatmentPlanRepository;

    private sealed class InMemoryTreatmentRecipes : InMemoryRecords<TreatmentRecipe>, ITreatmentRecipeRepository;

    [Fact]
    public async Task Marking_a_plant_on_a_case_deleted_elsewhere_does_not_say_it_was_marked()
    {
        var room = await AddRoomAsync("Living room");
        var seen = await AddPlantAsync(room, "Fig");
        var unseen = await AddPlantAsync(room, "Monstera");
        var pestCase = await AddPestCaseAsync(Pest.SpiderMites, Today.AddDays(-3), PestScope.PickedPlants,
            plants: [seen.Id, unseen.Id], foundOn: [seen.Id]);
        var page = CasePage(pestCase.Id);
        var button = page.WaitForElements("button[aria-pressed=false]").First(b => b.TextContent.Trim() == "Seen here");
        // The page has the stored record itself, so the deleted one is a copy
        var deleted = pestCase.Copy();
        deleted.DeletedAt = Clock.GetUtcNow();
        PestCaseStore.Records[pestCase.Id] = deleted;

        button.Click();

        page.WaitForAssertion(() => Assert.Empty(page.FindAll("button[aria-pressed]")));
        Assert.DoesNotContain("as seen", page.Markup);
        Assert.DoesNotContain(unseen.Id, deleted.FoundOnPlantIds);
    }

    [Fact]
    public async Task A_trap_count_on_the_same_day_as_the_last_leaves_out_the_days()
    {
        var room = await AddRoomAsync("Living room");
        var plant = await AddPlantAsync(room, "Fig");
        var pestCase = await AddPestCaseAsync(Pest.Thrips, Today.AddDays(-3), PestScope.PickedPlants,
            plants: [plant.Id], foundOn: [plant.Id]);
        await PestTreatmentStore.SaveAsync(new PestTreatment
        {
            CaseId = pestCase.Id,
            Kind = PestTreatmentKind.TrapCount,
            OccurredOn = Today,
            OnTrap = 2
        });
        await PestTreatmentStore.SaveAsync(new PestTreatment
        {
            CaseId = pestCase.Id,
            Kind = PestTreatmentKind.TrapCount,
            OccurredOn = Today,
            OnTrap = 12
        });

        var cut = CasePage(pestCase.Id);
        cut.WaitForAssertion(() =>
        {
            var card = cut.FindAll("section.detail-card").First(s => s.QuerySelector(".trap-head") is not null);
            Assert.Contains("10 new ones on the trap.", card.TextContent);
            Assert.DoesNotContain("0 days", card.TextContent);
            Assert.DoesNotContain(" in ", card.TextContent);
        });
    }
}
