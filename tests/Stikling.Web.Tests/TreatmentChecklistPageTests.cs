using Bunit;
using Microsoft.AspNetCore.Components;
using Microsoft.Extensions.DependencyInjection;
using Stikling.Core.Models;
using Stikling.Core.People;
using Stikling.Core.Pests;
using TreatmentChecklistPage = Stikling.Web.Pages.TreatmentChecklistPage;

namespace Stikling.Web.Tests;

public class TreatmentChecklistPageTests : RoomMapTestSupport
{
    private readonly InMemoryTreatmentRecipes recipeStore = new();

    public TreatmentChecklistPageTests()
    {
        Services.AddLogging();
        Services.AddSingleton<ITreatmentRecipeRepository>(recipeStore);
    }

    private IRenderedComponent<TreatmentChecklistPage> OpenChecklist(Guid caseId, Guid? treatmentId = null) =>
        Render<TreatmentChecklistPage>(parameters =>
        {
            parameters.Add(page => page.CaseId, caseId);
            parameters.Add(page => page.TreatmentId, treatmentId);
            parameters.AddCascadingValue(MemberAccess.Full(Guid.NewGuid()));
        });

    [Fact]
    public async Task Navigating_between_treatments_reloads_the_checklist_for_the_new_parameters()
    {
        var room = await AddRoomAsync("Living room");
        var fig = await AddPlantAsync(room, "Fig");
        var fern = await AddPlantAsync(room, "Fern");
        var pestCase = await AddPestCaseAsync(Pest.SpiderMites, Today.AddDays(-5), PestScope.PickedPlants,
            plants: [fig.Id, fern.Id], foundOn: [fig.Id]);

        var first = new PestTreatment
        {
            CaseId = pestCase.Id,
            Kind = PestTreatmentKind.Treated,
            OccurredOn = Today.AddDays(-3),
            What = "Neem oil",
            Notes = "First pass",
            TreatedPlantIds = [fig.Id]
        };
        var second = new PestTreatment
        {
            CaseId = pestCase.Id,
            Kind = PestTreatmentKind.Treated,
            OccurredOn = Today.AddDays(-1),
            What = "Soap spray",
            Notes = "Second pass",
            TreatedPlantIds = [fig.Id, fern.Id]
        };
        await PestTreatmentStore.SaveAsync(first);
        await PestTreatmentStore.SaveAsync(second);

        var cut = OpenChecklist(pestCase.Id, first.Id);
        cut.WaitForAssertion(() =>
        {
            Assert.Equal("Neem oil", cut.Find("#round-what").GetAttribute("value"));
            Assert.Equal("First pass", cut.Find("#round-notes").GetAttribute("value"));
            Assert.Contains("1 of 2", cut.Find(".tick-progress").TextContent);
        });

        cut.Render(parameters =>
        {
            parameters.Add(page => page.CaseId, pestCase.Id);
            parameters.Add(page => page.TreatmentId, second.Id);
        });

        cut.WaitForAssertion(() =>
        {
            Assert.Equal("Soap spray", cut.Find("#round-what").GetAttribute("value"));
            Assert.Equal("Second pass", cut.Find("#round-notes").GetAttribute("value"));
            Assert.Contains("2 of 2", cut.Find(".tick-progress").TextContent);
        });
    }

    [Fact]
    public async Task Navigating_to_a_different_case_reloads_plants_and_clears_stale_state()
    {
        var room = await AddRoomAsync("Living room");
        var fig = await AddPlantAsync(room, "Fig");
        var ivy = await AddPlantAsync(room, "Ivy");
        var caseA = await AddPestCaseAsync(Pest.Thrips, Today.AddDays(-2), PestScope.PickedPlants,
            plants: [fig.Id], foundOn: [fig.Id]);
        var caseB = await AddPestCaseAsync(Pest.Scale, Today.AddDays(-1), PestScope.PickedPlants,
            plants: [ivy.Id], foundOn: [ivy.Id]);

        var cut = OpenChecklist(caseA.Id);
        cut.WaitForAssertion(() => Assert.Contains("Fig", cut.Markup));

        cut.Render(parameters =>
        {
            parameters.Add(page => page.CaseId, caseB.Id);
            parameters.Add(page => page.TreatmentId, (Guid?)null);
        });

        cut.WaitForAssertion(() =>
        {
            Assert.Contains("Ivy", cut.Markup);
            Assert.DoesNotContain("Fig", cut.Markup);
        });
    }

    [Fact]
    public async Task First_tick_on_round_updates_address_without_losing_state_on_parameter_update()
    {
        var room = await AddRoomAsync("Living room");
        var fig = await AddPlantAsync(room, "Fig");
        var fern = await AddPlantAsync(room, "Fern");
        var pestCase = await AddPestCaseAsync(Pest.SpiderMites, Today.AddDays(-2), PestScope.PickedPlants,
            plants: [fig.Id, fern.Id], foundOn: [fig.Id]);

        var cut = OpenChecklist(pestCase.Id);
        cut.WaitForAssertion(() => Assert.Equal(2, cut.FindAll(".tick-row").Count));

        cut.FindAll(".tick-row")[0].Click();

        Guid savedId = Guid.Empty;
        cut.WaitForAssertion(() =>
        {
            var saved = Assert.Single(PestTreatmentStore.Records.Values);
            savedId = saved.Id;
            var nav = Services.GetRequiredService<NavigationManager>();
            Assert.EndsWith($"pests/{pestCase.Id}/treatments/{savedId}", nav.Uri);
        });

        // Replace the stored notes with a sentinel so a redundant reload would overwrite the page's input
        PestTreatmentStore.Records[savedId].Notes = "Reloaded from store";

        // Simulate the router delivering the new TreatmentId after NavigateTo(replace: true)
        cut.Render(parameters =>
        {
            parameters.Add(page => page.CaseId, pestCase.Id);
            parameters.Add(page => page.TreatmentId, savedId);
        });

        Assert.Contains("1 of 2", cut.Find(".tick-progress").TextContent);
        Assert.Equal("true", cut.FindAll(".tick-row")[0].GetAttribute("aria-pressed"));
        Assert.NotEqual("Reloaded from store", cut.Find("#round-notes").GetAttribute("value"));
    }

    private sealed class InMemoryTreatmentRecipes : InMemoryRecords<TreatmentRecipe>, ITreatmentRecipeRepository;
}
