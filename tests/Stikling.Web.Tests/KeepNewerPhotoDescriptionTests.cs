using System.Text.Json;
using Bunit;
using Microsoft.Extensions.DependencyInjection;
using Stikling.Core.Models;
using Stikling.Web.Components;
using Stikling.Web.Services;

namespace Stikling.Web.Tests;

/// <summary>What is typed about a photo in the viewer, when another device changes or deletes the photo meanwhile.</summary>
public class KeepNewerPhotoDescriptionTests : PlantPageTestSupport
{
    private readonly Photo photo = new() { SubjectId = Guid.NewGuid(), Description = "Before" };
    private readonly Photo other = new() { SubjectId = Guid.NewGuid(), Description = "Other" };
    private int? index = 0;

    // The page has its own copies, and the store another device's
    private IRenderedComponent<PhotoViewer> Open()
    {
        foreach (var each in new[] { photo, other })
            PhotoStore.Photos[each.Id] = JsonSerializer.Deserialize<Photo>(JsonSerializer.Serialize(each))!;
        var viewer = Render<PhotoViewer>(p => p
            .Add(v => v.PhotoList, [photo, other])
            .Add(v => v.Index, index)
            .Add(v => v.IndexChanged, (int? i) => index = i)
            .Add(v => v.OnDescribe, Services.GetRequiredService<PhotoService>().SetDescriptionAsync)
            .AddCascadingValue(Editor));
        viewer.FindAll("button").First(b => b.TextContent.Trim() == "Edit description").Click();
        viewer.Find("#viewer-describe-input").Input("Typed");
        return viewer;
    }

    private void ChangeElsewhere(Action<Photo> change)
    {
        change(PhotoStore.Photos[photo.Id]);
        PhotoStore.Photos[photo.Id].UpdatedAt = photo.UpdatedAt.AddMinutes(1);
    }

    private static void Save(IRenderedComponent<PhotoViewer> viewer) => viewer.Find(".viewer-describe-buttons .btn-light").Click();

    private string? Stored => PhotoStore.Photos[photo.Id].Description;

    [Fact]
    public void A_description_is_saved_beside_what_else_changed()
    {
        var viewer = Open();
        ChangeElsewhere(p => p.IsReference = true);

        Save(viewer);

        viewer.WaitForAssertion(() => Assert.Empty(viewer.FindAll("#viewer-describe-input")));
        Assert.Equal("Typed", Stored);
        Assert.True(PhotoStore.Photos[photo.Id].IsReference);
        Assert.Equal("Typed", photo.Description);
    }

    [Fact]
    public void A_newer_description_is_asked_about_before_it_is_replaced()
    {
        var viewer = Open();
        ChangeElsewhere(p => p.Description = "From the other device");

        Save(viewer);
        Assert.Contains("From the other device", viewer.WaitForElement(".newer-version").TextContent);
        Assert.Equal("From the other device", Stored);
        Assert.Equal("Before", photo.Description);

        viewer.Find(".newer-version input[value=newer]").Change("newer");
        Save(viewer);

        viewer.WaitForAssertion(() => Assert.Empty(viewer.FindAll("#viewer-describe-input")));
        Assert.Equal("From the other device", Stored);
        Assert.Equal("From the other device", photo.Description);
    }

    [Fact]
    public void A_photo_deleted_elsewhere_stays_deleted_and_the_viewer_says_so()
    {
        var viewer = Open();
        ChangeElsewhere(p => p.DeletedAt = Clock.GetUtcNow());

        Save(viewer);

        viewer.WaitForAssertion(() => Assert.Contains("deleted somewhere else", viewer.Find(".viewer-describe [role=alert]").TextContent));
        Assert.True(PhotoStore.Photos[photo.Id].IsDeleted);
        Assert.Equal("Before", Stored);
        Assert.Equal("Before", photo.Description);
        Assert.Equal("Typed", viewer.Find("#viewer-describe-input").GetAttribute("value"));
    }

    [Fact]
    public void What_is_typed_stays_on_its_photo_when_a_sync_moves_it()
    {
        var viewer = Open();
        viewer.Render(p => p.Add(v => v.PhotoList, [other, photo]));

        Assert.Equal("Typed", viewer.Find("#viewer-describe-input").GetAttribute("value"));
        Save(viewer);

        viewer.WaitForAssertion(() => Assert.Equal(1, index));
        Assert.Equal("Typed", Stored);
        Assert.Equal("Other", PhotoStore.Photos[other.Id].Description);
    }
}
