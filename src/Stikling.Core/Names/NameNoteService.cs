using Stikling.Core.Edits;
using Stikling.Core.Models;
using Strings = Stikling.Core.Resources;

namespace Stikling.Core.Names;

public interface INameNoteRepository : IRepository<NameNote>
{
    /// <summary>Every note stored, deleted ones too, so writing on a name again can bring its note back.</summary>
    Task<IReadOnlyList<NameNote>> GetStoredAsync();
}

/// <summary>
/// The person's own notes on a genus, species or cultivar. A note is found by the name it is on, with
/// an old name followed to the one it goes by now, so a plant that still has the old name finds the
/// note written on the current one.
/// </summary>
public sealed class NameNoteService(INameNoteRepository notes, PlantNameService names)
{
    /// <summary>
    /// The key a note on this name has, from names that are already the current ones. Null when the
    /// level needs a part the name doesn't have. The species is left out of a cultivar's key, since
    /// a cultivar belongs to its genus and plants of it aren't always written down with the species.
    /// </summary>
    public static string? KeyOf(NameLevel level, string? genus, string? species, string? cultivar)
    {
        var g = NameKey.Of(genus);
        if (g.Length == 0)
            return null;
        switch (level)
        {
            case NameLevel.Genus:
                return g;
            case NameLevel.Species:
                var s = NameKey.Of(species);
                return s.Length == 0 ? null : $"{g} {s}";
            default:
                var c = NameKey.Of(PlantNames.Cultivar(cultivar));
                return c.Length == 0 ? null : $"{g}|{c}";
        }
    }

    /// <summary>The note on this name, or null when there is none.</summary>
    public async Task<NameNote?> GetAsync(NameLevel level, string? genus, string? species = null, string? cultivar = null)
    {
        var (g, s) = (await names.GetDictionaryAsync()).Current(genus, species);
        var key = KeyOf(level, g, s, cultivar);
        return key is null ? null : await notes.GetAsync(NameNote.IdFor(level, key));
    }

    /// <summary>The notes a plant's names have, genus first and cultivar last. Only the ones that are written.</summary>
    public async Task<IReadOnlyList<NameNote>> ForNameAsync(string? genus, string? species, string? cultivar)
    {
        var result = new List<NameNote>();
        foreach (var level in Enum.GetValues<NameLevel>())
        {
            if (await GetAsync(level, genus, species, cultivar) is { } note)
                result.Add(note);
        }
        return result;
    }

    /// <summary>
    /// Writes the note on a name. Text with nothing in it removes the note. A note that was removed
    /// is brought back by writing on the name again, since both have the same id. Returns the note,
    /// or null when it was removed.
    /// </summary>
    public async Task<NameNote?> SaveAsync(NameLevel level, string? genus, string? species, string? cultivar, string? text)
    {
        var (g, s) = (await names.GetDictionaryAsync()).Current(genus, species);
        var key = KeyOf(level, g, s, cultivar) ?? throw new InvalidOperationException(Strings.NameNotes.NoteNeedsName);
        var id = NameNote.IdFor(level, key);
        var trimmed = (text ?? "").Trim();

        var holder = (await notes.GetStoredAsync()).FirstOrDefault(n => n.Id == id);
        if (trimmed.Length == 0)
        {
            if (holder is { IsDeleted: false })
                await notes.DeleteAsync(id);
            return null;
        }

        if (holder is { IsDeleted: false } && holder.Text == trimmed)
            return holder;

        var note = holder ?? new NameNote { Id = id };
        note.Level = level;
        note.Key = key;
        note.Text = trimmed;
        note.DeletedAt = null;
        if (note.Validate().Count > 0)
            throw new InvalidOperationException(note.Validate()[0]);
        await notes.SaveAsync(note);
        return note;
    }

    /// <summary>
    /// Starts writing on a name from the note the page shows, or from an empty one when it shows none, so a note that
    /// another device wrote on it meanwhile is found.
    /// </summary>
    public async Task<SheetEdit<NameNote>> EditAsync(NameNote? shown, NameLevel level, string? genus, string? species, string? cultivar)
    {
        if (shown is not null)
            return new(shown);
        var (g, s) = (await names.GetDictionaryAsync()).Current(genus, species);
        var key = KeyOf(level, g, s, cultivar) ?? throw new InvalidOperationException(Strings.NameNotes.NoteNeedsName);
        var note = new NameNote { Id = NameNote.IdFor(level, key), Level = level, Key = key };
        // One removed before this is written over, and one removed after it is asked about
        if (await notes.GetWithDeletedAsync(note.Id) is { IsDeleted: true } removed)
            note.UpdatedAt = removed.UpdatedAt;
        return new(note);
    }

    /// <summary>
    /// Saves what was written on a name, unless it has to ask first because the note was changed or removed elsewhere.
    /// Text with nothing in it removes the note.
    /// </summary>
    public async Task<EditOutcome> SaveAsync(SheetEdit<NameNote> sheet, string? text)
    {
        var trimmed = (text ?? "").Trim();
        var stored = await notes.GetWithDeletedAsync(sheet.Id);
        if (stored is not { IsDeleted: false })
        {
            // Nothing to take away, and a name that had no note gets its first one, also over one removed before the
            // writing began
            if (trimmed.Length == 0)
                return EditOutcome.Done;
            if (sheet.Opened.Text.Length == 0 && (stored is null || stored.UpdatedAt == sheet.Opened.UpdatedAt))
            {
                var note = stored ?? sheet.Opened;
                (note.Level, note.Key, note.Text, note.DeletedAt) = (sheet.Opened.Level, sheet.Opened.Key, trimmed, null);
                if (note.Validate() is { Count: > 0 } errors)
                    return new EditOutcome(false, errors);
                await notes.SaveAsync(note);
                RecordMerge.CopyTo(sheet.Shown, note);
                return EditOutcome.Done;
            }
        }
        return await sheet.SaveAsync(n => n.Text = trimmed, notes.GetWithDeletedAsync,
            (_, note) => note.Text.Length == 0 ? notes.DeleteAsync(note.Id) : notes.SaveAsync(note), n => n.Validate());
    }
}
