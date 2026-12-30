using Stikling.Core.Text;
using System.Text.Json;
using System.Text.Json.Serialization;
using Strings = Stikling.Core.Resources;

namespace Stikling.Core.Models;

/// <summary>
/// How the amounts in a mix are counted, if they're counted at all. A mix you mix by eye is
/// still a mix, so None is the default and a valid state, not a missing value.
/// </summary>
[JsonConverter(typeof(JsonStringEnumConverter<MixUnit>))]
public enum MixUnit
{
    None,
    Parts,
    Percent
}

/// <summary>One thing in a mix. The amount is optional, because it often isn't known.</summary>
public sealed class MixIngredient
{
    public string Name { get; set; } = "";

    public decimal? Amount { get; set; }

    /// <summary>
    /// The supply this ingredient comes out of, set once on the mix. It doesn't change the recipe, so
    /// linking one is not an edit of the mix. A supply that is gone is ignored.
    /// </summary>
    public Guid? SupplyId { get; set; }

    /// <summary>Fields this version of the app doesn't know, kept so saving doesn't erase what a newer version added.</summary>
    [JsonExtensionData]
    public Dictionary<string, JsonElement>? ExtensionData { get; set; }

    public MixIngredient Copy() => (MixIngredient)MemberwiseClone();
}

/// <summary>One ingredient and how many litres of it go into a batch.</summary>
public sealed record MixShare(string Name, decimal Litres);

/// <summary>
/// A soil mix you make yourself, saved under a name.
///
/// The order of the ingredients is the content: the first one is what there's most of. That's
/// how a mix gets described when the exact amounts were never measured, which is the usual case
/// when a batch gets topped up over time. Nothing is ever sorted automatically.
/// </summary>
public sealed class SoilMix : Entity
{
    public string? Name { get; set; }

    public string? Notes { get; set; }

    public MixUnit Unit { get; set; } = MixUnit.None;

    /// <summary>What's in it, most of first.</summary>
    public List<MixIngredient> Ingredients { get; set; } = [];

    /// <summary>
    /// When it stopped being mixed. A retired mix is off the picker, so old versions don't pile
    /// up in front of you, but the plants already in it still say so.
    /// </summary>
    public DateOnly? RetiredOn { get; set; }

    [JsonIgnore]
    public bool IsRetired => RetiredOn is not null;

    [JsonIgnore]
    public decimal Total => Ingredients.Sum(i => i.Amount ?? 0);

    /// <summary>True unless the mix is in percent and they don't reach 100.</summary>
    [JsonIgnore]
    public bool PercentAddsUp => Unit != MixUnit.Percent || Total == 100;

    /// <summary>The ingredients in order, for the line under a mix: "potting soil, bark, LECA".</summary>
    [JsonIgnore]
    public string Recipe => string.Join(", ", Named().Select(Describe));

    private string Describe(MixIngredient ingredient) => (Unit, ingredient.Amount) switch
    {
        (MixUnit.Parts, { } amount) => $"{Number(amount)} × {ingredient.Name.Trim()}",
        (MixUnit.Percent, { } amount) => $"{ingredient.Name.Trim()} {Number(amount)}%",
        _ => ingredient.Name.Trim()
    };

    /// <summary>An amount for showing, with the decimal sign of the language.</summary>
    public static string Number(decimal value) => ShownNumber.Of(value);

    private IEnumerable<MixIngredient> Named() =>
        Ingredients.Where(i => !string.IsNullOrWhiteSpace(i.Name));

    /// <summary>
    /// How much of each ingredient makes a batch of that many litres, in the order of the mix, or
    /// null when it can't be worked out: no amounts counted, an ingredient without one, or
    /// nothing to split. Parts and percent are both shares of the total, so they work the same.
    /// </summary>
    public IReadOnlyList<MixShare>? Batch(decimal litres)
    {
        var named = Named().ToList();

        if (litres <= 0 || Unit == MixUnit.None || named.Count == 0 || named.Any(i => i.Amount is null))
            return null;

        var total = named.Sum(i => i.Amount!.Value);
        if (total <= 0)
            return null;

        return [.. named.Select(i => new MixShare(i.Name.Trim(), litres * i.Amount!.Value / total))];
    }

    /// <summary>
    /// Every named ingredient with the litres of it in a batch of that size, or null for the litres when
    /// that can't be worked out (see <see cref="Batch"/>). The ingredient is the mix's own, so its
    /// supply link comes along.
    /// </summary>
    public IReadOnlyList<(MixIngredient Ingredient, decimal? Litres)> Portions(decimal litres)
    {
        var named = Named().ToList();
        var shares = Batch(litres);
        return [.. named.Select((ingredient, index) => (ingredient, shares?[index].Litres))];
    }

    /// <summary>True when a batch can be worked out, which is when the calculator is worth showing.</summary>
    [JsonIgnore]
    public bool CanMeasureOut => Batch(1) is not null;

    /// <summary>
    /// A volume to measure by eye: "1.5 L" from a litre up, whole millilitres under it. A pot of
    /// soil isn't measured any closer than that.
    /// </summary>
    public static string Volume(decimal litres) => litres < 1
        ? $"{ShownNumber.Of(Math.Round(litres * 1000, MidpointRounding.AwayFromZero), "0")} ml"
        : $"{ShownNumber.Of(Math.Round(litres, 1, MidpointRounding.AwayFromZero), "0.#")} L";

    /// <summary>A copy with its own ingredient list, so editing a draft can't change the original.</summary>
    public SoilMix Copy()
    {
        var copy = (SoilMix)MemberwiseClone();
        copy.Ingredients = [.. Ingredients.Select(i => i.Copy())];
        return copy;
    }

    /// <summary>The same mix under a new id, for saving an edit without changing what's in use.</summary>
    public SoilMix CopyAsNew(string name)
    {
        var copy = Copy();
        copy.Id = Guid.NewGuid();
        copy.Name = name;
        copy.CreatedAt = copy.UpdatedAt = default;
        copy.DeletedAt = null;
        copy.RetiredOn = null;
        return copy;
    }

    public void MoveUp(int index)
    {
        if (index > 0 && index < Ingredients.Count)
            (Ingredients[index - 1], Ingredients[index]) = (Ingredients[index], Ingredients[index - 1]);
    }

    public void MoveDown(int index)
    {
        if (index >= 0 && index < Ingredients.Count - 1)
            (Ingredients[index], Ingredients[index + 1]) = (Ingredients[index + 1], Ingredients[index]);
    }

    /// <summary>
    /// Drops the empty rows, and the amounts too when the mix doesn't count them, so what's
    /// stored is what was on screen.
    /// </summary>
    public void Tidy()
    {
        Ingredients = [.. Named().Select(i =>
        {
            var tidy = i.Copy();
            tidy.Name = i.Name.Trim();
            tidy.Amount = Unit == MixUnit.None ? null : i.Amount;
            return tidy;
        })];
    }

    public IReadOnlyList<string> Validate()
    {
        var errors = new List<string>();

        if (string.IsNullOrWhiteSpace(Name))
            errors.Add(Strings.Supplies.MixNeedsName);

        if (!Named().Any())
            errors.Add(Strings.Supplies.MixNeedsIngredient);

        if (Ingredients.Any(i => i.Amount < 0))
            errors.Add(Strings.Supplies.MixAmountNegative);

        // Percentages that don't reach 100 are said out loud, not refused: a mix you only half
        // remember is still worth writing down.
        return errors;
    }
}
