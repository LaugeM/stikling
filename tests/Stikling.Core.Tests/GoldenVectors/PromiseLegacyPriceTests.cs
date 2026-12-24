using System.Text.Json;
using Stikling.Core.Models;
using Stikling.Core.Promises;
using Stikling.Core.Settings;

namespace Stikling.Core.Tests.GoldenVectors;

public partial class GoldenVectors
{
    [Theory]
    [InlineData("+2.50", true)]
    [InlineData(".75", true)]
    [InlineData("2.50000000000000000000000000000001", true)]
    [InlineData("2.50000000000000000000000000000001", false)]
    public async Task A_web_decimal_price_does_not_stop_a_promise_being_dropped(string price, bool quoted)
    {
        var promises = new FakePromiseRepository();
        var rawPrice = quoted ? Json(price) : JsonSerializer.Deserialize<JsonElement>(price);
        var promise = Read<Promise>(Json(new { id = Id(101), of = "Plant", subjectId = Id(21), to = "Rae",
            madeOn = Today, state = "Reserved", price = rawPrice }));
        await promises.SaveAsync(promise);
        var service = new PromiseService(promises, new FakePropagationRepository(), new FakePlantRepository(),
            new FakeSeedLotRepository(), new FakePollenRepository(), new FakeTimelineRepository(), new FakePropagationCareLogRepository(),
            new FakeCareLogRepository(), new FakePhotoRepository(), new SettingsService(new FakeSettingsRepository()), Time);
        await service.SetStateAsync(promise, PromiseState.Dropped);
        var updated = Assert.IsType<Promise>(await promises.GetAsync(promise.Id));
        Assert.Equal(PromiseState.Dropped, updated.State);
        Assert.Equal(price == ".75" ? 0.75m : 2.50m, updated.Price);
    }
}
