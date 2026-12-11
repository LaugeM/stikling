using Stikling.Core.Models;
using Stikling.Core.Rooms;
using Stikling.Core.Text;
using static Stikling.Core.Text.Format;
using Strings = Stikling.Web.Resources;

namespace Stikling.Web.Services;

/// <summary>What the drawing of a room is coloured by.</summary>
public enum MapColour
{
    Plants,
    Watered,
    Light,
    Pests
}

/// <summary>
/// How one thing is drawn in a colour: a tone, which is the end of a class name in the drawing's CSS, a mark
/// and a short tag. The drawing doesn't know what any of them means.
/// </summary>
public sealed record MapLook(string? Tone, string? Mark, string? Tag)
{
    public static MapLook None { get; } = new(null, null, null);
}

/// <summary>
/// The tones, marks and tags of everything in a room for one colour. What a colour means is worked out in
/// <see cref="MapWater"/>, <see cref="MapLight"/> and <see cref="MapPests"/>. This only turns it into looks.
/// </summary>
/// <param name="Items">Plants and cuttings, by id.</param>
/// <param name="Spots">Spots, by id. The room's own id is the floor.</param>
public sealed record RoomMapPaint(MapColour Colour, IReadOnlyDictionary<Guid, MapLook> Items, IReadOnlyDictionary<Guid, MapLook> Spots)
{
    /// <summary>The plants' own colours, with nothing on top.</summary>
    public static RoomMapPaint Plain { get; } = new(MapColour.Plants, new Dictionary<Guid, MapLook>(), new Dictionary<Guid, MapLook>());

    public MapLook ItemLook(Guid id) => Items.GetValueOrDefault(id) ?? MapLook.None;

    public MapLook SpotLook(Guid id) => Spots.GetValueOrDefault(id) ?? MapLook.None;

    /// <summary>Leaves by when each was last watered, the same days for every plant, and the days as a tag.</summary>
    public static RoomMapPaint Watered(IReadOnlyDictionary<Guid, LastWatered> watered) => new(
        MapColour.Watered,
        watered.ToDictionary(w => w.Key, w => new MapLook(
            WaterTone(w.Value.Group), null, w.Value.Days is { } days ? F(Strings.HomeMap.DaysTag, days) : null)),
        new Dictionary<Guid, MapLook>());

    /// <summary>Each spot, and the floor, by its own newest light reading, with a lamp over it under a grow light.</summary>
    public static RoomMapPaint Light(IReadOnlyDictionary<Guid, PlaceLight> light) => new(
        MapColour.Light,
        new Dictionary<Guid, MapLook>(),
        light.ToDictionary(l => l.Key, l => new MapLook(
            LightTone(l.Value.Level), l.Value.Lamps.Count > 0 ? "lamp" : null, l.Value.Lux is { } lux ? Climate.Light(lux) : null)));

    /// <summary>Leaves in red where the pest was seen, grey elsewhere, and a ring for those to check.</summary>
    public static RoomMapPaint Pests(PestsInRoom pests) => new(
        MapColour.Pests,
        pests.Items.ToDictionary(p => p.Key, p => PestLook(p.Value.Mark)),
        new Dictionary<Guid, MapLook>());

    public static string WaterTone(WaterGroup group) => group switch
    {
        WaterGroup.Week => "water-1",
        WaterGroup.TwoWeeks => "water-2",
        WaterGroup.Longer => "water-3",
        _ => "water-none"
    };

    public static string LightTone(LightLevel? level) => level switch
    {
        LightLevel.Low => "light-1",
        LightLevel.Medium => "light-2",
        LightLevel.BrightIndirect => "light-3",
        LightLevel.DirectSun => "light-4",
        _ => "light-none"
    };

    public static MapLook PestLook(PestMark mark) => mark switch
    {
        PestMark.Seen => new("pest-found", "bug", null),
        PestMark.ToCheck => new("pest-none", "check", null),
        PestMark.Checked => new("pest-none", "tick", null),
        PestMark.InCase => new("pest-none", "case", null),
        _ => new("pest-none", null, null)
    };

    /// <summary>The colour as it is kept in the address, or null for the plants' own.</summary>
    public static string? QueryOf(MapColour colour) => colour switch
    {
        MapColour.Watered => "watered",
        MapColour.Light => "light",
        MapColour.Pests => "pests",
        _ => null
    };

    public static MapColour FromQuery(string? query) => query switch
    {
        "watered" => MapColour.Watered,
        "light" => MapColour.Light,
        "pests" => MapColour.Pests,
        _ => MapColour.Plants
    };
}
