using Stikling.Core.Models;

namespace Stikling.Core.Rooms;

/// <summary>
/// The map of a room: where its spots are and which plants and cuttings stand on them. What is stored on
/// <see cref="Place.Map"/> is drawn as it is, and the rest is worked out the same way every time, so a
/// room that was never arranged has a map too. Looking at a map saves nothing.
/// </summary>
/// <remarks>
/// Seen from inside the room and facing a wall, the left end of the wall is 0 along it and the right end
/// is 1. So along the back wall is from left to right on the floor plan, and along the front wall the other way.
/// </remarks>
public static partial class RoomMap
{
    /// <summary>How many plants and cuttings are drawn on a spot. The rest are only counted.</summary>
    public const int MostShown = 12;

    /// <summary>How high the walls of a room are, in metres, unless it's set.</summary>
    public const double StandardHeight = 2.4;

    /// <summary>The fewest and the most levels a standing shelf can have.</summary>
    public const int LeastLevels = 1, MostLevels = 8;

    // The other limits, in metres, so a mistyped number can't make a room or a spot that can't be drawn
    private const double ShortestSide = 1, LongestSide = 20;
    private const double LowestCeiling = 1.8, HighestCeiling = 6;
    private const double SmallestSpot = 0.15;

    /// <summary>What is kept free under the ceiling, for the plants on a wall shelf and the cord of a hanging spot.</summary>
    private const double UnderCeiling = 0.2;

    /// <summary>How far off the floor the lowest level of a standing shelf is.</summary>
    private const double LowestLevel = 0.08;

    /// <summary>A room with more spots than this starts out large.</summary>
    private const int SpotsInMedium = 8;

    /// <summary>The room as it is drawn.</summary>
    /// <param name="places">Every room and spot, for finding the spots of the room and what was merged into them.</param>
    /// <param name="items">Any plants and cuttings. The ones that aren't in the room, in the collection or still active are left out.</param>
    /// <param name="drafts">Maps to draw instead of the stored ones, by the id of the room or spot, while they are being arranged.</param>
    public static RoomScene Build(
        Place room, Places places, IEnumerable<MapItem> items, IReadOnlyDictionary<Guid, PlaceMap>? drafts = null)
    {
        PlaceMap? MapFor(Place place) =>
            drafts is not null && drafts.TryGetValue(place.Id, out var draft) ? draft : place.Map;

        var byPlace = InWalkingOrder(room, places, items).ToLookup(i => places.Find(i.PlaceId)!.Id);
        var spots = places.SpotsIn(room.Id)
            .Where(s => s.Id != room.Id)
            .Select(s => new DrawnSpot(s, MapFor(s), byPlace[s.Id].ToList()))
            .ToList();

        var roomMap = MapFor(room)?.Copy() ?? new PlaceMap();
        TidyRoom(roomMap);
        var usual = RoomMeasures(spots.Count > SpotsInMedium ? MapSize.Large : MapSize.Medium);
        var width = roomMap.Width ?? usual.Width;
        var depth = roomMap.Depth ?? usual.Depth;
        var height = roomMap.Height ?? StandardHeight;

        Arrange(spots, width, depth);

        return new RoomScene(
            room.Id, room.Name, width, depth, height, RoomSizeOf(width, depth),
            !IsArranged(roomMap, isSpot: false) && spots.All(s => s.Guessed),
            spots.Select(s => SceneOf(s, width, depth, height)).ToList(),
            ElsewhereIn(room, byPlace[room.Id].ToList(), spots, width, depth));
    }

    /// <summary>The inside measures a room of this size has, in metres.</summary>
    public static (double Width, double Depth) RoomMeasures(MapSize size) => size switch
    {
        MapSize.Small => (2.8, 2.4),
        MapSize.Large => (6, 4.6),
        _ => (4.2, 3.4)
    };

    /// <summary>
    /// The measures a spot of this size has, in metres: along its wall, out from it, its own height, how far
    /// off the floor it starts, and how many levels it has.
    /// </summary>
    public static (double Width, double Depth, double Height, double Raised, int Levels) SpotMeasures(SpotKind kind, MapSize size)
    {
        var (width, depth, height, raised) = kind switch
        {
            SpotKind.Windowsill => (1.4, 0.28, 0.06, 0.85),
            SpotKind.StandingShelf => (1.2, 0.4, 1.75, 0),
            SpotKind.WallShelf => (1.2, 0.26, 0.05, 1.35),
            SpotKind.Hanging => (0.9, 0.4, 0, 1.5),
            SpotKind.Floor => (1.2, 0.8, 0, 0),
            SpotKind.RaisedBed => (1.8, 0.8, 0.35, 0),
            _ => (1.3, 0.75, 0.73, 0d)
        };
        // A few hanging pots take up a lot less than a row of them
        var share = size switch { MapSize.Small => kind == SpotKind.Hanging ? 0.45 : 0.65, MapSize.Large => 1.5, _ => 1 };
        var levels = kind != SpotKind.StandingShelf ? 1
            : size switch { MapSize.Small => 3, MapSize.Large => 5, _ => 4 };
        return (Math.Round(width * share, 2), depth, height, raised, levels);
    }

    /// <summary>The map to store for the room as it is drawn, with everything else on the stored one kept.</summary>
    public static PlaceMap MapOf(RoomScene scene, PlaceMap? stored)
    {
        var map = stored?.Copy() ?? new PlaceMap();
        map.Width = scene.Width;
        map.Depth = scene.Depth;
        map.Height = scene.Height;
        TidyRoom(map);
        return map;
    }

    /// <summary>The map to store for a spot as it is drawn, with the fields this version doesn't know kept.</summary>
    public static PlaceMap MapOf(SceneSpot spot, PlaceMap? stored)
    {
        var sideways = spot.Wall is MapWall.Left or MapWall.Right;
        var map = new PlaceMap
        {
            Kind = spot.Kind,
            Wall = spot.Wall,
            X = spot.ShareX,
            Y = spot.ShareY,
            Width = sideways ? spot.D : spot.W,
            Depth = sideways ? spot.W : spot.D,
            // Only what the kind has, so a table that becomes a wall shelf doesn't end up on the floor
            Height = spot.Kind is SpotKind.Hanging or SpotKind.Floor ? null : spot.Z1 - spot.Z0,
            Raised = spot.Kind is SpotKind.Windowsill or SpotKind.WallShelf or SpotKind.Hanging ? spot.Z0 : null,
            Levels = spot.Kind == SpotKind.StandingShelf ? spot.Levels.Count : null,
            ExtensionData = stored?.Copy().ExtensionData
        };
        Tidy(map);
        return map;
    }

    /// <summary>
    /// Where along its wall a spot is, seen from inside the room: 0 is at the left end and 1 at the right.
    /// For one in the middle of the room, 0 is furthest to the left.
    /// </summary>
    public static double Along(SceneSpot spot) => spot.Wall switch
    {
        MapWall.Left => 1 - spot.ShareY,
        MapWall.Right => spot.ShareY,
        MapWall.Front => 1 - spot.ShareX,
        _ => spot.ShareX
    };

    /// <summary>The lowest and highest a wall shelf or a hanging spot can be put under this ceiling, in metres.</summary>
    public static (double Least, double Most) RaisedLimits(SceneSpot spot, double ceiling)
    {
        const double least = 0.1;
        return (least, Math.Max(least, Math.Round(ceiling - UnderCeiling - (spot.Z1 - spot.Z0), 3)));
    }

    /// <summary>Puts a spot on a wall, this far along it, see <see cref="Along"/>.</summary>
    public static void PutAlong(PlaceMap map, MapWall wall, double along)
    {
        var share = TidyShare(along) ?? 0.5;
        map.Wall = wall;
        switch (wall)
        {
            case MapWall.Left: (map.X, map.Y) = (0, TidyShare(1 - share)); break;
            case MapWall.Right: (map.X, map.Y) = (1, share); break;
            case MapWall.Front: (map.X, map.Y) = (TidyShare(1 - share), 1); break;
            case MapWall.Back: (map.X, map.Y) = (share, 0); break;
            default: map.X = share; break;
        }
    }

    /// <summary>Brings every measure inside the limits and clears what isn't a number.</summary>
    public static void Tidy(PlaceMap map)
    {
        map.Width = TidyMeasure(map.Width, SmallestSpot, LongestSide);
        map.Depth = TidyMeasure(map.Depth, SmallestSpot, LongestSide);
        map.Height = TidyMeasure(map.Height, 0, HighestCeiling);
        map.Raised = TidyMeasure(map.Raised, 0, HighestCeiling);
        map.X = TidyShare(map.X);
        map.Y = TidyShare(map.Y);
        map.Levels = map.Levels is { } levels ? Math.Clamp(levels, LeastLevels, MostLevels) : null;
    }

    /// <summary><see cref="Tidy"/> for the map of a room, whose sides and ceiling have limits of their own.</summary>
    internal static void TidyRoom(PlaceMap map)
    {
        Tidy(map);
        map.Width = TidyMeasure(map.Width, ShortestSide, LongestSide);
        map.Depth = TidyMeasure(map.Depth, ShortestSide, LongestSide);
        map.Height = TidyMeasure(map.Height, LowestCeiling, HighestCeiling);
    }

    /// <summary>
    /// Whether somebody has arranged the room or spot. A map can also hold only what a newer version added,
    /// and a room's only what else there is to say about it. Neither says how the room is laid out.
    /// </summary>
    internal static bool IsArranged(PlaceMap? map, bool isSpot)
    {
        if (map is null)
            return false;
        var tidied = map.Copy();
        Tidy(tidied);
        return tidied.Width is not null || tidied.Depth is not null
            || isSpot && (tidied.Height ?? tidied.X ?? tidied.Y ?? tidied.Raised ?? tidied.Levels) is not null
            || isSpot && (tidied.Kind is not null || tidied.Wall is not null);
    }

    // To the millimetre
    private static double? TidyMeasure(double? value, double least, double most) =>
        value is { } number && double.IsFinite(number) ? Math.Round(Math.Clamp(number, least, most), 3) : null;

    // Fine enough that a spot in the longest room moves less than a millimetre
    private static double? TidyShare(double? value) =>
        value is { } number && double.IsFinite(number) ? Math.Round(Math.Clamp(number, 0, 1), 6) : null;

    private static bool Same(double a, double b) => Math.Abs(a - b) < 0.005;

    private static MapSize? RoomSizeOf(double width, double depth)
    {
        foreach (var size in Enum.GetValues<MapSize>())
        {
            var usual = RoomMeasures(size);
            if (Same(usual.Width, width) && Same(usual.Depth, depth))
                return size;
        }
        return null;
    }

    // The levels are left out, since a shelf can have another number of them and be as big
    private static MapSize? SpotSizeOf(SpotKind kind, double width, double depth, double height)
    {
        foreach (var size in Enum.GetValues<MapSize>())
        {
            var usual = SpotMeasures(kind, size);
            if (Same(usual.Width, width) && Same(usual.Depth, depth)
                && (kind is SpotKind.Hanging or SpotKind.Floor || Same(usual.Height, height)))
                return size;
        }
        return null;
    }

    private static SceneSpot SceneOf(DrawnSpot spot, double roomWidth, double roomDepth, double roomHeight)
    {
        var box = spot.BoxIn(roomWidth, roomDepth);
        var (z0, z1, levels) = HeightsOf(spot, roomHeight);
        var (shown, scale) = Stand(spot.Items.Take(MostShown).ToList(), spot.Kind, spot.WallOrMiddle, box, levels);

        return new SceneSpot(
            spot.Place.Id, spot.Place.Name, spot.Kind, spot.WallOrMiddle, spot.ShareX ?? 0.5, spot.ShareY ?? 0.5,
            box.X, box.Y, box.W, box.D, z0, z1, levels, scale,
            SpotSizeOf(spot.Kind, spot.Width, spot.Depth, spot.Height),
            spot.Items, shown, spot.Guessed);
    }

    private static (double Z0, double Z1, IReadOnlyList<double> Levels) HeightsOf(DrawnSpot spot, double ceiling)
    {
        static double Round(double height) => Math.Round(height, 3);

        switch (spot.Kind)
        {
            case SpotKind.Hanging:
                var pot = Round(Math.Min(spot.Raised, ceiling - UnderCeiling));
                return (pot, pot, [pot]);

            case SpotKind.Windowsill or SpotKind.WallShelf:
                var board = Round(Math.Clamp(spot.Height, 0.02, ceiling - UnderCeiling));
                var start = Round(Math.Min(spot.Raised, ceiling - UnderCeiling - board));
                var end = Round(start + board);
                return (start, end, [end]);

            case SpotKind.Floor:
                return (0, 0, [0]);

            case SpotKind.StandingShelf:
                // The same space above every level, the top one too
                var top = Math.Clamp(spot.Height, 0.3, ceiling);
                var between = (top - LowestLevel) / spot.Levels;
                return (0, top, Enumerable.Range(0, spot.Levels).Select(i => Round(LowestLevel + i * between)).ToList());

            default:
                var height = Math.Clamp(spot.Height, 0.1, ceiling);
                return (0, height, [height]);
        }
    }

    /// <summary>A spot on its way to being drawn: what is stored for it, and what is worked out where nothing is.</summary>
    private sealed class DrawnSpot
    {
        public DrawnSpot(Place place, PlaceMap? stored, IReadOnlyList<MapItem> items)
        {
            var map = stored?.Copy() ?? new PlaceMap();
            Tidy(map);

            Place = place;
            Items = items;
            Guessed = !IsArranged(map, isSpot: true);
            Kind = map.Kind ?? GuessKind(place.Name) ?? SpotKind.Table;

            var usual = SpotMeasures(Kind, items.Count switch { <= 3 => MapSize.Small, <= 8 => MapSize.Medium, _ => MapSize.Large });
            Width = map.Width ?? usual.Width;
            Depth = map.Depth ?? usual.Depth;
            Height = map.Height ?? usual.Height;
            Raised = map.Raised ?? usual.Raised;
            Levels = map.Levels ?? usual.Levels;

            ShareX = map.X;
            ShareY = map.Y;
            Wall = map.Wall ?? WallFrom(map.X, map.Y);
        }

        public Place Place { get; }
        public IReadOnlyList<MapItem> Items { get; }

        /// <summary>Nothing is stored for it.</summary>
        public bool Guessed { get; }

        public SpotKind Kind { get; }

        /// <summary>Along the wall, before it is made to fit the room.</summary>
        public double Width { get; set; }

        /// <summary>Out from the wall, before it is made to fit the room.</summary>
        public double Depth { get; set; }

        public double Height { get; }
        public double Raised { get; }
        public int Levels { get; }
        public MapWall? Wall { get; set; }
        public double? ShareX { get; set; }
        public double? ShareY { get; set; }

        public MapWall WallOrMiddle => Wall ?? MapWall.Middle;

        /// <summary>Both the wall and how far along it are stored, so it stays where it is.</summary>
        public bool IsPlaced => Wall switch
        {
            MapWall.Back or MapWall.Front => ShareX is not null,
            MapWall.Left or MapWall.Right => ShareY is not null,
            MapWall.Middle => ShareX is not null || ShareY is not null,
            _ => false
        };

        public bool TakesFloor => Kind is SpotKind.StandingShelf or SpotKind.Table or SpotKind.Floor or SpotKind.RaisedBed;

        /// <summary>Its place on the floor plan. On a wall it is right up against it.</summary>
        public Box BoxIn(double roomWidth, double roomDepth)
        {
            var sideways = Wall is MapWall.Left or MapWall.Right;
            var w = Math.Min(sideways ? Depth : Width, roomWidth);
            var d = Math.Min(sideways ? Width : Depth, roomDepth);

            var x = Wall switch { MapWall.Left => 0, MapWall.Right => 1, _ => ShareX ?? 0.5 };
            var y = Wall switch { MapWall.Back => 0, MapWall.Front => 1, _ => ShareY ?? 0.5 };
            return new Box(x * (roomWidth - w), y * (roomDepth - d), w, d);
        }

        // For a wall this version doesn't know, from where in the room the spot is
        private static MapWall? WallFrom(double? x, double? y) => (x, y) switch
        {
            (null, null) => null,
            (_, null or <= 0) => MapWall.Back,
            (null or <= 0, _) => MapWall.Left,
            ( >= 1, _) => MapWall.Right,
            (_, >= 1) => MapWall.Front,
            _ => MapWall.Middle
        };
    }

    /// <summary>A rectangle on the floor plan, from its left and back corner.</summary>
    private readonly record struct Box(double X, double Y, double W, double D)
    {
        // So two boxes exactly the gap apart don't count as too near because of rounding
        private const double Slack = 1e-6;

        /// <summary>The boxes overlap, or there is less than the gap between them.</summary>
        public bool IsNear(Box other, double gap) =>
            X < other.X + other.W + gap - Slack && other.X < X + W + gap - Slack
            && Y < other.Y + other.D + gap - Slack && other.Y < Y + D + gap - Slack;

        /// <summary>Where it is in a room this big, as shares of what is left over beside it.</summary>
        public (double X, double Y) SharesIn(double roomWidth, double roomDepth)
        {
            static double Share(double at, double leftOver) => leftOver > 0.001 ? Math.Clamp(at / leftOver, 0, 1) : 0.5;
            return (Share(X, roomWidth - W), Share(Y, roomDepth - D));
        }
    }
}
