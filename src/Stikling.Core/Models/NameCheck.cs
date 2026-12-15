using System.Text.Json.Serialization;

namespace Stikling.Core.Models;

/// <summary>
/// How a plant's name was checked: the seller's tag it came with, a society's list, a key, or
/// someone who knows. Stored as text rather than as a value in an enum, so a way added later reads
/// as <see cref="Other"/> here instead of stopping the record from loading, and the text a later
/// version wrote is kept as it is.
/// </summary>
public static class NameCheckHow
{
    public const string SellerTag = "sellerTag";
    public const string SocietyList = "societyList";
    public const string Key = "key";
    public const string Person = "person";

    /// <summary>Anything this version doesn't know, and a check with no way said.</summary>
    public const string Other = "other";

    /// <summary>The ways a name can be checked, in the order they are offered.</summary>
    public static readonly IReadOnlyList<string> All = [SellerTag, SocietyList, Key, Person, Other];

    /// <summary>
    /// The way a check was made, read from the text it was stored as: matched without case or spaces
    /// around it, and anything this version doesn't know reads as <see cref="Other"/>. Null when
    /// nothing was written.
    /// </summary>
    public static string? Read(string? how)
    {
        var text = how?.Trim();
        if (string.IsNullOrEmpty(text))
            return null;
        foreach (var way in All)
        {
            if (string.Equals(text, way, StringComparison.OrdinalIgnoreCase))
                return way;
        }
        return Other;
    }
}

/// <summary>
/// One time a plant's unsure name was checked: on a day, how it was checked, and an own photo of the
/// plant kept as the evidence, like the flower or the underside of a leaf. Each check is a record of
/// its own, so a name checked twice keeps both, and a check never changes the plant or its name.
/// </summary>
public sealed class NameCheck : Entity
{
    public Guid PlantId { get; set; }

    /// <summary>The whole day the name was checked.</summary>
    public DateOnly CheckedOn { get; set; }

    /// <summary>
    /// How it was checked, as text: one of <see cref="NameCheckHow.All"/>, or what a later version
    /// wrote, which reads as <see cref="NameCheckHow.Other"/> and is kept as it is.
    /// </summary>
    public string? How { get; set; }

    /// <summary>
    /// An own photo of the same plant kept as the evidence. Null when there is none, and when the
    /// photo is gone the check still reads.
    /// </summary>
    public Guid? PhotoId { get; set; }

    /// <summary>How it was checked, for reading: an unknown way reads as Other. Null when nothing was said.</summary>
    [JsonIgnore]
    public string? KnownHow => NameCheckHow.Read(How);

    public IReadOnlyList<string> Validate(DateOnly today)
    {
        var errors = new List<string>();
        if (PlantId == Guid.Empty)
            errors.Add("A name check needs a plant.");
        if (CheckedOn == default)
            errors.Add("A name check needs a day.");
        else if (CheckedOn > today)
            errors.Add("That day hasn't come yet.");
        return errors;
    }
}
