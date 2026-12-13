using Bunit;
using Microsoft.AspNetCore.Components;
using Microsoft.Extensions.DependencyInjection;
using Microsoft.Extensions.Logging;
using Stikling.Core.Crosses;
using Stikling.Core.Models;
using Stikling.Core.People;
using Stikling.Core.Plants;
using Stikling.Core.Propagations;
using Stikling.Core.Rooms;
using Stikling.Web.Services;
using PropagationPage = Stikling.Web.Pages.PropagationDetail;

namespace Stikling.Web.Tests;

/// <summary>
/// A propagation's page and the Propagations list, drawn without a browser. Everything the plant page's
/// tests set up is reused, with the few services only these two pages ask for added.
/// </summary>
public abstract class PropagationPageTestSupport : PlantPageTestSupport
{
    protected PropagationPageTestSupport()
    {
        Services.AddLogging(builder => builder.SetMinimumLevel(LogLevel.None));
        Services.AddSingleton(new PropagationCareService(EmptyRepository.Of<IPropagationCareLogRepository>(), Clock));
        Services.AddSingleton(provider => new UnitForms(
            provider.GetRequiredService<PropagationService>(),
            provider.GetRequiredService<RoomService>(),
            provider.GetRequiredService<IPlantRepository>(),
            Clock));
        Services.AddSingleton(new PollenService(EmptyRepository.Of<IPollenRepository>(), EmptyRepository.Of<IPlantRepository>()));
        Services.AddSingleton(new ExperimentCardService(JSInterop.JSRuntime));
    }

    /// <summary>Every propagation, as the pages save them.</summary>
    protected IPropagationRepository PropagationStore => Services.GetRequiredService<IPropagationRepository>();

    /// <summary>The page of a propagation, as someone with this role sees it.</summary>
    protected IRenderedComponent<PropagationPage> PropagationPage(Guid id, MemberAccess? access = null) =>
        Render<PropagationPage>(parameters =>
        {
            parameters.Add(page => page.Id, id);
            parameters.AddCascadingValue(access ?? Editor);
        });

    /// <summary>A cutting in a room, which is all the page needs to draw.</summary>
    protected async Task<Propagation> AddCuttingAsync(
        string nickname,
        PropagationStage stage = PropagationStage.Started,
        PropagationType type = PropagationType.Cutting,
        Action<Propagation>? change = null)
    {
        var propagation = new Propagation
        {
            Nickname = nickname,
            Type = type,
            Stage = stage,
            Medium = type == PropagationType.Seed ? GrowingMedium.Soil : GrowingMedium.Water,
            StartedOn = Today.AddDays(-10)
        };
        change?.Invoke(propagation);
        await PropagationStore.SaveAsync(propagation);
        return propagation;
    }
}
