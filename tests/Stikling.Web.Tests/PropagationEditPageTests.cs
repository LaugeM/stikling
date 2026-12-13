using Bunit;

namespace Stikling.Web.Tests;

/// <summary>The form for starting a propagation or changing one.</summary>
public class PropagationEditPageTests : FormPageTestSupport
{
    [Fact]
    public void A_new_cutting_starts_with_what_it_is()
    {
        var page = AddCuttingForm();

        var legends = page.FindAll(".form-split-main fieldset > legend").Select(legend => legend.TextContent.Trim()).ToList();
        Assert.Equal(["Name", "How you started it", "Where it came from"], legends.Take(3));

        // What it roots in is at the top with the rest of what it is, help text and all
        Assert.Single(page.FindAll(".form-split-main #medium"));
        Assert.Contains("Grows in", page.Find(".form-split-main").TextContent);
    }

    [Fact]
    public void The_setup_stays_folded_on_a_new_cutting()
    {
        var page = AddCuttingForm();

        var setup = page.FindAll(".form-section")
            .Single(section => section.QuerySelector(".form-section-title")!.TextContent.Trim() == "Setup");
        Assert.False(setup.HasAttribute("open"));
        // The container, the aids and the experiment are still there, a fold away
        Assert.NotNull(setup.QuerySelector(".form-section-body"));
        Assert.Empty(page.FindAll(".form-split-main #container"));
    }

    [Fact]
    public async Task A_new_cutting_asks_for_a_seller_only_when_it_is_tapped()
    {
        var page = AddCuttingForm();

        Assert.Empty(page.FindAll(".seller-picker"));
        var ask = page.FindAll("button").Single(button => button.TextContent.Trim() == "Bought or from someone else?");
        await ask.ClickAsync();

        Assert.Single(page.FindAll(".seller-picker"));
        Assert.DoesNotContain(page.FindAll("button"), button => button.TextContent.Trim() == "Bought or from someone else?");
    }
}
