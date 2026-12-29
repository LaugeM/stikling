using Bunit;
using Stikling.Core.Away;
using Stikling.Core.Models;
using Stikling.Core.Plants;
using Stikling.Core.Rooms;
using SitterSheetPage = Stikling.Web.Pages.SitterSheet;

namespace Stikling.Web.Tests;

public class SitterSheetPrivacyTests : KeepNewerTestSupport
{
    [Theory]
    [InlineData(SheetLayout.Labels, ".sheet-cards")]
    [InlineData(SheetLayout.Visits, ".sheet-visits")]
    [InlineData(SheetLayout.Chart, ".sheet-chart")]
    public async Task Where_it_is_controls_the_preview_the_printed_paper_and_the_shared_text(SheetLayout layout, string layoutSelector)
    {
        var actions = JSInterop.SetupModule("./js/sitter.js");
        actions.Mode = JSRuntimeMode.Loose;
        actions.Setup<string>("shareText", _ => true).SetResult("shared");
        var room = new Place { Name = "Private studio" };
        var spot = new Place { Name = "Private windowsill", RoomId = room.Id };
        await Get<IPlaceRepository>().SaveAsync(room);
        await Get<IPlaceRepository>().SaveAsync(spot);
        await Get<IPlantRepository>().SaveAsync(new Plant { Nickname = "Fern", PlaceId = spot.Id });
        await Get<IAwayStretchRepository>().SaveAsync(new AwayStretch { From = Today, Until = Today.AddDays(5) });
        await Get<ISitterSheetRepository>().SaveAsync(new SitterSheet { Layout = layout, Visits = VisitPattern.EveryDay });
        var page = Open<SitterSheetPage>();

        // The printer uses the same article as the preview, not the editor above it.
        string Paper() => page.Find(".sitter-paper").OuterHtml;
        page.WaitForAssertion(() => Assert.Contains(spot.Name, Paper()));
        Assert.Contains(room.Name, page.Find($".sitter-paper {layoutSelector}").TextContent);

        page.Find("#show-places").Change(false);
        page.WaitForAssertion(() =>
        {
            var paper = Paper();
            Assert.Contains("Fern", paper);
            Assert.DoesNotContain(room.Name, paper, StringComparison.OrdinalIgnoreCase);
            Assert.DoesNotContain(spot.Name, paper, StringComparison.OrdinalIgnoreCase);
        });
        Assert.Contains(spot.Name, page.Find(".sitter-list").TextContent);
        Button(page, "Print or save as PDF").Click();
        Assert.Single(actions.Invocations["print"]);
        Button(page, "Share as text").Click();
        var text = Assert.IsType<string>(Assert.Single(actions.Invocations["shareText"]).Arguments[0]);
        Assert.Contains("Fern", text);
        Assert.DoesNotContain(room.Name, text, StringComparison.OrdinalIgnoreCase);
        Assert.DoesNotContain(spot.Name, text, StringComparison.OrdinalIgnoreCase);

        page.Find("#show-places").Change(true);
        page.WaitForAssertion(() => Assert.Contains(spot.Name, Paper()));
        Assert.Contains(room.Name, page.Find($".sitter-paper {layoutSelector}").TextContent);
    }
}
