namespace Stikling.Core;

/// <summary>
/// Safe to report. A decoding exception or its message can contain the person's data. The message is shown
/// where a form says why it couldn't save, so it is in the app's language.
/// </summary>
public sealed class UnreadableRecordException(string store) : Exception(Resources.Shared.UnreadableRecord)
{
    /// <summary>The store the record is in, one of the names in <see cref="Sync.RecordKinds"/>.</summary>
    public string Store { get; } = store;
}
