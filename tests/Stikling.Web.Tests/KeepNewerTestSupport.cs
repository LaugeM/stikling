using Bunit;
using Microsoft.AspNetCore.Components;
using Microsoft.Extensions.DependencyInjection;
using Microsoft.Extensions.DependencyInjection.Extensions;
using Stikling.Core.Care;
using Stikling.Core.Feeds;
using Stikling.Core.Fields;
using Stikling.Core.Measurements;
using Stikling.Core.Models;
using Stikling.Core.Pests;
using Stikling.Core.Plants;
using Stikling.Core.Pots;
using Stikling.Core.Products;
using Stikling.Core.Propagations;
using Stikling.Core.Sellers;
using Stikling.Core.Settings;
using Stikling.Core.SoilMixes;
using Stikling.Core.Stock;
using Stikling.Core.Sync;
using Stikling.Core.Timeline;
using Stikling.Core.Wishlist;
using Stikling.Web.Components;
using Stikling.Web.Services;
using IElement = AngleSharp.Dom.IElement;

namespace Stikling.Web.Tests;

/// <summary>Forms over <see cref="StoredRecords"/>, so a sync can change or delete the record while one is open.</summary>
public abstract class KeepNewerTestSupport : FormPageTestSupport
{
    internal StoredRecords Stored { get; } = new();

    protected KeepNewerTestSupport()
    {
        Services.AddSingleton(new IndexedDb(Stored));
        Services.AddSingleton<IProductRepository, IndexedDbProductRepository>();
        Services.AddSingleton<IFeedRepository, IndexedDbFeedRepository>();
        Services.AddSingleton<ISoilMixRepository, IndexedDbSoilMixRepository>();
        Services.AddSingleton<ITreatmentRecipeRepository, IndexedDbTreatmentRecipeRepository>();
        Services.AddSingleton<ITreatmentPlanRepository, IndexedDbTreatmentPlanRepository>();
        Services.AddSingleton<IPlantRepository, IndexedDbPlantRepository>();
        Services.AddSingleton<IPropagationRepository, IndexedDbPropagationRepository>();
        Services.AddSingleton<IWishRepository, IndexedDbWishRepository>();
        Services.AddSingleton<IPotRepository, IndexedDbPotRepository>();
        Services.AddSingleton<PotService>();
        Services.AddSingleton<ITimelineRepository, IndexedDbTimelineRepository>();
        Services.AddSingleton<IMeasurementRepository, IndexedDbMeasurementRepository>();
        Services.AddSingleton(EmptyRepository.Of<ISupplyRepository>());
        Services.AddSingleton(EmptyRepository.Of<ISupplyEntryRepository>());
        Services.AddSingleton(EmptyRepository.Of<IShoppingItemRepository>());
        Services.AddSingleton(EmptyRepository.Of<IFeedMixingRepository>());
        Services.AddSingleton(EmptyRepository.Of<ISoilBatchRepository>());
        Services.AddSingleton(EmptyRepository.Of<IBatchMixingRepository>());
        Services.AddSingleton(EmptyRepository.Of<IPropagationCareLogRepository>());
        Services.AddSingleton<ProductService>();
        Services.AddSingleton<StockService>();
        Services.AddSingleton<FeedService>();
        Services.AddSingleton<FeedMixingService>();
        Services.AddSingleton<SoilMixService>();
        Services.AddSingleton<PlantService>();
        Services.AddSingleton<PropagationService>();
        Services.AddSingleton<TimelineService>();
        Services.AddSingleton<WishService>();
        Services.AddSingleton<ScreenAwake>();
        Services.TryAddSingleton(EmptyRepository.Of<ISellerRepository>());
        Services.TryAddSingleton(EmptyRepository.Of<IOwnFieldRepository>());
        Services.TryAddSingleton(EmptyRepository.Of<IOwnMeasureKindRepository>());
        Services.AddSingleton<RecordNames>();
        Services.AddSingleton<MeasurementService>();
        Services.AddSingleton<EntryEdits>();
        // The list pages are tested by kind of record
        Services.AddSingleton<IRepository<Product>>(sp => sp.GetRequiredService<IProductRepository>());
        Services.AddSingleton<IRepository<Feed>>(sp => sp.GetRequiredService<IFeedRepository>());
        Services.AddSingleton<IRepository<SoilMix>>(sp => sp.GetRequiredService<ISoilMixRepository>());
        Services.AddSingleton<IRepository<TreatmentRecipe>>(sp => sp.GetRequiredService<ITreatmentRecipeRepository>());
        Services.AddSingleton<IRepository<TreatmentPlan>>(sp => sp.GetRequiredService<ITreatmentPlanRepository>());
        // Registered last by the support as the system clock
        Services.AddSingleton(Clock);
    }

    /// <summary>Saves a record the way the app does, then opens what shows it.</summary>
    protected async Task<T> SeedAsync<T>(IRepository<T> repository, T record) where T : Entity
    {
        await repository.SaveAsync(record);
        return record;
    }

    protected TService Get<TService>() where TService : notnull => Services.GetRequiredService<TService>();

    protected IRenderedComponent<T> Open<T>() where T : IComponent => Render<T>(p => p.AddCascadingValue(Editor));

    protected static IElement Button(IRenderedComponent<IComponent> page, string text) =>
        page.FindAll("button").First(b => b.TextContent.Trim() == text);
}
