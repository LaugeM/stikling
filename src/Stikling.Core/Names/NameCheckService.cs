using Stikling.Core.Models;
using Stikling.Core.Plants;
using Stikling.Core.Timeline;

namespace Stikling.Core.Names;

/// <summary>
/// Checking the name of a plant whose name was unsure: the seller's tag it came with, a society's
/// list, a key, or a person, with an own photo of the plant as the evidence. A check is only ever
/// added. It changes nothing on the plant, not its name and not how sure it is, and it never changes
/// or replaces an earlier check.
/// </summary>
public sealed class NameCheckService(
    INameCheckRepository checks,
    IPlantRepository plants,
    IPhotoRepository photos,
    TimeProvider time)
{
    private DateOnly Today => time.Today();

    /// <summary>
    /// The plant's checks and whether its name is still unsure. The checks stay readable after the
    /// name becomes sure, so what was checked and how it was found out is kept.
    /// </summary>
    public async Task<NameCheckHistory> GetHistoryAsync(Guid plantId)
    {
        var plantTask = plants.GetAsync(plantId);
        var checksTask = checks.GetAllAsync();
        await Task.WhenAll(plantTask, checksTask);
        return new NameCheckHistory(
            plantId,
            NameChecks.NeedsChecking(plantTask.Result?.NameQualifier),
            NameChecks.For(checksTask.Result, plantId));
    }

    /// <summary>
    /// Adds a check on a day, with its own id. The way it was checked is kept as one of
    /// <see cref="NameCheckHow.All"/>, and a way this version doesn't know reads as Other. A photo
    /// that isn't an own photo of the same plant is left off, since another plant's photo is no
    /// evidence, and the plant itself is never saved.
    /// </summary>
    public async Task<NameCheck> AppendAsync(Guid plantId, DateOnly checkedOn, string? how = null, Guid? photoId = null)
    {
        var plant = await plants.GetAsync(plantId);
        if (!NameChecks.NeedsChecking(plant?.NameQualifier))
            throw new InvalidOperationException("A name check needs a plant with an unsure name.");

        var check = new NameCheck
        {
            PlantId = plantId,
            CheckedOn = checkedOn,
            How = NameCheckHow.Read(how) ?? NameCheckHow.Other,
            PhotoId = await EvidenceAsync(plantId, photoId)
        };
        if (check.Validate(Today).FirstOrDefault() is { } error)
            throw new InvalidOperationException(error);

        await checks.SaveAsync(check);
        return check;
    }

    /// <summary>The photo kept as the evidence, or null when it isn't a photo of this plant itself.</summary>
    private async Task<Guid?> EvidenceAsync(Guid plantId, Guid? photoId) =>
        photoId is { } id
        && await photos.GetAsync(id) is { IsReference: false, SubjectType: SubjectType.Plant } photo
        && photo.SubjectId == plantId
            ? id
            : null;
}
