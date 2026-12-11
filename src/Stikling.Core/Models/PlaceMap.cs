using System.Text.Json;
using System.Text.Json.Serialization;

using Stikling.Core.Models.Json;

namespace Stikling.Core.Models;

/// <summary>
/// How a room or a spot is drawn on the map of the room, on <see cref="Place.Map"/>. Everything is
/// optional, and what isn't set is worked out when the map is drawn.
/// </summary>
public sealed class PlaceMap
{
    /// <summary>In metres. For a room, the inside from the left wall to the right. For a spot, along the wall it is on.</summary>
    public double? Width { get; set; }

    /// <summary>In metres. For a room, the inside from the back wall to the front. For a spot, out from the wall it is on.</summary>
    public double? Depth { get; set; }

    /// <summary>In metres. For a room, its walls. For a spot, its own, from where it starts to its top.</summary>
    public double? Height { get; set; }

    /// <summary>What a spot is. Null when not set, and for a kind this version doesn't know.</summary>
    [JsonConverter(typeof(TolerantNullableEnumConverter<SpotKind>))]
    public SpotKind? Kind { get; set; }

    /// <summary>The wall a spot is on. Null when not set, and for one this version doesn't know.</summary>
    [JsonConverter(typeof(TolerantNullableEnumConverter<MapWall>))]
    public MapWall? Wall { get; set; }

    /// <summary>
    /// Where a spot is from left to right, as a share of the room left over beside it: 0 is against
    /// the left wall and 1 against the right. So a spot can't stick out of the room, whatever is
    /// resized. Only counts for a spot that can move that way.
    /// </summary>
    public double? X { get; set; }

    /// <summary>The same from the back wall to the front: 0 is against the back wall and 1 against the front.</summary>
    public double? Y { get; set; }

    /// <summary>In metres from the floor to where a spot starts, like a wall shelf or a hanging spot.</summary>
    public double? Raised { get; set; }

    /// <summary>How many levels a standing shelf has.</summary>
    public int? Levels { get; set; }

    /// <summary>
    /// Which row of rooms a room is in on the map of the home, 0 at the back. A room has a place there
    /// when it has both this and <see cref="HomeColumn"/>.
    /// </summary>
    public int? HomeRow { get; set; }

    /// <summary>Its number in the row on the map of the home, 0 at the left.</summary>
    public int? HomeColumn { get; set; }

    /// <summary>How many quarter turns clockwise, seen from above, it is turned on the map of the home. Null is 0.</summary>
    public int? HomeTurn { get; set; }

    /// <summary>
    /// Fields this version of the app doesn't know, kept so that saving the place doesn't erase
    /// what a newer version added on another device.
    /// </summary>
    [JsonExtensionData]
    public Dictionary<string, JsonElement>? ExtensionData { get; set; }

    /// <summary>A copy that can be changed without changing this one.</summary>
    public PlaceMap Copy() => new()
    {
        Width = Width,
        Depth = Depth,
        Height = Height,
        Kind = Kind,
        Wall = Wall,
        X = X,
        Y = Y,
        Raised = Raised,
        Levels = Levels,
        HomeRow = HomeRow,
        HomeColumn = HomeColumn,
        HomeTurn = HomeTurn,
        ExtensionData = ExtensionData is { } data ? new(data) : null
    };
}

/// <summary>What a spot is, for drawing it on the map of its room.</summary>
public enum SpotKind
{
    Windowsill,
    StandingShelf,
    WallShelf,
    Hanging,
    Table,
    Floor,
    RaisedBed
}

/// <summary>Where in the room a spot is, with the walls named as they are seen when the map first opens.</summary>
public enum MapWall
{
    Back,
    Left,
    Right,
    Front,
    Middle
}
