using System.Text.Json.Serialization;
using Strings = Stikling.Core.Resources;

using Stikling.Core.Models.Json;

namespace Stikling.Core.Models;

/// <summary>Something done to a plant. Stored as text like the other enums.</summary>
[JsonConverter(typeof(JsonStringEnumConverter<CareKind>))]
public enum CareKind
{
    Watered,
    Fertilised,

    /// <summary>Semi-hydro: the reservoir was filled back up.</summary>
    ToppedUp,

    /// <summary>Semi-hydro: rinsed through to wash out built-up salts.</summary>
    Flushed,

    Repotted,
    Pruned,
    Rotated,
    LeavesCleaned,
    Harvested,

    /// <summary>A reading off the moisture meter, 0 to 10.</summary>
    MoistureReading
}

/// <summary>
/// One entry in a plant's care log: watered, fertilised, repotted and so on. Kept separate
/// from the timeline so "last watered" is a lookup rather than a search through history text.
/// </summary>
public sealed class CareLog : Entity, IHasCreatedBy
{
    /// <summary>
    /// Who added it, when they were signed in. Null when nobody was, and on everything from before this was
    /// kept. A helper can only change what they added themselves.
    /// </summary>
    public Guid? CreatedBy { get; set; }

    public Guid PlantId { get; set; }

    /// <summary>The day it was done, which can be earlier than when it was written down.</summary>
    public DateOnly OccurredOn { get; set; }

    public CareKind Kind { get; set; }

    /// <summary>The moisture meter reading, 0 to 10. Only on <see cref="CareKind.MoistureReading"/>.</summary>
    public int? Moisture { get; set; }

    /// <summary>
    /// What went in the water, in the order it went in. Only on the kinds that take a product,
    /// and each one is a copy of the product as it was that day.
    /// </summary>
    public List<ProductDose> Products { get; set; } = [];

    /// <summary>The saved feed the products came from, for finding the plants that had it.</summary>
    public Guid? FeedId { get; set; }

    /// <summary>The feed's name as it was that day, so renaming or deleting it leaves the entry alone.</summary>
    public string? FeedName { get; set; }

    /// <summary>How much water the products went into. The whole batch, when one was mixed for several plants.</summary>
    public decimal? WaterLitres { get; set; }

    /// <summary>The electrical conductivity of the water in mS/cm, from a meter. Only on the kinds that take a product.</summary>
    public decimal? Ec { get; set; }

    /// <summary>The pH of the water, 0 to 14, from a meter. Only on the kinds that take a product.</summary>
    public decimal? Ph { get; set; }

    /// <summary>
    /// The own kind of care this entry is, when it is one. <see cref="Kind"/> is then what the kind
    /// counts as: Watered, Fertilised, or Rotated for neither. These are top-level fields so an
    /// older version that saves the record keeps them.
    /// </summary>
    public Guid? OwnKindId { get; set; }

    /// <summary>The own kind's name as it was that day, so removing the kind leaves the entry readable.</summary>
    public string? OwnKindName { get; set; }

    /// <summary>
    /// How full the reservoir was, 0 to 100. Only on a reservoir reading, which is an entry with
    /// <see cref="OwnKindId"/> set to <see cref="CareKinds.ReservoirReadingId"/>. A top-level field
    /// so an older version that saves the record keeps it.
    /// </summary>
    public int? ReservoirLevel { get; set; }

    /// <summary>How much was harvested, in <see cref="HarvestUnit"/>. Grams are always stored as grams. Only on <see cref="CareKind.Harvested"/>.</summary>
    public decimal? HarvestAmount { get; set; }

    /// <summary>What <see cref="HarvestAmount"/> is counted in. Set whenever there is an amount.</summary>
    [JsonConverter(typeof(TolerantNullableEnumConverter<HarvestUnit>))]
    public HarvestUnit? HarvestUnit { get; set; }

    public string? Notes { get; set; }

    /// <summary>
    /// When the outer pot was emptied after this watering, ticked on Today. Null until then, and
    /// for entries saved before this existed.
    /// </summary>
    public DateTimeOffset? OuterPotEmptiedAt { get; set; }

    public CareLog Copy()
    {
        var copy = (CareLog)MemberwiseClone();
        copy.Products = [.. Products.Select(p => p.Copy())];
        return copy;
    }

    public IReadOnlyList<string> Validate(DateOnly today)
    {
        var errors = new List<string>();

        if (PlantId == Guid.Empty)
            errors.Add(Strings.Care.LogNeedsPlant);

        if (OccurredOn > today)
            errors.Add(Strings.Care.LogFuture);

        if (OwnKindId is not null)
        {
            if (string.IsNullOrWhiteSpace(OwnKindName))
                errors.Add(Strings.Care.LogOwnKindNeedsName);
            if (Kind is not (CareKind.Rotated or CareKind.Watered or CareKind.Fertilised))
                errors.Add(Strings.Care.LogOwnKindCountsAs);
        }

        if (CareKinds.IsReservoirReading(this))
        {
            if (ReservoirLevel is null)
                errors.Add(Strings.Care.LogReservoirNeedsLevel);
            else if (ReservoirLevel is < 0 or > 100)
                errors.Add(Strings.Care.LogReservoirRange);
        }
        else if (ReservoirLevel is not null)
        {
            errors.Add(Strings.Care.LogOnlyReservoirHasLevel);
        }

        if (Kind == CareKind.MoistureReading)
        {
            if (Moisture is null)
                errors.Add(Strings.Care.LogReadingNeedsNumber);
            else if (Moisture is < 0 or > 10)
                errors.Add(Strings.Care.LogReadingRange);
        }
        else if (Moisture is not null)
        {
            errors.Add(Strings.Care.LogOnlyReadingHasNumber);
        }

        if (HarvestAmount is not null || HarvestUnit is not null)
        {
            if (Kind != CareKind.Harvested || OwnKindId is not null)
                errors.Add(Strings.Weighing.ErrOnlyHarvestHasAmount);
            else if (HarvestAmount is null)
                errors.Add(Strings.Weighing.ErrHarvestNeedsAmount);
            else if (HarvestAmount <= 0)
                errors.Add(Strings.Weighing.ErrHarvestAmount);
            else if (HarvestUnit is null)
                errors.Add(Strings.Weighing.ErrHarvestNeedsUnit);
        }

        if (Products.Count > 0 && !CareKinds.TakesProducts(Kind))
            errors.Add(Strings.Care.LogOnlyFeedingHasProduct);

        if ((FeedName is not null || WaterLitres is not null) && !CareKinds.TakesProducts(Kind))
            errors.Add(Strings.Care.LogOnlyFeedingHasFeed);

        if ((Ec is not null || Ph is not null) && !CareKinds.TakesProducts(Kind))
            errors.Add(Strings.Care.LogOnlyFeedingHasEcPh);

        if (Ec is < 0 or > 20)
            errors.Add(Strings.Care.LogEcRange);

        if (Ph is < 0 or > 14)
            errors.Add(Strings.Care.LogPhRange);

        if (WaterLitres <= 0)
            errors.Add(Strings.Care.LogWaterAmount);

        if (Products.Any(p => string.IsNullOrWhiteSpace(p.Name)))
            errors.Add(Strings.Care.LogProductNeedsName);

        if (Products.Any(p => p.Amount < 0))
            errors.Add(Strings.Care.LogDoseNegative);

        if (Products.Any(p => p.Per <= 0))
            errors.Add(Doses.NoWater);

        return errors;
    }
}

/// <summary>Which kinds of care are worth a line in the plant's history.</summary>
public static class CareKinds
{
    /// <summary>
    /// The fixed id of the own kind a reservoir reading carries. No <see cref="OwnCareKind"/> record
    /// is behind it, so it is never listed as a kind of your own, and an older version shows the
    /// reading as an entry of the name stored on it.
    /// </summary>
    public static readonly Guid ReservoirReadingId = new("3271b0ba-716f-4e1d-9872-565911c5d149");

    /// <summary>Whether the entry is a note of how full the reservoir was. It counts as neither watering nor feeding.</summary>
    public static bool IsReservoirReading(CareLog entry) => entry.OwnKindId == ReservoirReadingId;

    /// <summary>
    /// Repotting, flushing and pruning change the plant enough to belong in its story. Watering
    /// and the rest would bury the photos and notes within a month, so they stay in the care log.
    /// </summary>
    public static bool IsNotable(CareKind kind) =>
        kind is CareKind.Repotted or CareKind.Flushed or CareKind.Pruned;

    /// <summary>
    /// Fertilising, and topping up a semi-hydro reservoir, which is usually done with the
    /// fertilised water rather than plain.
    /// </summary>
    public static bool TakesProducts(CareKind kind) =>
        kind is CareKind.Fertilised or CareKind.ToppedUp;
}
