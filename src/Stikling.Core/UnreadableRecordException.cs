namespace Stikling.Core;

/// <summary>Safe to report. A decoding exception or its message can contain the person's data.</summary>
public sealed class UnreadableRecordException(string store) : Exception($"Cannot read a record in {store}.");
