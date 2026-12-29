using System.Globalization;
using Bunit;
using Stikling.Core.Models;
using Stikling.Core.Readings;
using Stikling.Core.Rooms;
using Stikling.Core.Settings;
using Stikling.Core.Text;
using Stikling.Web.Components;

namespace Stikling.Web.Tests;

public class TypedNumberFormTests : KeepNewerTestSupport
{
    [Fact]
    public void A_count_of_supply_that_cannot_be_read_is_not_saved_as_the_old_amount()
    {
        var saved = new List<decimal>();
        JSInterop.SetupModule("./js/page.js").Mode = JSRuntimeMode.Loose;
        var sheet = Render<SupplyCountSheet>(p => p.Add(x => x.Amount, 5m).Add(x => x.OnSave, v => saved.Add(v)));

        sheet.Find("input").Input("7,5,,");
        Button(sheet, "Save").Click();
        Assert.Empty(saved);

        sheet.Find("input").Input("7,5");
        Button(sheet, "Save").Click();
        Assert.Equal(7.5m, Assert.Single(saved));
    }

    [Fact]
    public void A_reading_in_other_units_is_shown_without_extra_zeros_and_keeps_its_decimals()
    {
        using var lengths = Lengths.Scope(LengthUnit.Inches);
        using var climate = Climate.Scope(TemperatureUnit.Fahrenheit);
        var reading = new PlaceReading { PlaceId = Guid.NewGuid(), Day = Today, Lux = 10764, TemperatureC = 21.111111m };

        var sheet = Render<ReadingSheet>(p => p.Add(x => x.Reading, reading).Add(x => x.PlaceId, reading.PlaceId).Add(x => x.Open, true));

        sheet.WaitForAssertion(() =>
        {
            var numbers = sheet.FindAll("input[inputmode=decimal]").Select(i => i.GetAttribute("value")!).ToList();
            Assert.All(numbers, n => Assert.False(n.Contains('.') && n.EndsWith('0'), n));
        });
    }

    [Fact]
    public void A_light_reading_typed_with_a_thousands_separator_is_refused()
    {
        var sheet = Render<ReadingSheet>(p => p.Add(x => x.PlaceId, Guid.NewGuid()).Add(x => x.Open, true));
        sheet.WaitForAssertion(() => sheet.Find("textarea"));

        sheet.Find("input[inputmode=decimal]").Input("12.000");
        Button(sheet, "Save").Click();

        sheet.WaitForAssertion(() => Assert.Contains("thousands", sheet.Find("[role=alert]").TextContent));
        Assert.Equal("12.000", sheet.Find("input[inputmode=decimal]").GetAttribute("value"));
    }

    [Fact]
    public void The_Danish_texts_read_as_Danish()
    {
        var danish = CultureInfo.GetCultureInfo("da");
        string Text(string name, string key) =>
            new System.Resources.ResourceManager("Stikling.Web.Resources." + name, typeof(DecimalInput).Assembly).GetString(key, danish)!;

        Assert.StartsWith("{0}: skriv", Text("Shared", "TypeCount"));
        Assert.StartsWith("Den kan ikke længere vælges", Text("Shelf", "ChoiceChanged"));
    }
}
