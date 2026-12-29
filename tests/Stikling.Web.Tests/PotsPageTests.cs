using Bunit;

using Microsoft.AspNetCore.Components;

using Microsoft.Extensions.DependencyInjection;
using Microsoft.Extensions.Logging;
using Microsoft.Extensions.Logging.Abstractions;

using Stikling.Core.Models;
using Stikling.Core.Photos;
using Stikling.Core.Pots;
using Stikling.Core.Products;
using Stikling.Core.Settings;
using Stikling.Core.Stock;
using Stikling.Core.Timeline;
using Stikling.Web.Components;
using Stikling.Web.Services;

using PotsPage = Stikling.Web.Pages.Pots;

namespace Stikling.Web.Tests;

/// <summary>The Pots page, with the pots in memory and everything else answered with nothing.</summary>
public class PotsPageTests : RoomMapTestSupport
{
    private readonly InMemoryPots potStore = new();

    public PotsPageTests()
    {
        Services.AddSingleton<IPotRepository>(potStore);
        Services.AddSingleton(sp => new PotService(potStore, PlantStore, sp.GetRequiredService<IPhotoRepository>(), PropagationStore));
        Services.AddSingleton(new StockService(
            EmptyRepository.Of<ISupplyRepository>(), EmptyRepository.Of<ISupplyEntryRepository>(),
            EmptyRepository.Of<IShoppingItemRepository>(), EmptyRepository.Of<IProductRepository>(), potStore, Clock));
        Services.AddSingleton(sp => new PhotoService(JSInterop.JSRuntime, sp.GetRequiredService<IPhotoRepository>(), Clock));
        Services.AddSingleton(sp => new GooglePhotosService(JSInterop.JSRuntime, new GoogleSettings(null),
            sp.GetRequiredService<SettingsService>()));
        Services.AddSingleton(_ => new DeviceFiles(JSInterop.JSRuntime));
        Services.AddSingleton<ILogger<PotsPage>>(NullLogger<PotsPage>.Instance);
        Services.AddSingleton(new PhotoMarkupService(EmptyRepository.Of<IPhotoMarkupRepository>()));
        // The photo viewer on the page asks for these two as well
        var accountSettings = new AccountSettings(null, null, null);
        Services.AddSingleton(accountSettings);
        Services.AddSingleton(sp => new AccountService(JSInterop.JSRuntime,
            sp.GetRequiredService<NavigationManager>(), sp.GetRequiredService<DeviceFiles>(), accountSettings));
        Services.AddSingleton(sp => new CollectionsService(sp.GetRequiredService<DeviceFiles>(),
            sp.GetRequiredService<AccountService>(), sp, null!, sp.GetRequiredService<NavigationManager>(), JSInterop.JSRuntime));
    }

    [Fact]
    public async Task A_size_row_opens_a_sheet_with_delete_last_in_the_danger_style()
    {
        await potStore.SaveAsync(new Pot { Name = "Terracotta", TopCm = 12 });

        var page = Render<PotsPage>();

        page.WaitForAssertion(() => Assert.NotNull(page.Find("button.pot-row")));
        var row = page.Find("button.pot-row");
        Assert.Equal("dialog", row.GetAttribute("aria-haspopup"));

        row.Click();

        page.WaitForAssertion(() =>
        {
            // The page holds two sheets; the one the row opened has the actions
            var sheet = page.FindAll("dialog.sheet").Single(dialog => dialog.QuerySelector(".sheet-actions") is not null);
            Assert.Contains("12", sheet.QuerySelector("h2")!.TextContent);
            var actions = sheet.QuerySelectorAll(".sheet-action");
            Assert.Equal("Delete", actions.Last().TextContent.Trim());
            Assert.Contains("danger", actions.Last().ClassName ?? "");
        });
    }

    [Fact]
    public void The_button_for_a_new_pot_goes_away_while_the_form_is_open()
    {
        var page = Render<PotsPage>();
        page.WaitForAssertion(() => Assert.Single(page.FindAll(".form-actions button")));
        Assert.DoesNotContain("else", page.Markup);

        page.Find(".form-actions button").Click();

        page.WaitForAssertion(() => page.Find("#pot-top"));
        Assert.Single(page.FindAll(".form-actions"));
        page.Find("#pot-top").Change("abc");
        page.WaitForAssertion(() => page.Find("#pot-top.is-invalid"));

        // The next one starts with an empty box
        page.FindAll(".form-actions button").Last().Click();
        page.WaitForAssertion(() => Assert.Empty(page.FindAll("#pot-top")));
        page.Find(".form-actions button").Click();
        page.WaitForAssertion(() => page.Find("#pot-top"));
        Assert.True(string.IsNullOrEmpty(page.Find("#pot-top").GetAttribute("value")));
    }

    [Fact]
    public void The_picker_lists_the_smallest_pot_first_and_those_without_a_size_last()
    {
        Pot[] pots =
        [
            new() { Name = "Loose", TopCm = null }, new() { Name = "Clear", TopCm = 13 },
            new() { Name = "Terracotta", TopCm = 8.5m }, new() { Name = "Black", TopCm = 13 },
        ];

        var picker = Render<PotPicker>(parameters => parameters.Add(p => p.Pots, pots));

        var names = picker.FindAll(".chip-row .chip:not(.new)").Skip(1).Select(chip => chip.TextContent.Split(',')[0]);
        Assert.Equal(["Terracotta", "Black", "Clear", "Loose"], names);
    }

    private sealed class InMemoryPots : InMemoryRecords<Pot>, IPotRepository
    {
        public Task<bool> AddAdoptedAsync(Pot item) => throw new NotSupportedException();

        public Task<ContainerList> GetContainersAsync() => Task.FromResult(ContainerList.None);
    }
}
