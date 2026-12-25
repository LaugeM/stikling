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
