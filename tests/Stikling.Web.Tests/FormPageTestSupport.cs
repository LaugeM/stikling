using Bunit;
using Microsoft.Extensions.DependencyInjection;
using Stikling.Core.Feeds;
using Stikling.Core.Fields;
using Stikling.Core.Models;
using Stikling.Core.Names;
using Stikling.Core.Pests;
using Stikling.Core.Plants;
using Stikling.Core.Pots;
using Stikling.Core.Propagations;
using Stikling.Core.Rooms;
using Stikling.Core.Sellers;
using Stikling.Core.Settings;
using Stikling.Core.SoilMixes;
using Stikling.Core.Timeline;
using Stikling.Core.Wishlist;
using Stikling.Web.Services;
using PestCaseEditPage = Stikling.Web.Pages.PestCaseEdit;
using PlantEditPage = Stikling.Web.Pages.PlantEdit;
using PropagationEditPage = Stikling.Web.Pages.PropagationEdit;
using QuickAddPage = Stikling.Web.Pages.QuickAdd;

namespace Stikling.Web.Tests;

/// <summary>
/// What the add and edit forms need to be drawn without a browser: the repositories and services a
/// plant's page has, plus the two form builders over them, the share inbox and a care file with one
/// plant in it so a suggestion has something to offer. Everything else answers with nothing.
/// </summary>
public abstract class FormPageTestSupport : PlantPageTestSupport
{
    // Nothing is resolved here: bUnit lets nothing be added once a service has been asked for, so each
    // one is made from the provider the first time a form asks for it
    protected FormPageTestSupport()
    {
        Services.AddSingleton(provider => new PlantForms(
            provider.GetRequiredService<IPlantRepository>(),
            provider.GetRequiredService<IPropagationRepository>(),
            provider.GetRequiredService<IPotRepository>(),
            provider.GetRequiredService<ISoilMixRepository>(),
            provider.GetRequiredService<IFeedRepository>(),
            provider.GetRequiredService<IPestTreatmentRepository>(),
            provider.GetRequiredService<SettingsService>(),
            provider.GetRequiredService<PlantService>(),
            Wishes(provider),
            provider.GetRequiredService<PlantNameService>(),
            provider.GetRequiredService<RoomService>(),
            provider.GetRequiredService<SellerService>(),
            provider.GetRequiredService<OwnFieldService>(),
            Clock));

        Services.AddSingleton(provider => new PropagationForms(
            provider.GetRequiredService<IPlantRepository>(),
            provider.GetRequiredService<IPropagationRepository>(),
            provider.GetRequiredService<ISoilMixRepository>(),
            provider.GetRequiredService<PropagationService>(),
            Wishes(provider),
            provider.GetRequiredService<PlantNameService>(),
            provider.GetRequiredService<RoomService>(),
            provider.GetRequiredService<SellerService>(),
            provider.GetRequiredService<PotService>(),
            Clock));

        Services.AddSingleton(provider => new ShareInbox(JSInterop.JSRuntime, provider.GetRequiredService<PhotoService>()));
        Services.AddSingleton(provider => new PestPhotoService(
            provider.GetRequiredService<ITimelineRepository>(),
            provider.GetRequiredService<IPestTreatmentRepository>(),
            provider.GetRequiredService<IPestCaseRepository>(),
            Clock));
        Services.AddSingleton(EmptyRepository.Of<ITreatmentPlanRepository>());

        // The form offers what a plant usually likes from this, so one species is enough
        Services.AddSingleton(new PlantCareService(new OnePlantCareSource()));
    }

    /// <summary>A plant's form for a new plant, as it opens from Add a plant.</summary>
    protected IRenderedComponent<PlantEditPage> AddPlantForm() => Render<PlantEditPage>();

    /// <summary>A plant's form for one already in the collection.</summary>
    protected IRenderedComponent<PlantEditPage> EditPlantForm(Guid id) =>
        Render<PlantEditPage>(parameters => parameters.Add(page => page.Id, id));

    /// <summary>The form for starting a propagation.</summary>
    protected IRenderedComponent<PropagationEditPage> AddCuttingForm() => Render<PropagationEditPage>();

    /// <summary>The page for adding several plants from a list of names.</summary>
    protected IRenderedComponent<QuickAddPage> QuickAddForm() => Render<QuickAddPage>();

    /// <summary>The form for opening a pest case.</summary>
    protected IRenderedComponent<PestCaseEditPage> NewPestCaseForm() => Render<PestCaseEditPage>();

    /// <summary>A room nobody stands a plant in yet, which a quick add can be sent to.</summary>
    protected async Task<Place> AddRoomAsync(string name)
    {
        var place = new Place { Name = name };
        await Services.GetRequiredService<IPlaceRepository>().SaveAsync(place);
        return place;
    }

    // The forms read the wishes when they open, and none of these tests has any
    private static WishService Wishes(IServiceProvider provider) =>
        new(EmptyRepository.Of<IWishRepository>(), provider.GetRequiredService<IPhotoRepository>(), Clock);

    /// <summary>The care file with Monstera deliciosa in it, and nothing else.</summary>
    private sealed class OnePlantCareSource : IPlantCareSource
    {
        public Task<PlantCareData> LoadAsync() => Task.FromResult(new PlantCareData
        {
            Sources = [new CareSource("example.org", "Example care")],
            Plants =
            [
                new PlantCare
                {
                    Name = "Monstera deliciosa",
                    Light = LightLevel.BrightIndirect,
                    Water = WaterNeed.DryPartly,
                    CareFrom = "https://example.org/monstera"
                }
            ]
        });
    }
}
