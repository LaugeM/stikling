using System.Text.Json;
using System.Text.Json.Serialization;

using Strings = Stikling.Core.Resources;

using Stikling.Core.Models.Json;

namespace Stikling.Core.Models;

/// <summary>What a stocktake found for a plant: it's here, it can't be found, or its label is lost.</summary>
public enum StocktakeAnswer
{
    /// <summary>The plant was found where it belongs.</summary>
    Here,

    /// <summary>The plant couldn't be found anywhere it should be.</summary>
    NotFound,

    /// <summary>The plant was found but its label is gone, so it can't be told apart.</summary>
    LabelLost,
}

/// <summary>
/// One answer in a stocktake: a plant was marked Here, Can't find it or Label lost on a day.
/// A stocktake only confirms a plant still exists, so an answer is its own record and logs
/// nothing else, and two people doing different rooms add to each other cleanly on sync.
/// </summary>
public sealed class StocktakeEntry : Entity
{
    public Guid PlantId { get; set; }

    /// <summary>The whole day the plant was marked.</summary>
    public DateOnly On { get; set; }

    /// <summary>
    /// Null when a later version wrote an answer this one doesn't know. Such an answer is kept
    /// but ignored, so it isn't lost and doesn't stop anything loading.
    /// </summary>
    [JsonConverter(typeof(TolerantNullableEnumConverter<StocktakeAnswer>))]
    public StocktakeAnswer? Answer { get; set; }

    public IReadOnlyList<string> Validate(DateOnly today)
    {
        var errors = new List<string>();
        if (PlantId == Guid.Empty)
            errors.Add(Strings.Plants.ErrStocktakeNeedsPlant);
        if (Answer is null)
            errors.Add(Strings.Plants.ErrStocktakePickAnswer);
        if (On == default)
            errors.Add(Strings.Plants.ErrStocktakeNeedsDay);
        else if (On > today)
            errors.Add(Strings.Plants.ErrStocktakeInFuture);
        return errors;
    }
}
