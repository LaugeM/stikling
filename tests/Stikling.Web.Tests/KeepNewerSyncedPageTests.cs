using AngleSharp.Dom;
using Bunit;
using Microsoft.AspNetCore.Components;
using Microsoft.Extensions.DependencyInjection;
using Stikling.Core;
using Stikling.Core.Edits;
using Stikling.Core.Leaves;
using Stikling.Core.Lights;
using Stikling.Core.Models;
using Stikling.Core.Orders;
using Stikling.Core.Pests;
using Stikling.Core.Plants;
using Stikling.Core.Problems;
using Stikling.Core.Propagations;
using Stikling.Core.Today;
using Stikling.Core.Readings;
using Stikling.Core.Rooms;
using Stikling.Core.Sync;
using Stikling.Web.Components;
using Stikling.Web.Services;
using OrderPage = Stikling.Web.Pages.OrderDetail;
using PestCasePage = Stikling.Web.Pages.PestCaseDetail;
using PlantPage = Stikling.Web.Pages.PlantDetail;
using ProblemPage = Stikling.Web.Pages.ProblemDetail;
using PropagationPage = Stikling.Web.Pages.PropagationDetail;
using RoomPage = Stikling.Web.Pages.RoomPage;
using RoomReadingsPage = Stikling.Web.Pages.RoomReadings;

namespace Stikling.Web.Tests;

/// <summary>
/// The whole page with a sheet open on it, when a sync has brought something and the page loads again. What is
/// typed in the sheet has to be there afterwards, so the question can be asked when it is saved.
/// </summary>
public class KeepNewerSyncedPageTests : KeepNewerTestSupport
{
    public KeepNewerSyncedPageTests()
    {
        Services.AddLogging();
        Services.AddSingleton(new PutOffService(EmptyRepository.Of<IPutOffRepository>()));
        Services.AddSingleton(new PropagationCareService(EmptyRepository.Of<IPropagationCareLogRepository>(), Clock));
        Services.AddSingleton<UnitForms>();
        Services.AddSingleton<PestPhotoService>();
        Services.AddSingleton(new ExperimentCardService(JSInterop.JSRuntime));
    }

    /// <summary>A sync has written what it brought, and every page that is open hears of it.</summary>
    private void Sync(IRenderedComponent<IComponent> page)
    {
        // The page loads again from a store that answers at once, so it is done when this one is
        page.InvokeAsync(Get<SyncRunner>().NotifyChanged);
    }

    // The browser closes a sheet by itself, on Escape or the cross
    private static void Close(IRenderedComponent<IComponent> page)
    {
        var open = page.FindComponents<Sheet>().First(s => s.Instance.Open);
        page.InvokeAsync(() => open.Instance.OpenChanged.InvokeAsync(false));
    }

    private IRenderedComponent<T> Page<T>(Guid id) where T : IComponent =>
        Render<T>(p =>
        {
            p.TryAdd("Id", id);
            p.AddCascadingValue(Editor);
        });

    private static IElement Containing(IRenderedComponent<IComponent> page, string selector, string text) =>
        page.WaitForElements(selector).First(e => e.TextContent.Contains(text, StringComparison.Ordinal));

    private static void Type(IRenderedComponent<IComponent> page, string selector, string text) =>
        page.WaitForElement(selector).Input(text);

    private static void BringBack(IRenderedComponent<IComponent> page) =>
        page.WaitForElement(".newer-version .btn-outline-primary").Click();

    private async Task<Plant> PlantAsync() => await SeedAsync(Get<IPlantRepository>(), new Plant { Nickname = "Plant" });

    private async Task<Problem> ProblemAsync(Plant plant) => await Get<ProblemService>()
        .OpenAsync(plant, new Problem { StartedOn = new(2026, 6, 10), Signs = ["Spots"], Note = "Before" }, []);

    private async Task<ProblemUpdate> UpdateAsync(Problem problem) => await Get<ProblemService>()
        .AddUpdateAsync(problem, new ProblemUpdate { OccurredOn = new(2026, 6, 12), Trend = ProblemTrend.Same, Note = "Before" }, []);

    private async Task<(Leaf Leaf, IRenderedComponent<IComponent> Page)> OpenLeafAsync(SubjectType type)
    {
        var subject = type == SubjectType.Plant ? (await PlantAsync()).Id : (await CuttingAsync()).Id;
        var leaf = await SeedAsync(Get<ILeafRepository>(),
            new Leaf { SubjectType = type, SubjectId = subject, On = new(2026, 6, 10), Rating = Variegation.Medium, Note = "Before" });
        IRenderedComponent<IComponent> page = type == SubjectType.Plant ? Page<PlantPage>(subject) : Page<PropagationPage>(subject);
        page.WaitForElement("button.leaf-row").Click();
        Type(page, ".leaf-sheet textarea", "Typed");
        return (leaf, page);
    }

    private Task<Propagation> CuttingAsync() => SeedAsync(Get<IPropagationRepository>(),
        new Propagation { Nickname = "Cutting", Type = PropagationType.Cutting, StartedOn = Today.AddDays(-10) });

    [Theory]
    [InlineData(SubjectType.Plant)]
    [InlineData(SubjectType.Propagation)]
    public async Task A_leaf_deleted_elsewhere_keeps_its_sheet_and_asks(SubjectType type)
    {
        var (leaf, page) = await OpenLeafAsync(type);
        Stored.DeleteElsewhere(RecordKinds.Leaves, leaf.Id);

        Sync(page);

        Assert.Equal("Typed", page.Find(".leaf-sheet textarea").GetAttribute("value"));
        Button(page, "Save").Click();
        BringBack(page);
        page.WaitForAssertion(() => Assert.Null(Stored.Record(RecordKinds.Leaves, leaf.Id)["deletedAt"]));
        Assert.Equal("Typed", Stored.Text(RecordKinds.Leaves, leaf.Id, "note"));
        page.WaitForAssertion(() => Assert.Empty(page.FindAll(".leaf-sheet")));
    }

    [Theory]
    [InlineData(SubjectType.Plant, "That plant doesn't exist or was deleted.")]
    [InlineData(SubjectType.Propagation, "That propagation doesn't exist or was deleted.")]
    public async Task A_new_leaf_on_something_deleted_elsewhere_is_not_saved_and_not_lost(SubjectType type, string said)
    {
        var id = type == SubjectType.Plant ? (await PlantAsync()).Id : (await CuttingAsync()).Id;
        IRenderedComponent<IComponent> page = type == SubjectType.Plant ? Page<PlantPage>(id) : Page<PropagationPage>(id);
        page.WaitForElement("button.dock-more").Click();
        if (type == SubjectType.Plant)
            Containing(page, "button.sheet-action", "Flower, new leaf, rest").Click();
        Containing(page, "button.sheet-action", "New leaf").Click();
        Containing(page, ".leaf-sheet button", "Add a note").Click();
        Type(page, ".leaf-sheet textarea", "Typed");
        page.Find(".leaf-sheet .chip").Click();
        if (type == SubjectType.Plant)
            Stored.DeleteElsewhere(RecordKinds.Plants, id);
        else
            Stored.DeleteElsewhere(RecordKinds.Propagations, id);

        Sync(page);

        Assert.Equal("Typed", page.Find(".leaf-sheet textarea").GetAttribute("value"));
        page.Find(".leaf-sheet .btn-primary").Click();
        page.WaitForAssertion(() => Assert.Equal(said, page.Find(".leaf-sheet [role=alert]").TextContent));
        Assert.Empty(Stored.All(RecordKinds.Leaves));
        Assert.Equal("Typed", page.Find(".leaf-sheet textarea").GetAttribute("value"));

        // The page says it is gone when the sheet closes
        Close(page);
        page.WaitForAssertion(() => Assert.Contains(said, page.Markup));
        Assert.Empty(page.FindAll("dialog .leaf-sheet"));
    }

    [Fact]
    public async Task An_update_typed_on_the_plant_stays_when_the_problem_is_closed_elsewhere()
    {
        var plant = await PlantAsync();
        var problem = await ProblemAsync(plant);
        var page = Page<PlantPage>(plant.Id);
        page.WaitForElement(".problem-card-actions button").Click();
        AnswerUpdate(page);
        Stored.ChangeElsewhere(RecordKinds.Problems, problem.Id, "closedOn", "2026-06-14");
        Stored.ChangeElsewhere(RecordKinds.Problems, problem.Id, "outcome", "GotBetter");

        Sync(page);

        Assert.Equal("Typed", page.Find("dialog textarea").GetAttribute("value"));
        Button(page, "Save").Click();
        page.WaitForAssertion(() => Assert.Equal("Typed", Assert.Single(Stored.All(RecordKinds.ProblemUpdates))["note"]!.ToString()));
        Assert.Equal("2026-06-14", Stored.Text(RecordKinds.Problems, problem.Id, "closedOn"));
    }

    [Fact]
    public async Task An_update_typed_on_the_plant_asks_when_the_problem_is_deleted_elsewhere()
    {
        var plant = await PlantAsync();
        var problem = await ProblemAsync(plant);
        var page = Page<PlantPage>(plant.Id);
        page.WaitForElement(".problem-card-actions button").Click();
        AnswerUpdate(page);
        Stored.DeleteElsewhere(RecordKinds.Problems, problem.Id);

        Sync(page);

        Assert.Equal("Typed", page.Find("dialog textarea").GetAttribute("value"));
        Button(page, "Save").Click();
        Assert.Contains("comes back together with this", page.WaitForElement(".newer-version").TextContent);
        Assert.Empty(Stored.All(RecordKinds.ProblemUpdates));
        BringBack(page);
        page.WaitForAssertion(() => Assert.Equal("Typed", Assert.Single(Stored.All(RecordKinds.ProblemUpdates))["note"]!.ToString()));
        Assert.Null(Stored.Record(RecordKinds.Problems, problem.Id)["deletedAt"]);
    }

    // How it looks has to be picked before an update can be saved
    private static void AnswerUpdate(IRenderedComponent<IComponent> page)
    {
        Type(page, "dialog textarea", "Typed");
        Containing(page, "dialog button", "About the same").Click();
    }

    [Fact]
    public async Task What_was_seen_stays_typed_when_the_problem_is_deleted_elsewhere()
    {
        var problem = await ProblemAsync(await PlantAsync());
        var page = Page<ProblemPage>(problem.Id);
        Containing(page, "button.link-action", "Change what you saw").Click();
        Type(page, "dialog textarea", "Typed");
        Stored.DeleteElsewhere(RecordKinds.Problems, problem.Id);

        Sync(page);

        Assert.Equal("Typed", page.Find("dialog textarea").GetAttribute("value"));
        Button(page, "Save").Click();
        BringBack(page);
        page.WaitForAssertion(() => Assert.Null(Stored.Record(RecordKinds.Problems, problem.Id)["deletedAt"]));
        Assert.Equal("Typed", Stored.Text(RecordKinds.Problems, problem.Id, "note"));
    }

    [Fact]
    public async Task A_corrected_update_brings_its_problem_back_with_it()
    {
        var problem = await ProblemAsync(await PlantAsync());
        var update = await UpdateAsync(problem);
        var page = Page<ProblemPage>(problem.Id);
        page.WaitForElement("button.log-action").Click();
        Type(page, "dialog textarea", "Typed");
        Stored.DeleteElsewhere(RecordKinds.Problems, problem.Id);
        Stored.DeleteElsewhere(RecordKinds.ProblemUpdates, update.Id);

        Sync(page);

        Assert.Equal("Typed", page.Find("dialog textarea").GetAttribute("value"));
        Button(page, "Save").Click();
        Assert.Contains("comes back together with this", page.WaitForElement(".newer-version").TextContent);
        BringBack(page);
        page.WaitForAssertion(() => Assert.Null(Stored.Record(RecordKinds.ProblemUpdates, update.Id)["deletedAt"]));
        Assert.Equal("Typed", Stored.Text(RecordKinds.ProblemUpdates, update.Id, "note"));
        Assert.Null(Stored.Record(RecordKinds.Problems, problem.Id)["deletedAt"]);
    }

    [Fact]
    public async Task A_problem_brought_back_gets_its_line_when_the_first_try_failed_halfway()
    {
        var problem = await ProblemAsync(await PlantAsync());
        var update = await UpdateAsync(problem);
        var page = Page<ProblemPage>(problem.Id);
        page.WaitForElement("button.log-action").Click();
        Type(page, "dialog textarea", "Typed");
        Stored.DeleteElsewhere(RecordKinds.Problems, problem.Id);
        Stored.DeleteElsewhere(RecordKinds.ProblemUpdates, update.Id);
        foreach (var line in Stored.All(RecordKinds.Timeline))
            Stored.DeleteElsewhere(RecordKinds.Timeline, Guid.Parse(line["id"]!.ToString()));
        Button(page, "Save").Click();
        page.WaitForElement(".newer-version");
        Stored.FailNextWriteOf(RecordKinds.Timeline);

        BringBack(page);
        page.WaitForElement("dialog [role=alert]");
        Button(page, "Save").Click();

        page.WaitForAssertion(() => Assert.Null(Stored.Record(RecordKinds.ProblemUpdates, update.Id)["deletedAt"]));
        page.WaitForAssertion(() => Assert.Equal(2, Stored.All(RecordKinds.Timeline).Count(l => l["deletedAt"] is null)));
    }

    private async Task<Place> RoomAsync()
    {
        var room = new Place { Name = "Kitchen" };
        await Get<IPlaceRepository>().SaveAsync(room);
        return room;
    }

    [Fact]
    public async Task A_reading_stays_typed_when_the_room_is_removed_elsewhere()
    {
        var room = await RoomAsync();
        var page = Page<RoomPage>(room.Id);
        page.WaitForElement(".readings-add").Click();

        await AssertReadingStaysAsync(page, room);
    }

    [Fact]
    public async Task A_reading_on_the_list_stays_typed_when_the_room_is_removed_elsewhere()
    {
        var room = await RoomAsync();
        var page = Page<RoomReadingsPage>(room.Id);
        Containing(page, "button", "Add a reading").Click();

        await AssertReadingStaysAsync(page, room);
    }

    private Task AssertReadingStaysAsync(IRenderedComponent<IComponent> page, Place room)
    {
        Type(page, ".reading-sheet textarea", "Typed");
        // Find the visible humidity field by its accessible label, not a number-only HTML attribute.
        string HumidityId() => "#" + page.FindAll(".reading-sheet label")
            .Single(label => label.TextContent.Trim() == "Humidity").GetAttribute("for");
        page.Find(HumidityId()).Input("55");
        Stored.DeleteElsewhere(RecordKinds.Places, room.Id);

        Sync(page);

        Assert.Equal("55", page.Find(HumidityId()).GetAttribute("value"));
        Assert.Equal("Typed", page.Find(".reading-sheet textarea").GetAttribute("value"));
        page.Find(".reading-sheet .form-actions .btn-primary").Click();
        page.WaitForAssertion(() => Assert.Equal("This room or spot is gone.", page.Find(".reading-sheet .alert").TextContent));
        Assert.Empty(Stored.All(RecordKinds.PlaceReadings));

        Close(page);
        page.WaitForAssertion(() => Assert.Empty(page.FindAll(".reading-sheet")));
        return Task.CompletedTask;
    }

    [Fact]
    public async Task A_grow_light_stays_typed_when_the_room_is_removed_elsewhere()
    {
        var room = await RoomAsync();
        var light = await SeedAsync(Get<IGrowLightRepository>(), new GrowLight { Name = "Before", PlaceId = room.Id });
        var page = Page<RoomPage>(room.Id);
        page.WaitForElement("button.lamp-row").Click();
        page.WaitForAssertion(() => Assert.Contains(page.FindAll("dialog input[type=text]"), i => i.GetAttribute("value") == "Before"));
        page.FindAll("dialog input[type=text]").First(i => i.GetAttribute("value") == "Before").Input("Typed");
        Stored.DeleteElsewhere(RecordKinds.Places, room.Id);

        Sync(page);

        Assert.Contains(page.FindAll("dialog input[type=text]"), i => i.GetAttribute("value") == "Typed");
        page.FindAll("dialog .form-actions .btn-primary").First(b => b.TextContent.Trim() == "Save").Click();
        page.WaitForAssertion(() => Assert.Equal("Typed", Stored.Text(RecordKinds.GrowLights, light.Id, "name")));
    }

    [Fact]
    public async Task A_box_being_unpacked_stays_open_when_the_order_is_deleted_elsewhere()
    {
        var order = await SeedAsync(Get<IOrderRepository>(), new Order { SellerName = "Nursery", OrderedOn = Today.AddDays(-3) });
        await SeedAsync(Get<IOrderItemRepository>(), new OrderItem { OrderId = order.Id, Name = "First" });
        var page = Page<OrderPage>(order.Id);
        Containing(page, "button.btn-primary", "Unpack").Click();
        page.WaitForElement("#unpack-date").Change("2026-06-14");
        Stored.DeleteElsewhere(RecordKinds.Orders, order.Id);

        Sync(page);

        Assert.Equal("2026-06-14", page.Find("#unpack-date").GetAttribute("value"));
        page.Find(".unpack .form-actions .btn-primary").Click();
        page.WaitForAssertion(() => Assert.Contains("That order isn't here any more.", page.Find(".unpack .alert").TextContent));
        Assert.Empty(Stored.All(RecordKinds.Plants));
    }

    private async Task<(PestCase Case, IRenderedComponent<IComponent> Page)> OpenCaseAsync()
    {
        var plant = await PlantAsync();
        var item = await SeedAsync(Get<IPestCaseRepository>(), new PestCase
        {
            Pest = Pest.FungusGnats, StartedOn = Today.AddDays(-5), Scope = PestScope.PickedPlants, PlantIds = [plant.Id], FoundOnPlantIds = [plant.Id],
        });
        return (item, Page<PestCasePage>(item.Id));
    }

    [Theory]
    [InlineData(false)]
    [InlineData(true)]
    public async Task A_treatment_stays_typed_when_the_case_is_closed_or_deleted_elsewhere(bool deleted)
    {
        var (item, page) = await OpenCaseAsync();
        Containing(page, ".detail-actions button", "Log treatment").Click();
        page.WaitForElement(".care-sheet input[type=text], .care-sheet textarea");
        var notes = page.FindAll(".care-sheet input[type=text], .care-sheet textarea").Last();
        notes.Input("Typed");
        if (deleted)
            Stored.DeleteElsewhere(RecordKinds.PestCases, item.Id);
        else
            Stored.ChangeElsewhere(RecordKinds.PestCases, item.Id, "status", "Resolved");

        Sync(page);

        Assert.Equal("Typed", page.FindAll(".care-sheet input[type=text], .care-sheet textarea").Last().GetAttribute("value"));
        page.Find(".care-sheet .care-actions .btn-primary").Click();
        if (deleted)
        {
            page.WaitForAssertion(() => Assert.Equal("That case doesn't exist or was deleted.", page.Find(".care-sheet .alert").TextContent));
            Assert.Empty(Stored.All(RecordKinds.PestTreatments));
        }
        else
        {
            page.WaitForAssertion(() => Assert.Single(Stored.All(RecordKinds.PestTreatments)));
            Assert.Equal("Resolved", Stored.Text(RecordKinds.PestCases, item.Id, "status"));
        }
    }

    [Fact]
    public async Task A_trap_count_stays_typed_when_the_case_is_deleted_elsewhere()
    {
        var (item, page) = await OpenCaseAsync();
        Containing(page, "button", "Count trap").Click();
        Type(page, "#trap-count", "12");
        Stored.DeleteElsewhere(RecordKinds.PestCases, item.Id);

        Sync(page);

        Assert.Equal("12", page.Find("#trap-count").GetAttribute("value"));
        page.Find(".care-sheet .care-actions .btn-primary").Click();
        page.WaitForAssertion(() => Assert.Equal("That case doesn't exist or was deleted.", page.Find(".care-sheet .alert").TextContent));
        Assert.Empty(Stored.All(RecordKinds.PestTreatments));
    }

    // The form keeps the case it was opened for while it is open, and the next one is for the case as it is then

    [Theory]
    [InlineData("Cancel")]
    [InlineData("Close")]
    public async Task A_treatment_form_opened_again_is_for_the_step_that_is_due_now(string closing)
    {
        var plant = await PlantAsync();
        var item = new PestCase { StartedOn = Today, Scope = PestScope.PickedPlants, PlantIds = [plant.Id], FoundOnPlantIds = [plant.Id] };
        item.StartPlan(new TreatmentPlan { Name = "Plan", Steps = [new() { What = "Shower" }, new() { What = "Soap" }] }, Today);
        await SeedAsync(Get<IPestCaseRepository>(), item);
        var page = Page<PestCasePage>(item.Id);
        Containing(page, ".detail-actions button", "Log treatment").Click();
        Assert.Contains("Step 1 of 2", page.WaitForElement(".care-sheet").TextContent);
        await SeedAsync(Get<IPestTreatmentRepository>(),
            new PestTreatment { CaseId = item.Id, OccurredOn = Today, What = "Shower", PlanStepId = item.PlanSteps[0].Id });
        Sync(page);
        Assert.Contains("Step 1 of 2", page.Find(".care-sheet").TextContent);

        Button(page, closing).Click();
        page.WaitForAssertion(() => Assert.Empty(page.FindAll(".care-sheet")));
        Containing(page, ".detail-actions button", "Log treatment").Click();

        Assert.Contains("Step 2 of 2", page.WaitForElement(".care-sheet").TextContent);
        page.Find(".care-sheet .care-actions .btn-primary").Click();
        page.WaitForAssertion(() => Assert.Equal(
            item.PlanSteps.Select(s => s.Id.ToString()).Order(),
            Stored.All(RecordKinds.PestTreatments).Select(t => t["planStepId"]!.ToString()).Order()));
    }

    [Fact]
    public async Task A_form_opened_again_is_for_a_check_when_the_case_is_only_watched_now()
    {
        var (item, page) = await OpenCaseAsync();
        Containing(page, ".detail-actions button", "Log treatment").Click();
        page.WaitForElement("#treatment-what");
        Stored.ChangeElsewhere(RecordKinds.PestCases, item.Id, "status", "Monitoring");
        Sync(page);
        page.Find("#treatment-what");

        Button(page, "Cancel").Click();
        Containing(page, ".detail-actions button", "Log check").Click();

        page.WaitForElement(".care-sheet");
        Assert.Empty(page.FindAll("#treatment-what"));
        page.Find(".care-sheet .care-actions .btn-primary").Click();
        page.WaitForAssertion(() => Assert.Equal("Checked", Assert.Single(Stored.All(RecordKinds.PestTreatments))["kind"]!.ToString()));
    }

    [Fact]
    public async Task Care_stays_typed_when_the_plant_is_deleted_elsewhere()
    {
        var plant = await PlantAsync();
        var page = Page<PlantPage>(plant.Id);
        page.WaitForElement("button[data-shortcut=water]").Click();
        Type(page, "#care-notes", "Typed");
        Stored.DeleteElsewhere(RecordKinds.Plants, plant.Id);

        Sync(page);

        Assert.Equal("Typed", page.Find("#care-notes").GetAttribute("value"));
        page.Find(".care-sheet .care-actions .btn-primary").Click();
        page.WaitForAssertion(() => Assert.Equal("That plant doesn't exist or was deleted.", page.Find(".care-sheet .alert").TextContent));
        Assert.Empty(Stored.All(RecordKinds.CareLogs));
        Assert.Equal("Typed", page.Find("#care-notes").GetAttribute("value"));

        // The page says it is gone when the sheet closes
        Close(page);
        page.WaitForAssertion(() => Assert.Contains("That plant doesn't exist or was deleted.", page.Markup));
        Assert.Empty(page.FindAll(".care-sheet"));
    }

    [Fact]
    public async Task A_problem_changed_after_its_line_failed_doesnt_ask_about_what_was_typed()
    {
        var problem = await ProblemAsync(await PlantAsync());
        var page = Page<ProblemPage>(problem.Id);
        Containing(page, "button.link-action", "Change what you saw").Click();
        Type(page, "dialog textarea", "First");
        Stored.DeleteElsewhere(RecordKinds.Problems, problem.Id);
        DeleteLines();
        Button(page, "Save").Click();
        page.WaitForElement(".newer-version");
        Stored.FailNextWriteOf(RecordKinds.Timeline);
        BringBack(page);
        page.WaitForElement("dialog [role=alert]");

        Type(page, "dialog textarea", "Second");
        Button(page, "Save").Click();

        page.WaitForAssertion(() => Assert.Equal("Second", Stored.Text(RecordKinds.Problems, problem.Id, "note")));
        page.WaitForAssertion(() => Assert.Single(LiveLines()));
        Assert.Empty(page.FindAll(".newer-version"));
    }

    [Fact]
    public async Task A_line_of_a_problem_that_was_written_before_the_next_one_failed_isnt_written_twice()
    {
        var problem = await ProblemAsync(await PlantAsync());
        (problem.ClosedOn, problem.Outcome) = (new(2026, 6, 14), ProblemOutcome.GotBetter);
        await SeedAsync(Get<IProblemRepository>(), problem);
        var edit = new RecordEdit<Problem>(problem);
        var draft = problem.Copy();
        draft.Note = "First";
        Stored.DeleteElsewhere(RecordKinds.Problems, problem.Id);
        DeleteLines();
        Assert.False((await Get<ProblemService>().EditAsync(draft, edit)).Saved);
        edit.BringBack();
        // The second line fails, after the first is written
        Stored.BeforeEveryWrite = () =>
        {
            if (LiveLines().Count > 0)
                Stored.FailNextWriteOf(RecordKinds.Timeline);
        };
        await Assert.ThrowsAsync<PartlySavedException>(() => Get<ProblemService>().EditAsync(draft, edit));
        Stored.BeforeEveryWrite = null;
        Assert.Single(LiveLines());

        var again = problem.Copy();
        again.Note = "Second";
        var outcome = await Get<ProblemService>().EditAsync(again, edit);

        Assert.True(outcome.Saved);
        Assert.Equal("Second", Stored.Text(RecordKinds.Problems, problem.Id, "note"));
        Assert.Equal(2, LiveLines().Count);
        Assert.Equal(
            new[] { "timelineEntryId", "closedTimelineEntryId" }.Select(f => Stored.Text(RecordKinds.Problems, problem.Id, f)).Order(),
            LiveLines().Select(l => l["id"]!.ToString()).Order());
    }

    private void DeleteLines()
    {
        foreach (var line in Stored.All(RecordKinds.Timeline))
            Stored.DeleteElsewhere(RecordKinds.Timeline, Guid.Parse(line["id"]!.ToString()));
    }

    private List<System.Text.Json.Nodes.JsonObject> LiveLines() => [.. Stored.All(RecordKinds.Timeline).Where(l => l["deletedAt"] is null)];

    private async Task<(Problem Problem, IRenderedComponent<IComponent> Page)> OpenEndingsAsync()
    {
        var problem = await ProblemAsync(await PlantAsync());
        IRenderedComponent<IComponent> page = Page<ProblemPage>(problem.Id);
        Containing(page, "button", "It's over").Click();
        return (problem, page);
    }

    [Fact]
    public async Task A_problem_closed_elsewhere_says_how_it_ended_and_does_not_open_it_died()
    {
        var (problem, page) = await OpenEndingsAsync();
        Stored.ChangeElsewhere(RecordKinds.Problems, problem.Id, "closedOn", "2026-06-14");
        Stored.ChangeElsewhere(RecordKinds.Problems, problem.Id, "outcome", "GotBetter");

        page.Find("dialog .sheet-action.danger").Click();

        page.WaitForAssertion(() => Assert.Contains("already closed somewhere else", page.Find(".action-message").TextContent));
        Assert.Contains(ProblemText.Outcome(ProblemOutcome.GotBetter), page.Find(".action-message").TextContent);
        Assert.Equal("GotBetter", Stored.Text(RecordKinds.Problems, problem.Id, "outcome"));
        Assert.DoesNotContain(page.FindComponents<Sheet>(), s => s.Instance.Open);
    }

    [Fact]
    public async Task A_problem_closed_without_its_line_says_that_it_was_saved()
    {
        var (problem, page) = await OpenEndingsAsync();
        Stored.FailNextWriteOf(RecordKinds.Timeline);

        page.Find("dialog .sheet-action").Click();

        page.WaitForAssertion(() => Assert.Contains("It was saved, but", page.Find(".action-message").TextContent));
        Assert.Equal("GotBetter", Stored.Text(RecordKinds.Problems, problem.Id, "outcome"));
    }
}
