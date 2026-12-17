using System.Globalization;
using System.Text.Json;
using Stikling.Core.Models;
using Stikling.Core.Orders;
using Stikling.Core.Plants;
using Stikling.Core.Propagations;
using Stikling.Core.Today;
using Stikling.Core.Wishlist;

namespace Stikling.Core.Tests.GoldenVectors;

public partial class GoldenVectors
{
    private sealed record Collection(JsonElement Settings, JsonElement[] Plants, JsonElement[] CareLogs,
        JsonElement[] AwayStretches, JsonElement[] PutOffs);

    private static IEnumerable<(string Name, Collection Collection)> Collections()
    {
        static Collection Set(JsonElement[] plants, JsonElement[]? logs = null, bool watering = true,
            bool photos = false, JsonElement[]? away = null, JsonElement[]? putOffs = null) =>
            new(Json(new { id = UserSettings.SettingsId, wateringReminder = watering, photoReminder = photos }),
                plants, logs ?? [], away ?? [], putOffs ?? []);

        var fern = Json(new { id = Id(1), nickname = "Fern" });
        var fig = Json(new { id = Id(2), nickname = "Fig" });
        var attention = new Attention("Yellow leaves", Today.AddDays(-1));
        var flagged = Json(new { id = Id(1), nickname = "Bregne", attention });
        var key = PutOffs.Flag(Id(1), attention);
        var later = Json(new { id = PutOff.IdFor(key), key, until = Today.AddDays(2) });
        var away = Json(new { id = Id(9), from = Today, until = Today.AddDays(2), kind = "Away" });
        var quarantine = Json(new { id = Id(2), nickname = "Fig", quarantinedSince = Today.AddDays(-13) });
        var busy = Json(new
        {
            id = Id(1), nickname = "Fern", attention, quarantinedSince = Today.AddDays(-14),
            transitionSince = Today.AddDays(-42), growingSeason = "Summer"
        });

        yield return ("empty collection", Set([]));
        yield return ("soil check", Set([fern], Weekly()));
        yield return ("reminder off", Set([fern], Weekly(), watering: false));
        yield return ("reservoir due", Set([Json(new { id = Id(1), nickname = "Fern", waterInOuterPot = true })], Weekly()));
        yield return ("overdue and coming up", Set([fern, fig], [.. Weekly(1, 8), .. Weekly(2, 5)]));
        yield return ("quarantine ends tomorrow", Set([flagged, quarantine]));
        yield return ("put off for two days", Set([flagged], putOffs: [later]));
        yield return ("away and back", Set([flagged], Weekly(), away: [away]));
        yield return ("two flags", Set([flagged, Json(new { id = Id(2), nickname = "Fig", attention })]));
        yield return ("deleted and given away", Set([
            Json(new { id = Id(1), nickname = "Fern", attention, deletedAt = Now }),
            Json(new { id = Id(2), nickname = "Fig", attention, status = "GivenAway" })], photos: true));
        yield return ("five parts", Set([busy], Weekly()));
        yield return ("six parts", Set([busy, fig], Weekly(), photos: true));
    }

    private static async Task<TodayData> Load(Collection collection, int days)
    {
        var plants = new FakePlantRepository();
        var logs = new FakeCareLogRepository();
        var settings = new FakeSettingsRepository();
        var stretches = new FakeAwayStretchRepository();
        var putOffs = new FakePutOffRepository();
        foreach (var plant in collection.Plants.Select(Read<Plant>))
            plants.Plants.Add(plant.Id, plant);
        logs.Logs.AddRange(collection.CareLogs.Select(Read<CareLog>));
        await settings.SaveAsync(Read<UserSettings>(collection.Settings));
        foreach (var stretch in collection.AwayStretches.Select(Read<AwayStretch>))
            stretches.Stretches.Add(stretch.Id, stretch);
        foreach (var item in collection.PutOffs.Select(Read<PutOff>))
            putOffs.PutOffs.Add(item.Id, item);

        var propagations = new FakePropagationRepository();
        var propagationLogs = new FakePropagationCareLogRepository();
        var photos = new FakePhotoRepository();
        var timeline = new FakeTimelineRepository();
        var wishes = new FakeWishRepository();
        var orders = new OrderService(new FakeOrderRepository(), new FakeOrderItemRepository(), new FakeSellerRepository(),
            plants, propagations, new PlantService(plants, timeline, Time),
            new PropagationService(propagations, plants, timeline, propagationLogs, logs, photos, Time),
            wishes, new WishService(wishes, photos, Time));
        var service = new TodayService(plants, propagations, timeline, photos,
            new FakePestCaseRepository(), new FakePestTreatmentRepository(), logs, propagationLogs,
            new FakePotRepository(), new FakeCareIntervalRepository(), new FakeFeedRepository(),
            new(settings), new(putOffs), new(new FakeGrowLightRepository()), new(stretches),
            new(new FakeOwnCareKindRepository(), logs), new(new FakeProblemRepository(), new FakeProblemUpdateRepository(), timeline, Time),
            new(new FakePlaceRepository(), plants, propagations), orders, new FakeStocktakeRepository(), Time);
        return await service.LoadAsync(days);
    }

    [Fact]
    public async Task Notices()
    {
        const int days = 3;
        var cases = new List<Case>();
        foreach (var (name, collection) in Collections())
        {
            var data = await Load(collection, days);
            var expected = new Dictionary<string, IReadOnlyList<NoticeDay>>();
            foreach (var language in new[] { "en", "da" })
            {
                CultureInfo.CurrentUICulture = CultureInfo.GetCultureInfo(language);
                expected[language] = TodayNotice.Days(data, Time, days);
            }
            CultureInfo.CurrentUICulture = CultureInfo.InvariantCulture;
            cases.Add(new(name, new { now = Now, days, collection }, expected));
        }
        Check("today-notice.json", "Days with a notification and its exact text in each language.", cases);
    }

    [Fact]
    public async Task TodayOverCollection()
    {
        var cases = new List<Case>();
        foreach (var (name, collection) in Collections())
        {
            var data = await Load(collection, 1);
            var sections = TodaySections.For(data, Today, Time);
            cases.Add(new(name, new { now = Now, collection }, new
            {
                sections.Day, sections.Away, sections.Holding, sections.DueCount,
                flagged = sections.FlaggedNow.Select(i => i.Subject.Id),
                quarantine = sections.QuarantineNow.Select(p => p.Id),
                transition = sections.TransitionNow.Select(p => p.Id),
                rest = sections.RestNow.Select(r => r.Plant.Id),
                waterNow = sections.WaterNow.Select(w => w.Plant.Id),
                waterComing = sections.WaterComing.Select(w => w.Plant.Id),
                photos = sections.PhotosDue.Select(p => p.Subject.Id)
            }));
        }
        Check("today.json", "Selected sections and the total due from TodayService.LoadAsync and TodaySections.For.", cases);
    }
}
