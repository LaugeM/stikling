using System.Globalization;
using Stikling.Core.Examples;
using Stikling.Core.Models;
using Stikling.Core.Rooms;
using Stikling.Core.Timeline;
using Strings = Stikling.Core.Resources;

namespace Stikling.Core.Plants;

/// <summary>What a catalogue is grouped by.</summary>
public enum CatalogueGrouping
{
    Room,
    Genus
}

/// <summary>
/// What someone has picked for a printed catalogue. Nothing here is stored: it lives as long as the page
/// is open. The name always shows.
/// </summary>
public sealed class CatalogueChoices
{
    /// <summary>The room to list, spots in it included. Null for the whole collection.</summary>
    public Guid? RoomId { get; set; }

    public CatalogueGrouping Grouping { get; set; } = CatalogueGrouping.Room;

    public bool ShowPhoto { get; set; } = true;
    public bool ShowNumber { get; set; } = true;
    public bool ShowBotanical { get; set; } = true;
    public bool ShowRoom { get; set; } = true;
    public bool ShowReceived { get; set; } = true;
    public bool ShowPrice { get; set; }
}

/// <summary>One plant in the catalogue.</summary>
/// <param name="Botanical">Genus, species and cultivar, only when the plant has a nickname, since the name is it otherwise.</param>
/// <param name="Place">The room, and the spot when it is in one.</param>
/// <param name="Received">The day it came, as written (a year or a month when that is all that is known).</param>
/// <param name="PhotoId">The cover that shows, or null when there is none.</param>
/// <param name="PhotoAlt">What the photo shows: its description, or the plant's name.</param>
public sealed record CatalogueRow(
    Guid PlantId,
    string? Number,
    string Name,
    string? Botanical,
    string? Place,
    string? Received,
    decimal? Price,
    Guid? PhotoId,
    string PhotoAlt);

/// <summary>A heading and the plants under it.</summary>
/// <param name="PriceTotal">What the plants with a price cost together. Null when none has one.</param>
/// <param name="PricedCount">How many of the rows have a price.</param>
public sealed record CatalogueGroup(string Heading, IReadOnlyList<CatalogueRow> Rows, decimal? PriceTotal, int PricedCount);

/// <summary>The catalogue as it is drawn.</summary>
public sealed record CatalogueView(
    string Title, int Count, IReadOnlyList<CatalogueGroup> Groups, decimal? PriceTotal, int PricedCount);

/// <summary>Works out a printable catalogue of the plants. Saves nothing.</summary>
public static class CatalogueBuilder
{
    /// <param name="photoOf">Finds a photo by id, so its description can be the alt text. Null for a photo that isn't known.</param>
    /// <param name="referenceIds">The photos that are reference photos, which are never shown as a cover.</param>
    public static CatalogueView Build(
        IEnumerable<Plant> plants, Places places, Func<Guid, Photo?> photoOf, IReadOnlySet<Guid> referenceIds, CatalogueChoices choices)
    {
        var scope = choices.RoomId is { } roomId ? places.Find(roomId) : null;
        var inScope = plants
            .Where(p => !p.IsDeleted && p.InCollection && !ExampleFamily.PlantIds.Contains(p.Id))
            .Where(p => choices.RoomId is null || (scope is not null && places.RoomOf(p.PlaceId)?.Id == scope.Id))
            .Select(p => (Plant: p, Row: RowOf(p, places, photoOf, referenceIds)))
            .ToList();

        var text = StringComparer.Create(CultureInfo.CurrentCulture, ignoreCase: true);
        var noGroup = choices.Grouping == CatalogueGrouping.Room ? Strings.Catalogue.NoRoom : Strings.Catalogue.NoGenus;

        var groups = inScope
            .Select(x => (x.Plant, x.Row, Key: GroupKey(x.Plant, places, choices.Grouping)))
            .GroupBy(x => x.Key.Id)
            .Select(g => (Name: g.First().Key.Name, Id: g.Key, Items: g.ToList()))
            .OrderBy(g => g.Name is null)
            .ThenBy(g => g.Name ?? "", text)
            .ThenBy(g => g.Id, StringComparer.Ordinal)
            .Select(g => MakeGroup(g.Name ?? noGroup, g.Items.Select(i => (i.Plant, i.Row)), text))
            .ToList();

        var priced = groups.Sum(g => g.PricedCount);
        return new CatalogueView(
            scope is not null ? scope.Name : Strings.Catalogue.Title,
            inScope.Count,
            groups,
            priced > 0 ? groups.Sum(g => g.PriceTotal ?? 0) : null,
            priced);
    }

    // A group is its room or genus. Plants without one share the group with no name, which comes last.
    private static (string Id, string? Name) GroupKey(Plant plant, Places places, CatalogueGrouping grouping)
    {
        if (grouping == CatalogueGrouping.Room)
            return places.RoomOf(plant.PlaceId) is { } room ? (room.Id.ToString(), room.Name) : ("", null);

        return PlantNames.Genus(plant.Genus) is { } genus ? (genus.ToUpperInvariant(), genus) : ("", null);
    }

    private static CatalogueGroup MakeGroup(string heading, IEnumerable<(Plant Plant, CatalogueRow Row)> items, StringComparer text)
    {
        var rows = items
            .OrderBy(i => CollectionNumbers.SortKey(i.Plant.CollectionNumber), NumberOrder.Instance)
            .ThenBy(i => i.Row.Name, text)
            .ThenBy(i => i.Plant.Id)
            .Select(i => i.Row)
            .ToList();
        var priced = rows.Where(r => r.Price is not null).ToList();
        return new CatalogueGroup(heading, rows, priced.Count > 0 ? priced.Sum(r => r.Price!.Value) : null, priced.Count);
    }

    private static CatalogueRow RowOf(Plant plant, Places places, Func<Guid, Photo?> photoOf, IReadOnlySet<Guid> referenceIds)
    {
        var photoId = PhotoKinds.Shown(plant.CoverPhotoId, referenceIds);
        var description = photoId is { } id ? photoOf(id)?.Description : null;
        return new CatalogueRow(
            plant.Id,
            CollectionNumbers.Normalize(plant.CollectionNumber),
            plant.DisplayName,
            BotanicalOf(plant),
            places.NameOf(plant.PlaceId)?.Replace(" / ", " · "),
            plant.AcquiredOn?.Text(),
            plant.PricePaid,
            photoId,
            string.IsNullOrWhiteSpace(description) ? plant.DisplayName : description.Trim());
    }

    // Under the name, unless it is the name already
    private static string? BotanicalOf(Plant plant) =>
        string.IsNullOrWhiteSpace(plant.Nickname)
            ? null
            : PlantNames.Botanical(plant.Genus, plant.Species, plant.Cultivar, plant.NameQualifier, plant.NameNote);

    // Plants with a number first, in the order the app sorts numbers
    private sealed class NumberOrder : IComparer<IComparable?>
    {
        public static readonly NumberOrder Instance = new();

        public int Compare(IComparable? x, IComparable? y) =>
            (x, y) switch
            {
                (null, null) => 0,
                (null, _) => 1,
                (_, null) => -1,
                _ => x.CompareTo(y)
            };
    }
}
