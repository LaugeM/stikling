using System.Reflection;
using Stikling.Core.Models;
using Stikling.Core.Timeline;

namespace Stikling.Core.Edits;

/// <summary>
/// The fields that only mean something together, so a form never gets half of them from one device and half from
/// another. A field that isn't here stands on its own.
/// </summary>
public static class RecordGroups
{
    /// <summary>The names of the fields of a kind of record that a form can change.</summary>
    public static IReadOnlyList<string> FieldsOf(Type type) => [.. RecordMerge.FieldsOf(type).Values.Select(p => p.Name)];

    private static readonly Dictionary<Type, string[][]> Groups = new()
    {
        [typeof(Plant)] =
        [
            [nameof(Plant.Genus), nameof(Plant.Species), nameof(Plant.Cultivar), nameof(Plant.NameQualifier), nameof(Plant.NameNote)],
            [nameof(Plant.Source), nameof(Plant.SellerId)],
            [nameof(Plant.ParentPlantId), nameof(Plant.ParentIsGuess)],
            [nameof(Plant.PottedWithPlantId), nameof(Plant.PottedWithSince)],
            [nameof(Plant.LivesElsewhere), nameof(Plant.LivesWith)],
            [nameof(Plant.Verdict), nameof(Plant.VerdictReason), nameof(Plant.VerdictRating)],
            [
                nameof(Plant.Status), nameof(Plant.StatusSince), nameof(Plant.CauseOfDeath), nameof(Plant.LeftBecause), nameof(Plant.GetAgain),
                nameof(Plant.GetAgainWhy), nameof(Plant.LeftTo), nameof(Plant.LeftFor), nameof(Plant.SoldPrice), nameof(Plant.PotsTaken)
            ],
            [nameof(Plant.OuterPotId), nameof(Plant.WaterInOuterPot), nameof(Plant.OuterPotWatering), nameof(Plant.ReservoirFillCm)],
            // A mix belongs to the soil it was picked for
            [nameof(Plant.Medium), nameof(Plant.SoilMixId), nameof(Plant.SoilBatchId)],
            // Only a plant that rests in summer or winter has a way of resting
            [nameof(Plant.GrowingSeason), nameof(Plant.RestHow)],
            [nameof(Plant.WateringFeedId), nameof(Plant.WateringFeedEvery)],
            [nameof(Plant.DryWeightGrams), nameof(Plant.WateredWeightGrams), nameof(Plant.WeighedOn)],
            [nameof(Plant.QuarantinedSince), nameof(Plant.QuarantineDays)],
            [
                nameof(Plant.TransitionSince), nameof(Plant.TransitionTo), nameof(Plant.TransitionCheckWeeks), nameof(Plant.RootsWashedOn),
                nameof(Plant.FirstWaterRootOn), nameof(Plant.FirstNewLeafOn)
            ],
            [nameof(Plant.Attention), nameof(Plant.AttentionLater)]
        ],
        [typeof(Propagation)] =
        [
            [nameof(Propagation.Genus), nameof(Propagation.Species), nameof(Propagation.Cultivar), nameof(Propagation.NameQualifier), nameof(Propagation.NameNote)],
            // A cutting comes from a plant of one's own or from somewhere else, never both
            [nameof(Propagation.ParentPlantId), nameof(Propagation.ParentIsGuess), nameof(Propagation.Source), nameof(Propagation.SellerId)],
            [nameof(Propagation.Container), nameof(Propagation.ContainerPotId)],
            [nameof(Propagation.Medium), nameof(Propagation.SoilMixId), nameof(Propagation.SoilBatchId)],
            // What came up only belongs to seeds, and the size to a corm
            [nameof(Propagation.Type), nameof(Propagation.SeedsGerminated), nameof(Propagation.FirstGerminatedOn), nameof(Propagation.CormSizeMm)],
            [nameof(Propagation.Verdict), nameof(Propagation.VerdictReason), nameof(Propagation.VerdictRating)],
            [nameof(Propagation.Attention), nameof(Propagation.AttentionLater)]
        ],
        [typeof(Wish)] =
        [
            [nameof(Wish.Genus), nameof(Wish.Species), nameof(Wish.Cultivar), nameof(Wish.NameQualifier), nameof(Wish.NameNote)],
            [nameof(Wish.GotOn), nameof(Wish.PlantId), nameof(Wish.PropagationId)]
        ],
        // The names picked in a note belong to its text
        [typeof(EntryDraft)] =
        [
            [nameof(EntryDraft.Text), nameof(EntryDraft.Mentions)]
        ],
        [typeof(Product)] =
        [
            [nameof(Product.DefaultDose), nameof(Product.Unit), nameof(Product.Per), nameof(Product.PerUnit)]
        ],
        // The amounts are counted in the unit
        [typeof(SoilMix)] =
        [
            [nameof(SoilMix.Ingredients), nameof(SoilMix.Unit)]
        ],
        // How long to wait before eating is for what is in it
        [typeof(TreatmentRecipe)] =
        [
            [nameof(TreatmentRecipe.Ingredients), nameof(TreatmentRecipe.DaysBeforeEating)]
        ],
        // The wait before the next round is counted from the last step
        [typeof(TreatmentPlan)] =
        [
            [nameof(TreatmentPlan.Steps), nameof(TreatmentPlan.RepeatAfterDays)]
        ],
        [typeof(CareInterval)] =
        [
            // A feed only belongs to feeding
            [nameof(CareInterval.Kind), nameof(CareInterval.OwnKindId), nameof(CareInterval.FeedId)],
            [nameof(CareInterval.Every), nameof(CareInterval.Unit)],
            [nameof(CareInterval.FromMonth), nameof(CareInterval.ToMonth)],
            // The room, the tag or the plants belong to what it covers
            [nameof(CareInterval.Scope), nameof(CareInterval.OnlySemiHydro), nameof(CareInterval.PlaceId), nameof(CareInterval.Tag), nameof(CareInterval.PlantIds)]
        ],
        [typeof(Cross)] =
        [
            [nameof(Cross.PodParentPlantId), nameof(Cross.PodParentName)],
            // Stored pollen says which plant it came from
            [nameof(Cross.PollenIsStored), nameof(Cross.PollenId), nameof(Cross.PollenParentPlantId), nameof(Cross.PollenParentName)],
            [nameof(Cross.SeedAmount), nameof(Cross.SeedAmountUnit), nameof(Cross.SeedAmountIsAbout)]
        ],
        [typeof(SeedLot)] =
        [
            [nameof(SeedLot.Genus), nameof(SeedLot.Species), nameof(SeedLot.Cultivar)],
            [nameof(SeedLot.Source), nameof(SeedLot.SellerId)],
            [nameof(SeedLot.Amount), nameof(SeedLot.AmountUnit), nameof(SeedLot.AmountIsAbout)]
        ],
        [typeof(Pollen)] =
        [
            // The names are filled in from the plant
            [nameof(Pollen.FromPlantId), nameof(Pollen.FromName), nameof(Pollen.Genus), nameof(Pollen.Species)]
        ],
        [typeof(AwayStretch)] =
        [
            [nameof(AwayStretch.Kind), nameof(AwayStretch.From), nameof(AwayStretch.Until)]
        ],
        [typeof(PestCase)] =
        [
            [nameof(PestCase.Status), nameof(PestCase.ResolvedOn)],
            [nameof(PestCase.Scope), nameof(PestCase.PlaceId), nameof(PestCase.PlantIds)],
            [nameof(PestCase.PlanId), nameof(PestCase.PlanName), nameof(PestCase.PlanSteps), nameof(PestCase.PlanRepeatAfterDays), nameof(PestCase.PlanStartedOn)]
        ],
        // A recipe fills in what was used
        [typeof(PestTreatment)] =
        [
            [
                nameof(PestTreatment.What), nameof(PestTreatment.RecipeId), nameof(PestTreatment.Ingredients), nameof(PestTreatment.Method),
                nameof(PestTreatment.DaysBeforeEating)
            ]
        ],
        [typeof(Order)] =
        [
            [nameof(Order.SellerId), nameof(Order.SellerName)]
        ],
        [typeof(OrderItem)] =
        [
            [nameof(OrderItem.Name), nameof(OrderItem.Genus), nameof(OrderItem.Species), nameof(OrderItem.Cultivar)]
        ],
        // A supply for a product has the product's name
        [typeof(Supply)] =
        [
            [nameof(Supply.Kind), nameof(Supply.ProductId), nameof(Supply.Name)]
        ],
        [typeof(Pot)] =
        [
            [nameof(Pot.Group), nameof(Pot.ForPropagation)]
        ],
        [typeof(PlaceReading)] =
        [
            [nameof(PlaceReading.Day), nameof(PlaceReading.Time)]
        ],
        [typeof(CareLog)] =
        [
            [nameof(CareLog.HarvestAmount), nameof(CareLog.HarvestUnit)]
        ],
        [typeof(Problem)] =
        [
            [
                nameof(Problem.ClosedOn), nameof(Problem.Outcome), nameof(Problem.ClosedTimelineEntryId), nameof(Problem.ReopenedOn),
                nameof(Problem.ReopenedAt)
            ]
        ],
        [typeof(SitterSheet)] =
        [
            [nameof(SitterSheet.UseOwnWords), nameof(SitterSheet.DefaultMethod)]
        ]
    };

    // The day belongs to the status and is filled in by itself when it changes, so the same status set in two places
    // is the same change, and the first day stays
    private static readonly Dictionary<Type, (string Status, string Day)> Days = new()
    {
        [typeof(Plant)] = (nameof(Plant.Status), nameof(Plant.StatusSince))
    };

    /// <summary>The status and its day by the names they are stored under, for a kind of record that has them.</summary>
    internal static (string Status, string Day)? DayOfStatus(Type type, IReadOnlyDictionary<string, PropertyInfo> fields) =>
        Days.TryGetValue(type, out var names)
            ? (fields.First(f => f.Value.Name == names.Status).Key, fields.First(f => f.Value.Name == names.Day).Key)
            : null;

    /// <summary>A flag and when it starts to show, by the names they are stored under, for a kind of record that has them.</summary>
    internal static (string Flag, string Later)? FlagAndLater(Type type, IReadOnlyDictionary<string, PropertyInfo> fields) =>
        type == typeof(Plant) || type == typeof(Propagation)
            ? (fields.First(f => f.Value.Name == nameof(Plant.Attention)).Key, fields.First(f => f.Value.Name == nameof(Plant.AttentionLater)).Key)
            : null;

    /// <summary>Every field of a kind of record in the units it is compared in, by the names they are stored under.</summary>
    internal static IEnumerable<IReadOnlyList<string>> UnitsOf(Type type, IReadOnlyDictionary<string, PropertyInfo> fields)
    {
        var stored = fields.ToDictionary(f => f.Value.Name, f => f.Key);
        var groups = Groups.GetValueOrDefault(type) ?? [];
        var grouped = groups.SelectMany(g => g).ToHashSet();
        return groups.Select(g => (IReadOnlyList<string>)[.. g.Select(name => stored[name])])
            .Concat(stored.Where(f => !grouped.Contains(f.Key)).Select(f => (IReadOnlyList<string>)[f.Value]));
    }
}
