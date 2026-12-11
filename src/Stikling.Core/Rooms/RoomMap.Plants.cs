using Stikling.Core.Models;

namespace Stikling.Core.Rooms;

// Which plants and cuttings are on the map, and where on a spot or on the floor each one stands
public static partial class RoomMap
{
    /// <summary>How far apart plants stand, in metres, when they are drawn at full size.</summary>
    private const double FullSizeApart = 0.32;

    /// <summary>How far apart the levels of a shelf are, in metres, when plants on it are drawn at full size.</summary>
    private const double FullSizeTall = 0.53;

    private const double SmallestScale = 0.45;

    /// <summary>The plants and cuttings in the room and its spots, in the order they are visited in when going round it.</summary>
    private static IReadOnlyList<MapItem> InWalkingOrder(Place room, Places places, IEnumerable<MapItem> items)
    {
        bool Here(MapItem item) => item.Subject switch
        {
            Plant plant => !plant.IsDeleted && plant.InCollection,
            Propagation cutting => !cutting.IsDeleted && cutting.IsActive,
            _ => false
        } && places.RoomOf(item.PlaceId)?.Id == room.Id;

        // The plants in the same order as on the room's page, then the cuttings in the same kind of
        // order: the room itself first, then by spot name, then by name
        var usual = items
            .Where(Here)
            .Select(i => (Item: i, Cutting: i.Propagation is not null,
                Spot: places.Find(i.PlaceId) is { } at && at.Id != room.Id ? at.Name : null))
            .OrderBy(x => x.Cutting)
            .ThenBy(x => x.Spot is not null).ThenBy(x => x.Spot, StringComparer.CurrentCultureIgnoreCase)
            .ThenBy(x => x.Item.Name, StringComparer.CurrentCultureIgnoreCase)
            .Select(x => x.Item)
            .ToList();

        return room.RoundOrder is { Count: > 0 } order
            ? RoundOrders.Apply(usual, order, i => i.Id, i => places.Find(i.PlaceId)?.Id)
            : usual;
    }

    /// <summary>Where each plant or cutting stands on a spot, and how big they are drawn.</summary>
    private static (IReadOnlyList<SceneItem> Shown, double Scale) Stand(
        IReadOnlyList<MapItem> items, SpotKind kind, MapWall wall, Box box, IReadOnlyList<double> levels)
    {
        var (along, outwards) = wall is MapWall.Left or MapWall.Right ? (box.D, box.W) : (box.W, box.D);
        var shown = new List<SceneItem>();
        var scale = levels.Count > 1 ? (levels[1] - levels[0]) / FullSizeTall : 1;

        // From the top level down, with the ones left over on the upper levels
        for (var i = 0; i < levels.Count; i++)
        {
            var count = items.Count / levels.Count + (i < items.Count % levels.Count ? 1 : 0);
            var (points, apart) = InRows(count, along, outwards, oneRow: kind == SpotKind.Hanging);
            scale = Math.Min(scale, apart / FullSizeApart);

            foreach (var (u, v) in points)
            {
                // u is from the left end of the wall seen from inside the room, and v is out from the wall
                var (x, y) = wall switch
                {
                    MapWall.Left => (box.X + v, box.Y + box.D - u),
                    MapWall.Right => (box.X + box.W - v, box.Y + u),
                    MapWall.Front => (box.X + box.W - u, box.Y + box.D - v),
                    _ => (box.X + u, box.Y + v)
                };
                shown.Add(new SceneItem(items[shown.Count], x, y, levels[^(i + 1)]));
            }
        }
        return (shown, Math.Clamp(scale, SmallestScale, 1));
    }

    // In as many rows as keep them furthest apart, the one at the back first. Apart is how close the
    // nearest two are, and infinite when there aren't two.
    private static (IReadOnlyList<(double U, double V)> Points, double Apart) InRows(
        int count, double along, double outwards, bool oneRow)
    {
        double ApartIn(int rows) => Math.Min(along / Math.Ceiling(count / (double)rows), outwards / rows);

        var rows = 1;
        for (var more = 2; !oneRow && more <= count; more++)
            if (ApartIn(more) > ApartIn(rows) + 1e-6)
                rows = more;

        var points = new List<(double, double)>();
        var apart = rows > 1 ? outwards / rows : double.PositiveInfinity;
        for (var row = 0; row < rows; row++)
        {
            var inRow = count / rows + (row < count % rows ? 1 : 0);
            if (inRow > 1)
                apart = Math.Min(apart, along / inRow);
            for (var i = 0; i < inRow; i++)
                points.Add((along * (i + 0.5) / inRow, outwards * (row + 0.5) / rows));
        }
        return (points, apart);
    }

    /// <summary>The plants and cuttings in the room but on no spot, on the free floor nearest the middle of the room.</summary>
    private static SceneSpot? ElsewhereIn(
        Place room, IReadOnlyList<MapItem> items, IReadOnlyList<DrawnSpot> spots, double width, double depth)
    {
        if (items.Count == 0)
            return null;

        var inTheWay = spots.Where(s => s.TakesFloor).Select(s => s.BoxIn(width, depth)).ToList();
        bool IsFree(double x, double y) => !inTheWay.Any(b => b.IsNear(new Box(x, y, 0, 0), 0.1));

        // Closer together when they don't fit, and at last among the furniture
        var count = Math.Min(items.Count, MostShown);
        var points = new List<(double X, double Y)>();
        var apart = 0.5;
        foreach (var (step, anywhere) in new[] { (0.5, false), (0.25, false), (0.125, false), (0.25, true), (0.125, true) })
        {
            apart = step;
            points = [.. FloorPoints(step, width, depth).Where(p => anywhere || IsFree(p.X, p.Y)).Take(count)];
            if (points.Count == count)
                break;
        }

        // Space for the plants themselves around where they stand
        const double around = 0.15;
        var left = Math.Max(0, points.Min(p => p.X) - around);
        var back = Math.Max(0, points.Min(p => p.Y) - around);
        var box = new Box(left, back,
            Math.Min(width, points.Max(p => p.X) + around) - left,
            Math.Min(depth, points.Max(p => p.Y) + around) - back);
        var (shareX, shareY) = box.SharesIn(width, depth);

        return new SceneSpot(
            room.Id, room.Name, SpotKind.Floor, MapWall.Middle, shareX, shareY,
            box.X, box.Y, box.W, box.D, Z0: 0, Z1: 0, Levels: [0],
            PlantScale: count == 1 ? 1 : Math.Clamp(apart / FullSizeApart, SmallestScale, 1),
            Size: null, items,
            Shown: [.. points.Zip(items, (p, item) => new SceneItem(item, p.X, p.Y, 0))],
            Guessed: true);
    }

    // A grid around the middle of the room, nearest it first
    private static IEnumerable<(double X, double Y)> FloorPoints(double step, double width, double depth)
    {
        var margin = Math.Min(0.25, step);
        var across = (int)((width / 2 - margin) / step + 1e-6);
        var down = (int)((depth / 2 - margin) / step + 1e-6);

        return Enumerable.Range(-across, across * 2 + 1)
            .SelectMany(i => Enumerable.Range(-down, down * 2 + 1).Select(j => (I: i, J: j)))
            .OrderBy(p => p.I * p.I + p.J * p.J).ThenBy(p => p.J).ThenBy(p => p.I)
            .Select(p => (width / 2 + p.I * step, depth / 2 + p.J * step));
    }
}
