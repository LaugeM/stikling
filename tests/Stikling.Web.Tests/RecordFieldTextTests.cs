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
            nameof(Plant.CoverPhotoId), nameof(Plant.StatusSince), nameof(Plant.WateringSince), nameof(Plant.RootsWashedOn),
            nameof(Plant.FirstWaterRootOn), nameof(Plant.FirstNewLeafOn), nameof(Plant.PottedWithPlantId), nameof(Plant.PottedWithSince),
            nameof(Plant.HiddenFromPublicPage), nameof(Plant.FromPropagationId), nameof(Plant.WeighedOn), nameof(Plant.NotLogged)
        ],
        [typeof(Propagation)] =
        [
            nameof(Propagation.CoverPhotoId), nameof(Propagation.FinishedOn), nameof(Propagation.SeedLotId), nameof(Propagation.SplitFromId),
            nameof(Propagation.SplitOffCount), nameof(Propagation.HiddenFromPublicPage)
        ],
        [typeof(Wish)] = [nameof(Wish.GotOn), nameof(Wish.PlantId), nameof(Wish.PropagationId)],
        [typeof(Product)] = [],
        [typeof(Feed)] = [],
        [typeof(SoilMix)] = [],
        [typeof(TreatmentRecipe)] = [],
        [typeof(TreatmentPlan)] = [],
        [typeof(CareInterval)] = [nameof(CareInterval.StartsOn)],
        [typeof(Cross)] = [],
        [typeof(SeedLot)] = [],
        [typeof(Pollen)] = [],
        [typeof(AwayStretch)] = [],
        [typeof(PestCase)] = [nameof(PestCase.TreatingAgainOn), nameof(PestCase.PlanId), nameof(PestCase.PlanStartedOn), nameof(PestCase.PlanStoppedOn)],
        [typeof(Order)] = [],
        [typeof(OrderItem)] = [nameof(OrderItem.OrderId), nameof(OrderItem.WishId), nameof(OrderItem.PlantId), nameof(OrderItem.PropagationId), nameof(OrderItem.ArrivedOn), nameof(OrderItem.DidNotCome)],
        [typeof(Supply)] = [],
        [typeof(SupplyEntry)] = [nameof(SupplyEntry.SupplyId), nameof(SupplyEntry.Kind), nameof(SupplyEntry.UsedForId)],
        [typeof(ShoppingItem)] = [nameof(ShoppingItem.Text), nameof(ShoppingItem.PotId)],
        [typeof(Pot)] = [nameof(Pot.CoverPhotoId)],
        [typeof(GrowLight)] = [],
        [typeof(PlaceReading)] = [],
        [typeof(Leaf)] = [nameof(Leaf.SubjectType), nameof(Leaf.SubjectId), nameof(Leaf.TimelineEntryId)],
        [typeof(CareLog)] = [nameof(CareLog.CreatedBy), nameof(CareLog.PlantId), nameof(CareLog.Kind), nameof(CareLog.Products), nameof(CareLog.FeedId), nameof(CareLog.FeedName), nameof(CareLog.OwnKindId), nameof(CareLog.OwnKindName), nameof(CareLog.OuterPotEmptiedAt)],
        [typeof(Problem)] = [nameof(Problem.SubjectType), nameof(Problem.SubjectId), nameof(Problem.ClosedOn), nameof(Problem.Outcome), nameof(Problem.TimelineEntryId), nameof(Problem.ClosedTimelineEntryId), nameof(Problem.ReopenedOn), nameof(Problem.ReopenedAt)],
        [typeof(ProblemUpdate)] = [nameof(ProblemUpdate.ProblemId), nameof(ProblemUpdate.TimelineEntryId)],
        [typeof(SitterSheet)] = [nameof(SitterSheet.Layout), nameof(SitterSheet.Visits), nameof(SitterSheet.DefaultMethod), nameof(SitterSheet.UseOwnWords), nameof(SitterSheet.HasMeter), nameof(SitterSheet.HidePhotos), nameof(SitterSheet.HidePlaces), nameof(SitterSheet.HideHowWatered), nameof(SitterSheet.HidePace), nameof(SitterSheet.HideNotes), nameof(SitterSheet.LeftOff)],
        [typeof(OwnCareKind)] = [],
        [typeof(OwnMeasureKind)] = [nameof(OwnMeasureKind.IsLength)],
        [typeof(OwnField)] = [nameof(OwnField.Choices), nameof(OwnField.For), nameof(OwnField.IsLink), nameof(OwnField.Kind), nameof(OwnField.SeveralPicks)],
        [typeof(NameNote)] = [nameof(NameNote.Key), nameof(NameNote.Level)],
        [typeof(AttachedFile)] = [nameof(AttachedFile.AddedAt), nameof(AttachedFile.ContentType), nameof(AttachedFile.Size), nameof(AttachedFile.SubjectId), nameof(AttachedFile.SubjectType)],
        [typeof(Photo)] = [nameof(Photo.CreatedBy), nameof(Photo.Frame), nameof(Photo.Height), nameof(Photo.HiddenFromPublicPage), nameof(Photo.IsReference), nameof(Photo.ReceivedHistoryId), nameof(Photo.SubjectId), nameof(Photo.SubjectType), nameof(Photo.TakenAt), nameof(Photo.Width)],
        [typeof(PestTreatment)] = [nameof(PestTreatment.CaseId), nameof(PestTreatment.IsRelease), nameof(PestTreatment.Kind), nameof(PestTreatment.Mentions), nameof(PestTreatment.NewTrap), nameof(PestTreatment.NextDueOn), nameof(PestTreatment.OccurredOn), nameof(PestTreatment.OnTrap), nameof(PestTreatment.PlanRound), nameof(PestTreatment.PlanStepId), nameof(PestTreatment.PlantId), nameof(PestTreatment.RecipeId), nameof(PestTreatment.Skipped), nameof(PestTreatment.TreatedPlantIds)],
        [typeof(Seller)] = [nameof(Seller.MergedIntoId)],
        [typeof(Place)] = [nameof(Place.RoomId), nameof(Place.MergedIntoId), nameof(Place.Outdoors), nameof(Place.FrostFree), nameof(Place.Windows), nameof(Place.SunHours), nameof(Place.FromWindow), nameof(Place.InTheWay), nameof(Place.LeftOn), nameof(Place.RoundOrder), nameof(Place.Map)],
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

    [Theory]
    [InlineData(PlantStatus.Sold, "Sold for")]
    [InlineData(PlantStatus.GivenAway, "Swapped for")]
    public async Task What_a_plant_left_for_goes_by_how_it_left(PlantStatus status, string name)
    {
        var opened = new Plant { Nickname = "Plant", Status = PlantStatus.Active };
        var edit = new RecordEdit<Plant>(opened);
        var mine = Left(opened, status, "Neighbour", "A cutting");
        var newer = Left(opened, status, "Cousin", "A pot");
        newer.UpdatedAt = opened.UpdatedAt.AddMinutes(1);

        await edit.SaveAsync(mine, _ => Task.FromResult<Plant?>(newer), (_, _) => Task.CompletedTask);

        var conflict = Assert.Single(edit.Conflicts, c => c.Fields.Contains(nameof(Plant.LeftFor)));
        foreach (var version in new[] { mine, newer })
            Assert.Contains(name, RecordFieldText.Lines(conflict, version, _ => null).Select(l => l.Label));
    }

    [Fact]
    public async Task A_plant_in_no_room_says_so()
    {
        var (first, second) = (Guid.NewGuid(), Guid.NewGuid());
        var opened = new Plant { Nickname = "Plant", PlaceId = first };
        var edit = new RecordEdit<Plant>(opened);
        var (mine, newer) = (opened.Copy(), opened.Copy());
        mine.PlaceId = null;
        newer.PlaceId = second;
        newer.UpdatedAt = opened.UpdatedAt.AddMinutes(1);

        await edit.SaveAsync(mine, _ => Task.FromResult<Plant?>(newer), (_, _) => Task.CompletedTask);

        var conflict = Assert.Single(edit.Conflicts);
        Assert.Equal("No room", Assert.Single(RecordFieldText.Lines(conflict, mine, _ => "Kitchen")).Text);
        Assert.Equal("Kitchen", Assert.Single(RecordFieldText.Lines(conflict, newer, _ => "Kitchen")).Text);
    }

    private static Plant Left(Plant plant, PlantStatus status, string to, string what)
    {
        var left = plant.Copy();
        (left.Status, left.LeftTo, left.LeftFor) = (status, to, what);
        return left;
    }
}
