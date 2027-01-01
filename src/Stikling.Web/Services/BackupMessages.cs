using Stikling.Core.Text;
using Strings = Stikling.Web.Resources;
using static Stikling.Core.Text.Format;

namespace Stikling.Web.Services;

/// <summary>The same download, folder and missing media details wherever a backup is offered.</summary>
public static class BackupMessages
{
    public static string Import(ImportSummary summary)
    {
        var message = summary switch
        {
            { ChangedRecords: true } =>
                F(Strings.Account.BackupRestored,
                    Plural.Of(summary.Added, Strings.Account.NewItem_One, Strings.Account.NewItem_Other), summary.Updated,
                    Plural.Of(summary.Photos, Strings.Account.Photo_One, Strings.Account.Photo_Other))
                + (summary.BroughtBack > 0 ? " " + Plural.Of(summary.BroughtBack, Strings.Account.BackupBroughtBack_One, Strings.Account.BackupBroughtBack_Other) : "")
                + (summary.Kept > 0 ? " " + Plural.Of(summary.Kept, Strings.Account.BackupUpToDate_One, Strings.Account.BackupUpToDate_Other) : ""),
            { Photos: > 0 } => F(Strings.Account.BackupPicturesBack, Plural.Of(summary.Photos, Strings.Account.Photo_One, Strings.Account.Photo_Other)),
            { Files: > 0 } => "",
            _ => Strings.Account.BackupAlreadyHere
        };
        if (summary.Files == 0)
            return message;
        var files = Plural.Of(summary.Files, Strings.Account.BackupFilesBack_One, Strings.Account.BackupFilesBack_Other);
        return message.Length == 0 ? files : message + " " + files;
    }

    public static string Export(BackupExport made)
    {
        var plants = Labels.Plants(made.Counts.Plants);
        var cuttings = Plural.Of(made.Counts.Propagations, Strings.Account.Propagation_One, Strings.Account.Propagation_Other);
        var photos = Plural.Of(made.Counts.Photos, Strings.Account.Photo_One, Strings.Account.Photo_Other);
        var message = made switch
        {
            { Folder: { } folder, FolderFailed: true } => F(Strings.BackupFolder.Split, plants, cuttings, photos, folder),
            { Folder: { } folder } => F(Strings.BackupFolder.SavedInFolder, plants, cuttings, photos, folder),
            _ => F(Strings.Account.BackupSaved, plants, cuttings, photos)
        };
        if (made.FolderFailed && made.Folder is null)
            message += " " + Strings.BackupFolder.FolderFailed;
        if (made.Small)
            message += " " + Strings.BackupFolder.SavedSmall;
        if (made.Parts > 1)
            message += " " + F(Strings.BackupFolder.SavedParts, made.Parts);
        if (made.MissingPhotos > 0)
            message += " " + Plural.Of(made.MissingPhotos, Strings.Account.BackupPhotosLeftOut_One, Strings.Account.BackupPhotosLeftOut_Other);
        if (made.MissingFiles > 0)
            message += " " + Plural.Of(made.MissingFiles, Strings.Account.BackupFilesLeftOut_One, Strings.Account.BackupFilesLeftOut_Other);
        return message;
    }

    public static string SafetyCopy(BackupExport saved) => saved switch
    {
        { Folder: { } folder, FolderFailed: true } => F(Strings.BackupFolder.CheckedSplit, saved.Parts, folder, saved.FirstFile),
        { Folder: { } folder, Parts: > 1 } => F(Strings.BackupFolder.SavedAsPartsFolder, saved.Parts, folder, saved.FirstFile),
        { Folder: { } folder } => F(Strings.BackupFolder.SavedAsFolder, saved.FirstFile, folder),
        { Parts: > 1 } => F(Strings.BackupFolder.SavedAsParts, saved.Parts, saved.FirstFile),
        _ => F(Strings.Account.BackupSavedAs, saved.FirstFile)
    };
}
