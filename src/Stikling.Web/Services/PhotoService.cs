using Microsoft.AspNetCore.Components;
using Microsoft.JSInterop;
using Stikling.Core.Edits;
using Stikling.Core.Models;
using Stikling.Core.Photos;
using Stikling.Core.Text;
using Stikling.Core.Tidy;
using Stikling.Core.Timeline;
using Strings = Stikling.Web.Resources;

namespace Stikling.Web.Services;

/// <summary>What a send to the API answered: the HTTP status, and the Retry-After in seconds when it sent one.</summary>
public sealed record SendStatus(int Status, int RetryAfter);

/// <param name="Undated">Photos with no date of their own, whose day is only a guess.</param>
public sealed record PhotoSaveResult(IReadOnlyList<Photo> Saved, int Failed, int Undated)
{
    /// <summary>
    /// What to tell the user afterwards, or null when all went well. The guessed days are left out
    /// when they don't matter: a fresh camera photo is taken now, and a day picked by hand dates them all.
    /// </summary>
    public string? Message(bool guessesMatter)
    {
        var lines = new List<string>();

        if (Failed > 0)
            lines.Add(Plural.Of(Failed, Strings.Shared.PhotoSkipped_One, Strings.Shared.PhotoSkipped_Other));

        if (Undated > 0 && guessesMatter)
            lines.Add(Plural.Of(Undated, Strings.Shared.PhotoUndated_One, Strings.Shared.PhotoUndated_Other));

        return lines.Count == 0 ? null : string.Join(" ", lines);
    }
}

/// <summary>
/// Saves and shows photos. Image data is handled by wwwroot/js/photos.js;
/// the metadata goes through <see cref="IPhotoRepository"/>.
/// </summary>
public sealed class PhotoService(IJSRuntime js, IPhotoRepository photos, TimeProvider time) : JsModule(js, ModulePath), IRemovedPhotoImages
{
    internal const string ModulePath = "./js/photos.js";

    /// <summary>What photos.js returns for one stored image.</summary>
    public sealed record SavedFile(string Id, int Width, int Height, string? CameraDate, string? FileName, DateTimeOffset FileDate);

    /// <summary>What photos.js and googlephotos.js return after storing images.</summary>
    public sealed record SaveResponse(List<SavedFile> Saved, int Failed);

    /// <summary>Stores the files chosen in <paramref name="input"/> as photos of the given subject.</summary>
    public async Task<PhotoSaveResult> SaveFromInputAsync(
        ElementReference input, SubjectType subjectType, Guid subjectId, bool reference = false, bool record = true)
    {
        // With record off the images aren't put on the list to send yet, since there is no record
        // to send them for: RecordSavedAsync does that once the record is written
        var response = await (await Module).InvokeAsync<SaveResponse>("saveFromInput", input, record);
        return await RecordAsync(response, subjectType, subjectId, reference, record);
    }

    /// <summary>
    /// Makes photo records for images already stored by photos.js, whether they came from a file
    /// input or from Google Photos. Dates are picked from the camera, the file name and the file date.
    /// With <paramref name="record"/> off only the Photo objects are made and the caller writes them later
    /// with <see cref="RecordSavedAsync"/>.
    /// </summary>
    public async Task<PhotoSaveResult> RecordAsync(
        SaveResponse response, SubjectType subjectType, Guid subjectId, bool reference = false, bool record = true)
    {
        var saved = new List<Photo>(response.Saved.Count);
        var undated = 0;

        foreach (var file in response.Saved)
        {
            var (takenAt, source) = PhotoDates.Pick(file.CameraDate, file.FileName, file.FileDate, time);
            if (source != PhotoDateSource.Camera)
                undated++;

            saved.Add(new Photo
            {
                Id = Guid.Parse(file.Id),
                SubjectType = subjectType,
                SubjectId = subjectId,
                TakenAt = takenAt,
                Width = file.Width,
                Height = file.Height,
                IsReference = reference
            });
        }

        if (record && saved.Count > 0)
            await photos.AddManyAsync(saved);

        return new PhotoSaveResult(saved, response.Failed, undated);
    }

    /// <summary>
    /// Fetches an image from this app's own files and stores it under the given id. Returns its
    /// size. Throws when it can't be fetched or read.
    /// </summary>
    public async Task<(int Width, int Height)> SaveFromUrlAsync(string url, Guid id)
    {
        var size = await (await Module).InvokeAsync<ImageSize>("saveFromUrl", url, id);
        return (size.Width, size.Height);
    }

    private sealed record ImageSize(int Width, int Height);

    /// <summary>
    /// Writes the records of photos whose image data was stored with <c>record: false</c>, once what
    /// they belong to is saved. Until then only the image data exists, so nothing is left in the records.
    /// </summary>
    public async Task RecordSavedAsync(IEnumerable<Photo> saved)
    {
        var list = saved as IReadOnlyList<Photo> ?? saved.ToList();
        if (list.Count == 0)
            return;

        await photos.AddManyAsync(list);

        // The images were stored without being queued to send, so queue them now that the records are there
        await (await Module).InvokeVoidAsync("queueUploads", list.Select(p => p.Id).ToArray());
    }

    /// <summary>An address usable in &lt;img src&gt;, or null if the photo is missing.</summary>
    public async Task<string?> GetUrlAsync(Guid id, bool thumbnail) =>
        await (await Module).InvokeAsync<string?>("getUrl", id, thumbnail);

    /// <summary>A photo's frame changed, so everywhere it's shown cropped can move it.</summary>
    public event Action<Photo>? FrameChanged;

    /// <summary>The photo's details, like its size and frame, or null when it's deleted or missing.</summary>
    public Task<Photo?> GetDetailsAsync(Guid id) => photos.GetAsync(id);

    /// <summary>Saves how the photo sits where it's cropped. The image itself isn't touched.</summary>
    public async Task SetFrameAsync(Photo photo, PhotoFrame? frame)
    {
        var changed = await photos.ChangeAsync(photo, p =>
        {
            p.Frame = frame;
            return true;
        });
        if (changed)
            FrameChanged?.Invoke(photo);
    }

    /// <summary>
    /// Saves the line on what the photo shows, or stops to ask when another one was written somewhere else. Nothing
    /// is written when it's the same as before.
    /// </summary>
    /// <returns>Not saved and no errors means that <paramref name="sheet"/> asks something first, or that the photo is gone.</returns>
    public async Task<EditOutcome> SetDescriptionAsync(SheetEdit<Photo> sheet, string? description)
    {
        var tidy = PhotoText.TidyDescription(description);
        if (tidy == sheet.Shown.Description && !sheet.Edit.IsAsking)
            return new EditOutcome(true, []);
        return await sheet.SaveAsync(p => p.Description = tidy, photos.GetWithDeletedAsync, (_, p) => photos.UpdateAsync(p));
    }

    /// <summary>
    /// Moves a photo to the reference photos of its plant or propagation, or back to its history.
    /// Its timeline entry is not touched, so a photo moved back is where it was.
    /// </summary>
    public Task SetReferenceAsync(Photo photo, bool reference) => photos.ChangeAsync(photo, p =>
    {
        if (p.IsReference == reference)
            return false;
        p.IsReference = reference;
        return true;
    });

    /// <summary>The stored image data, for writing into a backup. Null when it's missing.</summary>
    public async Task<byte[]?> GetBytesAsync(Guid id, bool thumbnail) =>
        await (await Module).InvokeAsync<byte[]?>("getBytes", id, thumbnail);

    /// <summary>True when the photo's image data is on this device.</summary>
    public async Task<bool> HasBytesAsync(Guid id) =>
        await (await Module).InvokeAsync<bool>("hasBytes", id);

    /// <summary>Puts image data back from a backup. An image the backup doesn't have is null, and what is here of it stays.</summary>
    public async Task PutBytesAsync(Guid id, byte[]? bytes, byte[]? thumbnail) =>
        await (await Module).InvokeVoidAsync("putBytes", id, bytes, thumbnail);

    /// <summary>
    /// Sends the image kept here to <paramref name="address"/>. The status is 0 when the image isn't
    /// on this device, or -1 when the address couldn't be reached.
    /// </summary>
    public async Task<SendStatus> UploadAsync(Uri address, string token, Guid id, bool thumbnail) =>
        await (await Module).InvokeAsync<SendStatus>("upload", address.ToString(), token, id, thumbnail);

    /// <summary>
    /// Fetches the image from <paramref name="address"/> and keeps it here. The status is -1 when the
    /// address couldn't be reached.
    /// </summary>
    public async Task<SendStatus> DownloadAsync(Uri address, string token, Guid id, bool thumbnail) =>
        await (await Module).InvokeAsync<SendStatus>("download", address.ToString(), token, id, thumbnail);

    /// <summary>
    /// Fetches the image of a photo on a public share link from <paramref name="address"/>, makes its
    /// thumbnail and keeps both as <paramref name="storeAs"/>. Returns false when it couldn't.
    /// </summary>
    public async Task<bool> FetchSharedAsync(Uri address, Guid storeAs) =>
        await (await Module).InvokeAsync<bool>("fetchShared", address.ToString(), storeAs);

    /// <summary>
    /// Removes the photo: its metadata is soft-deleted. The images stay on the device for 30 days, so it can be put
    /// back from Recently removed. <see cref="FreeOldDeletedAsync"/> frees them after that.
    /// </summary>
    public async Task DeleteAsync(Guid id) => await photos.DeleteAsync(id);

    /// <summary>Puts a photo that was put back on the list of images to send to the server.</summary>
    public async Task QueueUploadAsync(Guid id) =>
        await (await Module).InvokeVoidAsync("queueUpload", id);

    /// <summary>Frees the images of photos deleted more than 30 days ago. Run once when the app starts.</summary>
    public async Task FreeOldDeletedAsync() =>
        await (await Module).InvokeVoidAsync("freeOldDeleted", (time.GetUtcNow() - RemovedRules.Window).ToString("O"));

    /// <summary>Frees the image data only, for a photo whose metadata is already marked deleted.</summary>
    public async Task RemoveBytesAsync(Guid id) =>
        await (await Module).InvokeVoidAsync("remove", id);
}
