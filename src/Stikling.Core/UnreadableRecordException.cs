using Strings = Stikling.Core.Resources;

namespace Stikling.Core;

/// <summary>
/// A record this version of the app can't read stood in the way. It carries the store's name and nothing of the
/// record, and its message is for the person.
/// </summary>
public sealed class UnreadableRecordException(string store) : Exception(Strings.Shared.UnreadableRecord)
{
    public string Store { get; } = store;
}
