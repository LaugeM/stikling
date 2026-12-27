using System.Globalization;
using Stikling.Core.Care;
using Stikling.Core.Crosses;
using Stikling.Core.Feeds;
using Stikling.Core.Fields;
using Stikling.Core.Measurements;
using Stikling.Core.Models;
using Stikling.Core.Pests;
using Stikling.Core.Plants;
using Stikling.Core.Pots;
using Stikling.Core.Products;
using Stikling.Core.Propagations;
using Stikling.Core.Rooms;
using Stikling.Core.Sellers;
using Stikling.Core.SoilMixes;
using Stikling.Core.Timeline;

namespace Stikling.Web.Services;

/// <summary>Something the person made a name for themselves, and how a value stored under it is shown.</summary>
public sealed record OwnEntry(string Name, Func<string, string?> Show);

/// <summary>The names of the records another record points at, as they are now, for showing one of its fields.</summary>
public sealed class RecordNames(
    IPlantRepository plants,
    IPropagationRepository propagations,
    IPlaceRepository places,
    ISellerRepository sellers,
    IPotRepository pots,
    ISoilMixRepository mixes,
    ISoilBatchRepository batches,
    IFeedRepository feeds,
    ITreatmentRecipeRepository recipes,
    IProductRepository products,
    IPollenRepository pollen,
    ICrossRepository crosses,
    IOwnCareKindRepository careKinds,
    IOwnFieldRepository ownFields,
    IOwnMeasureKindRepository measureKinds)
{
    /// <summary>The name of what a field points at, or null when it isn't here any more.</summary>
    public async Task<string?> FindAsync(string field, Guid id) => field switch
    {
        nameof(Plant.PlaceId) => (await places.GetPlacesAsync()).NameOf(id),
        nameof(Plant.SellerId) => (await sellers.GetSellersAsync()).Find(id)?.Name,
        nameof(Plant.ParentPlantId) or nameof(Plant.PottedWithPlantId) or nameof(Wish.PlantId)
            or nameof(Cross.PodParentPlantId) or nameof(Cross.PollenParentPlantId) or nameof(Pollen.FromPlantId)
            or nameof(PestCase.PlantIds) or nameof(PestCase.FoundOnPlantIds) => (await plants.GetAsync(id))?.DisplayName,
        nameof(Wish.PropagationId) => (await propagations.GetAsync(id))?.DisplayName,
        nameof(Plant.InnerPotId) or nameof(Plant.OuterPotId) or nameof(Propagation.ContainerPotId) => (await pots.GetAsync(id))?.DisplayName,
        nameof(Plant.SoilMixId) => (await mixes.GetAsync(id))?.Name,
        nameof(Plant.SoilBatchId) => await batches.GetAsync(id) is { } batch ? Labels.Date(batch.MixedOn) : null,
        nameof(Plant.WateringFeedId) or nameof(CareInterval.FeedId) => (await feeds.GetAsync(id))?.Name,
        nameof(CareInterval.OwnKindId) => (await careKinds.GetAsync(id))?.Name,
        nameof(Supply.ProductId) => (await products.GetAsync(id))?.Name,
        nameof(Cross.PollenId) => await pollen.GetAsync(id) is { } stored ? stored.FromName ?? PlantNames.Botanical(stored.Genus, stored.Species, null) : null,
        nameof(SeedLot.CrossId) => await crosses.GetAsync(id) is { } cross
            ? string.IsNullOrWhiteSpace(cross.Name) ? $"{cross.PodParentName} × {cross.PollenParentName}" : cross.Name
            : null,
        nameof(PlanStep.RecipeId) => (await recipes.GetAsync(id))?.Name,
        _ => null
    };

    /// <summary>The field or kind of measurement a person made themselves that an entry of a record belongs to, or null when it is gone.</summary>
    public async Task<OwnEntry?> FindOwnAsync(string field, Guid id) => field switch
    {
        nameof(Plant.OwnFields) => await ownFields.GetAsync(id) is { } own ? new(own.Name, stored => OwnFieldValues.Display(own, stored)) : null,
        nameof(EntryDraft.Measurements) => await measureKinds.GetAsync(id) is { } kind
            ? new(kind.Name, stored => decimal.TryParse(stored, CultureInfo.InvariantCulture, out var value) ? MeasureText.Value(kind.IsLength, value) : stored)
            : null,
        _ => null
    };
}
