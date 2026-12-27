using Strings = Stikling.Web.Resources;
using Stikling.Core.People;
using Stikling.Core.Text;
using static Stikling.Core.Text.Format;

namespace Stikling.Web.Services;

/// <summary>What a collection is called on screen, the same everywhere a name is shown.</summary>
public static class CollectionText
{
    /// <summary>
    /// A name someone chose is shown as it is. One still called by the server's English default is
    /// "Your plants" or "Anna's plants", in the language of the app.
    /// </summary>
    public static string Name(RegisteredCollection collection) => Name(CollectionNames.Label(collection));

    public static string Name(CollectionLabel label) => label.Kind switch
    {
        CollectionLabelKind.Yours => Strings.People.NameYours,
        CollectionLabelKind.Owners => F(Strings.People.NameOwners, Possessive.Of(label.Text)),
        _ => label.Text,
    };

    /// <summary>What to call a copy on this device, to the person with this sign-in, or null when nobody is signed in.</summary>
    public static string Name(DeviceCopy copy, string? subject) => copy.LabelFor(subject) switch
    {
        { Kind: CollectionLabelKind.Named } label when CollectionNames.IsServerDefault(label.Text) => Strings.People.CopyDefaultName,
        { } label => Name(label),
        null => copy.CollectionId is null ? Strings.People.CopyNoCollection : Strings.People.CopyNoName,
    };

    /// <summary>Who kept a copy on this device, or null when it is the person's own or its name already says that nobody did.</summary>
    public static string? KeptBy(DeviceCopy copy, string? subject) => copy.OwnerFor(subject) switch
    {
        CopyOwner.Yours => null,
        CopyOwner.SomeoneElses => string.IsNullOrWhiteSpace(copy.PersonName) ? Strings.People.CopyKeptBySomeone : F(Strings.People.CopyKeptBy, copy.PersonName),
        _ => copy.CollectionId is null ? null : Strings.People.CopyKeptUnknown,
    };

    /// <summary>What is in a copy and nowhere else, or null when the server has all of it.</summary>
    public static string? Unsent(DeviceCopy copy)
    {
        if (copy.OnlyHere)
            return Strings.People.CopyOnlyHere;
        if (!copy.HasUnsent || copy.CollectionId is null)
            return null;

        var changes = copy.Pending > 0 ? Plural.Of(copy.Pending, Strings.People.CopyUnsentChanges_One, Strings.People.CopyUnsentChanges_Other) : null;
        var media = copy.Media > 0 ? Plural.Of(copy.Media, Strings.People.CopyUnsentMedia_One, Strings.People.CopyUnsentMedia_Other) : null;
        return string.Join(". ", new[] { changes, media }.Where(text => text is not null));
    }

    /// <summary>The line under a collection's name: whose it is and what the person can do in it.</summary>
    public static string Hint(RegisteredCollection collection)
    {
        if (collection.Gone)
            return Strings.People.CollectionGone;
        if (collection.IsOwner)
            return Strings.People.CollectionYours;

        var verb = RoleText.Verb(collection.Role, collection.ManagesPeople);
        return string.IsNullOrWhiteSpace(collection.OwnerName)
            ? F(Strings.People.CollectionSharedNoOwner, verb)
            : F(Strings.People.CollectionShared, collection.OwnerName, verb);
    }
}
