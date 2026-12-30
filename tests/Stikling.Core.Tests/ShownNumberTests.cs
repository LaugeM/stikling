using System.Globalization;
using Stikling.Core.Care;
using Stikling.Core.Fields;
using Stikling.Core.Models;
using Stikling.Core.Text;
using Stikling.Core.Timeline;
using Stikling.Core.Wishlist;

namespace Stikling.Core.Tests;

/// <summary>Numbers people read follow the language. Numbers in text that is saved always have a point.</summary>
public class ShownNumberTests
{
    private static T In<T>(string language, Func<T> read)
    {
        var (culture, ui) = (CultureInfo.CurrentCulture, CultureInfo.CurrentUICulture);
        try
        {
            CultureInfo.CurrentCulture = CultureInfo.CurrentUICulture = CultureInfo.GetCultureInfo(language);
            return read();
        }
        finally
        {
            CultureInfo.CurrentCulture = culture;
            CultureInfo.CurrentUICulture = ui;
        }
    }

    private static void Shows(string danish, string english, Func<string?> read)
    {
        Assert.Equal(danish, In("da", read));
        Assert.Equal(english, In("en", read));
        // As saved text is made, also when the app is in Danish
        Assert.Equal(english, In("da", () => SavedText.InEnglish(read)));
    }

    [Fact]
    public void Only_the_amounts_of_saved_doses_change()
    {
        const string saved = "Silica, 0.5 ml/L + Bloom 7.5, 2.5 drops per 1.5 L + Mix 1.5 ml · gave 0.5 L";
        Shows("Silica, 0,5 ml/L + Bloom 7.5, 2,5 drops per 1,5 L + Mix 1.5 ml · gave 0.5 L", saved, () => ShownNumber.InSavedDoses(saved));
    }

    [Fact]
    public void An_amount_has_a_comma_in_danish_and_a_point_in_english()
    {
        Shows("7,5", "7.5", () => ShownNumber.Of(7.5m));
        Shows("7", "7", () => ShownNumber.Of(7.00m));
        Shows("1234,57", "1234.57", () => ShownNumber.Of(1234.567m));
        Shows("-0,5", "-0.5", () => ShownNumber.Of(-0.5m));
    }

    [Fact]
    public void Doses_water_and_nutrients_follow_the_language()
    {
        Shows("0,5 ml/L", "0.5 ml/L", () => Doses.Text(0.5m, DoseUnit.Millilitres, 1, WaterUnit.Litres));
        Shows("7,5 L", "7.5 L", () => Doses.Water(7.5m));
        Shows("2,5 ml", "2.5 ml", () => Doses.Measured(2.5m, DoseUnit.Millilitres));
        Shows("Silica, 0,5 ml/L", "Silica, 0.5 ml/L", () => new ProductDose { Name = "Silica", Amount = 0.5m }.ToString());
        var product = new Product { Nutrients = [new() { Nutrient = Nutrient.Nitrogen, Percent = 3.5m }] };
        Assert.Contains("3,5", In("da", () => product.NutrientText));
        Assert.Contains("3.5", In("en", () => product.NutrientText));
    }

    [Fact]
    public void A_mix_and_a_batch_of_it_follow_the_language()
    {
        var mix = new SoilMix { Unit = MixUnit.Parts, Ingredients = [new() { Name = "Bark", Amount = 2.5m }, new() { Name = "LECA", Amount = 1 }] };
        Shows("2,5 × Bark, 1 × LECA", "2.5 × Bark, 1 × LECA", () => mix.Recipe);
        Shows("1,5 L", "1.5 L", () => SoilMix.Volume(1.5m));
        Shows("250 ml", "250 ml", () => SoilMix.Volume(0.25m));
    }

    [Fact]
    public void Prices_follow_the_language()
    {
        var plant = new Plant { Origin = PlantOrigin.Purchased, PricePaid = 7.5m };
        Shows("7,5", "7.5", () => plant.PaidText);
        var wish = new Wish { Genus = "Hoya", MostToPay = 79.5m };
        string Text() => WishlistText.Write([wish], null, new WishlistTextOptions(MostToPay: true, AppLine: false));
        Assert.Contains("79,5", In("da", Text));
        Assert.Contains("79.5", In("en", Text));
    }

    [Fact]
    public void An_own_number_is_shown_with_every_decimal_and_other_kinds_as_written()
    {
        Shows("12,3456", "12.3456", () => OwnFieldValues.Display(OwnFieldKind.Number, "12.3456"));
        Shows("v1.2", "v1.2", () => OwnFieldValues.Display(OwnFieldKind.Text, "v1.2"));
        Shows("1,000", "1,000", () => OwnFieldValues.Display(OwnFieldKind.Number, "1,000"));
        Shows("about 1.2", "about 1.2", () => OwnFieldValues.Display(OwnFieldKind.Number, "about 1.2"));
        Assert.Equal("12.3456", In("da", () => OwnFieldValues.Normalize(OwnFieldKind.Number, "12,3456", out _)));
    }

    [Theory]
    [InlineData("da")]
    [InlineData("en")]
    public async Task A_care_line_is_saved_with_points_and_shown_in_the_language(string language)
    {
        var timeline = new FakeTimelineRepository();
        var service = new CareService(new FakeCareLogRepository(), timeline, new FakePlantRepository(), new FakeFeedRepository(),
            new FakeProductRepository(), new FakeOwnCareKindRepository(), new FixedTime(new DateTimeOffset(2026, 12, 30, 9, 0, 0, TimeSpan.Zero)));
        var entry = new CareLog
        {
            PlantId = Guid.NewGuid(), Kind = CareKind.Repotted, OccurredOn = new DateOnly(2026, 12, 30), FeedName = "Mix", WaterLitres = 7.5m,
            Ec = 1.25m, Ph = 6, Products = [new() { Name = "Silica", Amount = 0.5m }]
        };
        static string Label(Enum value) => value.ToString();
        await In(language, () => service.LogAsync(entry, Label));

        var saved = Assert.Single(timeline.Entries);
        Assert.Equal("Repotted with Mix (7.5 L): Silica, 0.5 ml/L · EC 1.25 · pH 6.0", saved.Text);
        var shown = In(language, () => CareService.Describe(entry, Label));
        if (language == "da")
        {
            Assert.EndsWith("(7,5 L): Silica, 0,5 ml/L · EC 1,25 · pH 6,0", shown);
            // The doses are text in the saved line, so they stay as they were saved
            Assert.EndsWith("(7,5 L): Silica, 0,5 ml/L · EC 1,25 · pH 6,0",
                HistoryText.Show(saved, Label, Label, CultureInfo.GetCultureInfo("da")));
        }
        else
            Assert.Equal(saved.Text, shown);
    }

    [Theory]
    [InlineData("7,5")]
    [InlineData("7.5")]
    public void Both_signs_are_read_and_what_a_box_shows_reads_back_the_same(string typed)
    {
        foreach (var language in new[] { "da", "en" })
        {
            Assert.True(In(language, () => TypedNumber.TryRead(typed, out var read) && read == 7.5m));
            foreach (var stored in new[] { 7.5m, 0.12345m, 1234.5678m, 12m })
                Assert.True(In(language, () => TypedNumber.TryRead(TypedNumber.Show(stored), out var read) && read == stored));
        }
    }
}
