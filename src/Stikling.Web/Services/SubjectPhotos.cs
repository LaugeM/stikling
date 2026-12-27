using Microsoft.AspNetCore.Components;
using Stikling.Core.Edits;
using Stikling.Core.Models;
using Stikling.Core.Plants;
using Stikling.Core.Propagations;
using Stikling.Core.Timeline;

namespace Stikling.Web.Services;

/// <summary>
/// Saves the photo chosen in a file input straight onto a plant's or propagation's history, for the
/// places that take a photo without opening its page (the photo round on Today and going round).
/// </summary>
public sealed class SubjectPhotos(
    PhotoService photos, TimelineService timeline, IPlantRepository plants, IPropagationRepository propagations,
    CollectionsService collections)
{
    /// <summary>
    /// Saves the photos in <paramref name="input"/>. The first photo of something becomes its cover,
    /// the same as on its own page. Returns what to tell the person and whether anything was saved.
    /// </summary>
    public async Task<(string? Message, bool Saved)> TakeAsync(ElementReference input, Entity subject)
    {
        var subjectType = subject is Plant ? SubjectType.Plant : SubjectType.Propagation;
        var result = await photos.SaveFromInputAsync(input, subjectType, subject.Id);
        return await FinishAsync(subject, result);
    }

    /// <summary>
    /// Puts photos that are already stored on the subject's history, the second half of
    /// <see cref="TakeAsync"/>, for the camera and the share inbox that store them themselves. The
    /// first photo of something becomes its cover. Returns what to tell the person and whether
    /// anything was saved.
    /// </summary>
    public async Task<(string? Message, bool Saved)> FinishAsync(Entity subject, PhotoSaveResult result)
    {
        var message = result.Message(guessesMatter: false);
        if (result.Saved.Count == 0)
            return (message, false);

        var subjectType = subject is Plant ? SubjectType.Plant : SubjectType.Propagation;
        // A helper can add photos but not change the plant, so its cover is left as it is
        var canEdit = (await collections.GetAccessAsync()).CanEdit;
        await timeline.AddPhotosAsync(subjectType, subject.Id, result.Saved, asNotes: !canEdit);
        if (canEdit)
            await SetCoverAsync(subject, PhotoEntries.Cover(result.Saved).Id);
        return (message, true);
    }

    private async Task SetCoverAsync(Entity subject, Guid photoId)
    {
        switch (subject)
        {
            case Plant { CoverPhotoId: null } plant:
                await plants.ChangeAsync(plant, p =>
                {
                    if (p.CoverPhotoId is not null)
                        return false;
                    p.CoverPhotoId = photoId;
                    return true;
                });
                break;
            case Propagation { CoverPhotoId: null } propagation:
                await propagations.ChangeAsync(propagation, p =>
                {
                    if (p.CoverPhotoId is not null)
                        return false;
                    p.CoverPhotoId = photoId;
                    return true;
                });
                break;
        }
    }
}
