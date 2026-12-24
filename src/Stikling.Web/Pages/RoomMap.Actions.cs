using Microsoft.AspNetCore.Components;
using Stikling.Core;
using Stikling.Core.Care;
using Stikling.Core.Lights;
using Stikling.Core.Models;
using Stikling.Core.Pests;
using Stikling.Core.Plants;
using Stikling.Core.Propagations;
using Stikling.Core.Readings;
using Stikling.Core.Rooms;
using Stikling.Core.Settings;
using Stikling.Core.Text;
using Stikling.Core.Timeline;
using Stikling.Web.Components;
using Stikling.Web.Services;
using static Stikling.Core.Text.Format;
using Strings = Stikling.Web.Resources;

namespace Stikling.Web.Pages;

// What the map does besides showing the room: the colours, moving a plant or cutting by tapping its new spot,
// and going round from a spot. The markup is in RoomMap.razor.
public partial class RoomMap
{
    [Inject] private ICareLogRepository CareLogs { get; set; } = null!;
    [Inject] private IPropagationCareLogRepository CuttingLogs { get; set; } = null!;
    [Inject] private IPlaceReadingRepository Readings { get; set; } = null!;
    [Inject] private IGrowLightRepository GrowLights { get; set; } = null!;
    [Inject] private IPestCaseRepository PestCases { get; set; } = null!;
    [Inject] private IPestTreatmentRepository PestTreatments { get; set; } = null!;
    [Inject] private PlaceMoves Moves { get; set; } = null!;
    [Inject] private PlantService PlantService { get; set; } = null!;
    [Inject] private SettingsService Settings { get; set; } = null!;
    [Inject] private NavigationManager Navigation { get; set; } = null!;
    [Inject] private TimeProvider Time { get; set; } = null!;
    [Inject] private Announcer Announcer { get; set; } = null!;

    /// <summary>What the drawing is coloured by, kept in the address so going to a plant and back keeps it.</summary>
    [SupplyParameterFromQuery(Name = "colour")]
    public string? ColourQuery { get; set; }

    /// <summary>The cutting to show, whose page the map was opened from.</summary>
    [SupplyParameterFromQuery(Name = "propagation")]
    public Guid? PropagationId { get; set; }

    private MapColour Colour => RoomMapPaint.FromQuery(ColourQuery);

    // --- Colours ---

    private RoomMapPaint paint = RoomMapPaint.Plain;
    private IReadOnlyDictionary<Guid, LastWatered> watered = new Dictionary<Guid, LastWatered>();
    private IReadOnlyDictionary<Guid, PlaceLight> light = new Dictionary<Guid, PlaceLight>();
    private PestsInRoom? pests;

    private IEnumerable<MapItem> AllItems => rows.SelectMany(r => r.Items);

    /// <summary>
    /// Works out the colour that is picked. The records it needs are read only for that colour, when it is picked
    /// and when the map loads again after a sync, since care logs can be thousands.
    /// </summary>
    private async Task PaintAsync()
    {
        if (scene is null || data is null)
        {
            paint = RoomMapPaint.Plain;
            return;
        }
        switch (Colour)
        {
            case MapColour.Watered:
                watered = MapWater.For(AllItems, await CareLogs.GetAllAsync(), await CuttingLogs.GetAllAsync(), Time.Today());
                paint = RoomMapPaint.Watered(watered);
                break;
            case MapColour.Light:
                light = MapLight.For(
                    [.. scene.Spots.Select(s => s.Id), scene.RoomId], await Readings.GetAllAsync(), await GrowLights.GetAllAsync(), data.Places);
                paint = RoomMapPaint.Light(light);
                break;
            case MapColour.Pests:
                pests = MapPests.For(AllItems, await PestCases.GetAllAsync(), await PestTreatments.GetAllAsync(), data.Places, Time.Today());
                paint = RoomMapPaint.Pests(pests);
                break;
            default:
                paint = RoomMapPaint.Plain;
                break;
        }
    }

    private void PickColour(MapColour picked)
    {
        if (picked == Colour)
            return;
        Navigation.NavigateTo(Navigation.GetUriWithQueryParameter("colour", RoomMapPaint.QueryOf(picked)), replace: true);
    }

    private static string ColourName(MapColour colour) => colour switch
    {
        MapColour.Watered => Strings.HomeMap.ColourWatered,
        MapColour.Light => Strings.HomeMap.ColourLight,
        MapColour.Pests => Strings.HomeMap.ColourPests,
        _ => Strings.HomeMap.ColourPlants
    };

    /// <summary>What the key says for the colour that is picked: its lines, or what to say when there is nothing.</summary>
    private (IReadOnlyList<MapKey.Entry> Entries, string? Empty, string? Note) Key
    {
        get
        {
            switch (Colour)
            {
                case MapColour.Watered:
                    var groups = AllItems.Select(i => watered.GetValueOrDefault(i.Id)?.Group ?? WaterGroup.NotLogged).ToHashSet();
                    if (!watered.Values.Any(w => w.Days is not null))
                        return ([], Strings.HomeMap.WaterNone, null);
                    return ([.. Enum.GetValues<WaterGroup>().Where(groups.Contains)
                        .Select(g => new MapKey.Entry(RoomMapPaint.WaterTone(g), WaterGroupName(g)))], null, Strings.HomeMap.WaterNote);

                case MapColour.Light:
                    if (!light.Values.Any(l => l.Lux is not null))
                        return ([], Strings.HomeMap.LightNone, null);
                    var levels = light.Values.Where(l => l.Lux is not null && l.Level is not null).Select(l => l.Level!.Value).ToHashSet();
                    var entries = Enum.GetValues<LightLevel>().Where(levels.Contains)
                        .Select(l => new MapKey.Entry(RoomMapPaint.LightTone(l), LightLevelName(l))).ToList();
                    if (scene!.Spots.Any(s => light.GetValueOrDefault(s.Id)?.Lux is null))
                        entries.Add(new MapKey.Entry("light-none", Strings.HomeMap.LightNoReading));
                    return (entries, null, Strings.HomeMap.LightNote);

                case MapColour.Pests:
                    if (pests is null || (pests.OpenCases.Count == 0 && pests.Unmarked.Count == 0))
                        return ([], Strings.HomeMap.PestsNone, null);
                    var marks = pests.Items.Values.Select(p => p.Mark).ToHashSet();
                    return ([.. new[] { PestMark.Seen, PestMark.ToCheck, PestMark.Checked, PestMark.InCase }.Where(marks.Contains)
                        .Select(m => new MapKey.Entry(m == PestMark.Seen ? "pest-found" : RoomMapPaint.PestLook(m).Mark!, PestMarkName(m)))], null, null);

                default:
                    return ([], null, null);
            }
        }
    }

    private static string WaterGroupName(WaterGroup group) => group switch
    {
        WaterGroup.Week => Strings.HomeMap.WaterWeek,
        WaterGroup.TwoWeeks => Strings.HomeMap.WaterTwoWeeks,
        WaterGroup.Longer => Strings.HomeMap.WaterLonger,
        _ => Strings.HomeMap.WaterNotLogged
    };

    // The cut-offs are the light check's own, in lux or foot-candles as the settings say
    private static string LightLevelName(LightLevel level)
    {
        var (low, high) = LightGuess.LuxRange(level);
        return level switch
        {
            LightLevel.Low => F(Strings.HomeMap.LightLow, Climate.Light(high ?? low)),
            LightLevel.Medium => F(Strings.HomeMap.LightMedium, Climate.Light(low), Climate.Light(high ?? low)),
            LightLevel.BrightIndirect => F(Strings.HomeMap.LightBright, Climate.Light(low), Climate.Light(high ?? low)),
            _ => F(Strings.HomeMap.LightVeryBright, Climate.Light(low))
        };
    }

    private static string PestMarkName(PestMark mark) => mark switch
    {
        PestMark.Seen => Strings.HomeMap.PestsSeen,
        PestMark.ToCheck => Strings.HomeMap.PestsToCheck,
        PestMark.Checked => Strings.HomeMap.PestsChecked,
        _ => Strings.HomeMap.PestsInCase
    };

    /// <summary>What the list says under a plant or cutting in the colour that is picked, the same as the drawing shows.</summary>
    private string? ColourLine(MapItem item)
    {
        switch (Colour)
        {
            case MapColour.Watered:
                var last = watered.GetValueOrDefault(item.Id);
                return last?.Days is { } days
                    ? F(last.ChangedWater ? Strings.HomeMap.WaterChangedAgo : Strings.HomeMap.WateredAgo, Labels.DaysAgo(days))
                    : Strings.HomeMap.WaterNotLogged;
            case MapColour.Pests when pests?.Items.GetValueOrDefault(item.Id) is { Mark: not PestMark.None } found:
                return found.Mark is PestMark.ToCheck or PestMark.Checked
                    ? $"{PestMarkName(found.Mark)} · {CheckedText(found)}"
                    : PestMarkName(found.Mark);
            default:
                return null;
        }
    }

    private string CheckedText(ItemPests found) => found.LastChecked is { } day
        ? F(Strings.Pests.CaseChecked, Labels.DaysAgo(Math.Max(0, Time.Today().DayNumber - day.DayNumber)))
        : Strings.Pests.CaseNeverChecked;

    /// <summary>What the list says under a spot in Light: its own newest reading, and the grow lights over it.</summary>
    private IEnumerable<string> LightLines(SceneSpot row)
    {
        if (Colour != MapColour.Light || light.GetValueOrDefault(row.Id) is not { } here)
            yield break;
        yield return here.Lux is { } lux && here.On is { } on
            ? F(Strings.HomeMap.LightReading, Climate.Light(lux), Labels.Date(on))
            : Strings.HomeMap.LightNoReading;
        if (here.Lamps.Count > 0)
            yield return F(Strings.HomeMap.UnderGrowLight, string.Join(", ", here.Lamps.Select(l => l.Name)));
    }

    /// <summary>The pests seen on a spot, by case, with the names of the plants they were seen on there.</summary>
    private IReadOnlyList<(PestCase Case, string Names)> SeenOn(SceneSpot row) =>
        Colour != MapColour.Pests || pests is null ? []
        : [.. row.Items
            .Select(i => (Item: i, Pests: pests.Items.GetValueOrDefault(i.Id)))
            .Where(x => x.Pests?.Mark == PestMark.Seen)
            .SelectMany(x => x.Pests!.Cases.Select(c => (Case: c, x.Item)))
            .GroupBy(x => x.Case.Id)
            .Select(g => (g.First().Case, string.Join(", ", g.Select(x => x.Item.Name).Distinct())))];

    /// <summary>The ones on a spot to check because the pest was seen on another there, and the ones checked.</summary>
    private IReadOnlyList<(MapItem Item, ItemPests Pests)> ToCheckOn(SceneSpot row) =>
        Colour != MapColour.Pests || pests is null ? []
        : [.. row.Items
            .Select(i => (Item: i, Pests: pests.Items.GetValueOrDefault(i.Id)))
            .Where(x => x.Pests?.Mark is PestMark.ToCheck or PestMark.Checked)
            .Select(x => (x.Item, x.Pests!))];

    // In Pests the spots where pests were seen come first, so what to check is at the top
    private IEnumerable<SceneSpot> RowsInOrder =>
        Colour == MapColour.Pests && pests is not null
            ? rows.OrderBy(r => r.Items.Any(i => pests.Items.GetValueOrDefault(i.Id)?.Mark == PestMark.Seen) ? 0 : 1)
            : rows;

    private async Task CheckedNoSignsAsync(Plant plant)
    {
        if (busy)
            return;
        busy = true;
        try
        {
            await PestTreatments.SaveAsync(PestService.StartPlantCheck(plant, Time.Today()));
            await PaintAsync();
        }
        finally
        {
            busy = false;
        }
    }

    // --- Moving ---

    private MapItem? moving;            // what is being moved, while the panel says where it can go
    private PlaceMove? lastMove;        // the last move, for Undo, until something else is picked or moved
    private string? moveMessage;
    private string? moveError;
    private Guid? movedToRoom;          // when it went to another room: that room, for Show it there
    private bool cameIn;                // asking about quarantine, for a plant that came in from outside
    private Guid? madeForMove;          // a room or spot the move to another room made, which Undo takes away again
    private bool busy;
    private bool focusMessage;
    private ElementReference messageRef;
    private IReadOnlyList<Room> allRooms = [];

    /// <summary>Only with edit access, and never in a room left behind, so Undo always puts back what was there.</summary>
    private bool CanMove => Access.CanEdit && data?.Room.LeftOn is null;

    // Where what is being moved stands now: a spot, or the room's own id for on no spot
    private Guid? MovingFrom => moving is { } item ? rows.FirstOrDefault(r => r.Items.Any(i => i.Id == item.Id))?.Id : null;

    private IReadOnlyList<MapMovePanel.Option> MoveOptions =>
    [
        .. scene!.Spots.OrderBy(s => s.Name, StringComparer.CurrentCultureIgnoreCase).Select(s => new MapMovePanel.Option(s.Id, s.Name, s.Id == MovingFrom)),
        new MapMovePanel.Option(scene.RoomId, Strings.HomeMap.MoveNoSpot, scene.RoomId == MovingFrom)
    ];

    private async Task StartMoveAsync(MapItem item)
    {
        ClearMoved();
        moving = item;
        // The whole room, so every spot it can go to is in the drawing
        zoomed = false;
        allRooms = await RoomService.GetAllAsync();
        await Page.ScrollToIdAsync("map-stage");
    }

    private void CancelMove()
    {
        if (moving is { } item)
            (plantId, focusCard, focusWithoutScroll) = (item.Id, true, false);
        moving = null;
    }

    private async Task MoveToRoomAsync(string text)
    {
        if (moving is null)
            return;
        var before = await RoomService.GetPlacesAsync();
        if (await RoomService.PlaceIdAsync(text) is not { } id)
            return;

        // A typed name can make a new room, or a new spot in a room. Remembered so Undo takes it away too
        var after = await RoomService.GetPlacesAsync();
        Guid? made = after.RoomOf(id) is { } room && before.Find(room.Id) is null ? room.Id
            : before.Find(id) is null ? id
            : null;
        await MoveToAsync(id);
        if (lastMove is { } move && move.To == id)
            madeForMove = made;
        else if (made is { } unused)
            await RemoveIfEmptyAsync(unused);
    }

    private async Task RemoveIfEmptyAsync(Guid id)
    {
        try
        {
            await RoomService.RemoveAsync(id);
        }
        catch (Exception e) when (e is InvalidOperationException or ArgumentException or UnreadableRecordException)
        {
            // Something stands there now or may, or it is gone already: it stays as it is
        }
    }

    /// <summary>Saves the move at once, as the app's other moves do, with Undo in the message.</summary>
    private async Task MoveToAsync(Guid to)
    {
        if (moving is not { } item || busy)
            return;
        busy = true;
        try
        {
            ClearMoved();
            var move = await Moves.MoveAsync(item.Type, item.Id, to, Labels.For);
            moving = null;
            var places = await RoomService.GetPlacesAsync();
            await LoadAsync();
            if (move is null)
                return;

            var here = places.RoomOf(move.To)?.Id == scene?.RoomId;
            lastMove = move;
            movedToRoom = here ? null : places.RoomOf(move.To)?.Id;
            cameIn = move.CameInside;
            moveMessage = F(Strings.HomeMap.Moved, move.Name, places.NameOf(move.To) ?? "");
            moveError = move.HistoryError;
            // On to where it went, with it picked
            if (here && rows.FirstOrDefault(r => r.Items.Any(i => i.Id == move.Id)) is { } on)
                (spotId, plantId, zoomed) = (on.Id, move.Id, true);
            else
                (spotId, plantId, zoomed) = (null, null, false);
            Said(moveMessage);
        }
        catch (InvalidOperationException e)
        {
            moving = null;
            moveMessage = e.Message;
            Said(moveMessage);
        }
        finally
        {
            busy = false;
        }
    }

    private async Task UndoAsync()
    {
        if (lastMove is not { } move || busy)
            return;
        busy = true;
        try
        {
            var made = madeForMove;
            var back = await Moves.UndoAsync(move);
            ClearMoved();
            if (back && made is { } place)
                await RemoveIfEmptyAsync(place);
            await LoadAsync();
            if (back && rows.FirstOrDefault(r => r.Items.Any(i => i.Id == move.Id)) is { } on)
                (spotId, plantId, zoomed) = (on.Id, move.Id, true);
            Said(F(back ? Strings.HomeMap.MovedBack : Strings.HomeMap.MovedAgain, move.Name));
        }
        finally
        {
            busy = false;
        }
    }

    // Answering takes Undo away, since undoing would leave the answer behind
    private async Task QuarantineMovedAsync()
    {
        if (lastMove is not { } move || busy)
            return;
        busy = true;
        try
        {
            if (await PlantRepository.GetAsync(move.Id) is { IsDeleted: false } plant && !plant.InQuarantine)
                await PlantService.SetQuarantineAsync(plant, Time.Today(), Labels.For, (await Settings.GetAsync()).QuarantineDays);
            ClearMoved();
            Said(F(Strings.Plants.ListPutInQuarantineDone, Labels.Plants(1)));
            await LoadAsync();
        }
        finally
        {
            busy = false;
        }
    }

    private async Task CheckedMovedAsync()
    {
        if (lastMove is not { } move || busy)
            return;
        busy = true;
        try
        {
            if (await PlantRepository.GetAsync(move.Id) is { IsDeleted: false } plant)
                await PestTreatments.SaveAsync(PestService.StartPlantCheck(plant, Time.Today()));
            ClearMoved();
            Said(F(Strings.Plants.ListCheckedForPests, Labels.Plants(1)));
        }
        finally
        {
            busy = false;
        }
    }

    private void NotNow() => cameIn = false;

    // The message is read out, and the keyboard goes on from it
    private void Said(string text)
    {
        moveMessage = text;
        focusMessage = true;
        Announcer.Say(text);
    }

    private void ClearMoved()
    {
        (lastMove, moveMessage, moveError, movedToRoom, cameIn, madeForMove) = (null, null, null, null, false, null);
    }

    private string ShowItThereHref(PlaceMove move) =>
        $"rooms/{movedToRoom}/map?{(move.Type == SubjectType.Propagation ? "propagation" : "plant")}={move.Id}";

    // --- Going round ---

    /// <summary>Only for someone who can log, never in a room left behind, and only with something to go round.</summary>
    private bool CanGoRound => Access.CanLog && data?.Room.LeftOn is null && rows.Any(r => r.Items.Count > 0);

    private string RoundFrom(SceneSpot row) => $"round/{scene!.RoomId}?start={row.Id}&from=map";
}
