using System.Reflection;
using Bunit;
using Microsoft.Extensions.DependencyInjection;
using Microsoft.Extensions.Logging.Abstractions;
using Stikling.Core.Care;
using Stikling.Core.Feeds;
using Stikling.Core.Products;
using Stikling.Core.Propagations;
using Stikling.Core.Models;
using Stikling.Core.Pests;
using Stikling.Core.Plants;
using Stikling.Core.Rooms;
using Stikling.Core.Timeline;
using Stikling.Web.Components;

namespace Stikling.Web.Tests;

/// <summary>
/// An empty repository that answers some calls with what the test puts in it. Each proxy gets its
/// answers from <see cref="Of{T}"/>, so tests running at the same time can't see each other's.
/// </summary>
public class StubRepository : EmptyRepository
{
    private IReadOnlyDictionary<(Type, string), Func<object?[]?, object?>> answers = new Dictionary<(Type, string), Func<object?[]?, object?>>();

    public static T Of<T>(IReadOnlyDictionary<(Type, string), Func<object?[]?, object?>> answers) where T : class
    {
        var proxy = Create<T, StubRepository>();
        ((StubRepository)(object)proxy).answers = answers;
        return proxy;
    }

    protected override object? Invoke(MethodInfo? targetMethod, object?[]? args)
    {
        if (answers.TryGetValue((targetMethod!.DeclaringType!, targetMethod.Name), out var answer))
            return answer(args);
        return base.Invoke(targetMethod, args);
    }
}

public class CareSheetWaitTests : BunitContext
{
    private readonly DateOnly today = TimeProvider.System.Today();
    private readonly Plant basil = new() { Nickname = "Basil" };

    private IRenderedComponent<CareSheet> Sheet(PestCaseStatus status, int? days, DateOnly treatedOn)
    {
        var item = new PestCase { Scope = PestScope.PickedPlants, PlantIds = [basil.Id], Status = status, StartedOn = treatedOn };
        var spray = new PestTreatment { CaseId = item.Id, OccurredOn = treatedOn, DaysBeforeEating = days };

        var answers = new Dictionary<(Type, string), Func<object?[]?, object?>>
        {
            [(typeof(IRepository<Plant>), nameof(IRepository<Plant>.GetAsync))] = _ => Task.FromResult<Plant?>(basil),
            [(typeof(IRepository<PestCase>), nameof(IRepository<PestCase>.GetAllAsync))] = _ => Task.FromResult<IReadOnlyList<PestCase>>([item]),
            [(typeof(IRepository<PestTreatment>), nameof(IRepository<PestTreatment>.GetAllAsync))] = _ => Task.FromResult<IReadOnlyList<PestTreatment>>([spray]),
        };

        T Repo<T>() where T : class => StubRepository.Of<T>(answers);
        var plants = Repo<IPlantRepository>();
        var kinds = Repo<IOwnCareKindRepository>();
        var logs = Repo<ICareLogRepository>();
        var feeds = Repo<IFeedRepository>();
        var products = Repo<IProductRepository>();
        Services.AddSingleton(TimeProvider.System);
        Services.AddSingleton(NullLogger<CareSheet>.Instance);
        Services.AddSingleton(plants);
        Services.AddSingleton(feeds);
        Services.AddSingleton(products);
        Services.AddSingleton(Repo<IPestCaseRepository>());
        Services.AddSingleton(Repo<IPestTreatmentRepository>());
        Services.AddSingleton(new OwnCareKindService(kinds, logs));
        Services.AddSingleton(new CareService(logs, Repo<ITimelineRepository>(), plants, feeds, products, kinds, TimeProvider.System));
        Services.AddSingleton(new RoomService(Repo<IPlaceRepository>(), plants, Repo<IPropagationRepository>()));

        return Render<CareSheet>(p => p.Add(c => c.PlantIds, [basil.Id]));
    }

    [Fact]
    public void Choosing_harvested_shows_a_wait_that_is_running()
    {
        var cut = Sheet(PestCaseStatus.Active, 7, today.AddDays(-1));

        Assert.DoesNotContain("The label says to wait", cut.Markup);
        cut.Find("#care-kind").Change(nameof(CareKind.Harvested));

        cut.WaitForAssertion(() => Assert.Contains("The label says to wait until", cut.Markup));
    }

    [Fact]
    public void The_wait_still_shows_after_the_case_is_resolved()
    {
        var cut = Sheet(PestCaseStatus.Resolved, 7, today.AddDays(-1));

        cut.Find("#care-kind").Change(nameof(CareKind.Harvested));

        cut.WaitForAssertion(() => Assert.Contains("The label says to wait until", cut.Markup));
    }

    [Fact]
    public void Switching_away_from_harvested_takes_the_wait_off()
    {
        var cut = Sheet(PestCaseStatus.Active, 7, today.AddDays(-1));
        cut.Find("#care-kind").Change(nameof(CareKind.Harvested));
        cut.WaitForAssertion(() => Assert.Contains("The label says to wait until", cut.Markup));

        cut.Find("#care-kind").Change(nameof(CareKind.Watered));

        cut.WaitForAssertion(() => Assert.DoesNotContain("The label says to wait", cut.Markup));
    }

    [Fact]
    public void A_treatment_with_0_days_shows_nothing()
    {
        var none = Sheet(PestCaseStatus.Active, 0, today);
        none.Find("#care-kind").Change(nameof(CareKind.Harvested));
        none.WaitForAssertion(() => Assert.NotEmpty(none.FindAll("#care-harvest")));
        Assert.DoesNotContain("The label says to wait", none.Markup);
    }

    [Fact]
    public void A_wait_that_is_over_shows_nothing()
    {
        var over = Sheet(PestCaseStatus.Active, 3, today.AddDays(-5));
        over.Find("#care-kind").Change(nameof(CareKind.Harvested));
        over.WaitForAssertion(() => Assert.NotEmpty(over.FindAll("#care-harvest")));
        Assert.DoesNotContain("The label says to wait", over.Markup);
    }
}
