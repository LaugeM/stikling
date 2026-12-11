using Microsoft.AspNetCore.Components;
using Microsoft.JSInterop;
using Stikling.Core.Models;
using Stikling.Core.Rooms;
using Strings = Stikling.Web.Resources;

namespace Stikling.Web.Services;

/// <summary>The three ways to look at a room's map.</summary>
public enum RoomViewpoint
{
    ThreeD,
    Flat,
    Wall
}

/// <summary>What was picked on the drawing: a spot, and the plant on it when it was a plant that was tapped.</summary>
public sealed record MapPick(Guid SpotId, Guid? PlantId);

/// <summary>Draws a room's map, which only the browser can do. The work is in wwwroot/js/homemap.js.</summary>
public sealed class RoomMapView(IJSRuntime js) : JsModule(js, "./js/homemap.js")
{
    /// <summary>What the drawing is pointed at, and whether something is being moved on it.</summary>
    public sealed record State(string View, Guid? Spot, Guid? Plant, bool Zoomed, string? Wall, bool Moving);

    /// <summary>What the drawing says after it has been pointed at something: which wall is at the back, from 0 to 3.</summary>
    public sealed record Answer(int Turn);

    public sealed record DrawnPlant(Guid Id, string Name, double X, double Y, double Z, int Look, string Shape,
        string? Tone, string? Mark, string? Tag);

    /// <summary>A plant or cutting that is on a spot but isn't drawn, since there are too many.</summary>
    public sealed record RestPlant(Guid Id, string Name);

    public sealed record DrawnSpot(
        Guid Id, string Name, string Kind, string Wall, double X, double Y, double W, double D, double Z0, double Z1,
        IReadOnlyList<double> Levels, double PlantScale, int More, IReadOnlyList<DrawnPlant> Plants, IReadOnlyList<RestPlant> Rest,
        string? Tone, string? Mark, string? Tag, bool Target, bool Here);

    public sealed record Drawing(double Width, double Depth, double Height, string? FloorTone, IReadOnlyList<DrawnSpot> Spots);

    /// <summary>Starts drawing in the svg. What comes back has update, show, turn and dispose.</summary>
    public async Task<IJSObjectReference> AttachAsync<T>(ElementReference svg, Drawing drawing, State state, DotNetObjectReference<T> picked)
        where T : class =>
        await (await Module).InvokeAsync<IJSObjectReference>("attach", svg, drawing, state, picked);

    public static State StateOf(RoomViewpoint view, Guid? spot, Guid? plant, bool zoomed, MapWall? wall, bool moving) => new(
        view switch { RoomViewpoint.Flat => "flat", RoomViewpoint.Wall => "wall", _ => "d3" }, spot, plant, zoomed,
        wall is { } named ? Camel(named.ToString()) : null, moving);

    /// <summary>The room as the script draws it, coloured by the paint, with the places to move to while something is moved.</summary>
    public static Drawing DrawingOf(RoomScene scene, RoomMapPaint paint, Guid? movingFrom) => new(
        scene.Width, scene.Depth, scene.Height, paint.SpotLook(scene.RoomId).Tone,
    [
        .. scene.Spots.Select(s => Drawn(s, s.Name, Camel(s.Kind.ToString()), paint, movingFrom)),
        .. scene.Elsewhere is { } rest ? [Drawn(rest, scene.Spots.Count == 0 ? Strings.HomeMap.InTheRoom : Strings.HomeMap.Elsewhere, "elsewhere", paint, movingFrom)] : Array.Empty<DrawnSpot>()
    ]);

    private static DrawnSpot Drawn(SceneSpot s, string name, string kind, RoomMapPaint paint, Guid? movingFrom)
    {
        var look = paint.SpotLook(s.Id);
        return new(
            s.Id, name, kind, Camel(s.Wall.ToString()), s.X, s.Y, s.W, s.D, s.Z0, s.Z1, s.Levels, s.PlantScale, s.More,
            [.. s.Shown.Select(p => Drawn(p, paint))],
            [.. s.Items.Skip(s.Shown.Count).Select(i => new RestPlant(i.Id, i.Name))],
            // The floor of the room is no target: on no spot is a button in the move panel, so a slip off a spot
            // doesn't put a plant on the floor
            look.Tone, look.Mark, look.Tag, movingFrom is not null && kind != "elsewhere" && s.Id != movingFrom, s.Id == movingFrom);
    }

    private static DrawnPlant Drawn(SceneItem p, RoomMapPaint paint)
    {
        var look = paint.ItemLook(p.Item.Id);
        return new(p.Item.Id, p.Item.Name, p.X, p.Y, p.Z, LookOf(p.Item.Id), ShapeOf(p.Item), look.Tone, look.Mark, look.Tag);
    }

    // Which of the drawings a plant gets. It comes from the id, so a plant looks the same every time.
    internal static int LookOf(Guid id) => id.ToByteArray().Aggregate(0, (sum, b) => (sum * 31 + b) % 1000);

    // How the script draws it: a plant, a glass, a box or a pot
    internal static string ShapeOf(MapItem item) => item.Shape switch
    {
        MapShape.Glass => "glass",
        MapShape.Box => "box",
        MapShape.Pot => "pot",
        _ => "plant"
    };

    internal static string Camel(string name) => char.ToLowerInvariant(name[0]) + name[1..];
}
