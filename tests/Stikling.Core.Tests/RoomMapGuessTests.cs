using Stikling.Core.Models;
using Stikling.Core.Rooms;

namespace Stikling.Core.Tests;

/// <summary>What a spot is guessed to be from its name, in English and Danish.</summary>
public class RoomMapGuessTests
{
    [Theory]
    [InlineData("Windowsill")]
    [InlineData("window sill")]
    [InlineData("The sill")]
    [InlineData("Kitchen window")]
    [InlineData("In the window")]
    [InlineData("Vindueskarm")]
    [InlineData("vindueskarmen")]
    [InlineData("Karmen")]
    [InlineData("Køkkenvindue")]
    [InlineData("KØKKENVINDUET")]
    [InlineData("I vinduet")]
    [InlineData("Bedroom window")]
    public void A_windowsill(string name) => Assert.Equal(SpotKind.Windowsill, RoomMap.GuessKind(name));

    [Theory]
    [InlineData("Wall shelf")]
    [InlineData("Floating shelves")]
    [InlineData("wall-mounted shelf")]
    [InlineData("Shelf on the wall")]
    [InlineData("Væghylde")]
    [InlineData("Væghylden")]
    [InlineData("Svævehylde")]
    [InlineData("Hylde på væggen")]
    public void A_wall_shelf(string name) => Assert.Equal(SpotKind.WallShelf, RoomMap.GuessKind(name));

    [Theory]
    [InlineData("Shelf 2")]
    [InlineData("shelves")]
    [InlineData("Plant rack")]
    [InlineData("Bookcase")]
    [InlineData("Greenhouse cabinet")]
    [InlineData("Wall cabinet")]
    [InlineData("Cupboard")]
    [InlineData("Reol")]
    [InlineData("Reolen")]
    [InlineData("Bogreol")]
    [InlineData("Hylden")]
    [InlineData("Øverste hylde")]
    [InlineData("Skab")]
    [InlineData("Køkkenskabet")]
    [InlineData("Hængeskab")]
    [InlineData("Vitrine")]
    [InlineData("Vitrineskab")]
    [InlineData("Bedroom shelf")]
    [InlineData("Shelf by the window")]
    [InlineData("Hylde over skrivebordet")]
    public void A_standing_shelf(string name) => Assert.Equal(SpotKind.StandingShelf, RoomMap.GuessKind(name));

    [Theory]
    [InlineData("Hanging")]
    [InlineData("Hanging in the window")]
    [InlineData("Hook")]
    [InlineData("Ampel")]
    [InlineData("Ampler")]
    [InlineData("Hængende fra loftet")]
    [InlineData("Hængeplanter")]
    [InlineData("Krog")]
    public void Hanging(string name) => Assert.Equal(SpotKind.Hanging, RoomMap.GuessKind(name));

    [Theory]
    [InlineData("Table")]
    [InlineData("Bedside table")]
    [InlineData("Desk by the window")]
    [InlineData("Sideboard")]
    [InlineData("Dresser")]
    [InlineData("Bord")]
    [InlineData("Bordet")]
    [InlineData("Skrivebord")]
    [InlineData("Skrivebordet ved vinduet")]
    [InlineData("Sofabord")]
    [InlineData("Skakbord")]
    [InlineData("Kommoden")]
    [InlineData("Køkkenbænk")]
    [InlineData("Table next to the bookcase")]
    public void A_table(string name) => Assert.Equal(SpotKind.Table, RoomMap.GuessKind(name));

    [Theory]
    [InlineData("Floor")]
    [InlineData("On the floor by the window")]
    [InlineData("Floor under the table")]
    [InlineData("Gulv")]
    [InlineData("Gulvet")]
    [InlineData("På gulvet ved reolen")]
    public void The_floor(string name) => Assert.Equal(SpotKind.Floor, RoomMap.GuessKind(name));

    [Theory]
    [InlineData("Raised bed")]
    [InlineData("Garden bed")]
    [InlineData("Bed")]
    [InlineData("Bed 1")]
    [InlineData("bed no. 2")]
    [InlineData("Højbed")]
    [InlineData("Højbedet")]
    [InlineData("Plantekasse")]
    [InlineData("Altankasser")]
    public void A_raised_bed(string name) => Assert.Equal(SpotKind.RaisedBed, RoomMap.GuessKind(name));

    [Theory]
    [InlineData("")]
    [InlineData("   ")]
    [InlineData("On top of the PC")]
    [InlineData("Keyboard")]
    [InlineData("By the bed")]
    [InlineData("Bedroom")]
    [InlineData("Bedside")]
    [InlineData("Loft")]
    [InlineData("Loftet")]
    [InlineData("Tablet stand")]
    [InlineData("Stable")]
    [InlineData("Soundtrack")]
    [InlineData("Læsekrog")]
    [InlineData("First floor")]
    [InlineData("Hyldeblomst")]
    [InlineData("Landskab")]
    [InlineData("Ved hængekøjen")]
    public void A_name_that_does_not_say(string name) => Assert.Null(RoomMap.GuessKind(name));

    [Fact]
    public void A_spot_whose_name_does_not_say_is_drawn_as_a_table()
    {
        var places = new FakePlaceRepository();
        var room = places.Add("Office");
        places.Add("On top of the PC", room);

        Assert.Equal(SpotKind.Table, RoomMap.Build(room, places.Current, []).Spots.Single().Kind);
    }

    [Fact]
    public void What_is_stored_goes_before_the_name()
    {
        var places = new FakePlaceRepository();
        var room = places.Add("Office");
        places.Add("Windowsill", room).Map = new PlaceMap { Kind = SpotKind.Floor };

        Assert.Equal(SpotKind.Floor, RoomMap.Build(room, places.Current, []).Spots.Single().Kind);
    }
}
