using Stikling.Core.Fields;
using Stikling.Core.Models;
using static Stikling.Core.Text.Format;

namespace Stikling.Core.Plants;

/// <summary>Which plants to show in the list.</summary>
public enum StatusFilter
{
    Active,
    Gone,
    All
}

/// <summary>The order of the plant list.</summary>
public enum PlantSort
{
    Name,
    Newest,
    Room,
    Genus,
    LastActivity
}

/// <summary>A need the plant list can be narrowed by. See <see cref="CareLikes"/>.</summary>
public enum LikesFilter
{
    HighHumidity,
    StaysMoist,
    DriesOut,
    RestsInWinter,
    RestsInSummer,
    DarkerThanItLikes
}

/// <summary>
/// One pick in the Fields filter. A null <paramref name="FieldId"/> is How it was raised, and
/// <paramref name="Value"/> a <see cref="RaisedAs"/> name matched against the effective value. Otherwise
/// it is a field of the person's own and the value is one of its choices. A null value is "Not set".
/// </summary>
public sealed record FieldPick(Guid? FieldId, string? Value);

/// <summary>Search, filter and sort rules for the plant list.</summary>
/// <param name="PlaceIds">The room or spot picked, as every id that counts as being in it
/// (see <see cref="Rooms.Places.IdsIn"/>). A room also shows what's in its spots.</param>
/// <param name="Tags">Picking several tags narrows the list: a plant has to carry all of them.</param>
/// <param name="Quarantine">Only the plants in quarantine.</param>
/// <param name="Dormant">Only the dormant plants.</param>
/// <param name="OnlyIds">Only these plants, like the ones with an open problem. Null for no limit.</param>
/// <param name="Sort">Name sorts A to Z. Room sorts by the room, then the spot, with the plants that
/// have no place last. Genus sorts by genus, with the plants that have none last. Newest and last
/// activity put the most recent first.</param>
/// <param name="PlaceName">The full name of a plant's room or spot, for sorting by room.</param>
/// <param name="LastActivity">When each plant last had something on its timeline, by plant id.
/// A plant with nothing there counts from when it was added.</param>
/// <param name="GoneAs">Under Gone, only the plants that left this way (died, given away or sold). Ignored for the other statuses.</param>
/// <param name="Likes">Only the plants with this need: high humidity, stays moist, dries out, rests in
/// winter or summer, or stands darker than it likes. Null for no limit.</param>
/// <param name="Everyday">The everyday name shown for a plant, like "Snake plant", which the search looks through too.</param>
/// <param name="Picks">Picks on How it was raised and the choice fields. A plant has to match every one.</param>
/// <param name="FieldText">The values of the plant's own text and choice fields, which the search looks through too.</param>
/// <param name="Genus">Only the plants of this genus, ignoring case and spacing.</param>
/// <param name="WithoutGenus">Only the plants with no genus.</param>
/// <param name="FavouritesFirst">Favourites come first. Off for the sorts that show a heading per group, so a
/// favourite stays with the rest of its group. Within a group they still come first.</param>
/// <param name="RoomName">The name of a plant's room alone, with no spot. Rooms are the groups of the Room sort.</param>
/// <param name="UnderGrowLight">Only the plants <paramref name="IsLit"/> says are under a grow light.</param>
/// <param name="LightAt">Only the plants whose light where it stands (<see cref="Plant.Light"/>) is this.</param>
/// <param name="IsLit">Says whether a plant is under a grow light. Without it nothing counts as lit.</param>
/// <param name="CodeIds">Only the plants that share a collector code, see <see cref="LineageOrigins.SharingCode"/>. Null for no limit.</param>
/// <param name="GoodFor">Only the plants whose good months for this kind of care include <paramref name="Month"/>. Null for no limit.</param>
/// <param name="Month">The month the good months are looked at for, 1 to 12. Only matters with <paramref name="GoodFor"/>.</param>
public sealed record PlantFilter(
    string? Search = null,
    StatusFilter Status = StatusFilter.Active,
    IReadOnlySet<Guid>? PlaceIds = null,
    IReadOnlyCollection<string>? Tags = null,
    bool Quarantine = false,
    bool Dormant = false,
    PlantSort Sort = PlantSort.Name,
    Func<Guid?, string?>? PlaceName = null,
    IReadOnlyDictionary<Guid, DateTimeOffset>? LastActivity = null,
    Func<Plant, string?>? Everyday = null,
    PlantStatus? GoneAs = null,
    IReadOnlySet<Guid>? OnlyIds = null,
    LikesFilter? Likes = null,
    Func<Plant, IEnumerable<string>>? FieldText = null,
    IReadOnlyList<FieldPick>? Picks = null,
    string? Genus = null,
    bool WithoutGenus = false,
    bool FavouritesFirst = true,
    Func<Guid?, string?>? RoomName = null,
    bool UnderGrowLight = false,
    LightLevel? LightAt = null,
    Func<Plant, bool>? IsLit = null,
    IReadOnlySet<Guid>? CodeIds = null,
    GoodMonthKind? GoodFor = null,
    int Month = 0)
{
    /// <summary>
    /// How many plants there are under the status picked, before the other filters. A dead or
    /// given-away plant only counts toward the total when the status filter shows it.
    /// </summary>
    public int Total(IEnumerable<Plant> plants) =>
        plants.Count(p => !p.IsDeleted && !p.LivesElsewhere && MatchesStatus(p));

    public IEnumerable<Plant> Apply(IEnumerable<Plant> plants) =>
        Order(plants
            // A plant that lives with someone else isn't in the list at all, not even under Gone or All
            .Where(p => !p.IsDeleted && !p.LivesElsewhere)
            .Where(MatchesStatus)
            .Where(MatchesLocation)
            .Where(p => !Quarantine || p.InQuarantine)
            .Where(p => !Dormant || p.IsDormant)
            .Where(p => !UnderGrowLight || IsLit?.Invoke(p) == true)
            .Where(p => LightAt is null || p.Light == LightAt)
            .Where(p => OnlyIds is null || OnlyIds.Contains(p.Id))
            .Where(p => CodeIds is null || CodeIds.Contains(p.Id))
            .Where(p => GoodFor is null || GoodMonths.Suits(p, GoodFor.Value, Month))
            .Where(MatchesLikes)
            .Where(MatchesPicks)
            .Where(MatchesGenus)
            .Where(p => Tags is null || Tags.All(tag => PlantTags.Has(p, tag)))
            .Where(MatchesSearch));

    // Favourites come first unless the sort groups, and then within each group. Every order falls
    // back on the name, so plants that tie keep a steady place
    private IEnumerable<Plant> Order(IEnumerable<Plant> all)
    {
        var byName = StringComparer.CurrentCultureIgnoreCase;
        // Under Gone with Died picked, the plants group by how they left: died, lost track of, culled, pests
        var groupByReason = Status == StatusFilter.Gone && GoneAs == PlantStatus.Died;
        var plants = FavouritesFirst && !groupByReason ? all.OrderBy(p => !p.Favourite) : all.OrderBy(_ => 0);
        if (groupByReason)
            plants = plants.ThenBy(LeftBecauseRank);
        return Sort switch
        {
            PlantSort.Newest => plants.ThenByDescending(p => p.CreatedAt).ThenBy(p => p.DisplayName, byName),
            PlantSort.Room => plants
                .ThenBy(p => RoomOf(p) is null)
                .ThenBy(RoomOf, byName)
                .ThenBy(p => !p.Favourite)
                .ThenBy(p => PlaceName?.Invoke(p.PlaceId), byName)
                .ThenBy(p => p.DisplayName, byName),
            PlantSort.Genus => plants
                .ThenBy(p => GenusOf(p) is null)
                .ThenBy(GenusOf, byName)
                .ThenBy(p => !p.Favourite)
                .ThenBy(p => p.DisplayName, byName),
            PlantSort.LastActivity => plants
                .ThenByDescending(p => LastActivity is not null && LastActivity.TryGetValue(p.Id, out var at) && at > p.CreatedAt ? at : p.CreatedAt)
                .ThenBy(p => p.DisplayName, byName),
            _ => plants.ThenBy(p => p.DisplayName, byName)
        };
    }

    // The room alone when the page can say it, otherwise the whole place name
    private string? RoomOf(Plant plant) => (RoomName ?? PlaceName)?.Invoke(plant.PlaceId);

    // How it left, for the groups under Gone with Died picked: no reason first, then lost track of, culled, pests
    private static int LeftBecauseRank(Plant plant) => plant.LeftBecause switch
    {
        null => 0,
        Models.LeftBecause.LostTrack => 1,
        Models.LeftBecause.Culled => 2,
        Models.LeftBecause.Pests => 3,
        _ => 0
    };

    private static string? GenusOf(Plant plant) =>
        Clean(plant.Genus);

    private bool MatchesGenus(Plant plant) =>
        WithoutGenus ? GenusOf(plant) is null
        : Genus is null || string.Equals(GenusOf(plant), Genus.Trim(), StringComparison.CurrentCultureIgnoreCase);

    private bool MatchesStatus(Plant plant) => Status switch
    {
        StatusFilter.Active => plant.InCollection,
        StatusFilter.Gone => !plant.InCollection && (GoneAs is null || plant.Status == GoneAs),
        _ => true
    };

    private bool MatchesLikes(Plant plant) => Likes switch
    {
        LikesFilter.HighHumidity => plant.LikesHumidity == HumidityNeed.High,
        LikesFilter.StaysMoist => plant.LikesWater == WaterNeed.EvenlyMoist,
        LikesFilter.DriesOut => plant.LikesWater == WaterNeed.DryOut,
        LikesFilter.RestsInWinter => plant.GrowingSeason == GrowingSeason.Summer,
        LikesFilter.RestsInSummer => plant.GrowingSeason == GrowingSeason.Winter,
        LikesFilter.DarkerThanItLikes => CareLikes.Fit(plant) == LightFit.Darker,
        _ => true
    };

    private bool MatchesPicks(Plant plant) => Picks is null || Picks.All(pick =>
    {
        var have = pick.FieldId is { } id
            ? plant.OwnFields.TryGetValue(id, out var text) && !string.IsNullOrWhiteSpace(text) ? text.Trim() : null
            : plant.Raised?.ToString();
        if (pick.FieldId is not null && pick.Value is not null)
            return have is not null && OwnFieldValues.ContainsPick(have, pick.Value);
        return pick.Value is null
            ? have is null
            : have is not null && string.Equals(have, pick.Value.Trim(), StringComparison.CurrentCultureIgnoreCase);
    });

    private bool MatchesLocation(Plant plant) =>
        PlaceIds is null || plant.PlaceId is { } id && PlaceIds.Contains(id);

    // Every word typed must appear somewhere in the plant's names or tags, so "thai monstera"
    // finds "Monstera deliciosa 'Thai Constellation'"
    private bool MatchesSearch(Plant plant)
    {
        if (string.IsNullOrWhiteSpace(Search))
            return true;

        var haystack = string.Join(' ', [plant.Nickname, plant.Genus, plant.Species, plant.Cultivar, plant.NameNote, plant.BotanicalName, Everyday?.Invoke(plant), .. plant.Tags, .. FieldText?.Invoke(plant) ?? []]);
        return Search
            .Split(' ', StringSplitOptions.RemoveEmptyEntries)
            .All(word => haystack.Contains(word, StringComparison.CurrentCultureIgnoreCase)
                || CollectionNumbers.MatchesSearch(plant.CollectionNumber, word));
    }
}
