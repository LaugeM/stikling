using Strings = Stikling.Core.Resources;
using System.Text.Json;
using System.Text.Json.Serialization;
using static Stikling.Core.Text.Format;

using Stikling.Core.Models.Json;

namespace Stikling.Core.Models;

/// <summary>What a field of the person's own holds.</summary>
[JsonConverter(typeof(TolerantEnumConverter<OwnFieldKind>))]
public enum OwnFieldKind
{
    Text,
    Number,
    Date,
    Choice
}

/// <summary>What a field of the person's own is on. Only plants for now, so propagations can be added later without changing what is stored.</summary>
[JsonConverter(typeof(TolerantEnumConverter<OwnFieldSubject>))]
public enum OwnFieldSubject
{
    Plants
}

/// <summary>
/// A field the app doesn't have, like "Clone name" or "Awards", that someone added themselves and
/// fills in on their plants. A plant keeps its value in <see cref="Plant.OwnFields"/> under the id
/// of the field, as text, so removing a field leaves the values where they are.
/// </summary>
public sealed class OwnField : Entity
{
    // Must never change. The id of a new field is made from its name with this, so that two devices
    // that both add "Clone name" make the same record. Changing it would make them two again.
    public static readonly Guid IdNamespace = new("daac4675-de30-4de0-94a3-9ffa6a0db7fc");

    public const int MaxNameLength = 40;
    public const int MaxChoices = 50;

    public string Name { get; set; } = "";

    public OwnFieldKind Kind { get; set; } = OwnFieldKind.Text;

    /// <summary>The choices of a Choice field, in the order they are shown. Empty for the other kinds.</summary>
    public List<string> Choices { get; set; } = [];

    /// <summary>What the field is on. Only plants for now.</summary>
    public OwnFieldSubject For { get; set; } = OwnFieldSubject.Plants;

    /// <summary>
    /// A Text field that holds a web address, shown as a link that opens in a new tab when it starts
    /// with http or https. A flag and not a kind of its own, since a new <see cref="OwnFieldKind"/>
    /// would stop older versions reading the field. Ignored for the other kinds.
    /// </summary>
    public bool IsLink { get; set; }

    /// <summary>
    /// A Choice field where a plant can have more than one of the choices. The picks are kept in the
    /// same text value, one per line, so an older version shows them as plain text. Ignored for the other kinds.
    /// </summary>
    public bool SeveralPicks { get; set; }

    /// <summary>True when this is a Text field that holds a link.</summary>
    [JsonIgnore]
    public bool HoldsLink => Kind == OwnFieldKind.Text && IsLink;

    /// <summary>True when this is a Choice field that takes several picks.</summary>
    [JsonIgnore]
    public bool TakesSeveral => Kind == OwnFieldKind.Choice && SeveralPicks;

    /// <summary>The id a new field with this name gets. The same for "Clone name" and " clone name ".</summary>
    public static Guid IdFor(string name) => NameBasedId.For(IdNamespace, name.Trim().ToLowerInvariant());

    public OwnField Copy()
    {
        var copy = (OwnField)MemberwiseClone();
        copy.Choices = [.. Choices];
        return copy;
    }

    public IReadOnlyList<string> Validate()
    {
        var errors = new List<string>();
        if (string.IsNullOrWhiteSpace(Name))
            errors.Add(Strings.Shared.FieldNameRequired);
        else if (Name.Trim().Length > MaxNameLength)
            errors.Add(F(Strings.Shared.FieldNameLong, MaxNameLength));

        var choices = Choices ?? [];
        if (choices.Any(c => string.IsNullOrWhiteSpace(c)))
            errors.Add(Strings.Shared.FieldChoiceEmpty);
        if (choices.Any(c => c.Trim().Length > MaxNameLength))
            errors.Add(F(Strings.Shared.FieldChoiceLong, MaxNameLength));
        if (choices.Count > MaxChoices)
            errors.Add(F(Strings.Shared.FieldTooManyChoices, MaxChoices));
        if (choices.Select(c => c.Trim()).Distinct(StringComparer.CurrentCultureIgnoreCase).Count() != choices.Count)
            errors.Add(Strings.Shared.FieldChoiceTwice);
        return errors;
    }
}
