using Stikling.Core.Models;
using Stikling.Core.Pots;
using Stikling.Core.Rooms;

namespace Stikling.Core.Tests;

/// <summary>How a cutting is drawn on the map: from its container's name, its material, then its medium and rooting aids.</summary>
public class MapShapesTests
{
    private static Propagation Cutting(GrowingMedium medium = GrowingMedium.Soil) => new() { Medium = medium };

    private static MapShape ShapeOf(Propagation cutting, params Pot[] pots) =>
        MapShapes.Of(cutting, new ContainerList(pots));

    private static Pot Container(string? name, PotMaterial material = PotMaterial.Plastic) =>
        new() { Name = name, Material = material, ForPropagation = true };

    [Theory]
    [InlineData(GrowingMedium.Water, MapShape.Glass)]
    [InlineData(GrowingMedium.CormRiser, MapShape.Box)]
    [InlineData(GrowingMedium.Soil, MapShape.Pot)]
    [InlineData(GrowingMedium.OrchidBark, MapShape.Pot)]
    [InlineData(GrowingMedium.Leca, MapShape.Pot)]
    [InlineData(GrowingMedium.Pon, MapShape.Pot)]
    [InlineData(GrowingMedium.Perlite, MapShape.Pot)]
    [InlineData(GrowingMedium.Sphagnum, MapShape.Pot)]
    [InlineData(GrowingMedium.Other, MapShape.Pot)]
    public void Each_medium_draws_its_own_shape(GrowingMedium medium, MapShape shape) =>
        Assert.Equal(shape, ShapeOf(Cutting(medium)));

    [Fact]
    public void A_humidity_dome_draws_a_box() =>
        Assert.Equal(MapShape.Box, ShapeOf(new Propagation
        {
            Medium = GrowingMedium.Soil,
            RootingAids = [RootingAid.HumidityDome]
        }));

    [Fact]
    public void Other_rooting_aids_draw_a_pot() =>
        Assert.Equal(MapShape.Pot, ShapeOf(new Propagation
        {
            Medium = GrowingMedium.Soil,
            RootingAids = [RootingAid.RootingPowder]
        }));

    [Theory]
    [InlineData("box", MapShape.Box)]
    [InlineData("Propagator", MapShape.Box)]
    [InlineData("tray", MapShape.Box)]
    [InlineData("Terrarium", MapShape.Box)]
    [InlineData("glass", MapShape.Glass)]
    [InlineData("Jar", MapShape.Glass)]
    [InlineData("vase", MapShape.Glass)]
    [InlineData("bottle", MapShape.Glass)]
    [InlineData("boks", MapShape.Box)]
    [InlineData("kasse", MapShape.Box)]
    [InlineData("kuppel", MapShape.Box)]
    [InlineData("bakke", MapShape.Box)]
    [InlineData("drivhus", MapShape.Box)]
    [InlineData("bøtte", MapShape.Box)]
    [InlineData("glas", MapShape.Glass)]
    [InlineData("flaske", MapShape.Glass)]
    public void Container_words_in_english_and_danish(string name, MapShape shape) =>
        Assert.Equal(shape, ShapeOf(new Propagation { Medium = GrowingMedium.Soil, Container = name }));

    [Theory]
    [InlineData("fugtkasse", MapShape.Box)]
    [InlineData("syltetøjsglas", MapShape.Glass)]
    public void A_compound_word_matches_by_its_ending(string name, MapShape shape) =>
        Assert.Equal(shape, ShapeOf(new Propagation { Medium = GrowingMedium.Soil, Container = name }));

    [Fact]
    public void The_last_matching_word_wins_so_glass_box_is_a_box() =>
        Assert.Equal(MapShape.Box, ShapeOf(new Propagation { Medium = GrowingMedium.Soil, Container = "Glass box" }));

    [Fact]
    public void The_last_matching_word_wins_so_glass_jar_is_glass() =>
        Assert.Equal(MapShape.Glass, ShapeOf(new Propagation { Medium = GrowingMedium.Soil, Container = "Glass jar" }));

    [Fact]
    public void The_container_name_beats_the_medium() =>
        Assert.Equal(MapShape.Box, ShapeOf(new Propagation { Medium = GrowingMedium.Water, Container = "box" }));

    [Fact]
    public void A_saved_glass_container_with_no_telling_name_draws_glass()
    {
        var pot = Container("2 l", PotMaterial.Glass);
        var cutting = new Propagation { Medium = GrowingMedium.Soil, ContainerPotId = pot.Id };

        Assert.Equal(MapShape.Glass, ShapeOf(cutting, pot));
    }

    [Fact]
    public void A_saved_container_is_named_by_its_name_even_without_the_text()
    {
        var pot = Container("box");
        var cutting = new Propagation { Medium = GrowingMedium.Soil, ContainerPotId = pot.Id };

        Assert.Equal(MapShape.Box, ShapeOf(cutting, pot));
    }

    [Fact]
    public void A_deleted_container_is_ignored()
    {
        var pot = Container("box", PotMaterial.Glass);
        pot.DeletedAt = DateTimeOffset.UnixEpoch;
        var cutting = new Propagation { Medium = GrowingMedium.Soil, ContainerPotId = pot.Id };

        Assert.Equal(MapShape.Pot, ShapeOf(cutting, pot));
    }

    [Fact]
    public void No_container_draws_the_medium_only() =>
        Assert.Equal(MapShape.Pot, ShapeOf(new Propagation { Medium = GrowingMedium.Soil }));

    [Fact]
    public void An_air_layer_in_soil_draws_a_pot() =>
        Assert.Equal(MapShape.Pot, ShapeOf(new Propagation { Type = PropagationType.AirLayer, Medium = GrowingMedium.Soil }));
}
