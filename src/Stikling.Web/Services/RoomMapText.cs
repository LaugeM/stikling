using Stikling.Core.Models;
using Stikling.Core.Rooms;
using Strings = Stikling.Web.Resources;

namespace Stikling.Web.Services;

/// <summary>The words on the map of a room.</summary>
public static class RoomMapText
{
    public static string View(RoomViewpoint view) => view switch
    {
        RoomViewpoint.Flat => Strings.HomeMap.ViewFlat,
        RoomViewpoint.Wall => Strings.HomeMap.ViewWall,
        _ => Strings.HomeMap.View3D
    };

    /// <summary>A wall, named as it is seen when the map first opens.</summary>
    public static string Wall(MapWall wall) => wall switch
    {
        MapWall.Left => Strings.HomeMap.WallLeft,
        MapWall.Right => Strings.HomeMap.WallRight,
        MapWall.Front => Strings.HomeMap.WallFront,
        MapWall.Middle => Strings.HomeMap.WallMiddle,
        _ => Strings.HomeMap.WallBack
    };

    public static string Kind(SpotKind kind) => kind switch
    {
        SpotKind.Windowsill => Strings.HomeMap.KindWindowsill,
        SpotKind.StandingShelf => Strings.HomeMap.KindStandingShelf,
        SpotKind.WallShelf => Strings.HomeMap.KindWallShelf,
        SpotKind.Hanging => Strings.HomeMap.KindHanging,
        SpotKind.Floor => Strings.HomeMap.KindFloor,
        SpotKind.RaisedBed => Strings.HomeMap.KindRaisedBed,
        _ => Strings.HomeMap.KindTable
    };

    public static string Size(MapSize size) => size switch
    {
        MapSize.Small => Strings.HomeMap.SizeSmall,
        MapSize.Large => Strings.HomeMap.SizeLarge,
        _ => Strings.HomeMap.SizeMedium
    };
}
