using System.Text.Json;
using System.Text.Json.Serialization;
using Strings = Stikling.Core.Resources;

using Stikling.Core.Models.Json;

namespace Stikling.Core.Models;

/// <summary>
/// How variegated a new leaf is, from a leaf that has gone green again to one with no green at all.
/// Kept as text, so the order here is only the order the choices are offered in.
/// </summary>
public enum Variegation
{
    /// <summary>The leaf has lost its variegation and is plain green.</summary>
    Reverted,

    Low,

    Medium,

    High,

    AllWhite
}

/// <summary>
/// A new leaf on a plant or a cutting, with how variegated it is. Each leaf is a record of its own,
/// so two devices logging leaves only add records and never overwrite each other.
/// </summary>
public sealed class Leaf : Entity
{
    /// <summary>Plant or Propagation.</summary>
    public SubjectType SubjectType { get; set; } = SubjectType.Plant;

    public Guid SubjectId { get; set; }

    public DateOnly On { get; set; }

    /// <summary>
    /// Null when a later version wrote a rating this one doesn't know. Such a leaf is kept but
    /// ignored by the log and the trend, so it isn't lost and doesn't stop anything loading.
    /// </summary>
    [JsonConverter(typeof(TolerantNullableEnumConverter<Variegation>))]
    public Variegation? Rating { get; set; }

    public string? Note { get; set; }

    /// <summary>The history line written with the leaf, so removing the leaf takes it off again.</summary>
    public Guid? TimelineEntryId { get; set; }

    public Leaf Copy() => (Leaf)MemberwiseClone();

    public IReadOnlyList<string> Validate(DateOnly today)
    {
        var errors = new List<string>();
        if (SubjectId == Guid.Empty)
            errors.Add(Strings.Pests.LeafNeedsSubject);
        if (Rating is null)
            errors.Add(Strings.Pests.LeafPickRating);
        if (On > today)
            errors.Add(Strings.Pests.LeafInFuture);
        return errors;
    }
}
