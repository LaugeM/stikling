using Microsoft.AspNetCore.Components;
using Microsoft.JSInterop;
using Stikling.Core.Rooms;

namespace Stikling.Web.Services;

/// <summary>Draws the map of the home, which only the browser can do. The work is in wwwroot/js/homeview.js.</summary>
public sealed class HomeMapView(IJSRuntime js) : JsModule(js, "./js/homeview.js")
{
    /// <summary>How many plants and cuttings a spot shows on the map of the home. The rest are counted.</summary>
    public const int MostShown = 5;

    /// <summary>
    /// What the drawing is pointed at: the room it was opened from or that is being arranged, and the spot and
    /// plant it was opened for.
    /// </summary>
    public sealed record State(string View, Guid? Room, Guid? Spot, Guid? Plant);

    /// <summary>What the drawing says after it has been turned: how many quarters, from 0 to 3.</summary>
    public sealed record Answer(int Turn);

    public sealed record DrawnPlant(Guid Id, double X, double Y, double Z, int Look, string Shape);

    public sealed record DrawnSpot(
        Guid Id, string Kind, double X, double Y, double W, double D, double Z0, double Z1, double PlantScale,
        int More, IReadOnlyList<DrawnPlant> Plants);

    public sealed record DrawnRoom(
        Guid Id, string Name, bool Outdoors, double X, double Y, double W, double D, IReadOnlyList<DrawnSpot> Spots);

    public sealed record Drawing(double Width, double Depth, IReadOnlyList<DrawnRoom> Rooms);

    /// <summary>Starts drawing in the svg. What comes back has update, show, turn and dispose.</summary>
    public async Task<IJSObjectReference> AttachAsync<T>(ElementReference svg, Drawing drawing, State state, DotNetObjectReference<T> picked)
        where T : class =>
        await (await Module).InvokeAsync<IJSObjectReference>("attach", svg, drawing, state, picked);

    public static State StateOf(RoomViewpoint view, Guid? room, Guid? spot, Guid? plant) =>
        new(view == RoomViewpoint.Flat ? "flat" : "d3", room, spot, plant);

    /// <summary>
    /// The home as the script draws it: every room where it stands, turned, with its spots and a few of the plants
    /// on each. The plant given is always among them when its room's map draws it.
    /// </summary>
    public static Drawing DrawingOf(HomeScene home, Guid? plant = null) => new(
        home.Width, home.Depth,
        [.. home.Rooms.Select(room =>
        {
            var box = HomeMap.Placed(room, 0, 0, room.Scene.Width, room.Scene.Depth);
            return new DrawnRoom(
                room.Room.Id, room.Room.Name, room.Outdoors, box.X, box.Y, box.W, box.D,
                [
                    .. room.Scene.Spots.Select(s => Drawn(room, s, RoomMapView.Camel(s.Kind.ToString()), plant)),
                    .. room.Scene.Elsewhere is { } rest ? [Drawn(room, rest, "elsewhere", plant)] : Array.Empty<DrawnSpot>()
                ]);
        })]);

    private static DrawnSpot Drawn(HomeRoom room, SceneSpot spot, string kind, Guid? plant)
    {
        var box = HomeMap.Placed(room, spot.X, spot.Y, spot.W, spot.D);
        var shown = Fewer(spot.Shown, plant);
        return new(
            spot.Id, kind, box.X, box.Y, box.W, box.D, spot.Z0, spot.Z1, spot.PlantScale,
            spot.Items.Count - shown.Count,
            [.. shown.Select(p =>
            {
                var at = HomeMap.Placed(room, p.X, p.Y, 0, 0);
                return new DrawnPlant(p.Item.Id, at.X, at.Y, p.Z, RoomMapView.LookOf(p.Item.Id), RoomMapView.ShapeOf(p.Item));
            })]);
    }

    /// <summary>
    /// A few of the plants a room's map draws on a spot, spread over it the same way, so they don't bunch up at one
    /// end. The one asked for takes the place of the nearest when it isn't among them.
    /// </summary>
    public static IReadOnlyList<SceneItem> Fewer(IReadOnlyList<SceneItem> shown, Guid? plant = null)
    {
        if (shown.Count <= MostShown)
            return shown;
        var picks = Enumerable.Range(0, MostShown)
            .Select(i => (int)Math.Round(i * (shown.Count - 1) / (double)(MostShown - 1)))
            .ToList();
        var wanted = plant is { } id ? shown.ToList().FindIndex(p => p.Item.Id == id) : -1;
        if (wanted >= 0 && !picks.Contains(wanted))
        {
            var nearest = picks.MinBy(i => Math.Abs(i - wanted));
            picks[picks.IndexOf(nearest)] = wanted;
            picks.Sort();
        }
        return [.. picks.Select(i => shown[i])];
    }
}
