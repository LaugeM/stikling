namespace Stikling.Core.Edits;

/// <summary>
/// The record was written by someone else after it was read, so the write was turned down and nothing was
/// stored. Only thrown for a record with <see cref="Models.Entity.WritesOver"/> set.
/// </summary>
public sealed class RecordChangedException() : Exception(Resources.Shared.RecordChangedAgain);
