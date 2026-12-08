using System.Text.Json;
using Stikling.Core.Models;
using Stikling.Core.Models.Json;

namespace Stikling.Core.Tests;

public class TolerantEnumConverterTests
{
    [Fact]
    public void A_known_value_round_trips_as_text()
    {
        Assert.Equal("\"Number\"", JsonSerializer.Serialize(OwnFieldKind.Number));
        Assert.Equal(OwnFieldKind.Number, JsonSerializer.Deserialize<OwnFieldKind>("\"Number\""));
    }

    [Fact]
    public void An_unknown_name_reads_as_the_first_member()
    {
        Assert.Equal(OwnFieldKind.Text, JsonSerializer.Deserialize<OwnFieldKind>("\"Hologram\""));
        Assert.Equal(OwnFieldKind.Text, JsonSerializer.Deserialize<OwnFieldKind>("42"));
    }

    [Fact]
    public void An_unknown_seller_kind_reads_as_other()
    {
        Assert.Equal(SellerKind.Other, JsonSerializer.Deserialize<SellerKind>("\"CarrierPigeon\""));
        Assert.Equal(SellerKind.Person, JsonSerializer.Deserialize<SellerKind>("\"Person\""));
        Assert.Equal("\"Other\"", JsonSerializer.Serialize(SellerKind.Other));
    }

    [Fact]
    public void A_nullable_enum_writes_null_and_reads_an_unknown_name_as_null()
    {
        var options = new JsonSerializerOptions { Converters = { new TolerantNullableEnumConverter<CrossMethod>() } };

        Assert.Equal("\"ByHand\"", JsonSerializer.Serialize<CrossMethod?>(CrossMethod.ByHand, options));
        Assert.Equal("null", JsonSerializer.Serialize<CrossMethod?>(null, options));
        Assert.Equal(CrossMethod.Brush, JsonSerializer.Deserialize<CrossMethod?>("\"Brush\"", options));
        Assert.Null(JsonSerializer.Deserialize<CrossMethod?>("\"Telepathy\"", options));
        Assert.Null(JsonSerializer.Deserialize<CrossMethod?>("null", options));
    }

    [Fact]
    public void A_list_of_enums_drops_unknown_names_and_duplicates()
    {
        var options = new JsonSerializerOptions { Converters = { new TolerantEnumListConverter<WindowDirection>() } };

        var read = JsonSerializer.Deserialize<List<WindowDirection>>("[\"North\",\"Roof\",\"North\",\"Underground\"]", options);

        Assert.Equal([WindowDirection.North, WindowDirection.Roof], read);
        Assert.Equal("[\"North\",\"Roof\"]", JsonSerializer.Serialize(read, options));
        Assert.Empty(JsonSerializer.Deserialize<List<WindowDirection>>("null", options)!);
    }

    [Fact]
    public void The_models_still_use_the_shared_converters()
    {
        Assert.Equal(SellerKind.Other, JsonSerializer.Deserialize<Seller>("{\"Kind\":\"CarrierPigeon\"}")!.Kind);
        Assert.Null(JsonSerializer.Deserialize<Cross>("{\"Method\":\"Telepathy\"}")!.Method);
        Assert.Equal([WindowDirection.North], JsonSerializer.Deserialize<Place>("{\"Windows\":[\"North\",\"Underground\"]}")!.Windows);
    }

    [Fact]
    public void A_plant_reads_an_unknown_left_reason_and_get_again_as_null_without_failing()
    {
        var plant = JsonSerializer.Deserialize<Plant>("{\"Status\":\"Died\",\"LeftBecause\":\"Composted\",\"GetAgain\":\"Absolutely\"}")!;

        Assert.Equal(PlantStatus.Died, plant.Status);
        Assert.Null(plant.LeftBecause);
        Assert.Null(plant.GetAgain);
        Assert.Contains("\"LeftBecause\":null", JsonSerializer.Serialize(plant));
        Assert.Contains("\"GetAgain\":null", JsonSerializer.Serialize(plant));
    }
}
