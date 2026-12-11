using Stikling.Core.Models;

namespace Stikling.Core.Rooms;

// Where the spots go that nobody has put anywhere
public static partial class RoomMap
{
    // The front wall is left out of the first view, so what is on it is faint. That makes it the last to fill.
    private static readonly MapWall[] WallsInOrder = [MapWall.Back, MapWall.Left, MapWall.Right, MapWall.Front];

    // In metres, at full size. They shrink along with the spots.
    private const double Gap = 0.2, Corner = 0.05, Aisle = 0.4;

    /// <summary>
    /// Gives every spot a place in the room. The ones that have one keep it. The others go along the walls,
    /// oldest first, and then in rows in the middle of the room, around what is already there. When there
    /// are too many they get smaller, and at last they are spread evenly whatever stands where.
    /// </summary>
    private static void Arrange(IReadOnlyList<DrawnSpot> spots, double width, double depth)
    {
        var taken = spots.Where(s => s.IsPlaced).Select(s => s.BoxIn(width, depth)).ToList();

        // Some of it is stored, but not all it takes to know where it is
        foreach (var spot in spots.Where(s => !s.Guessed && !s.IsPlaced))
        {
            PutSomewhere(spot, new FloorPlan(width, depth, 1, taken));
            taken.Add(spot.BoxIn(width, depth));
        }

        var open = spots.Where(s => s.Guessed).ToList();
        var fits = open.Count == 0;
        for (var scale = 1.0; !fits && scale > 0.1; scale *= 0.8)
            fits = TryArrange(open, new FloorPlan(width, depth, scale, taken));
        if (!fits)
            SpreadEvenly(open, width, depth);
    }

    private static void PutSomewhere(DrawnSpot spot, FloorPlan plan)
    {
        MapWall[] walls = spot.Wall is { } only ? [only] : [.. WallsInOrder, MapWall.Middle];
        foreach (var wall in walls)
        {
            if ((wall == MapWall.Middle ? plan.InTheMiddle(spot) : plan.OnWall(spot, wall)) is not { } box)
                continue;
            spot.Wall = wall;
            plan.SetShares(spot, box);
            return;
        }
        spot.Wall ??= MapWall.Middle;
    }

    private static bool TryArrange(IReadOnlyList<DrawnSpot> open, FloorPlan plan)
    {
        var left = open.ToList();
        var found = new List<(DrawnSpot Spot, MapWall Wall, Box Box)>();

        foreach (var wall in WallsInOrder)
            foreach (var (spot, box) in plan.Fill(wall, left.ToList()))
            {
                found.Add((spot, wall, box));
                left.Remove(spot);
            }

        foreach (var spot in left)
        {
            if (plan.InTheMiddle(spot) is not { } box)
                return false;
            plan.Take(box);
            found.Add((spot, MapWall.Middle, box));
        }

        foreach (var (spot, wall, box) in found)
        {
            (spot.Width, spot.Depth) = plan.MeasuresOf(spot);
            spot.Wall = wall;
            plan.SetShares(spot, box);
        }
        return true;
    }

    private static void SpreadEvenly(IReadOnlyList<DrawnSpot> open, double width, double depth)
    {
        var plan = new FloorPlan(width, depth, 1, []);
        var columns = Math.Max(1, (int)Math.Ceiling(Math.Sqrt(open.Count * width / depth)));
        var rows = (open.Count + columns - 1) / columns;
        var (cellWidth, cellDepth) = (width / columns, depth / rows);

        static double Fit(double usual, double cell) => Math.Max(SmallestSpot, Math.Round(Math.Min(usual, cell * 0.8), 3));

        for (var i = 0; i < open.Count; i++)
        {
            var spot = open[i];
            (spot.Width, spot.Depth) = (Fit(spot.Width, cellWidth), Fit(spot.Depth, cellDepth));
            spot.Wall = MapWall.Middle;

            var x = (i % columns + 0.5) * cellWidth - spot.Width / 2;
            var y = (i / columns + 0.5) * cellDepth - spot.Depth / 2;
            plan.SetShares(spot, new Box(x, y, spot.Width, spot.Depth));
        }
    }

    /// <summary>The room from above with what is already taken, for finding free places in it.</summary>
    private sealed class FloorPlan(double width, double depth, double scale, IEnumerable<Box> boxes)
    {
        private readonly List<Box> taken = [.. boxes];
        private readonly double gap = Gap * scale, corner = Corner * scale, aisle = Aisle * scale;

        public void Take(Box box) => taken.Add(box);

        /// <summary>The measures along the wall and out from it at this scale.</summary>
        public (double Along, double Out) MeasuresOf(DrawnSpot spot)
        {
            double Scaled(double usual) => Math.Max(SmallestSpot, Math.Round(usual * scale, 3));
            return (Scaled(spot.Width), Scaled(spot.Depth));
        }

        /// <summary>Sets where the spot is, leaving what is stored of it as it is.</summary>
        public void SetShares(DrawnSpot spot, Box box)
        {
            var (x, y) = box.SharesIn(width, depth);
            spot.ShareX ??= x;
            spot.ShareY ??= y;
        }

        /// <summary>Puts the spots there is room for along a wall, in the order they come, and spreads them over it.</summary>
        public IReadOnlyList<(DrawnSpot Spot, Box Box)> Fill(MapWall wall, IReadOnlyList<DrawnSpot> spots)
        {
            var before = taken.Count;
            var onIt = new List<(DrawnSpot Spot, Box Box)>();
            foreach (var spot in spots)
            {
                if (OnWall(spot, wall) is not { } box)
                    continue;
                Take(box);
                onIt.Add((spot, box));
            }
            if (onIt.Count == 0)
                return onIt;

            // What is left of the wall after the last one is shared out between them
            onIt = [.. onIt.OrderBy(s => StartOf(wall, s.Box))];
            var rest = Math.Max(0, LengthOf(wall) - corner - EndOf(wall, onIt[^1].Box));
            var spread = onIt
                .Select((s, i) => (s.Spot, Box: Moved(wall, s.Box, rest * (i + 0.5) / onIt.Count)))
                .ToList();

            var others = taken.Take(before).ToList();
            if (spread.Any(s => others.Any(o => s.Box.IsNear(o, gap))))
                return onIt;

            taken.RemoveRange(before, taken.Count - before);
            taken.AddRange(spread.Select(s => s.Box));
            return spread;
        }

        /// <summary>The first free place along a wall, from its left or back end, or null when there is none.</summary>
        public Box? OnWall(DrawnSpot spot, MapWall wall)
        {
            var (along, outwards) = MeasuresOf(spot);
            var starts = taken.Select(b => EndOf(wall, b) + gap).Append(corner).Where(s => s >= corner);

            foreach (var start in starts.Order())
            {
                if (start + along > LengthOf(wall) - corner)
                    return null;
                var box = wall switch
                {
                    MapWall.Back => new Box(start, 0, along, outwards),
                    MapWall.Front => new Box(start, depth - outwards, along, outwards),
                    MapWall.Left => new Box(0, start, outwards, along),
                    _ => new Box(width - outwards, start, outwards, along)
                };
                if (IsFree(box, gap))
                    return box;
            }
            return null;
        }

        /// <summary>The free place nearest the middle of the room, in rows, with space to walk around it. Null when there is none.</summary>
        public Box? InTheMiddle(DrawnSpot spot)
        {
            var (along, outwards) = MeasuresOf(spot);
            foreach (var y in FromTheMiddle(depth - outwards))
                foreach (var x in FromTheMiddle(width - along))
                {
                    var box = new Box(x, y, along, outwards);
                    if (IsFree(box, aisle))
                        return box;
                }
            return null;
        }

        // Every step from the middle outwards, as long as there is an aisle along the walls
        private IEnumerable<double> FromTheMiddle(double leftOver)
        {
            var middle = leftOver / 2;
            var step = Math.Max(0.1, Math.Max(width, depth) / 30);
            for (var off = 0.0; middle - off >= aisle; off += step)
            {
                yield return middle - off;
                if (off > 0)
                    yield return middle + off;
            }
        }

        private bool IsFree(Box box, double apart)
        {
            if (box.X < 0 || box.Y < 0 || box.X + box.W > width || box.Y + box.D > depth)
                return false;
            foreach (var other in taken)
                if (box.IsNear(other, apart))
                    return false;
            return true;
        }

        private static bool RunsAcross(MapWall wall) => wall is MapWall.Back or MapWall.Front;

        private double LengthOf(MapWall wall) => RunsAcross(wall) ? width : depth;

        private static double StartOf(MapWall wall, Box box) => RunsAcross(wall) ? box.X : box.Y;

        private static double EndOf(MapWall wall, Box box) => RunsAcross(wall) ? box.X + box.W : box.Y + box.D;

        private static Box Moved(MapWall wall, Box box, double by) =>
            RunsAcross(wall) ? box with { X = box.X + by } : box with { Y = box.Y + by };
    }
}
