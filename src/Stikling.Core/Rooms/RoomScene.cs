using Stikling.Core.Models;

namespace Stikling.Core.Rooms;

/// <summary>A size to pick for a room or a spot. Never stored, only the measures it stands for are.</summary>
public enum MapSize
{
    Small,
    Medium,
    Large
}

/// <summary>A plant or cutting that is drawn on the map, and where it stands in the room, in metres.</summary>
public sealed record SceneItem(MapItem Item, double X, double Y, double Z);

/// <summary>A spot as it is drawn on the map of its room. All measures are in metres.</summary>
/// <param name="Kind">What it is: as arranged, or else guessed from its name.</param>
/// <param name="ShareX">Where it is from left to right, see <see cref="PlaceMap.X"/>.</param>
/// <param name="ShareY">Where it is from back to front, see <see cref="PlaceMap.Y"/>.</param>
/// <param name="X">The left edge of its box on the floor plan. The box is always inside the room.</param>
/// <param name="Y">The back edge of its box on the floor plan.</param>
/// <param name="W">How wide the box is from left to right, whichever wall it is on.</param>
/// <param name="D">How deep the box is from back to front, whichever wall it is on.</param>
/// <param name="Z0">How far off the floor the furniture starts. For a hanging spot, the height of the pot.</param>
/// <param name="Z1">How far off the floor the furniture ends. For a hanging spot, the height of the pot.</param>
/// <param name="Levels">The heights plants stand at, lowest first: one for most, several for a standing shelf.</param>
/// <param name="PlantScale">1 draws a plant about 0.45 m tall. Smaller when they stand close, or the levels do.</param>
/// <param name="Size">The size its measures match, or null when they match none.</param>
/// <param name="Items">Every plant and cutting on it, in the room's walking order.</param>
/// <param name="Shown">The first <see cref="RoomMap.MostShown"/> of them.</param>
/// <param name="Guessed">Nothing is stored for it, so all of it is worked out.</param>
public sealed record SceneSpot(
    Guid Id, string Name, SpotKind Kind, MapWall Wall,
    double ShareX, double ShareY,
    double X, double Y, double W, double D,
    double Z0, double Z1,
    IReadOnlyList<double> Levels,
    double PlantScale,
    MapSize? Size,
    IReadOnlyList<MapItem> Items,
    IReadOnlyList<SceneItem> Shown,
    bool Guessed)
{
    /// <summary>How many of its plants and cuttings aren't drawn.</summary>
    public int More => Items.Count - Shown.Count;
}

/// <summary>
/// A room as it is drawn on its map. X goes from the left wall to the right, Y from the back wall to
/// the front and Z up from the floor, all in metres.
/// </summary>
/// <param name="Size">The size its width and depth match, or null when they match none.</param>
/// <param name="Guessed">Nothing is stored about the layout of the room or any spot in it.</param>
/// <param name="Spots">The spots in the room, oldest first.</param>
/// <param name="Elsewhere">
/// The plants and cuttings in the room but on no spot, with the room's id. Null when there are none.
/// </param>
public sealed record RoomScene(
    Guid RoomId, string Name, double Width, double Depth, double Height, MapSize? Size,
    bool Guessed,
    IReadOnlyList<SceneSpot> Spots,
    SceneSpot? Elsewhere);

/// <summary>How a room or a spot was when arranging began.</summary>
/// <param name="Drawn">The map it was drawn with, worked out where nothing was stored.</param>
/// <param name="Stored">The map that was stored for it, if any.</param>
public sealed record MapAtStart(PlaceMap Drawn, PlaceMap? Stored);

/// <summary>What the map of a room, and the page for arranging it, need.</summary>
/// <param name="Room">The room as stored.</param>
/// <param name="Spot">The spot that was asked for, when it was one in the room.</param>
/// <param name="Places">Every room and spot, to draw the scene again while arranging it.</param>
/// <param name="Items">The plants and cuttings in the room and its spots, to draw the scene again while arranging it.</param>
public sealed record RoomMapData(Place Room, Place? Spot, RoomScene Scene, Places Places, IReadOnlyList<MapItem> Items);
