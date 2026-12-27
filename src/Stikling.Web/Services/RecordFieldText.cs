using System.Collections;
using System.Globalization;
using System.Text.RegularExpressions;
using Stikling.Core.Away;
using Stikling.Core.Care;
using Stikling.Core.Crosses;
using Stikling.Core.Edits;
using Stikling.Core.Leaves;
using Stikling.Core.Measurements;
using Stikling.Core.Models;
using Stikling.Core.Plants;
using Stikling.Core.Problems;
using Stikling.Core.Propagations;
using Stikling.Core.Sharing;
using Stikling.Core.Text;
using Stikling.Core.Timeline;
using Strings = Stikling.Web.Resources;
using static Stikling.Core.Text.Format;

namespace Stikling.Web.Services;

/// <summary>One line of a value: the field's name when there is more than one, and what it holds.</summary>
public sealed record FieldLine(string? Label, string Text);

/// <summary>
/// The fields of a stored record in words, for asking which version of one to keep. A field has the name it
/// has on its form.
/// </summary>
public static partial class RecordFieldText
{
    private static readonly string[] NameFields =
        [nameof(Plant.Genus), nameof(Plant.Species), nameof(Plant.Cultivar), nameof(Plant.NameQualifier), nameof(Plant.NameNote)];

    private static readonly string[] DoseFields =
        [nameof(Product.DefaultDose), nameof(Product.Unit), nameof(Product.Per), nameof(Product.PerUnit)];

    /// <summary>What to call the question: the field's name, or the first one's when several are asked about together.</summary>
    public static string Heading(EditConflict conflict, Entity record, OwnEntry? own = null) =>
        IsBotanicalName(conflict) ? record is Pollen ? Strings.Crosses.PollenWhat : Strings.PlantEdit.LegendName
        : conflict.Key is null ? Label(record, Shown(conflict, record.GetType())[0]) ?? Strings.Shared.NewerOtherField
        : conflict.Fields[0] == nameof(Plant.GoodMonths) ? GoodMonthName(conflict.Key)
        : Enum.TryParse<MeasureKind>(conflict.Key, out var kind) ? MeasureText.KindName(kind)
        : own?.Name ?? Strings.Shared.NewerOtherField;

    /// <summary>What one version has in the fields of a question. More than one line when several fields differ.</summary>
    /// <param name="nameOf">The name of a record another field points at, or null when it isn't here.</param>
    public static IReadOnlyList<FieldLine> Lines(EditConflict conflict, Entity record, Func<Guid, string?> nameOf, OwnEntry? own = null)
    {
        if (IsBotanicalName(conflict))
            return [new(null, BotanicalName(record) ?? Strings.Shared.NewerEmpty)];
        if (record is Product product && conflict.Fields.All(f => DoseFields.Contains(f)) && product.DoseText is { } dose)
            return [new(null, dose)];
        // The names picked in a note are in its text
        if (record is EntryDraft { Text: var text } && conflict.Fields.Contains(nameof(EntryDraft.Mentions)))
            return [new(null, string.IsNullOrWhiteSpace(text) ? Strings.Shared.NewerEmpty : text.Trim())];
        if (record is SoilMix mix && conflict.Fields.Contains(nameof(SoilMix.Ingredients)) && mix.Ingredients.Count > 0)
            return [new(null, mix.Recipe)];

        if (conflict.Fields.Contains(nameof(Cross.SeedAmount)) && record is Cross cross)
            return [new(null, SeedAmounts.Describe(cross) ?? Strings.Shared.NewerEmpty)];
        if (conflict.Fields.Contains(nameof(SeedLot.Amount)) && record is SeedLot lot)
            return [new(null, SeedAmounts.Describe(lot) ?? Strings.Shared.NewerEmpty)];
        if (record is PestCase or CareInterval && conflict.Fields.Contains(nameof(PestCase.Scope)) && Covers(record, nameOf) is { } covers)
            return [new(null, covers)];

        var shown = Shown(conflict, record.GetType());
        List<FieldLine> lines = [.. shown.Select(field =>
        {
            var value = record.GetType().GetProperty(field)?.GetValue(record);
            if (conflict.Key is { } key)
                value = Entry(value, key, own);
            // The room picker has a choice for this, so the question uses its words
            if (value is null && field == nameof(Plant.PlaceId) && record is (Plant or Propagation))
                return new FieldLine(shown.Count > 1 ? Label(record, field)?.TrimEnd('?') : null, Strings.Shared.RoomPickerNoRoom);
            // A question on the form is a name with a colon after it here
            return new FieldLine(shown.Count > 1 ? Label(record, field)?.TrimEnd('?') : null, Value(field, value, nameOf));
        })];
        // A name typed beside the record it belongs to is one thing on the form
        return [.. lines.GroupBy(l => l.Label).SelectMany(same =>
            same.Where(l => l.Text != Strings.Shared.NewerEmpty).DistinctBy(l => l.Text) is var said && said.Any() ? said : same.Take(1))];
    }

    // What a pest case or a care interval covers, in the words of its form
    private static string? Covers(Entity record, Func<Guid, string?> nameOf) => record switch
    {
        PestCase { Scope: PestScope.Everywhere } => Strings.Pests.CaseEditAllPlants,
        PestCase { Scope: PestScope.Room, PlaceId: var room } => Value("", room, nameOf),
        PestCase { Scope: PestScope.PickedPlants, PlantIds: var picked } => Value("", picked, nameOf),
        CareInterval { Scope: CareScope.Everywhere, OnlySemiHydro: true } => Strings.Care.IntervalEditScopeSemiHydro,
        CareInterval { Scope: CareScope.Everywhere } => Strings.Care.IntervalEditScopeAll,
        CareInterval { Scope: CareScope.Room, PlaceId: var room } => Value("", room, nameOf),
        CareInterval { Scope: CareScope.Tag, Tag: var tag } => Value("", tag, nameOf),
        CareInterval { Scope: CareScope.PickedPlants, PlantIds: var picked } => Value("", picked, nameOf),
        _ => null
    };

    // A date the app sets by itself, like when a pot was weighed, says nothing next to the fields it goes with
    private static IReadOnlyList<string> Shown(EditConflict conflict, Type type) =>
        conflict.Fields.Where(field => Label(type, field) is not null).ToList() is { Count: > 0 } named ? named : conflict.Fields;

    /// <summary>The ids in the fields of a question, whose names are looked up before it is shown.</summary>
    public static IEnumerable<(string Field, Guid Id)> Ids(EditConflict conflict, Entity record)
    {
        foreach (var field in conflict.Fields)
        {
            var value = record.GetType().GetProperty(field)?.GetValue(record);
            if (value is Guid id)
                yield return (field, id);
            if (value is IEnumerable<Guid> ids)
            {
                foreach (var each in ids)
                    yield return (field, each);
            }
            if (value is IEnumerable<PlanStep> steps)
            {
                foreach (var recipe in steps.Select(s => s.RecipeId).OfType<Guid>())
                    yield return (nameof(PlanStep.RecipeId), recipe);
            }
        }
    }

    // The form for a plant that left asks differently when it was sold
    private static string? Label(Entity record, string field) =>
        record is Plant { Status: PlantStatus.Sold } && field == nameof(Plant.LeftFor)
            ? Strings.PlantDetail.SoldFor
            : Label(record.GetType(), field);

    /// <summary>The name a field has on its form, or null for one that is on no form.</summary>
    public static string? Label(Type type, string field) => (type.Name, field) switch
    {
        (nameof(Product), nameof(Product.Kind)) => Strings.Supplies.WhatItIs,
        (nameof(Product), nameof(Product.DefaultDose) or nameof(Product.Per) or nameof(Product.PerUnit)) => Strings.Supplies.ProductUsualDose,
        (nameof(Product), nameof(Product.Unit)) => Strings.Supplies.ProductMeasuredIn,
        (nameof(Product), nameof(Product.Nutrients)) => Strings.Supplies.WhatsInIt,
        (nameof(Feed), nameof(Feed.Products)) => Strings.Supplies.FeedsWhatGoesIn,
        (nameof(SoilMix), nameof(SoilMix.Unit)) => Strings.Supplies.MixesAmounts,
        (nameof(SoilMix), nameof(SoilMix.RetiredOn)) => Strings.Supplies.MixesNoLongerMixed,

        (nameof(Wish), nameof(Wish.Name)) => Strings.Shared.WishEditOwnName,
        (_, nameof(Wish.Priority)) => Strings.Shared.WishEditPriority,
        (_, nameof(Wish.FoundAt)) => Strings.Shared.WishEditFoundAt,
        (_, nameof(Wish.MostToPay)) => Strings.Shared.WishEditMostToPay,

        (nameof(CareInterval), nameof(CareInterval.Kind)) => Strings.Care.IntervalEditWhat,
        (nameof(CareInterval), nameof(CareInterval.OwnKindId)) => Strings.Care.IntervalEditWhat,
        (nameof(CareInterval), nameof(CareInterval.FeedId)) => Strings.Care.SheetFeed,
        (nameof(CareInterval), nameof(CareInterval.Every)) => Strings.Care.IntervalEditEvery,
        (nameof(CareInterval), nameof(CareInterval.Unit)) => Strings.Care.IntervalEditUnit,
        (nameof(CareInterval), nameof(CareInterval.FromMonth)) => Strings.Care.IntervalEditFrom,
        (nameof(CareInterval), nameof(CareInterval.ToMonth)) => Strings.Care.IntervalEditTo,
        (nameof(CareInterval), nameof(CareInterval.Scope) or nameof(CareInterval.PlantIds)) => Strings.Care.IntervalEditCovers,
        (nameof(CareInterval), nameof(CareInterval.OnlySemiHydro)) => Strings.Care.IntervalEditScopeSemiHydro,
        (nameof(CareInterval), nameof(CareInterval.PlaceId)) => Strings.Care.IntervalEditRoom,
        (nameof(CareInterval), nameof(CareInterval.Tag)) => Strings.Care.IntervalEditTag,

        (nameof(Cross), nameof(Cross.Name)) => Strings.Crosses.WorkingName,
        (nameof(Cross), nameof(Cross.PodParentPlantId) or nameof(Cross.PodParentName)) => Strings.Crosses.PodParent,
        (nameof(Cross), nameof(Cross.PollenParentPlantId) or nameof(Cross.PollenParentName)) => Strings.Crosses.PollenParent,
        (nameof(Cross), nameof(Cross.PollinatedOn)) => Strings.Crosses.PollinatedOn,
        (nameof(Cross), nameof(Cross.Method)) => Strings.Crosses.Method,
        (nameof(Cross), nameof(Cross.PollenIsStored)) => Strings.Crosses.PollenKind,
        (nameof(Cross), nameof(Cross.PollenId)) => Strings.Crosses.WhichPollen,
        (nameof(Cross), nameof(Cross.Bagged)) => Strings.Crosses.Bagged,
        (nameof(Cross), nameof(Cross.FlowersPollinated)) => Strings.Crosses.FlowersPollinated,
        (nameof(Cross), nameof(Cross.Outcome)) => Strings.Crosses.Outcome,
        (nameof(Cross), nameof(Cross.PodsSet)) => Strings.Crosses.PodsSet,
        (nameof(Cross), nameof(Cross.SeedRipeOn)) => Strings.Crosses.SeedRipeOn,
        (nameof(Cross), nameof(Cross.SeedAmount)) => Strings.Crosses.SeedAmount,
        (nameof(Cross), nameof(Cross.SeedAmountUnit)) or (nameof(SeedLot), nameof(SeedLot.AmountUnit)) => Strings.Crosses.Unit,
        (nameof(Cross), nameof(Cross.SeedAmountIsAbout)) or (nameof(SeedLot), nameof(SeedLot.AmountIsAbout)) => Strings.Crosses.AmountIsAbout,
        (nameof(SeedLot), nameof(SeedLot.CrossId)) => Strings.Crosses.LotCross,
        (nameof(SeedLot), nameof(SeedLot.Source) or nameof(SeedLot.SellerId)) => Strings.Crosses.LotSource,
        (nameof(SeedLot), nameof(SeedLot.CollectedOn)) => Strings.Crosses.LotCollectedOn,
        (nameof(SeedLot), nameof(SeedLot.SowBy)) => Strings.Crosses.LotSowBy,
        (nameof(SeedLot), nameof(SeedLot.Amount)) => Strings.Crosses.LotAmount,
        (nameof(SeedLot) or nameof(Pollen), nameof(SeedLot.UsedUpOn)) => Strings.Crosses.LotUsedUpOn,
        (nameof(Pollen), nameof(Pollen.FromPlantId) or nameof(Pollen.FromName) or nameof(Pollen.Genus) or nameof(Pollen.Species)) => Strings.Crosses.PollenWhat,
        (nameof(Pollen), nameof(Pollen.CollectedOn)) => Strings.Crosses.PollenCollectedOn,
        (nameof(Pollen), nameof(Pollen.KeptIn)) => Strings.Crosses.PollenKeptIn,
        (nameof(Pollen), nameof(Pollen.Amount)) => Strings.Crosses.PollenAmount,
        (nameof(Cross) or nameof(SeedLot) or nameof(Pollen), nameof(Cross.Note)) => Strings.Crosses.Note,

        (nameof(AwayStretch), nameof(AwayStretch.Kind)) => Strings.Care.AwayEditKind,
        (nameof(AwayStretch), nameof(AwayStretch.From)) => Strings.Care.AwayEditFrom,
        (nameof(AwayStretch), nameof(AwayStretch.Until)) => Strings.Care.AwayEditUntil,

        (nameof(PestCase), nameof(PestCase.Pest)) => Strings.Pests.CaseEditPest,
        (nameof(PestCase), nameof(PestCase.StartedOn)) => Strings.Pests.CaseEditFoundOn,
        (nameof(PestCase), nameof(PestCase.Status)) => Strings.Pests.CaseEditHowItStands,
        (nameof(PestCase), nameof(PestCase.ResolvedOn)) => Strings.Pests.CaseEditResolvedOn,
        (nameof(PestCase), nameof(PestCase.Scope) or nameof(PestCase.PlantIds)) => Strings.Pests.CaseEditWhatCovers,
        (nameof(PestCase), nameof(PestCase.PlaceId)) => Strings.Pests.CaseEditRoom,
        (nameof(PestCase), nameof(PestCase.FoundOnPlantIds)) => Strings.Pests.CaseEditSeenOn,
        (nameof(PestCase), nameof(PestCase.IntervalDays)) => Strings.Pests.CaseEditTreatEvery,
        (nameof(PestCase), nameof(PestCase.PlanName)) => Strings.Pests.CaseEditPlan,
        (nameof(PestCase), nameof(PestCase.PlanSteps)) => Strings.Pests.PlansSteps,
        (nameof(PestCase), nameof(PestCase.PlanRepeatAfterDays)) => Strings.Pests.PlansRepeatDays,

        (nameof(Order), nameof(Order.SellerId) or nameof(Order.SellerName)) => Strings.Orders.FormSeller,
        (nameof(Order), nameof(Order.OrderedOn)) => Strings.Orders.FormOrderedOn,
        (nameof(Order), nameof(Order.ExpectedOn)) => Strings.Orders.FormExpected,
        (nameof(Order), nameof(Order.Shipping)) => Strings.Orders.FormShipping,
        (nameof(Order), nameof(Order.Notes)) => Strings.Orders.FormNote,
        (nameof(OrderItem), nameof(OrderItem.Price)) => Strings.Orders.FormItemPrice,

        (nameof(Supply), nameof(Supply.Kind)) => Strings.Stock.StockFormKind,
        (nameof(Supply), nameof(Supply.Name) or nameof(Supply.ProductId)) => Strings.Stock.StockFormName,
        (nameof(Supply), nameof(Supply.Unit)) => Strings.Stock.StockFormUnit,
        (nameof(Supply), nameof(Supply.OpenedOn)) => Strings.Stock.StockFormOpenedOn,
        (nameof(Supply), nameof(Supply.KeepsMonths)) => Strings.Stock.StockFormKeeps,
        (nameof(SupplyEntry), nameof(SupplyEntry.At)) or (nameof(ShoppingItem), nameof(ShoppingItem.BoughtAt)) => Strings.Stock.BoughtDay,
        (nameof(SupplyEntry) or nameof(ShoppingItem), nameof(SupplyEntry.Amount)) => Strings.Stock.BoughtAmount,
        (nameof(SupplyEntry) or nameof(ShoppingItem), nameof(SupplyEntry.Price)) => Strings.Stock.BoughtPrice,

        (nameof(Pot), nameof(Pot.Group)) => Strings.Supplies.PotsWhatKind,
        (nameof(Pot), nameof(Pot.ForPropagation)) => Strings.Labels.PotPropagation,
        (nameof(Pot), nameof(Pot.Material)) => Strings.Supplies.PotsMadeOf,
        (nameof(Pot), nameof(Pot.Colour)) => Strings.Supplies.PotsColour,
        (nameof(Pot), nameof(Pot.TopCm)) => WithoutUnit(Strings.Supplies.PotsAcrossTop),
        (nameof(Pot), nameof(Pot.BottomCm)) => WithoutUnit(Strings.Supplies.PotsAcrossBottom),
        (nameof(Pot), nameof(Pot.HeightCm)) => WithoutUnit(Strings.Supplies.PotsHeight),
        (nameof(Pot), nameof(Pot.RimMm)) => WithoutUnit(Strings.Supplies.PotsRim),
        (nameof(Pot), nameof(Pot.Owned)) => Strings.Supplies.PotsHowMany,
        (nameof(Pot), nameof(Pot.SelfWatering)) => Strings.Supplies.PotsHowWatersItself,

        (nameof(GrowLight), nameof(GrowLight.PlaceId)) => Resources.Light.LampLights,
        (nameof(GrowLight), nameof(GrowLight.Watts)) => Resources.Light.LampWattsLabel,
        (nameof(GrowLight), nameof(GrowLight.HoursPerDay)) => Resources.Light.LampHoursLabel,
        (nameof(GrowLight), nameof(GrowLight.Notes)) => Resources.Light.LampNote,

        (nameof(PlaceReading), nameof(PlaceReading.Day)) => Strings.Shared.ReadingDate,
        (nameof(PlaceReading), nameof(PlaceReading.Time)) => Strings.Shared.ReadingTime,
        (nameof(PlaceReading), nameof(PlaceReading.Lux)) => Strings.Shared.ReadingLight,
        (nameof(PlaceReading), nameof(PlaceReading.TemperatureC)) => Strings.Shared.ReadingTemperature,
        (nameof(PlaceReading), nameof(PlaceReading.HumidityPercent)) => Strings.Shared.ReadingHumidity,
        (nameof(PlaceReading), nameof(PlaceReading.Window)) => Strings.Shared.ReadingWindow,
        (nameof(PlaceReading), nameof(PlaceReading.Notes)) => Strings.Shared.ReadingNote,

        (nameof(Leaf), nameof(Leaf.On)) => Strings.Shared.LeafDay,
        (nameof(Leaf), nameof(Leaf.Rating)) => Strings.Shared.LeafHowVariegated,
        (nameof(Leaf), nameof(Leaf.Note)) => Strings.Shared.LeafNote,

        (nameof(CareLog), nameof(CareLog.OccurredOn)) => Strings.Care.CareWhen,
        (nameof(CareLog), nameof(CareLog.Moisture)) => Strings.Care.CareReading,
        (nameof(CareLog), nameof(CareLog.WaterLitres)) => Strings.Care.CareWater,
        (nameof(CareLog), nameof(CareLog.Ec)) => Strings.Care.CareEc,
        (nameof(CareLog), nameof(CareLog.Ph)) => Strings.Care.CarePh,
        (nameof(CareLog), nameof(CareLog.ReservoirLevel)) => Strings.Care.SheetHowFull,
        (nameof(CareLog), nameof(CareLog.HarvestAmount)) => Strings.Weighing.HarvestAmount,
        (nameof(CareLog), nameof(CareLog.HarvestUnit)) => Strings.Weighing.HarvestUnit,
        (nameof(CareLog), nameof(CareLog.Notes)) => Strings.Care.CareNotes,

        (nameof(Problem), nameof(Problem.Signs)) => Strings.Pests.SheetWhatDoYouSee,
        (nameof(Problem), nameof(Problem.StartedOn)) => Strings.Pests.SheetSince,
        (nameof(ProblemUpdate), nameof(ProblemUpdate.OccurredOn)) => Strings.Shared.ReadingDate,
        (nameof(ProblemUpdate), nameof(ProblemUpdate.Trend)) => Strings.Pests.ProblemHowDoesItLook,
        (nameof(ProblemUpdate), nameof(ProblemUpdate.Did)) => Strings.Pests.SheetWhatDidYouDo,
        (nameof(Problem) or nameof(ProblemUpdate), nameof(Problem.Note)) => Strings.Pests.SheetNote,
        (nameof(Problem) or nameof(ProblemUpdate), nameof(Problem.LookAgainOn)) => Strings.Pests.SheetLookAgain,

        (nameof(SitterSheet), nameof(SitterSheet.OwnWords)) => Strings.Care.SitterOwnWordsLabel,
        (nameof(SitterSheet), nameof(SitterSheet.MeterWhere)) => Strings.Care.SitterMeterWhere,
        (nameof(SitterSheet), nameof(SitterSheet.GeneralNote)) => Strings.Care.SitterGeneralNote,

        (nameof(PestTreatment), nameof(PestTreatment.What)) => Strings.Pests.RoundWhat,
        (nameof(NameNote), nameof(NameNote.Text)) => Strings.NameNotes.NoteLabel,
        (nameof(OwnCareKind), nameof(OwnCareKind.CountsAs)) => Strings.Care.OwnKindCountsAs,
        (nameof(OwnCareKind), nameof(OwnCareKind.OnHistory)) => Strings.Care.OwnKindOnHistory,

        (nameof(Seller), nameof(Seller.Kind)) => Strings.Supplies.WhatItIs,
        (nameof(Place), nameof(Place.Notes)) => Strings.Shared.RoomPageNote,

        (_, nameof(SoilMix.Ingredients)) => Strings.Supplies.WhatsInIt,
        (_, nameof(Feed.KeepsMonths)) => Strings.Supplies.FeedsKeeps,
        (_, nameof(TreatmentRecipe.Method)) => Strings.Pests.RecipesHowToUse,
        (_, nameof(TreatmentRecipe.DaysBeforeEating)) => Strings.Pests.RecipesDaysBeforeEating,
        (_, nameof(TreatmentPlan.Steps)) => Strings.Pests.PlansSteps,
        (_, nameof(TreatmentPlan.RepeatAfterDays)) => Strings.Pests.PlansRepeatDays,

        (_, "Name") => Strings.Supplies.Name,
        (nameof(Plant) or nameof(Propagation), "Notes") => Strings.PlantDetail.AboutIt,
        (_, "Notes") => Strings.Supplies.Notes,

        (nameof(EntryDraft), nameof(EntryDraft.Text)) => Strings.Propagations.TlKindNote,
        (_, nameof(EntryDraft.Day)) => Strings.Propagations.TlHappenedOn,
        (_, nameof(EntryDraft.ComesBackOn)) => Strings.Propagations.BringLabel,

        (_, nameof(Plant.Nickname)) => Strings.PlantEdit.Nickname,
        (_, nameof(Plant.CollectionNumber)) => Strings.PlantEdit.CollectionNumber,
        (_, nameof(Plant.Genus)) => Strings.Plants.NameGenus,
        (_, nameof(Plant.Species)) => Strings.Plants.NameSpecies,
        (_, nameof(Plant.Cultivar)) => Strings.Plants.NameCultivar,
        (_, nameof(Plant.NameQualifier)) => Strings.Plants.NameHowSure,
        (_, nameof(Plant.NameNote)) => Strings.Plants.NameLocality,
        (_, nameof(Plant.PlaceId)) => Strings.Propagations.EditWhere,
        (_, nameof(Plant.Light)) => Strings.PlantEdit.LightWhereItStands,
        (_, nameof(Plant.LikesLight)) => Strings.PlantEdit.LightItLikes,
        (_, nameof(Plant.LikesWater)) => Strings.PlantEdit.Water,
        (_, nameof(Plant.LikesHumidity)) => Strings.PlantEdit.Humidity,
        (_, nameof(Plant.GrowingSeason)) => Strings.PlantEdit.GrowingSeason,
        (_, nameof(Plant.RestHow)) => Strings.PlantEdit.HowItRests,
        (_, nameof(Plant.EatsIt)) => Strings.PlantEdit.EatsIt,
        (_, nameof(Plant.LowestTemperature)) => Strings.PlantEdit.LowestTemperature,
        (_, nameof(Plant.GoodMonths)) => Strings.PlantEdit.GoodMonthsLegend,
        (_, nameof(Plant.Origin)) => Strings.PlantEdit.HowYouGotIt,
        (_, nameof(Plant.RaisedAs)) => Strings.Plants.ListHowRaised,
        (_, nameof(Plant.AcquiredOn)) => Strings.PlantEdit.WhenYouGotIt,
        (_, nameof(Plant.Source) or nameof(Plant.SellerId)) => Strings.Plants.SellerWhereFrom,
        (_, nameof(Plant.ArrivedIn)) => Strings.PlantEdit.SectionArrival,
        (_, nameof(Plant.ArrivalProblems)) => Strings.Plants.ArrivalWrong,
        (_, nameof(Plant.ArrivalNote)) => Strings.Plants.Note,
        (_, nameof(Plant.Verdict)) => Strings.Crosses.CompareVerdict,
        (_, nameof(Plant.VerdictReason)) => Strings.Shared.VerdictReason,
        (_, nameof(Plant.VerdictRating)) => Strings.Shared.VerdictRating,
        (_, nameof(Plant.PricePaid)) => Strings.PlantEdit.PricePaid,
        (_, nameof(Plant.Status)) => Strings.Plants.ListStatusLabel,
        (_, nameof(Plant.LeftBecause)) => Strings.PlantDetail.HowItLeft,
        (_, nameof(Plant.CauseOfDeath)) => Strings.PlantDetail.WhatHappenedQ,
        (_, nameof(Plant.LeftTo)) => Strings.PlantDetail.WhoGotIt,
        (_, nameof(Plant.LeftFor)) => Strings.PlantDetail.SwappedFor,
        (_, nameof(Plant.SoldPrice)) => Strings.PlantDetail.SoldPrice,
        (_, nameof(Plant.PotsTaken)) => Strings.PlantDetail.WhatWentWith,
        (_, nameof(Plant.GetAgain)) => Strings.PlantDetail.WouldGetAgain,
        (_, nameof(Plant.GetAgainWhy)) => Strings.PlantDetail.GetAgainWhy,
        (_, nameof(Plant.Count)) => Strings.PlantEdit.HowManyInPot,
        (_, nameof(Plant.LivesElsewhere)) => Strings.PlantEdit.LivesElsewhere,
        (_, nameof(Plant.LivesWith)) => Strings.PlantEdit.WhoseIsIt,
        (_, nameof(Plant.Medium)) => Strings.PlantDetail.GrowsIn,
        (_, nameof(Plant.InnerPotId)) => Strings.Shared.PotPickerPot,
        (_, nameof(Plant.OuterPotId)) => Strings.PlantEdit.OuterPot,
        (_, nameof(Plant.WaterInOuterPot)) => Strings.PlantEdit.OuterWater,
        (_, nameof(Plant.OuterPotWatering)) => Strings.PlantEdit.OuterWateringHow,
        (_, nameof(Plant.ReservoirFillCm)) => WithoutUnit(Strings.PlantEdit.ReservoirFill),
        (_, nameof(Plant.WateringReminder)) => Strings.PlantEdit.RemindToWater,
        (_, nameof(Plant.WaterAt)) => Strings.PlantEdit.WaterAt,
        (_, nameof(Plant.SoilMixId)) => Strings.Plants.MixLabel,
        (_, nameof(Plant.SoilBatchId)) => Strings.Plants.BatchLabel,
        (_, nameof(Plant.WateringFeedId)) => Strings.PlantDetail.WateringFeed,
        (_, nameof(Plant.WateringFeedEvery)) => Strings.PlantEdit.FeedHowOften,
        (_, nameof(Plant.WaterBy)) => Strings.PlantEdit.HowYouWater,
        (_, nameof(Plant.WaterType)) => Strings.Weighing.WaterLabel,
        (_, nameof(Plant.DryWeightGrams)) => WithoutUnit(Strings.Weighing.WeightDry),
        (_, nameof(Plant.WateredWeightGrams)) => WithoutUnit(Strings.Weighing.WeightWatered),
        (_, nameof(Plant.OwnFields)) => Strings.Plants.ListYourFields,
        (_, nameof(Plant.SitterNote)) => Strings.PlantEdit.SitterNote,
        (_, nameof(Plant.Tags)) => Strings.Plants.ListTagsLabel,
        (_, nameof(Plant.NeedsAHand)) => Strings.Plants.NeedsAHandLabel,
        (_, nameof(Plant.Traits)) => Strings.Crosses.TraitsHeading,
        (_, nameof(Plant.QuarantinedSince)) => Strings.PlantEdit.InQuarantine,
        (_, nameof(Plant.QuarantineDays)) => Strings.PlantEdit.QuarantineLength,
        (_, nameof(Plant.TransitionSince)) => Strings.PlantDetail.MovingToSemiHydro,
        (_, nameof(Plant.TransitionTo)) => Strings.PlantDetail.TransitionInto,
        (_, nameof(Plant.TransitionCheckWeeks)) => Strings.PlantDetail.TransitionWeeksLabel,
        (_, nameof(Plant.Spare)) => Strings.PlantDetail.SwapOffered,
        (_, nameof(Photo.Description)) => Strings.Shared.PhotoViewerDescriptionLabel,
        (_, nameof(Plant.Attention)) => Strings.Propagations.AttentionLabel,
        (_, nameof(Plant.AttentionLater)) => Strings.Propagations.AttentionWhen,
        (_, nameof(Plant.DormantSince)) => Strings.PlantDetail.DormantSinceLabel,
        (_, nameof(Plant.Favourite)) => Strings.PlantDetail.Favourite,
        (_, nameof(Plant.ParentPlantId)) => Strings.PlantEdit.ParentPlant,
        (_, nameof(Plant.ParentIsGuess)) => Strings.Tidy.ParentIsGuess,

        (_, nameof(Propagation.Type)) => Strings.Propagations.EditType,
        (_, nameof(Propagation.Container) or nameof(Propagation.ContainerPotId)) => Strings.Propagations.ContainerLabel,
        (_, nameof(Propagation.Experiment)) => Strings.Propagations.EditExperiment,
        (_, nameof(Propagation.StartedOn)) => Strings.Propagations.EditStartedOn,
        (_, nameof(Propagation.RootedOn)) => Strings.Propagations.EditRootedOn,
        (_, nameof(Propagation.FirstRootOn)) => Strings.Propagations.EditFirstRoot,
        (_, nameof(Propagation.FirstLeafOn)) => Strings.Propagations.EditFirstLeaf,
        (_, nameof(Propagation.SeedsGerminated)) => Strings.Propagations.EditCameUp,
        (_, nameof(Propagation.FirstGerminatedOn)) => Strings.Propagations.EditFirstOn,
        (_, nameof(Propagation.CormSizeMm)) => WithoutUnit(Strings.Propagations.EditCormSize),
        (_, nameof(Propagation.RootingAids)) => Strings.Propagations.EditAids,
        (_, nameof(Propagation.DriedForHours)) => Strings.Propagations.EditDriedFor,
        (_, nameof(Propagation.WaterChangeDays)) => Strings.Propagations.EditWaterChange,
        (_, nameof(Propagation.InitialCount)) => Strings.Propagations.EditHowMany,
        (_, nameof(Propagation.PottedUpCount)) => Strings.Propagations.EditPottedUp,
        (_, nameof(Propagation.FailedCount)) => Strings.Propagations.EditFailed,
        (_, nameof(Propagation.GivenAwayCount)) => Strings.Propagations.EditGivenAway,
        (_, nameof(Propagation.Stage)) => Strings.Propagations.EditHowFar,
        (_, nameof(Propagation.SpareCount)) => Strings.Propagations.EditSpare,
        _ => null
    };

    private static string Value(string field, object? value, Func<Guid, string?> nameOf) => (field, value) switch
    {
        (_, null or "") => Strings.Shared.NewerEmpty,
        (nameof(Plant.LowestTemperature), decimal degrees) => Climate.Temperature(degrees),
        (nameof(Plant.ReservoirFillCm), decimal cm) => Lengths.Cm(cm),
        (nameof(Propagation.CormSizeMm), decimal mm) => Lengths.Mm(mm),
        (nameof(Plant.DryWeightGrams) or nameof(Plant.WateredWeightGrams), int grams) => Weights.Grams(grams),
        (nameof(Propagation.DriedForHours), int hours) => Drying.Shown(hours),
        (nameof(Plant.WateringFeedEvery), int every) => every switch
        {
            1 => Strings.PlantEdit.FeedEvery,
            2 => Strings.PlantEdit.FeedEverySecond,
            3 => Strings.PlantEdit.FeedEveryThird,
            _ => every.ToString(CultureInfo.CurrentCulture)
        },
        (nameof(CareInterval.FromMonth) or nameof(CareInterval.ToMonth), int month) => GoodMonthsText.Months([month]),
        (nameof(Pot.TopCm) or nameof(Pot.BottomCm) or nameof(Pot.HeightCm), decimal cm) => Lengths.Cm(cm),
        (nameof(Pot.RimMm), decimal mm) => Lengths.Mm(mm),
        (nameof(PlaceReading.Lux), int lux) => Climate.Light(lux),
        (nameof(PlaceReading.TemperatureC), decimal degrees) => Climate.Temperature(degrees),
        (nameof(PlaceReading.HumidityPercent), int percent) => Climate.Humidity(percent),
        (nameof(CareLog.WaterLitres), decimal litres) => Doses.Water(litres),
        (nameof(CareLog.ReservoirLevel), int level) => ReservoirLevels.Text(level),
        (nameof(Cross.PollenIsStored), bool stored) => stored ? Strings.Crosses.PollenStored : Strings.Crosses.PollenFresh,
        (nameof(Problem.Signs), IEnumerable<string> signs) => List(signs.Select(s => Enum.TryParse<ProblemSign>(s, out var sign) ? ProblemText.Sign(sign) : s), ", "),
        (nameof(ProblemUpdate.Did), IEnumerable<string> did) => List(did.Select(s => Enum.TryParse<ProblemAction>(s, out var action) ? ProblemText.Action(action) : s), ", "),
        (_, string text) => text.Trim(),
        (_, bool on) => on ? Strings.Common.Yes : Strings.Common.No,
        (_, int number) => number.ToString(CultureInfo.CurrentCulture),
        (_, decimal number) => Labels.Money(number),
        (_, DateOnly day) => Labels.Date(day),
        (_, LooseDate day) => Labels.Date(day),
        (_, DateTimeOffset moment) => Labels.Date(TimeProvider.System.LocalDay(moment)),
        (_, TimeOnly time) => time.ToString("t", CultureInfo.CurrentCulture),
        (_, Guid id) => nameOf(id) ?? Strings.Shared.NewerNotHere,
        (_, Enum choice) => Choice(choice),
        (_, Attention flag) => flag.Reason,
        (_, AttentionLater later) => later.From is { } from ? Labels.Date(from) : Strings.Shared.NewerEmpty,
        (_, IEnumerable<NutrientAmount> nutrients) => new Product { Nutrients = [.. nutrients] }.NutrientText ?? Strings.Shared.NewerEmpty,
        (_, IEnumerable<PlanStep> steps) => List(steps.Select((step, i) => Step(step, i, nameOf)), "\n"),
        (_, IEnumerable<string> texts) => List(texts, ", "),
        (_, IEnumerable items) => List(items.Cast<object>().Select(item => Value("", item, nameOf)), field is nameof(Feed.Products) or nameof(SoilMix.Ingredients) ? "\n" : ", "),
        _ => value!.ToString() ?? Strings.Shared.NewerEmpty
    };

    private static string List(IEnumerable<string> items, string between) =>
        string.Join(between, items) is { Length: > 0 } text ? text : Strings.Shared.NewerEmpty;

    // "Spray (Soap mix), 7 days after the step before"
    private static string Step(PlanStep step, int index, Func<Guid, string?> nameOf)
    {
        var what = step.RecipeId is { } id && nameOf(id) is { } recipe
            ? string.IsNullOrWhiteSpace(step.What) ? recipe : $"{step.What.Trim()} ({recipe})"
            : step.What?.Trim();
        var text = $"{index + 1}. {what}";
        if (index > 0)
            text += $" · {Strings.Pests.PlansDaysAfter}: {step.DaysAfter.ToString(CultureInfo.CurrentCulture)}";
        return string.IsNullOrWhiteSpace(step.Notes) ? text : $"{text} · {step.Notes.Trim()}";
    }

    private static string Choice(Enum value) => value switch
    {
        WaterNeed need => Labels.For(need),
        HumidityNeed need => Labels.For(need),
        GrowingSeason season => Labels.For(season),
        RestKind rest => Labels.For(rest),
        RaisedAs raised => Labels.For(raised),
        ArrivalRating rating => Labels.For(rating),
        ArrivalProblem problem => Labels.For(problem),
        WaterMethod method => SitterSheetText.MethodName(method),
        WaterType type => PotWeight.Name(type),
        SpareMark mark => SwapLists.MarkText(mark),
        CrossMethod method => CrossLabels.Method(method),
        CrossOutcome outcome => CrossLabels.Outcome(outcome),
        PollenStorage kept => PollenService.Where(kept),
        AwayKind.Away => Strings.Care.AwayKindAway,
        AwayKind => Strings.Care.AwayKindQuiet,
        IntervalUnit.Days => Strings.Care.IntervalEditUnitDays,
        IntervalUnit.Weeks => Strings.Care.IntervalEditUnitWeeks,
        IntervalUnit.Months => Strings.Care.IntervalEditUnitMonths,
        IntervalUnit => Strings.Care.IntervalEditUnitYears,
        SupplyKind kind => Labels.For(kind),
        SupplyUnit unit => Labels.For(unit),
        PotGroup.Inner => Labels.For(PotKind.Inner),
        PotGroup.Outer => Labels.For(PotKind.Outer),
        PotGroup => Labels.For(PotKind.Standalone),
        Variegation rating => LeafText.Rating(rating),
        HarvestUnit.Grams => Weights.UnitName,
        HarvestUnit => Strings.Weighing.HarvestPiecesUnit,
        ProblemTrend trend => ProblemText.Trend(trend),
        SellerKind kind => Labels.For(kind),
        WishPriority.MustHave => Strings.Shared.WishPriorityMustHave,
        WishPriority.Want => Strings.Shared.WishPriorityWant,
        WishPriority.Maybe => Strings.Shared.WishPriorityMaybe,
        KeepVerdict.Keep => Strings.Shared.VerdictKeep,
        KeepVerdict.Pass => Strings.Shared.VerdictPass,
        KeepVerdict => Strings.Shared.VerdictUndecided,
        PotsTaken.None => Strings.Labels.TakenPlantOnly_One,
        PotsTaken.Inner => Strings.Labels.TakenWithPot_One,
        PotsTaken => Strings.Labels.TakenWithBothPots,
        NameQualifier qualifier => PlantNames.QualifierText(qualifier) ?? Strings.Shared.NewerEmpty,
        _ => Labels.For(value)
    };

    private static object? Entry(object? value, string key, OwnEntry? own) => value switch
    {
        Dictionary<string, List<int>> months => months.TryGetValue(key, out var picked) && picked.Count > 0 ? GoodMonthsText.Months(picked) : null,
        Dictionary<Guid, string> fields when Guid.TryParse(key, out var id) && fields.TryGetValue(id, out var stored) => own?.Show(stored) ?? stored,
        Dictionary<string, decimal> measured when measured.TryGetValue(key, out var number) =>
            Enum.TryParse<MeasureKind>(key, out var kind) ? MeasureText.Value(MeasureKinds.IsLength(kind), number)
            : own?.Show(number.ToString(CultureInfo.InvariantCulture)) ?? number.ToString(CultureInfo.CurrentCulture),
        _ => null
    };

    private static string GoodMonthName(string key) =>
        Enum.TryParse<GoodMonthKind>(key, out var kind) ? GoodMonthsText.KindName(kind) : Strings.PlantEdit.GoodMonthsLegend;

    private static bool IsBotanicalName(EditConflict conflict) => conflict.Fields.Any(f => NameFields.Contains(f));

    private static string? BotanicalName(Entity record) => record switch
    {
        Plant plant => plant.BotanicalName,
        Propagation propagation => propagation.BotanicalName,
        Wish wish => PlantNames.Botanical(wish.Genus, wish.Species, wish.Cultivar, wish.NameQualifier, wish.NameNote),
        SeedLot lot => lot.BotanicalName,
        OrderItem item => string.Join(" · ", new[] { item.Name?.Trim(), PlantNames.Botanical(item.Genus, item.Species, item.Cultivar) }
            .Where(part => !string.IsNullOrEmpty(part))) is { Length: > 0 } name ? name : null,
        Pollen pollen => string.IsNullOrWhiteSpace(pollen.FromName) ? PlantNames.Botanical(pollen.Genus, pollen.Species, null) : pollen.FromName.Trim(),
        _ => null
    };

    // The label of a field in a unit says "Weight when dry (g)". The value has its own unit here.
    private static string WithoutUnit(string label) => Unit().Replace(label, "");

    [GeneratedRegex(@"\s*\(\{0\}\)")]
    private static partial Regex Unit();
}
