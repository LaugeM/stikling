using Bunit;
using Stikling.Core.Models;
using Stikling.Core.Rooms;
using Stikling.Core.Plants;
using Stikling.Core.Propagations;
using Stikling.Core.Shelves;
using Stikling.Core.Sync;
using Stikling.Core.Timeline;
using Microsoft.AspNetCore.Components.Web;
using Microsoft.Extensions.DependencyInjection;
using Stikling.Web.Components;
using Stikling.Web.Pages;
using Stikling.Web.Services;

namespace Stikling.Web.Tests;

public class ShelfSelectionTests : KeepNewerTestSupport
{
    public ShelfSelectionTests() => Services.AddScoped<ShelfPage>();

    [Fact]
    public async Task The_grid_shows_a_local_original_when_its_thumbnail_is_missing()
    {
        var place = new Place { Name = "Kitchen" };
        await Get<IPlaceRepository>().SaveAsync(place);
        var photo = new Photo { SubjectType = SubjectType.Place, SubjectId = place.Id, TakenAt = Clock.GetUtcNow() };
        await PhotoStore.AddAsync(photo);
        var images = JSInterop.SetupModule("./js/photos.js");
        images.Setup<string?>("getUrl", photo.Id, true).SetResult(null);
        images.Setup<string?>("getUrl", photo.Id, false).SetResult("blob:local-original");
        var page = Open<ShelfPhotos>();
        page.WaitForAssertion(() => Assert.Equal("blob:local-original", page.Find(".shelf-tile img").GetAttribute("src")));
    }

    [Fact]
    public async Task A_plant_and_cutting_with_the_same_id_are_two_distinct_picker_rows()
    {
        var photo = new Photo { SubjectType = SubjectType.Place, SubjectId = Guid.NewGuid(), TakenAt = Clock.GetUtcNow() };
        await PhotoStore.AddAsync(photo);
        var fern = await SeedAsync(Get<IPlantRepository>(), new Plant { Nickname = "Fern" });
        await SeedAsync(Get<IPropagationRepository>(), new Propagation { Id = fern.Id, Nickname = "Cutting", StartedOn = Today });
        var page = Render<ShelfPhoto>(p => p.Add(x => x.PhotoId, photo.Id).AddCascadingValue(Editor));
        Button(page, "Mark plants").Click();
        page.Find(".shelf-box").KeyDown(new KeyboardEventArgs { Key = "Enter" });
        Assert.Equal(2, page.FindAll(".shelf-pick-row").Count);
    }

    [Theory]
    [InlineData(true)]
    [InlineData(false)]
    public async Task A_stale_mark_choice_cannot_duplicate_a_dot_or_mark_a_plant_that_left(bool alreadyMarked)
    {
        var photo = new Photo { SubjectType = SubjectType.Place, SubjectId = Guid.NewGuid(), TakenAt = Clock.GetUtcNow() };
        await PhotoStore.AddAsync(photo);
        var fern = await SeedAsync(Get<IPlantRepository>(), new Plant { Nickname = "Fern" });
        var page = Render<ShelfPhoto>(p => p.Add(x => x.PhotoId, photo.Id).AddCascadingValue(Editor));
        Button(page, "Mark plants").Click();
        page.Find(".shelf-box").KeyDown(new KeyboardEventArgs { Key = "Enter" });
        var choice = page.Find(".shelf-pick-row");
        if (alreadyMarked)
            await Get<IPhotoMarkRepository>().SaveAsync(new PhotoMark { PhotoId = photo.Id, SubjectId = fern.Id, SubjectType = SubjectType.Plant });
        else
            Stored.ChangeElsewhere(RecordKinds.Plants, fern.Id, "livesElsewhere", true);
        choice.Click();
        Assert.Equal(alreadyMarked ? 1 : 0, (await Get<IPhotoMarkRepository>().GetForPhotoAsync(photo.Id)).Count);
    }

    [Fact]
    public async Task A_deleted_dot_with_an_unreadable_old_coordinate_on_another_photo_does_not_block_marking()
    {
        var photo = new Photo { SubjectType = SubjectType.Place, SubjectId = Guid.NewGuid(), TakenAt = Clock.GetUtcNow() };
        await PhotoStore.AddAsync(photo);
        var fern = await SeedAsync(Get<IPlantRepository>(), new Plant { Nickname = "Fern" });
        var marks = Get<IPhotoMarkRepository>();
        var old = new PhotoMark { PhotoId = Guid.NewGuid(), SubjectId = fern.Id, SubjectType = SubjectType.Plant };
        await marks.SaveAsync(old);
        var page = Render<ShelfPhoto>(p => p.Add(x => x.PhotoId, photo.Id).AddCascadingValue(Editor));
        Button(page, "Mark plants").Click();
        page.Find(".shelf-box").KeyDown(new KeyboardEventArgs { Key = "Enter" });
        var choice = page.Find(".shelf-pick-row");

        Stored.DeleteElsewhere(RecordKinds.PhotoMarks, old.Id);
        Stored.ChangeElsewhere(RecordKinds.PhotoMarks, old.Id, "x", "old coordinate");
        choice.Click();

        Assert.Equal(fern.Id, Assert.Single(await marks.GetForPhotoAsync(photo.Id)).SubjectId);
        Assert.Equal("old coordinate", Stored.Text(RecordKinds.PhotoMarks, old.Id, "x"));
    }

    [Fact]
    public async Task A_live_unreadable_dot_still_blocks_editing_and_is_not_removed()
    {
        var marks = Get<IPhotoMarkRepository>();
        var mark = new PhotoMark { PhotoId = Guid.NewGuid(), SubjectId = Guid.NewGuid(), SubjectType = SubjectType.Plant };
        await marks.SaveAsync(mark);
        Stored.ChangeElsewhere(RecordKinds.PhotoMarks, mark.Id, "x", "unreadable coordinate");
        await Assert.ThrowsAsync<Stikling.Core.UnreadableRecordException>(() => marks.GetForPhotoAsync(mark.PhotoId));
        Assert.Equal("unreadable coordinate", Stored.Text(RecordKinds.PhotoMarks, mark.Id, "x"));
    }

    [Fact]
    public async Task Clicking_the_second_of_two_identical_room_chips_selects_its_own_spot()
    {
        var places = Get<IPlaceRepository>();
        var first = new Place { Id = Guid.Parse("10000000-0000-4000-8000-000000000001"), Name = "Kitchen" };
        var second = new Place { Id = Guid.Parse("10000000-0000-4000-8000-000000000002"), Name = "Kitchen" };
        var spot = new Place { Name = "Windowsill", RoomId = second.Id };
        await places.SaveAsync(first);
        await places.SaveAsync(second);
        await places.SaveAsync(spot);
        var photoId = Guid.NewGuid();
        JSInterop.SetupModule("./js/photos.js").Setup<PhotoService.SaveResponse>("saveFromInput", _ => true)
            .SetResult(new([new(photoId.ToString(), 10, 10, null, "leaf.png", Clock.GetUtcNow())], 0));
        var page = Open<ShelfPhotos>();
        page.Find(".shelf-empty-add").Click();
        var choices = page.FindAll(".room-chip").Where(x => x.TextContent.Trim() == "Kitchen").ToList();
        Assert.Equal(2, choices.Count);
        choices[1].Click();
        Button(page, "Windowsill").Click();
        page.Find("#shelf-gallery").Change("leaf.png");
        Assert.Equal(spot.Id, PhotoStore.Photos[photoId].SubjectId);
    }

    [Theory]
    [InlineData(false)]
    [InlineData(true)]
    public async Task The_chosen_shelf_room_survives_rename_and_never_resurrects_a_deleted_room(bool deleted)
    {
        var room = new Place { Name = "Kitchen" };
        var places = Get<IPlaceRepository>();
        await places.SaveAsync(room);
        var photoId = Guid.NewGuid();
        JSInterop.SetupModule("./js/photos.js").Setup<PhotoService.SaveResponse>("saveFromInput", _ => true)
            .SetResult(new([new(photoId.ToString(), 10, 10, null, "leaf.png", Clock.GetUtcNow())], 0));
        var page = Open<ShelfPhotos>();
        page.Find(".shelf-empty-add").Click();
        Button(page, "Kitchen").Click();
        if (deleted)
            await places.DeleteAsync(room.Id);
        else
        {
            room.Name = "Winter garden";
            await places.SaveAsync(room);
        }
        // A namesake must not become the photo's owner.
        await places.SaveAsync(new Place { Name = "Kitchen" });
        page.Find("#shelf-gallery").Change("leaf.png");
        if (deleted)
        {
            Assert.False(PhotoStore.Photos.ContainsKey(photoId));
            Assert.NotEmpty(page.FindAll("[role=alert]"));
        }
        else
        {
            Assert.Equal(room.Id, PhotoStore.Photos[photoId].SubjectId);
            Assert.Equal(2, (await places.GetPlacesAsync()).Rooms.Count());
        }
    }

    [Fact]
    public async Task A_room_left_behind_in_a_move_is_shown_as_picked()
    {
        var left = new Place { Name = "Kitchen", LeftOn = Today };
        await Get<IPlaceRepository>().SaveAsync(left);
        await Get<IPlaceRepository>().SaveAsync(new Place { Name = "Kitchen" });
        var rooms = await Get<RoomService>().GetAllAsync();

        var picker = Render<RoomPicker>(p => p.Add(x => x.Rooms, rooms)
            .Add(x => x.Selection, PickedPlace.At(new Places([left]), left.Id))
            .Add(x => x.SelectionChanged, _ => { }));

        Assert.Single(picker.FindAll(".room-chips:not(.spots) .room-chip.picked"));
    }
}
