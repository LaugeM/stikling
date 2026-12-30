using System.Globalization;
using Bunit;
using Microsoft.Extensions.DependencyInjection;
using Stikling.Core.Flowering;
using Stikling.Core.Models;
using Stikling.Web.Services;

namespace Stikling.Web.Tests;

public class FloweringPrecisionTests : PlantPageTestSupport
{
    private sealed class Marks : InMemoryRecords<FloweringMark>, IFloweringMarkRepository;

    [Theory]
    [InlineData("da", "Har den stadig knopper? Sidst markeret i juli.")]
    [InlineData("en", "Does it still have buds? Last marked in July.")]
    public async Task Removing_the_flower_stage_leaves_the_month_only_buds(string language, string expected)
    {
        var (original, ui) = (CultureInfo.CurrentCulture, CultureInfo.CurrentUICulture);
        try
        {
            CultureInfo.CurrentCulture = CultureInfo.CurrentUICulture = CultureInfo.GetCultureInfo(language);
            var (plant, service) = await FloweringPlantAsync();
            var marks = await service.AddPastAsync(plant, LooseDate.Of(2026, 7), LooseDate.Of(2026, 8), null);
            await service.RemoveAsync(marks[1]);
            Assert.Equal(expected, PlantPage(plant.Id).WaitForElement(".still-card p").TextContent);
        }
        finally
        {
            CultureInfo.CurrentCulture = original;
            CultureInfo.CurrentUICulture = ui;
        }
    }

    private async Task<(Plant, FloweringService)> FloweringPlantAsync()
    {
        var clock = new FixedTimeProvider(new DateTimeOffset(2026, 12, 1, 12, 0, 0, TimeSpan.Zero));
        Services.AddSingleton<TimeProvider>(clock);
        var service = new FloweringService(new Marks(), TimelineStore, clock);
        Services.AddSingleton(service);
        return (await AddPlantAsync("Fern"), service);
    }

    // The page and the writer share a fixed December clock. All of these marks are stale but not forgotten.
    [Theory]
    [InlineData("da", "2026-07", "Stadig i blomst? Sidst markeret i juli.")]
    [InlineData("en", "2026-07", "Still in flower? Last marked in July.")]
    [InlineData("da", "2026", "Stadig i blomst? Sidst markeret i 2026.")]
    [InlineData("en", "2026", "Still in flower? Last marked in 2026.")]
    [InlineData("da", "2026-07-01", null)]
    [InlineData("en", "2026-07-01", null)]
    public async Task The_still_flowering_question_uses_only_the_date_entered(string language, string stored, string? expected)
    {
        var (original, ui) = (CultureInfo.CurrentCulture, CultureInfo.CurrentUICulture);
        try
        {
            CultureInfo.CurrentCulture = CultureInfo.CurrentUICulture = CultureInfo.GetCultureInfo(language);
            Assert.True(LooseDate.TryParse(stored, out var date));
            var (plant, service) = await FloweringPlantAsync();
            await service.AddPastAsync(plant, null, date!, null);
            var page = PlantPage(plant.Id);
            var exact = language == "da" ? $"Stadig i blomst? Sidst markeret den {Labels.Date(date!.Start)}."
                : $"Still in flower? Last marked on {Labels.Date(date!.Start)}.";
            Assert.Equal(expected ?? exact, page.WaitForElement(".still-card p").TextContent);
        }
        finally
        {
            CultureInfo.CurrentCulture = original;
            CultureInfo.CurrentUICulture = ui;
        }
    }
}
