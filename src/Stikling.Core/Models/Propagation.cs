using System.Text.Json.Serialization;
using Stikling.Core.Text;
using Strings = Stikling.Core.Resources;
using static Stikling.Core.Text.Format;

using Stikling.Core.Models.Json;

namespace Stikling.Core.Models;

/// <summary>
/// Cuttings, corms, seeds and so on that are on their way to becoming plants. One propagation
/// can hold several units (a batch, e.g. "3 corms in LECA") that are potted up or fail one by one.
/// </summary>
public sealed class Propagation : Entity
{
    /// <summary>Your own label, e.g. "Corm test: perlite".</summary>
    public string? Nickname { get; set; }

    /// <summary>
    /// Its code, like "117a" for a cutting from plant 117. Null when it has none. Plants potted up
    /// from it keep it. See <see cref="Plants.CollectionNumbers"/>.
    /// </summary>
    public string? CollectionNumber { get; set; }

    public string? Genus { get; set; }
    public string? Species { get; set; }
    public string? Cultivar { get; set; }

    /// <summary>How sure the name is: cf., aff., sp. or lost. Null when it is sure.</summary>
    [JsonConverter(typeof(TolerantNullableEnumConverter<NameQualifier>))]
    public NameQualifier? NameQualifier { get; set; }

    /// <summary>A locality or collector code that goes with the name, like "Sumatra EPC 123".</summary>
    public string? NameNote { get; set; }

    /// <summary>The species that counts: none while sp. or a lost name hides it. The stored value stays.</summary>
    [JsonIgnore]
    public string? KnownSpecies => PlantNames.SpeciesToLookUp(Species, NameQualifier);

    /// <summary>The plant it was taken from. Empty for e.g. bought seeds.</summary>
    public Guid? ParentPlantId { get; set; }

    /// <summary>
    /// The seed lot it was sown from. The pod parent is also the <see cref="ParentPlantId"/> when it is a
    /// plant in the app, so everything that follows one parent works as before; the other parent is found
    /// through the lot and its cross. Null for every other propagation.
    /// </summary>
    public Guid? SeedLotId { get; set; }

    /// <summary>The parent is a guess, so the page says "Probably from" and the family tree draws the line dotted. False on every older record.</summary>
    public bool ParentIsGuess { get; set; }

    /// <summary>Where it came from when there's no parent plant, e.g. "Seeds from the garden centre".</summary>
    public string? Source { get; set; }

    /// <summary>The seller it came from, with the name kept in <see cref="Source"/> too. See <see cref="Plant.SellerId"/>.</summary>
    public Guid? SellerId { get; set; }

    /// <summary>How it was when it arrived. Null when not said.</summary>
    [JsonConverter(typeof(TolerantNullableEnumConverter<ArrivalRating>))]
    public ArrivalRating? ArrivedIn { get; set; }

    /// <summary>
    /// Whether to keep it or pass on it, from looking at a seedling or a cutting. Null when no choice
    /// is made, and on every older record. An older version of the app ignores it.
    /// </summary>
    [JsonConverter(typeof(TolerantNullableEnumConverter<KeepVerdict>))]
    public KeepVerdict? Verdict { get; set; }

    /// <summary>Why, in a few words ("dark new leaves"). Null when blank. At most 200 characters. Older versions ignore it.</summary>
    public string? VerdictReason { get; set; }

    /// <summary>A rating from 1 to 5. Null for none. Older versions ignore it.</summary>
    public int? VerdictRating { get; set; }

    /// <summary>What was wrong when it arrived.</summary>
    [JsonConverter(typeof(TolerantEnumListConverter<ArrivalProblem>))]
    public List<ArrivalProblem> ArrivalProblems { get; set; } = [];

    public string? ArrivalNote { get; set; }

    public PropagationType Type { get; set; } = PropagationType.Cutting;
    public GrowingMedium Medium { get; set; } = GrowingMedium.Water;

    /// <summary>The soil mix it is in, when the medium is soil and it is one you have saved.</summary>
    public Guid? SoilMixId { get; set; }

    /// <summary>The batch of that mix it is in, when one was picked.</summary>
    public Guid? SoilBatchId { get; set; }

    /// <summary>Free text for the setup, e.g. "Humidity box" or "Glass jar".</summary>
    public string? Container { get; set; }

    /// <summary>
    /// The container it's in, from the pot library. <see cref="Container"/> keeps the name as text
    /// beside it so older versions, the CSV and the timeline still show it. Null for none, or for
    /// an old propagation not yet linked.
    /// </summary>
    public Guid? ContainerPotId { get; set; }

    /// <summary>The room or spot it stands in. See <see cref="Place"/>.</summary>
    public Guid? PlaceId { get; set; }

    /// <summary>
    /// Groups propagations started together so they can be compared, e.g. "Alocasia corm test"
    /// for the same corms in LECA, perlite, sphagnum and on a riser.
    /// </summary>
    public string? Experiment { get; set; }

    public DateOnly StartedOn { get; set; }

    /// <summary>The day it first reached Rooted, kept so batches can be compared.</summary>
    public DateOnly? RootedOn { get; set; }

    /// <summary>The day the last unit was potted up or failed, so the propagation became Done or Failed. Null while it is going.</summary>
    public DateOnly? FinishedOn { get; set; }

    /// <summary>The day the first root showed on any unit in the batch.</summary>
    public DateOnly? FirstRootOn { get; set; }

    /// <summary>The day the first new leaf showed on any unit in the batch.</summary>
    public DateOnly? FirstLeafOn { get; set; }

    /// <summary>How many of the seeds have come up so far. Only for seeds, where <see cref="InitialCount"/> is the number sown and <see cref="StartedOn"/> the sowing day.</summary>
    public int? SeedsGerminated { get; set; }

    /// <summary>The day the first seed came up.</summary>
    public DateOnly? FirstGerminatedOn { get; set; }

    /// <summary>The size of the corm when it was started, in millimetres, measured across. Only for corms.</summary>
    public decimal? CormSizeMm { get; set; }

    /// <summary>What was used to help it root, e.g. cinnamon on the cut or a dome for humidity.</summary>
    public List<RootingAid> RootingAids { get; set; } = [];

    /// <summary>How many hours the cut end dried before it went in. Null when it went straight in.</summary>
    public int? DriedForHours { get; set; }

    /// <summary>
    /// Remind to change the water every this many days, 1 to 60. Null for no reminder. Only counts in
    /// a medium that takes a water change, and is left as it is when the medium is something else.
    /// </summary>
    public int? WaterChangeDays { get; set; }

    public const int MaxWaterChangeDays = 60;

    /// <summary>How many units the batch started with.</summary>
    public int InitialCount { get; set; } = 1;

    public int PottedUpCount { get; set; }
    public int FailedCount { get; set; }

    /// <summary>Units given away to someone else before or without being potted up. Records from before read as 0.</summary>
    public int GivenAwayCount { get; set; }

    /// <summary>Units moved out of this batch into propagations of their own. Records from before read as 0.</summary>
    public int SplitOffCount { get; set; }

    /// <summary>On a propagation that was split off from a batch: that batch. Null for every other one.</summary>
    public Guid? SplitFromId { get; set; }

    public PropagationStage Stage { get; set; } = PropagationStage.Started;

    public string? Notes { get; set; }

    /// <summary>Short texts for what it shows, like "dark new leaves". See <see cref="Plants.Traits"/>.</summary>
    public List<string> Traits { get; set; } = [];

    /// <summary>A note for whoever looks after it while you are away. Not shared. Older propagations read as null.</summary>
    public string? SitterNote { get; set; }

    public Guid? CoverPhotoId { get; set; }

    /// <summary>Kept off the public collection page. Everything shows on it unless this is set, and it never stands for anything else.</summary>
    public bool HiddenFromPublicPage { get; set; }

    /// <summary>
    /// The day it went dormant, e.g. a corm sitting still for the winter. Null while it's
    /// growing. A dormant propagation doesn't come up on Today to be checked on.
    /// </summary>
    public DateOnly? DormantSince { get; set; }

    [JsonIgnore]
    public bool IsDormant => DormantSince is not null;

    /// <summary>Something it needs doing, which keeps it on Today until cleared. Null when nothing is.</summary>
    public Attention? Attention { get; set; }

    /// <summary>
    /// When the flag starts to show on Today, if it was set for later. Only counts while it was set
    /// for the current flag. At the top of the record, so an older version saving it keeps it.
    /// </summary>
    public AttentionLater? AttentionLater { get; set; }

    /// <summary>
    /// How many of its units are offered for swap. Null or 0 when none is. What shows is never more
    /// than what is left, see <see cref="SpareAvailable"/>.
    /// </summary>
    public int? SpareCount { get; set; }

    /// <summary>Units offered for swap that are still here: nothing once it is finished, and never more than what is left.</summary>
    [JsonIgnore]
    public int SpareAvailable =>
        IsDeleted || !IsActive || SpareCount is not > 0 ? 0 : Math.Min(SpareCount.Value, Math.Max(0, RemainingCount));

    /// <summary>Share of the sown seeds that came up. Null unless it's seeds with a count of how many came up.</summary>
    [JsonIgnore]
    public double? GerminationRate =>
        Type == PropagationType.Seed && SeedsGerminated is { } up && InitialCount > 0 ? up / (double)InitialCount : null;

    /// <summary>Units still in the propagation (not potted up, given away or failed).</summary>
    [JsonIgnore]
    public int RemainingCount => InitialCount - PottedUpCount - FailedCount - GivenAwayCount - SplitOffCount;

    /// <summary>
    /// The units that were this batch's own: the start count without the ones split off, since those are
    /// neither a success nor a failure of this batch. What "x of y" and success rates divide by.
    /// </summary>
    [JsonIgnore]
    public int StartedCount => InitialCount - SplitOffCount;

    /// <summary>Still in progress (not done and not failed).</summary>
    [JsonIgnore]
    public bool IsActive => Stage is not (PropagationStage.Done or PropagationStage.Failed);

    [JsonIgnore]
    public string? BotanicalName => PlantNames.Botanical(Genus, Species, Cultivar, NameQualifier, NameNote);

    [JsonIgnore]
    public string DisplayName =>
        !string.IsNullOrWhiteSpace(Nickname) ? Nickname.Trim() : BotanicalName ?? (NameQualifier == Models.NameQualifier.Unknown ? Strings.Propagations.NameUnknown : Strings.Propagations.UnnamedPropagation);

    /// <summary>
    /// The name where plants and propagations are listed together, so a propagation isn't
    /// mistaken for its parent: "Cutting of Monstera deliciosa". A nickname is used as it is.
    /// </summary>
    [JsonIgnore]
    public string ListName
    {
        get
        {
            if (!string.IsNullOrWhiteSpace(Nickname))
                return Nickname.Trim();

            if (BotanicalName is { } botanical)
            {
                var of = Type switch
                {
                    PropagationType.Cutting => Strings.Propagations.ListOfCutting,
                    PropagationType.Corm => Strings.Propagations.ListOfCorm,
                    PropagationType.Offset => Strings.Propagations.ListOfOffset,
                    PropagationType.Seed => Strings.Propagations.ListOfSeed,
                    PropagationType.Division => Strings.Propagations.ListOfDivision,
                    PropagationType.AirLayer => Strings.Propagations.ListOfAirLayer,
                    PropagationType.Leaf => Strings.Propagations.ListOfLeaf,
                    _ => Strings.Propagations.ListOfOther
                };
                return F(of, botanical);
            }

            return Type switch
            {
                PropagationType.Cutting => Strings.Propagations.ListUnnamedCutting,
                PropagationType.Corm => Strings.Propagations.ListUnnamedCorm,
                PropagationType.Offset => Strings.Propagations.ListUnnamedOffset,
                PropagationType.Seed => Strings.Propagations.ListUnnamedSeed,
                PropagationType.Division => Strings.Propagations.ListUnnamedDivision,
                PropagationType.AirLayer => Strings.Propagations.ListUnnamedAirLayer,
                PropagationType.Leaf => Strings.Propagations.ListUnnamedLeaf,
                _ => Strings.Propagations.ListUnnamedOther
            };
        }
    }

    /// <summary>How long it took to root, or null while it hasn't.</summary>
    [JsonIgnore]
    public int? DaysToRoot =>
        RootedOn is { } rooted ? Math.Max(0, rooted.DayNumber - StartedOn.DayNumber) : null;

    /// <summary>Days from the start to the first root, or null while none has shown.</summary>
    [JsonIgnore]
    public int? DaysToFirstRoot => DaysFromStart(FirstRootOn);

    /// <summary>Days from the start to the first leaf, or null while none has shown.</summary>
    [JsonIgnore]
    public int? DaysToFirstLeaf => DaysFromStart(FirstLeafOn);

    private int? DaysFromStart(DateOnly? date) =>
        date is { } d ? Math.Max(0, d.DayNumber - StartedOn.DayNumber) : null;

    /// <summary>Days dormant, counting the day it went dormant as day 0.</summary>
    public int? DaysDormant(DateOnly today) =>
        DormantSince is { } since ? Math.Max(0, today.DayNumber - since.DayNumber) : null;

    /// <summary>Days since it was started: 0 on the day itself.</summary>
    public int DaysSinceStart(DateOnly today) => Math.Max(0, today.DayNumber - StartedOn.DayNumber);

    /// <summary>
    /// Remembers the day it first reached Rooted. Only Rooted, never Done: a batch can go
    /// straight from Started to potted up, and a guessed date would spoil the comparison.
    /// </summary>
    public void NoteRooted(DateOnly today)
    {
        if (Stage == PropagationStage.Rooted && RootedOn is null)
            RootedOn = today;
    }

    /// <summary>
    /// A root showing means it's rooting, so a first root date on one still at Started moves it
    /// on. A stage picked in a form never fills in the date, since it may have been rooting for a
    /// while before it was written down. See <see cref="NoteFirstSign"/> for the one that does.
    /// </summary>
    public void NoteFirstRoot()
    {
        if (FirstRootOn is not null && Stage == PropagationStage.Started)
            Stage = PropagationStage.Rooting;
    }

    /// <summary>
    /// Moving it to Rooting on its page means a root, or for seeds the first seedling, was just
    /// seen, so that day is kept as the first one unless it already has a date.
    /// </summary>
    public void NoteFirstSign(DateOnly on)
    {
        if (Stage != PropagationStage.Rooting)
            return;
        if (Type == PropagationType.Seed)
            FirstGerminatedOn ??= on;
        else
            FirstRootOn ??= on;
    }

    /// <summary>Sets a milestone to the given day. Only on one still going.</summary>
    public void RecordMilestone(Milestone milestone, DateOnly on)
    {
        if (!IsActive)
            throw new InvalidOperationException(Strings.Propagations.ErrFinished);
        if (milestone == Milestone.FirstRoot)
            FirstRootOn = on;
        else
            FirstLeafOn = on;
        NoteFirstRoot();
    }

    /// <summary>Soil, bark, LECA and PON are mediums plants live in. The rest (water, perlite and so on) are for rooting.</summary>
    public static bool IsPlantMedium(GrowingMedium medium) =>
        medium is GrowingMedium.Soil or GrowingMedium.OrchidBark or GrowingMedium.Leca or GrowingMedium.Pon;

    /// <summary>
    /// True when it is already in a medium plants live in, like a rooted pup in soil. It can become
    /// a plant as it is, without being potted up into something else.
    /// </summary>
    public bool InPlantMedium => IsPlantMedium(Medium);

    /// <summary>A mix only makes sense in soil, so moving to another medium lets go of it.</summary>
    public void ClearMixUnlessSoil()
    {
        if (Medium != GrowingMedium.Soil)
        {
            SoilMixId = null;
            SoilBatchId = null;
        }
    }

    public Propagation Copy()
    {
        var copy = (Propagation)MemberwiseClone();
        copy.RootingAids = [.. RootingAids];
        copy.ArrivalProblems = [.. ArrivalProblems];
        copy.Traits = [.. Traits];
        return copy;
    }

    /// <summary>Moves between Started, Rooting and Rooted. Done and Failed follow from the counts.</summary>
    public void SetStage(PropagationStage stage)
    {
        if (!IsActive)
            throw new InvalidOperationException(Strings.Propagations.ErrFinished);
        if (stage is PropagationStage.Done or PropagationStage.Failed)
            throw new ArgumentException("Done and Failed are set by potting up or marking units as failed.", nameof(stage));
        Stage = stage;
    }

    /// <summary>Records that <paramref name="count"/> units became plants on <paramref name="on"/>.</summary>
    public void RecordPottedUp(int count, DateOnly on)
    {
        CheckCount(count);
        PottedUpCount += count;
        SyncStageWithCounts(on);
    }

    /// <summary>Records that <paramref name="count"/> units didn't make it on <paramref name="on"/>.</summary>
    public void RecordFailed(int count, DateOnly on)
    {
        CheckCount(count);
        FailedCount += count;
        SyncStageWithCounts(on);
    }

    /// <summary>Records that <paramref name="count"/> units were given away on <paramref name="on"/>.</summary>
    public void RecordGivenAway(int count, DateOnly on)
    {
        CheckCount(count);
        GivenAwayCount += count;
        // What was given away was the spare ones first, in the same save
        if (SpareCount is > 0)
            SpareCount = Math.Max(0, SpareCount.Value - count);
        SyncStageWithCounts(on);
    }

    /// <summary>True when this many can be potted up, given away or marked failed: at least one, and no more than are left.</summary>
    public bool CanTake(int count) => count >= 1 && count <= RemainingCount;

    private void CheckCount(int count)
    {
        if (!IsActive)
            throw new InvalidOperationException(Strings.Propagations.ErrFinished);
        if (!CanTake(count))
            throw new ArgumentOutOfRangeException(nameof(count), count, F(Strings.Propagations.ErrChooseBetween, RemainingCount));
    }

    /// <summary>
    /// Nothing left: it's done if anything was potted up, otherwise it failed. Units left on a
    /// finished propagation (the count was raised, or a count corrected, when editing) open it
    /// again, at the stage its dates show it had reached. A finished propagation isn't resting any
    /// more, so it stops being dormant, and nothing is left to do for it.
    /// </summary>
    public void SyncStageWithCounts(DateOnly today)
    {
        if (RemainingCount <= 0)
        {
            Stage = PottedUpCount + GivenAwayCount > 0 ? PropagationStage.Done : PropagationStage.Failed;
            FinishedOn ??= today;
            DormantSince = null;
            Attention = null;
            AttentionLater = null;
        }
        else if (!IsActive)
        {
            Stage = RootedOn is not null ? PropagationStage.Rooted
                : FirstRootOn is not null || FirstGerminatedOn is not null ? PropagationStage.Rooting
                : PropagationStage.Started;
            FinishedOn = null;
        }
    }

    public IReadOnlyList<string> Validate(DateOnly today)
    {
        var errors = new List<string>();
        if (string.IsNullOrWhiteSpace(Nickname) && string.IsNullOrWhiteSpace(Genus) && NameQualifier != Models.NameQualifier.Unknown)
            errors.Add(Strings.Propagations.ErrNeedName);
        errors.AddRange(PlantNames.QualifierErrors(Genus, Species, NameQualifier));
        if (Plants.CollectionNumbers.Normalize(CollectionNumber) is { } code && !Plants.CollectionNumbers.IsValid(code))
            errors.Add(Plants.CollectionNumbers.NotValidText);
        if (PottedUpCount < 0 || FailedCount < 0 || GivenAwayCount < 0 || SplitOffCount < 0)
            errors.Add(Strings.Propagations.ErrCountsNegative);
        if (InitialCount < 1)
            errors.Add(Strings.Propagations.ErrStartWithOne);
        else if (InitialCount < PottedUpCount + FailedCount + GivenAwayCount + SplitOffCount)
            errors.Add(F(Strings.Propagations.ErrCountLowerThanUsed, PottedUpCount + FailedCount + GivenAwayCount + SplitOffCount));
        if (RootedOn is { } rooted && rooted < StartedOn)
            errors.Add(Strings.Propagations.ErrRootedBeforeStart);
        if (FirstRootOn < StartedOn || FirstLeafOn < StartedOn)
            errors.Add(Strings.Propagations.ErrSignBeforeStart);
        if (FirstRootOn > today || FirstLeafOn > today)
            errors.Add(Strings.Propagations.ErrSignFuture);
        if (SeedsGerminated < 0)
            errors.Add(Strings.Propagations.ErrCameUpNegative);
        else if (SeedsGerminated > InitialCount)
            errors.Add(Strings.Propagations.ErrCameUpMoreThanSown);
        if (FirstGerminatedOn < StartedOn)
            errors.Add(Strings.Propagations.ErrSeedBeforeSown);
        if (FirstGerminatedOn > today)
            errors.Add(Strings.Propagations.ErrSeedFuture);
        if (CormSizeMm is <= 0 or > 200)
            errors.Add(Lengths.IsInches ? Strings.Propagations.ErrCormSize_Inches : Strings.Propagations.ErrCormSize);
        if (DormantSince > today)
            errors.Add(Strings.Propagations.ErrDormantFuture);
        if (SpareCount < 0)
            errors.Add(Strings.Propagations.ErrSwapNegative);
        // Only where the number counts and the form shows it. In another medium it is left as it is.
        if (WaterChangeDays is < 1 or > MaxWaterChangeDays && Propagations.WaterChangeLog.Takes(Medium))
            errors.Add(F(Strings.Propagations.ErrWaterChangeDays, MaxWaterChangeDays));
        return errors;
    }
}

/// <summary>The first signs of growth a propagation is compared on.</summary>
public enum Milestone
{
    FirstRoot,
    FirstLeaf
}
