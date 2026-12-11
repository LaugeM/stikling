using Stikling.Core.Models;
using Stikling.Core.Pots;

namespace Stikling.Core.Rooms;

/// <summary>How a thing on the map is drawn.</summary>
public enum MapShape { Plant, Glass, Box, Pot }

/// <summary>A plant or a propagation on the map of a room.</summary>
/// <param name="Subject">The <see cref="Plant"/> or <see cref="Propagation"/>.</param>
public sealed record MapItem(Entity Subject, MapShape Shape)
{
    public Guid Id => Subject.Id;

    /// <summary>Where it stands.</summary>
    public Guid? PlaceId => Subject switch
    {
        Plant plant => plant.PlaceId,
        Propagation propagation => propagation.PlaceId,
        _ => null
    };

    /// <summary>What it is called where plants and cuttings are listed together.</summary>
    public string Name => Subject switch
    {
        Plant plant => plant.DisplayName,
        Propagation propagation => propagation.ListName,
        _ => ""
    };

    public SubjectType Type => Subject is Plant ? SubjectType.Plant : SubjectType.Propagation;

    public Plant? Plant => Subject as Plant;

    public Propagation? Propagation => Subject as Propagation;

    public static MapItem Of(Plant plant) => new(plant, MapShape.Plant);

    public static MapItem Of(Propagation propagation, ContainerList containers) =>
        new(propagation, MapShapes.Of(propagation, containers));
}

/// <summary>How a cutting is drawn on the map, from what it stands in and how it grows.</summary>
public static class MapShapes
{
    private static readonly string[] BoxWords =
    [
        "box", "boxes", "boks", "kasse", "propagator", "dome", "kuppel", "tray", "bakke",
        "terrarium", "greenhouse", "drivhus", "cloche", "bag", "pose", "tub", "bøtte"
    ];

    private static readonly string[] GlassWords =
    [
        "glass", "glas", "jar", "jars", "vase", "bottle", "flaske", "tube", "beaker"
    ];

    /// <summary>
    /// First match wins: the container's name, then its material, then its medium and rooting aids.
    /// Anything else is a pot.
    /// </summary>
    public static MapShape Of(Propagation propagation, ContainerList containers)
    {
        var container = containers.For(propagation.ContainerPotId, propagation.Container);
        var text = container?.Name ?? propagation.Container;
        if (!string.IsNullOrWhiteSpace(text) && ShapeFromWords(text) is { } fromName)
            return fromName;

        if (container is { Material: PotMaterial.Glass })
            return MapShape.Glass;

        return propagation.Medium switch
        {
            GrowingMedium.Water => MapShape.Glass,
            GrowingMedium.CormRiser => MapShape.Box,
            _ when propagation.RootingAids.Contains(RootingAid.HumidityDome) => MapShape.Box,
            _ => MapShape.Pot
        };
    }

    // The last word in the text that matches one of the lists wins, so "Glass box" is a box and
    // "Glass jar" is glass. A word matches when it is, or ends with, one of the words.
    private static MapShape? ShapeFromWords(string text)
    {
        MapShape? found = null;
        var start = -1;
        for (var i = 0; i <= text.Length; i++)
        {
            if (i < text.Length && char.IsLetter(text[i]))
            {
                if (start < 0)
                    start = i;
            }
            else if (start >= 0)
            {
                found = Match(text[start..i].ToLowerInvariant()) ?? found;
                start = -1;
            }
        }
        return found;

        static MapShape? Match(string word) =>
            BoxWords.Any(w => word.EndsWith(w, StringComparison.Ordinal)) ? MapShape.Box
            : GlassWords.Any(w => word.EndsWith(w, StringComparison.Ordinal)) ? MapShape.Glass
            : null;
    }
}
