using Stikling.Core.Edits;
using Stikling.Core.Models;
using Stikling.Core.Timeline;
using Stikling.Web.Services;

namespace Stikling.Web.Tests;

/// <summary>A field that was changed in two places is asked about by the name it has on its form.</summary>
public class RecordFieldTextTests
{
    // Set by a button, a service or another page, so what is typed in a form never meets a newer one of them
    private static readonly Dictionary<Type, string[]> OnNoForm = new()
    {
        [typeof(Plant)] =
        [
            nameof(Plant.CoverPhotoId), nameof(Plant.StatusSince), nameof(Plant.PotsTaken), nameof(Plant.LeftBecause), nameof(Plant.CauseOfDeath),
            nameof(Plant.GetAgain), nameof(Plant.GetAgainWhy), nameof(Plant.LeftTo), nameof(Plant.LeftFor), nameof(Plant.SoldPrice),
            nameof(Plant.WateringSince), nameof(Plant.RootsWashedOn), nameof(Plant.FirstWaterRootOn), nameof(Plant.FirstNewLeafOn),
            nameof(Plant.TransitionCheckWeeks), nameof(Plant.PottedWithPlantId), nameof(Plant.PottedWithSince), nameof(Plant.AttentionLater),
            nameof(Plant.HiddenFromPublicPage), nameof(Plant.FromPropagationId), nameof(Plant.WeighedOn), nameof(Plant.NotLogged)
        ],
        [typeof(Propagation)] =
        [
            nameof(Propagation.CoverPhotoId), nameof(Propagation.FinishedOn), nameof(Propagation.SeedLotId), nameof(Propagation.SplitFromId),
            nameof(Propagation.SplitOffCount), nameof(Propagation.AttentionLater), nameof(Propagation.HiddenFromPublicPage)
        ],
        [typeof(Wish)] = [nameof(Wish.GotOn), nameof(Wish.PlantId), nameof(Wish.PropagationId)],
        [typeof(Product)] = [],
        [typeof(Feed)] = [],
        [typeof(SoilMix)] = [],
        [typeof(TreatmentRecipe)] = [],
        [typeof(TreatmentPlan)] = [],
        [typeof(CareInterval)] = [nameof(CareInterval.Scope), nameof(CareInterval.PlantIds), nameof(CareInterval.StartsOn), nameof(CareInterval.Notes)],
        [typeof(Cross)] = [nameof(Cross.PodParentPlantId), nameof(Cross.PodParentName), nameof(Cross.PollenParentPlantId), nameof(Cross.PollenParentName), nameof(Cross.Note)],
        [typeof(SeedLot)] = [nameof(SeedLot.Source), nameof(SeedLot.SellerId), nameof(SeedLot.Note), nameof(SeedLot.UsedUpOn)],
        [typeof(Pollen)] = [nameof(Pollen.FromPlantId), nameof(Pollen.FromName), nameof(Pollen.Note), nameof(Pollen.UsedUpOn)],
        [typeof(AwayStretch)] = [],
        [typeof(PestCase)] = [nameof(PestCase.TreatingAgainOn), nameof(PestCase.Scope), nameof(PestCase.PlantIds), nameof(PestCase.Notes), nameof(PestCase.PlanId), nameof(PestCase.PlanStartedOn), nameof(PestCase.PlanStoppedOn)],
        [typeof(Order)] = [nameof(Order.SellerId), nameof(Order.SellerName)],
        [typeof(OrderItem)] = [nameof(OrderItem.OrderId), nameof(OrderItem.Name), nameof(OrderItem.WishId), nameof(OrderItem.PlantId), nameof(OrderItem.PropagationId), nameof(OrderItem.ArrivedOn), nameof(OrderItem.DidNotCome)],
        [typeof(Supply)] = [nameof(Supply.Name), nameof(Supply.ProductId), nameof(Supply.Notes)],
        [typeof(SupplyEntry)] = [nameof(SupplyEntry.SupplyId), nameof(SupplyEntry.Kind), nameof(SupplyEntry.Amount), nameof(SupplyEntry.Price), nameof(SupplyEntry.SellerId), nameof(SupplyEntry.UsedForId)],
        [typeof(ShoppingItem)] = [nameof(ShoppingItem.Text), nameof(ShoppingItem.PotId), nameof(ShoppingItem.Amount), nameof(ShoppingItem.Price), nameof(ShoppingItem.SellerId)],
        [typeof(Pot)] = [nameof(Pot.Name), nameof(Pot.Notes), nameof(Pot.CoverPhotoId)],
        [typeof(GrowLight)] = [nameof(GrowLight.Name)],
        [typeof(PlaceReading)] = [],
        [typeof(Leaf)] = [nameof(Leaf.SubjectType), nameof(Leaf.SubjectId), nameof(Leaf.TimelineEntryId)],
        [typeof(CareLog)] = [nameof(CareLog.CreatedBy), nameof(CareLog.PlantId), nameof(CareLog.Kind), nameof(CareLog.Products), nameof(CareLog.FeedId), nameof(CareLog.FeedName), nameof(CareLog.OwnKindId), nameof(CareLog.OwnKindName), nameof(CareLog.OuterPotEmptiedAt)],
        [typeof(Problem)] = [nameof(Problem.SubjectType), nameof(Problem.SubjectId), nameof(Problem.Note), nameof(Problem.LookAgainOn), nameof(Problem.ClosedOn), nameof(Problem.Outcome), nameof(Problem.TimelineEntryId), nameof(Problem.ClosedTimelineEntryId), nameof(Problem.ReopenedOn), nameof(Problem.ReopenedAt)],
        [typeof(ProblemUpdate)] = [nameof(ProblemUpdate.ProblemId), nameof(ProblemUpdate.Note), nameof(ProblemUpdate.LookAgainOn), nameof(ProblemUpdate.TimelineEntryId)],
        [typeof(SitterSheet)] = [nameof(SitterSheet.Layout), nameof(SitterSheet.Visits), nameof(SitterSheet.DefaultMethod), nameof(SitterSheet.UseOwnWords), nameof(SitterSheet.HasMeter), nameof(SitterSheet.HidePhotos), nameof(SitterSheet.HidePlaces), nameof(SitterSheet.HideHowWatered), nameof(SitterSheet.HidePace), nameof(SitterSheet.HideNotes), nameof(SitterSheet.LeftOff)],
        [typeof(Seller)] = [nameof(Seller.Name), nameof(Seller.Notes), nameof(Seller.MergedIntoId)],
        [typeof(Place)] = [nameof(Place.Name), nameof(Place.RoomId), nameof(Place.MergedIntoId), nameof(Place.Outdoors), nameof(Place.FrostFree), nameof(Place.Windows), nameof(Place.SunHours), nameof(Place.FromWindow), nameof(Place.InTheWay), nameof(Place.LeftOn), nameof(Place.RoundOrder), nameof(Place.Map)],
        // The names picked in a note are asked about with its text, and a measurement by the kind it is
        [typeof(EntryDraft)] = [nameof(EntryDraft.Mentions), nameof(EntryDraft.Measurements)]
    };

    public static TheoryData<Type> Kinds => [.. OnNoForm.Keys];

    [Theory]
    [MemberData(nameof(Kinds))]
    public void Every_field_on_a_form_has_a_name(Type type)
    {
        var unnamed = RecordGroups.FieldsOf(type).Where(field => RecordFieldText.Label(type, field) is null).Order();

        Assert.Equal(string.Join(", ", OnNoForm[type].Order()), string.Join(", ", unnamed));
    }
}
