using Stikling.Core.Models;
using Stikling.Web.Services;

namespace Stikling.Web.Tests;

public class CoverPhotosTests
{
    private readonly InMemoryPhotos photos = new();

    private Photo Saved(bool isReference = false)
    {
        var photo = new Photo { SubjectType = SubjectType.Plant, SubjectId = Guid.NewGuid(), IsReference = isReference };
        photos.Photos[photo.Id] = photo;
        return photo;
    }

    [Fact]
    public async Task A_deleted_cover_stops_showing_and_comes_back_with_its_photo()
    {
        var photo = Saved();
        var covers = new CoverPhotos(photos);
        await covers.EnsureLoadedAsync();
        Assert.Equal(photo.Id, covers.Shown(photo.Id));

        var changes = 0;
        covers.Changed += () => changes++;
        photo.DeletedAt = DateTimeOffset.UtcNow;
        await covers.RefreshAsync();

        Assert.Null(covers.Shown(photo.Id));
        Assert.Empty(covers.ReferenceIds);
        Assert.Equal(1, changes);

        photo.DeletedAt = null;
        await covers.RefreshAsync();
        Assert.Equal(photo.Id, covers.Shown(photo.Id));
    }

    [Fact]
    public async Task A_cover_that_has_not_synced_yet_shows_and_a_reference_photo_does_not()
    {
        var reference = Saved(isReference: true);
        var covers = new CoverPhotos(photos);
        await covers.EnsureLoadedAsync();

        var notHere = Guid.NewGuid();
        Assert.Equal(notHere, covers.Shown(notHere));
        Assert.Null(covers.Shown(reference.Id));
    }
}
