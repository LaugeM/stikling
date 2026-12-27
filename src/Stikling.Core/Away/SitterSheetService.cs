using Stikling.Core.Edits;
using Stikling.Core.Models;

namespace Stikling.Core.Away;

public interface ISitterSheetRepository : IRepository<SitterSheet>
{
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
        if (await sheets.GetWithDeletedAsync(SitterSheet.SheetId) is not null)
            return await edit.SaveAsync(draft, sheets);
        await sheets.SaveAsync(draft);
        return EditOutcome.Done;
    }

    /// <summary>Makes one choice on the newest sheet, and shows it on <paramref name="sheet"/>. The first choice stores the sheet.</summary>
    public async Task ChangeAsync(SitterSheet sheet, Action<SitterSheet> change)
    {
        if (await sheets.GetWithDeletedAsync(SitterSheet.SheetId) is null)
        {
            change(sheet);
            await sheets.SaveAsync(sheet);
            return;
        }
        await sheets.ChangeAsync(sheet, s =>
        {
            change(s);
            return true;
        });
    }
}
