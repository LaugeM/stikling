namespace Stikling.Core.Edits;

/// <summary>
/// The record was written by someone else after it was read, so the write was turned down and nothing was
/// stored. Only thrown for a record with <see cref="Models.Entity.WritesOver"/> set. The pages show its message and
/// keep what was typed, as they do for anything else that can't be saved.
/// </summary>
public sealed class RecordChangedException() : InvalidOperationException(Resources.Shared.RecordChangedAgain);
