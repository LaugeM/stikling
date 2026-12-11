using Stikling.Core.Models;
using Stikling.Core.Pots;

namespace Stikling.Core.Rooms;

/// <summary>Where a room is on the map of the home.</summary>
/// <param name="RoomId">The room it is for.</param>
/// <param name="Row">Which row it is in, 0 at the back.</param>
/// <param name="Column">Its place in the row, 0 at the left.</param>
/// <param name="Turn">How many quarter turns clockwise it is turned, from 0 to 3.</param>
public sealed record HomePlace(Guid RoomId, int Row, int Column, int Turn);

/// <summary>A room as it stands on the map of the home. All measures are in metres.</summary>
/// <param name="Room">The room as stored.</param>
/// <param name="Scene">The room as it is drawn on its own map.</param>
/// <param name="Outdoors">Whether it is outside, like a balcony or a garden.</param>
/// <param name="At">Its row, its place in the row, and its turn.</param>
/// <param name="Arranged">Somebody put it where it is, rather than it being worked out.</param>
/// <param name="X">The left edge of the room on the floor plan.</param>
/// <param name="Y">The back edge of the room on the floor plan.</param>
/// <param name="W">How wide it is from left to right, after turning.</param>
/// <param name="D">How deep it is from back to front, after turning.</param>
/// <param name="Plants">How many plants are in it, on its spots and on no spot.</param>
/// <param name="Propagations">How many cuttings are in it, the same way.</param>
public sealed record HomeRoom(
    Place Room, RoomScene Scene, bool Outdoors, HomePlace At, bool Arranged,
    double X, double Y, double W, double D, int Plants, int Propagations);

/// <summary>The whole home as it is drawn on one map.</summary>
/// <param name="Rooms">Every room, row by row from the back, left to right in each row.</param>
/// <param name="Width">The far right edge, and 0 when there are no rooms.</param>
/// <param name="Depth">The front edge, and 0 when there are no rooms.</param>
/// <param name="Guessed">There are rooms and nobody put any of them anywhere.</param>
/// <param name="SomeGuessed">Some rooms were put somewhere and some weren't.</param>
public sealed record HomeScene(
    IReadOnlyList<HomeRoom> Rooms, double Width, double Depth, bool Guessed, bool SomeGuessed);

/// <summary>What can be done with a room on the map of the home.</summary>
public enum HomeMove
{
    /// <summary>One place to the left in its row.</summary>
    Left,

    /// <summary>One place to the right in its row.</summary>
    Right,

    /// <summary>A row of its own behind its row, or the end of the row behind.</summary>
    Back,

    /// <summary>A row of its own in front of its row, or the end of the row in front.</summary>
    Closer,

    /// <summary>A quarter turn more.</summary>
    Turn
}

/// <summary>
/// The map of the whole home: every room in use, in rows of rooms next to each other. Where a room is
/// stored on <see cref="PlaceMap"/> is drawn as it is, and the rest is worked out the same way on every
/// device, so a home nobody has arranged has a map too. Looking at the map saves nothing.
/// </summary>
public static class HomeMap
{
    /// <summary>How far apart the rooms in a row stand, in metres.</summary>
    private const double Gap = 0.15;

    /// <summary>How many rooms go in a row, at most.</summary>
    private const int MostInARow = 4;

    /// <summary>
    /// How wide the rows of rooms nobody arranged may grow, as a multiple of the square root of the floor
    /// area of the whole home. A home with more floor to spread out on has wider rows.
    /// </summary>
    private const double Spread = 1.25;

    /// <summary>The highest row or column a room can be stored at.</summary>
    private const int HighestNumber = 99;

    // So a row that is exactly as wide as the limit isn't broken up by rounding
    private const double Slack = 1e-9;

    /// <summary>The home as it is drawn.</summary>
    /// <param name="places">Every room and spot, for the rooms in use and for counting what is in them.</param>
    /// <param name="plants">Any plants. The ones that left the collection, or aren't in a room, aren't counted.</param>
    /// <param name="propagations">Any cuttings. The finished ones aren't counted.</param>
    /// <param name="draft">
    /// Where the rooms are while they are being arranged, instead of what is stored. Every room with an
    /// entry is arranged, and an entry for a room that isn't in use is ignored.
    /// </param>
    /// <param name="containers">What the cuttings stand in, so each is drawn as a glass, a box or a pot.</param>
    public static HomeScene Build(
        Places places, IEnumerable<Plant> plants, IEnumerable<Propagation> propagations,
        IReadOnlyList<HomePlace>? draft = null, ContainerList? containers = null)
    {
        var allPlants = plants as IReadOnlyList<Plant> ?? plants.ToList();
        var allPropagations = propagations as IReadOnlyList<Propagation> ?? propagations.ToList();
        containers ??= ContainerList.None;
        // The same plants and cuttings as on a room's map, which leaves out the rest by itself
        var items = allPlants.Select(MapItem.Of)
            .Concat(allPropagations.Select(p => MapItem.Of(p, containers)))
            .ToList();
        var drafted = draft?
            .GroupBy(at => at.RoomId)
            .ToDictionary(group => group.Key, group => group.First());

        var plantsIn = Tally(places, allPlants.Where(p => !p.IsDeleted && p.InCollection).Select(p => p.PlaceId));
        var cuttingsIn = Tally(places, allPropagations.Where(p => !p.IsDeleted && p.IsActive).Select(p => p.PlaceId));

        var rooms = new List<DrawnRoom>();
        foreach (var room in places.CurrentRooms)
        {
            var (isArranged, row, column, turn) = WhereOf(room, drafted);
            rooms.Add(new DrawnRoom(
                room, RoomMap.Build(room, places, items), places.IsOutdoors(room.Id),
                plantsIn.GetValueOrDefault(room.Id), cuttingsIn.GetValueOrDefault(room.Id),
                isArranged, row, column, turn));
        }

        return Lay(rooms);
    }

    /// <summary>
    /// The same home with the rooms where a draft puts them, while they are being arranged. Nothing is read again:
    /// each room keeps its scene and counts.
    /// </summary>
    /// <param name="home">The home as it was built.</param>
    /// <param name="draft">Where the rooms are now. A room with no entry is worked out, as in <see cref="Build"/>.</param>
    public static HomeScene Arranged(HomeScene home, IReadOnlyList<HomePlace> draft)
    {
        var drafted = draft
            .GroupBy(at => at.RoomId)
            .ToDictionary(group => group.Key, group => group.First());
        var rooms = home.Rooms
            .OrderBy(r => r.Room.CreatedAt).ThenBy(r => r.Room.Id)
            .Select(r =>
            {
                var (isArranged, row, column, turn) = WhereOf(r.Room, drafted);
                return new DrawnRoom(r.Room, r.Scene, r.Outdoors, r.Plants, r.Propagations, isArranged, row, column, turn);
            })
            .ToList();
        return Lay(rooms);
    }

    // Puts every room in its place on the floor plan: the arranged ones where they are, then the rest in front
    private static HomeScene Lay(List<DrawnRoom> rooms)
    {
        // The rooms somebody put somewhere, row by row, oldest first where two share a place
        var arranged = rooms
            .Where(r => r.Arranged)
            .OrderBy(r => r.Row).ThenBy(r => r.Column).ThenBy(r => r.Room.CreatedAt).ThenBy(r => r.Room.Id)
            .ToList();
        Number(arranged);

        // Then the rest, in front of the last row of those, indoors first and oldest first
        var limit = WidthLimit(rooms);
        var lastIndoor = Pack(Oldest(rooms.Where(r => !r.Arranged && !r.Outdoors)), (arranged.Count == 0 ? 0 : arranged[^1].Row + 1), limit);
        Pack(Oldest(rooms.Where(r => !r.Arranged && r.Outdoors)), lastIndoor + 1, limit);

        PlaceRows(rooms);

        var home = rooms
            .OrderBy(r => r.Row).ThenBy(r => r.Column)
            .Select(r => new HomeRoom(
                r.Room, r.Scene, r.Outdoors, new HomePlace(r.Room.Id, r.Row, r.Column, r.Turn), r.Arranged,
                r.X, r.Y, r.W, r.D, r.Plants, r.Propagations))
            .ToList();

        return new HomeScene(
            home,
            home.Count == 0 ? 0 : home.Max(r => r.X + r.W),
            home.Count == 0 ? 0 : home.Max(r => r.Y + r.D),
            rooms.Count > 0 && arranged.Count == 0,
            arranged.Count > 0 && arranged.Count < rooms.Count);
    }

    /// <summary>
    /// Whether a room can be moved this way: false for a room that isn't on the map, and for a move past
    /// the end of its row, or past the back or front row when it is alone there.
    /// </summary>
    /// <param name="places">The home, as it is now.</param>
    /// <param name="roomId">The room to move.</param>
    /// <param name="move">The way to move it.</param>
    public static bool CanMove(IReadOnlyList<HomePlace> places, Guid roomId, HomeMove move)
    {
        var rows = Rows(places);
        var row = RowOf(rows, roomId);
        if (row < 0)
            return false;

        var at = rows[row].FindIndex(place => place.RoomId == roomId);
        return move switch
        {
            HomeMove.Left => at > 0,
            HomeMove.Right => at < rows[row].Count - 1,
            HomeMove.Back => rows[row].Count > 1 || row > 0,
            HomeMove.Closer => rows[row].Count > 1 || row < rows.Count - 1,
            _ => true
        };
    }

    /// <summary>
    /// The home after moving a room, in order and numbered from 0. A move that isn't possible, or a room
    /// that isn't on the home, hands the home back in order and otherwise as it was.
    /// </summary>
    /// <param name="places">The home, as it is now.</param>
    /// <param name="roomId">The room to move.</param>
    /// <param name="move">The way to move it.</param>
    public static IReadOnlyList<HomePlace> Move(IReadOnlyList<HomePlace> places, Guid roomId, HomeMove move)
    {
        var rows = Rows(places);
        var row = RowOf(rows, roomId);
        if (row < 0 || !CanMove(places, roomId, move))
            return Whole(rows);

        var at = rows[row].FindIndex(place => place.RoomId == roomId);
        var place = rows[row][at];
        switch (move)
        {
            case HomeMove.Left:
                (rows[row][at - 1], rows[row][at]) = (rows[row][at], rows[row][at - 1]);
                break;

            case HomeMove.Right:
                (rows[row][at + 1], rows[row][at]) = (rows[row][at], rows[row][at + 1]);
                break;

            // A row of its own, just behind the one it is in
            case HomeMove.Back when rows[row].Count > 1:
                rows[row].RemoveAt(at);
                rows.Insert(row, [place]);
                break;

            // Alone in its row, at the right end of the row behind
            case HomeMove.Back:
                rows[row].RemoveAt(at);
                rows.RemoveAt(row);
                rows[row - 1].Add(place);
                break;

            // A row of its own, just in front of the one it is in
            case HomeMove.Closer when rows[row].Count > 1:
                rows[row].RemoveAt(at);
                rows.Insert(row + 1, [place]);
                break;

            // Alone in its row, at the right end of the row in front
            case HomeMove.Closer:
                rows[row].RemoveAt(at);
                rows.RemoveAt(row);
                rows[row].Add(place);
                break;

            default:
                rows[row][at] = place with { Turn = TurnOf(place.Turn + 1) };
                break;
        }

        return Whole(rows);
    }

    /// <summary>
    /// Where a box standing in a room lands on the map of the home, in its own metres: the left and back
    /// corner of the box and how wide and deep it is in the room.
    /// </summary>
    /// <param name="room">The room the box stands in.</param>
    /// <param name="x">How far the left of the box is from the left wall of the room.</param>
    /// <param name="y">How far the back of the box is from the back wall of the room.</param>
    /// <param name="w">How wide the box is in the room.</param>
    /// <param name="d">How deep the box is in the room.</param>
    public static (double X, double Y, double W, double D) Placed(HomeRoom room, double x, double y, double w, double d) =>
        TurnOf(room.At.Turn) switch
        {
            1 => (room.X + room.Scene.Depth - y - d, room.Y + x, d, w),
            2 => (room.X + room.Scene.Width - x - w, room.Y + room.Scene.Depth - y - d, w, d),
            3 => (room.X + y, room.Y + room.Scene.Width - x - w, d, w),
            _ => (room.X + x, room.Y + y, w, d)
        };

    /// <summary>
    /// Brings where a room is on the home inside the limits, and its turn into 0 to 3. A number that isn't
    /// there stays that way, and nothing else on the map is touched.
    /// </summary>
    public static void Tidy(PlaceMap map)
    {
        map.HomeRow = map.HomeRow is { } row ? NumberOf(row) : null;
        map.HomeColumn = map.HomeColumn is { } column ? NumberOf(column) : null;
        map.HomeTurn = map.HomeTurn is { } turn ? TurnOf(turn) : null;
    }

    // Where a room is in the draft, or else where it is stored
    private static (bool Arranged, int Row, int Column, int Turn) WhereOf(
        Place room, IReadOnlyDictionary<Guid, HomePlace>? draft)
    {
        if (draft is not null)
            return draft.TryGetValue(room.Id, out var at)
                ? (true, NumberOf(at.Row), NumberOf(at.Column), TurnOf(at.Turn))
                : (false, 0, 0, 0);

        if (room.Map?.Copy() is { } map)
        {
            Tidy(map);
            // A room has a place when it has both, and its turn only counts with both
            if (map.HomeRow is { } row && map.HomeColumn is { } column)
                return (true, row, column, TurnOf(map.HomeTurn ?? 0));
        }
        return (false, 0, 0, 0);
    }

    // Numbers the rooms from 0, row by row, so holes and two rooms on the same number come out right
    private static void Number(IReadOnlyList<DrawnRoom> rooms)
    {
        int? lastRow = null;
        var row = -1;
        var column = 0;
        foreach (var room in rooms)
        {
            if (room.Row != lastRow)
            {
                row++;
                column = 0;
                lastRow = room.Row;
            }
            room.Row = row;
            room.Column = column++;
        }
    }

    // Lays the rooms in rows, and hands back the row the last of them went in
    private static int Pack(IReadOnlyList<DrawnRoom> rooms, int firstRow, double limit)
    {
        if (rooms.Count == 0)
            return firstRow - 1;

        var row = firstRow;
        var column = 0;
        var width = 0d;
        foreach (var room in rooms)
        {
            if (column > 0 && (column == MostInARow || width + Gap + room.W > limit + Slack))
            {
                row++;
                column = 0;
                width = 0;
            }

            room.Row = row;
            room.Column = column;
            width = column == 0 ? room.W : width + Gap + room.W;
            column++;
        }
        return row;
    }

    // How wide a row of rooms nobody arranged may be, in metres
    private static double WidthLimit(IReadOnlyList<DrawnRoom> rooms)
    {
        var widestRow = rooms
            .Where(r => r.Arranged)
            .GroupBy(r => r.Row)
            .Select(row => row.Sum(r => r.W) + Gap * (row.Count() - 1))
            .DefaultIfEmpty(0)
            .Max();
        var widestRoom = rooms.Count == 0 ? 0 : rooms.Max(r => r.W);
        var forTheFloor = Spread * Math.Sqrt(rooms.Sum(r => r.W * r.D));
        return Math.Max(widestRow, Math.Max(widestRoom, forTheFloor));
    }

    // Puts the rows one in front of the other, each room the gap from the one before it, with the backs in line
    private static void PlaceRows(IReadOnlyList<DrawnRoom> rooms)
    {
        var y = 0d;
        foreach (var row in rooms.GroupBy(r => r.Row).OrderBy(group => group.Key))
        {
            var x = 0d;
            foreach (var room in row.OrderBy(r => r.Column))
            {
                room.X = x;
                room.Y = y;
                x += room.W + Gap;
            }
            y += row.Max(r => r.D) + Gap;
        }
    }

    private static List<DrawnRoom> Oldest(IEnumerable<DrawnRoom> rooms) =>
        rooms.OrderBy(r => r.Room.CreatedAt).ThenBy(r => r.Room.Id).ToList();

    // How many of something point at each room, counting what is in a spot as being in the room around it
    private static Dictionary<Guid, int> Tally(Places places, IEnumerable<Guid?> placeIds)
    {
        var counts = new Dictionary<Guid, int>();
        foreach (var id in placeIds)
        {
            if (places.RoomOf(id) is { } room)
                counts[room.Id] = counts.GetValueOrDefault(room.Id) + 1;
        }
        return counts;
    }

    // The home as rows, back to front, numbered from 0 with no holes and the turns brought into 0 to 3
    private static List<List<HomePlace>> Rows(IReadOnlyList<HomePlace> places)
    {
        var ordered = places
            .Select((place, index) => (Place: place, Index: index))
            .OrderBy(at => at.Place.Row).ThenBy(at => at.Place.Column).ThenBy(at => at.Index)
            .ToList();

        var rows = new List<List<HomePlace>>();
        int? lastRow = null;
        foreach (var (place, _) in ordered)
        {
            if (place.Row != lastRow)
            {
                rows.Add([]);
                lastRow = place.Row;
            }
            rows[^1].Add(place);
        }
        return rows;
    }

    // Rows as one list, numbered from 0, with the turns brought into 0 to 3
    private static IReadOnlyList<HomePlace> Whole(IReadOnlyList<IReadOnlyList<HomePlace>> rows)
    {
        var home = new List<HomePlace>();
        for (var row = 0; row < rows.Count; row++)
        {
            for (var column = 0; column < rows[row].Count; column++)
            {
                var place = rows[row][column];
                home.Add(place with { Row = row, Column = column, Turn = TurnOf(place.Turn) });
            }
        }
        return home;
    }

    private static int RowOf(IReadOnlyList<IReadOnlyList<HomePlace>> rows, Guid roomId)
    {
        for (var row = 0; row < rows.Count; row++)
        {
            if (rows[row].Any(place => place.RoomId == roomId))
                return row;
        }
        return -1;
    }

    private static int NumberOf(int value) => Math.Clamp(value, 0, HighestNumber);

    private static int TurnOf(int turn) => ((turn % 4) + 4) % 4;

    /// <summary>A room on its way onto the map of the home: its scene, and where it goes.</summary>
    private sealed class DrawnRoom(
        Place room, RoomScene scene, bool outdoors, int plants, int propagations,
        bool arranged, int row, int column, int turn)
    {
        public Place Room { get; } = room;
        public RoomScene Scene { get; } = scene;
        public bool Outdoors { get; } = outdoors;
        public int Plants { get; } = plants;
        public int Propagations { get; } = propagations;
        public bool Arranged { get; } = arranged;
        public int Row { get; set; } = row;
        public int Column { get; set; } = column;
        public int Turn { get; } = turn;

        /// <summary>Its left edge on the floor plan.</summary>
        public double X { get; set; }

        /// <summary>Its back edge on the floor plan.</summary>
        public double Y { get; set; }

        /// <summary>How wide it is from left to right, after turning.</summary>
        public double W => Turn % 2 == 0 ? Scene.Width : Scene.Depth;

        /// <summary>How deep it is from back to front, after turning.</summary>
        public double D => Turn % 2 == 0 ? Scene.Depth : Scene.Width;
    }
}
