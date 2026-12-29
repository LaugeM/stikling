using Stikling.Core.Edits;
using Stikling.Core.Models;

namespace Stikling.Core.Away;

public interface ISitterSheetRepository : IRepository<SitterSheet>
{
    /// <summary>Sets the normal save dates and creates the sheet only if nobody has filled its id, even with a deletion.</summary>
    Task<bool> CreateIfMissingAsync(SitterSheet sheet);
}

/// <summary>The choices behind the plant-sitter sheet, kept as one record.</summary>
public sealed class SitterSheetService(ISitterSheetRepository sheets)
{
    /// <summary>The saved sheet, or an unsaved default when nothing has been chosen yet.</summary>
    public async Task<SitterSheet> GetAsync() =>
        await sheets.GetAsync(SitterSheet.SheetId) ?? new SitterSheet();

    /// <summary>Saves a sheet with something typed in it, or stops to ask when the same text was changed elsewhere.</summary>
    public async Task<EditOutcome> SaveAsync(SitterSheet draft, RecordEdit<SitterSheet> edit)
    {
        if (!await TryFirstWriteAsync(draft))
            return await edit.SaveAsync(draft, sheets);
        edit.AcceptCreated(draft);
        return EditOutcome.Done;
    }

    /// <summary>Makes one choice on the newest sheet, and shows it on <paramref name="sheet"/>. The first choice stores the sheet.</summary>
    public async Task ChangeAsync(SitterSheet sheet, Action<SitterSheet> change)
    {
        if (await TryFirstWriteAsync(sheet, change))
            return;
        await sheets.ChangeAsync(sheet, s =>
        {
            change(s);
            return true;
        });
    }

    // Another tab can fill the sheet's fixed id between our read and our first write. If it does, the caller
    // makes just its own choice on the newer sheet, or asks about a note changed in both places.
    private async Task<bool> TryFirstWriteAsync(SitterSheet shown, Action<SitterSheet>? change = null)
    {
        if (await sheets.GetWithDeletedAsync(SitterSheet.SheetId) is not null)
            return false;

        var first = shown.Copy();
        change?.Invoke(first);
        if (!await sheets.CreateIfMissingAsync(first))
            return false;
        RecordMerge.CopyTo(shown, first);
        return true;
    }
}
