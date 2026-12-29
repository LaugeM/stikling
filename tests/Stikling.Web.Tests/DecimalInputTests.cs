using System.Globalization;
using Bunit;
using Microsoft.AspNetCore.Components;
using Stikling.Core.Models;
using Stikling.Core.Settings;
using Stikling.Core.Text;
using Stikling.Web.Components;

namespace Stikling.Web.Tests;

public class DecimalInputTests : BunitContext
{
    private readonly List<decimal?> given = [];
    private readonly DecimalBoxes boxes = new();

    public DecimalInputTests()
    {
        JSInterop.Mode = JSRuntimeMode.Loose;
        JSInterop.SetupModule("./js/page.js").Mode = JSRuntimeMode.Loose;
    }

    private IRenderedComponent<DecimalInput> Box(decimal? value = null, bool noGrouping = false) =>
        Render<DecimalInput>(p => p.Add(x => x.Value, value).Add(x => x.Min, 0m).Add(x => x.NoGrouping, noGrouping)
            .Add(x => x.ValueChanged, v => given.Add(v)).AddCascadingValue(boxes));

    [Theory]
    [InlineData("7,5")]
    [InlineData("7.5")]
    public async Task Both_decimal_signs_are_read(string typed)
    {
        Box().Find("input").Change(typed);

        Assert.Equal(7.5m, Assert.Single(given));
        Assert.True(await boxes.CheckAsync());
    }

    [Theory]
    [InlineData("7,5,,", false)]
    [InlineData("-1", false)]
    [InlineData("12.000", true)]
    public async Task What_cannot_be_saved_stays_in_the_box_with_a_message_and_stops_the_save(string typed, bool noGrouping)
    {
        var box = Box(3m, noGrouping);

        box.Find("input").Change(typed);

        Assert.Empty(given);
        var input = box.Find("input");
        Assert.Equal(typed, input.GetAttribute("value"));
        Assert.Equal("true", input.GetAttribute("aria-invalid"));
        Assert.Contains(box.Find("[role=alert]").Id!, input.GetAttribute("aria-describedby"));
        Assert.False(await boxes.CheckAsync());
        Assert.Single(JSInterop.Invocations, i => i.Identifier == "import");

        box.Find("input").Change("4");
        Assert.True(await boxes.CheckAsync());
    }

    [Fact]
    public void A_weight_in_grams_keeps_three_decimals()
    {
        var box = Render<DecimalInput>(p => p.Add(x => x.ValueChanged, v => given.Add(v)));

        box.Find("input").Change("1,250");

        Assert.Equal(1.25m, Assert.Single(given));
    }
}
