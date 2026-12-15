using System.Text.Json.Serialization;
using Stikling.Core.Models.Json;
using Strings = Stikling.Core.Resources;

namespace Stikling.Core.Models;

/// <summary>What a promise is of. Stored as text, so a value is never renamed.</summary>
public enum PromiseOf
{
    /// <summary>A whole plant from the collection.</summary>
    Plant,

    /// <summary>Some of the units of a propagation: cuttings, seedlings, offsets.</summary>
    Propagation,

    /// <summary>Some of the seeds in a seed lot.</summary>
    SeedLot,

    /// <summary>Some pollen.</summary>
    Pollen,
}

/// <summary>Where a promise stands. Stored as text, so a value is never renamed.</summary>
public enum PromiseState
{
    /// <summary>Someone asked for it, nothing is held back yet.</summary>
    Asked,

    /// <summary>Held back for them. Reserved cuttings come off what the swap list shows.</summary>
    Reserved,

    /// <summary>It went to them, given or swapped.</summary>
    HandedOver,

    /// <summary>It went to them for the price.</summary>
    Sold,

    /// <summary>Lent out, like seeds, and some are to come back.</summary>
    OwedBack,

    /// <summary>It didn't happen.</summary>
    Dropped,
}

/// <summary>
/// A cutting, a plant, a seed lot or some pollen promised to someone. Each promise is a record of its
/// own, so a second promise never overwrites the first, and two devices promising the same cutting
/// both keep theirs. A promise never changes the counts on what it is of: handing over goes through
/// Gave some away or the plant's status, and the swap list takes reserved units off only the number it
/// shows.
/// </summary>
public sealed class Promise : Entity
{
    public const int MaxToLength = 120;

    /// <summary>
    /// What kind of record <see cref="SubjectId"/> is. Null when a later version wrote a kind this one
    /// doesn't know; such a promise is kept but left out of every list.
    /// </summary>
    [JsonConverter(typeof(TolerantNullableEnumConverter<PromiseOf>))]
    public PromiseOf? Of { get; set; }

    /// <summary>The plant, propagation, seed lot or pollen promised.</summary>
    public Guid SubjectId { get; set; }

    /// <summary>Who it is promised to, in the person's own words: "Anna", "the plant swap in March".</summary>
    public string? To { get; set; }

    /// <summary>How many: cuttings, seeds or portions. Null for a whole plant, or when it wasn't said.</summary>
    public int? Count { get; set; }

    /// <summary>The asking price, as a number with no currency. Null when it is free or a swap.</summary>
    public decimal? Price { get; set; }

    /// <summary>
    /// Null when a later version wrote a state this one doesn't know. Such a promise is kept and shown
    /// as it is, but counts as neither reserved nor done.
    /// </summary>
    [JsonConverter(typeof(TolerantNullableEnumConverter<PromiseState>))]
    public PromiseState? State { get; set; } = PromiseState.Reserved;

    /// <summary>The day it was promised.</summary>
    public DateOnly MadeOn { get; set; }

    /// <summary>The day the state last changed. Null while it has the state it was made with.</summary>
    public DateOnly? StateSince { get; set; }

    public string? Note { get; set; }

    /// <summary>Asked, reserved or owed back: something still to happen.</summary>
    [JsonIgnore]
    public bool IsOpen => !IsDeleted && State is PromiseState.Asked or PromiseState.Reserved or PromiseState.OwedBack;

    /// <summary>Held back for someone, so it comes off what the swap list shows.</summary>
    [JsonIgnore]
    public bool IsReserved => !IsDeleted && State == PromiseState.Reserved;

    public Promise Copy() => (Promise)MemberwiseClone();

    public IReadOnlyList<string> Validate(DateOnly today)
    {
        var errors = new List<string>();
        if (Of is null || SubjectId == Guid.Empty)
            errors.Add(Strings.Promises.ErrNeedsSubject);
        if (string.IsNullOrWhiteSpace(To))
            errors.Add(Strings.Promises.ErrNeedsTo);
        else if (To.Trim().Length > MaxToLength)
            errors.Add(Strings.Promises.ErrToTooLong);
        if (Count is < 1)
            errors.Add(Strings.Promises.ErrCount);
        if (Price is < 0)
            errors.Add(Strings.Promises.ErrPrice);
        if (MadeOn == default)
            errors.Add(Strings.Promises.ErrNeedsDay);
        else if (MadeOn > today)
            errors.Add(Strings.Promises.ErrFuture);
        return errors;
    }
}
