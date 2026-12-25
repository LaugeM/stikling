using Stikling.Core.People;
using Stikling.Core.Sync;

namespace Stikling.Core.Tests;

public class PhotoSyncServiceTests
{
    private readonly Guid collectionId = Guid.NewGuid();
    private readonly FakePhotoSyncStore phone = new();
    private readonly FakePhotoServer server;
    private readonly RefusedUploads refusals = new();

    public PhotoSyncServiceTests() => server = new FakePhotoServer(phone);

    private static readonly MemberAccess Editor = MemberAccess.Full(Guid.NewGuid());
    private static readonly MemberAccess Viewer = new(Guid.NewGuid(), CollectionRole.Viewer, false, false);

    private Task<PhotoSyncResult> Sync(bool canEdit = true) => Sync(canEdit ? Editor : Viewer);

    private Task<PhotoSyncResult> Sync(MemberAccess me) =>
        new PhotoSyncService(phone, server, refusals).SyncAsync(collectionId, me);

    /// <summary>A photo taken on the phone whose record has already reached the server.</summary>
    private Guid Take()
    {
        var id = phone.Take();
        server.Records.Add(id);
        return id;
    }

    [Fact]
    public async Task Restricted_roles_clear_only_the_bytes_the_server_has()
    {
        var id = Take();
        server.Images.Add((id, PhotoSize.Thumbnail));
        await Sync(Viewer);
        Assert.Contains(id, phone.Uploads);

        phone.Images.Remove((id, PhotoSize.Full));
        await Sync(new MemberAccess(Guid.NewGuid(), CollectionRole.Helper, false, false));
        Assert.Empty(phone.Uploads);
        Assert.Empty(server.Tried);

        var both = Take();
        server.Images.Add((both, PhotoSize.Full));
        server.Images.Add((both, PhotoSize.Thumbnail));
        await Sync(Viewer);
        Assert.Empty(phone.Uploads);
    }

    [Fact]
    public async Task A_role_change_during_upload_keeps_the_only_copy_pending()
    {
        var id = Take();
        server.Forbidden = true;
        await Sync();

        Assert.Contains(id, phone.Uploads);
        server.Forbidden = false;
        Assert.Equal(1, (await Sync()).Uploaded);
        Assert.Empty(phone.Uploads);
    }

    [Fact]
    public async Task A_new_photo_sends_its_thumbnail_then_its_full_size()
    {
        var id = Take();

        var result = await Sync();

        Assert.Equal([(id, PhotoSize.Thumbnail), (id, PhotoSize.Full)], server.Sent);
        Assert.Equal(1, result.Uploaded);
        Assert.Empty(phone.Uploads);
    }

    [Fact]
    public async Task Images_already_on_the_server_are_not_sent_again()
    {
        var id = Take();
        server.Images.Add((id, PhotoSize.Thumbnail));

        await Sync();

        Assert.Equal([(id, PhotoSize.Full)], server.Sent);
        Assert.Empty(phone.Uploads);
    }

    [Fact]
    public async Task A_photo_whose_record_the_server_doesnt_have_yet_is_tried_again_later()
    {
        var id = phone.Take();

        var result = await Sync();

        Assert.Equal(0, result.Uploaded);
        Assert.Contains(id, phone.Uploads);
    }

    [Fact]
    public async Task A_photo_with_only_its_thumbnail_here_sends_that_and_comes_off_the_list()
    {
        var id = Take();
        phone.Images.Remove((id, PhotoSize.Full));

        await Sync();

        Assert.Equal([(id, PhotoSize.Thumbnail)], server.Sent);
        Assert.Empty(phone.Uploads);
    }

    [Theory]
    [InlineData(PhotoSize.Thumbnail)]
    [InlineData(PhotoSize.Full)]
    public async Task A_photo_the_server_will_never_take_stays_on_the_list_and_is_counted_but_only_tried_once(PhotoSize size)
    {
        var id = Take();
        server.Refuses.Add((id, size));

        Assert.Equal(1, (await Sync()).Refused);
        Assert.Equal(1, (await Sync()).Refused);

        Assert.Single(server.Tried, (id, size));
        Assert.Contains(id, phone.Uploads);
    }

    [Fact]
    public async Task A_refused_photo_doesnt_hold_up_the_others()
    {
        server.Refuses.Add((Take(), PhotoSize.Full));
        var ok = Take();

        var result = await Sync();

        Assert.Contains((ok, PhotoSize.Full), server.Sent);
        Assert.Equal(1, result.Refused);
        Assert.Single(phone.Uploads);
    }

    [Fact]
    public async Task A_refused_photo_comes_off_the_list_once_it_is_deleted()
    {
        var id = Take();
        server.Refuses.Add((id, PhotoSize.Full));
        await Sync();
        phone.Deleted.Add(id);
        server.Deleted.Add(id);

        Assert.Equal(0, (await Sync()).Refused);
        Assert.Empty(phone.Uploads);
    }

    [Fact]
    public async Task A_photo_deleted_here_isnt_sent_while_its_delete_waits()
    {
        var id = Take();
        phone.Deleted.Add(id);

        await Sync();

        Assert.Empty(server.Tried);
        Assert.Empty(phone.Uploads);
    }

    [Fact]
    public async Task A_refused_photo_that_was_deleted_and_put_back_sends_its_thumbnail_again()
    {
        var id = Take();
        server.Refuses.Add((id, PhotoSize.Full));
        await Sync();
        phone.Deleted.Add(id);
        await Sync();
        server.Images.Clear();
        server.Sent.Clear();

        phone.Deleted.Clear();
        phone.Uploads.Add(id);
        var result = await Sync();

        Assert.Equal([(id, PhotoSize.Thumbnail)], server.Sent);
        Assert.Equal(1, result.Refused);
    }

    [Fact]
    public async Task A_refused_thumbnail_isnt_counted_once_another_device_has_sent_one()
    {
        var id = Take();
        phone.Images.Remove((id, PhotoSize.Full));
        server.Refuses.Add((id, PhotoSize.Thumbnail));
        Assert.Equal(1, (await Sync()).Refused);

        server.Images.Add((id, PhotoSize.Thumbnail));
        var result = await Sync();

        Assert.Equal(0, result.Refused);
        Assert.Empty(phone.Uploads);
    }

    [Fact]
    public async Task A_photo_refused_in_one_collection_is_still_tried_in_another()
    {
        var id = Take();
        server.Refuses.Add((id, PhotoSize.Full));
        await Sync();
        server.Refuses.Clear();

        await new PhotoSyncService(phone, server, refusals).SyncAsync(Guid.NewGuid(), Editor);

        Assert.Contains((id, PhotoSize.Full), server.Sent);
        Assert.Empty(phone.Uploads);
    }

    [Fact]
    public async Task A_photo_put_back_here_waits_while_its_record_is_refused()
    {
        var id = Take();
        server.Deleted.Add(id);
        phone.Pending.Add(id);

        await Sync();

        Assert.Empty(server.Sent);
        Assert.Equal([id], phone.Uploads);

        // The details are put right, so the record reaches the server and the photo follows it
        phone.Pending.Clear();
        server.Deleted.Clear();
        await Sync();

        Assert.Contains(id, server.Sent.Select(s => s.Id));
        Assert.Empty(phone.Uploads);
    }

    [Theory]
    [InlineData(true)]
    [InlineData(false)]
    public async Task A_photo_isnt_sent_again_while_its_record_is_refused(bool deletedThere)
    {
        var id = phone.Take();
        phone.Pending.Add(id);
        if (deletedThere)
            server.Deleted.Add(id);

        // Tried once, since the server can have the record and only refuse the last change to it
        for (var i = 0; i < 3; i++)
        {
            refusals.RecordsSent(collectionId, [id]);
            await Sync();
        }
        Assert.Single(server.Tried);
        Assert.Equal([id], phone.Uploads);

        // The record is accepted, so it goes in the same sync
        phone.Pending.Clear();
        server.Deleted.Clear();
        server.Records.Add(id);
        refusals.RecordsSent(collectionId, []);
        await Sync();
        Assert.Contains(id, server.Sent.Select(s => s.Id));
        Assert.Empty(phone.Uploads);
    }

    [Fact]
    public async Task A_photo_goes_up_when_only_the_last_change_to_its_record_is_refused()
    {
        var id = Take();
        phone.Pending.Add(id);
        refusals.RecordsSent(collectionId, [id]);

        await Sync();

        Assert.Contains(id, server.Sent.Select(s => s.Id));
        Assert.Empty(phone.Uploads);
    }

    [Fact]
    public async Task A_photo_whose_record_is_only_new_is_tried_in_every_sync()
    {
        var id = phone.Take();
        phone.Pending.Add(id);
        refusals.RecordsSent(collectionId, []);

        await Sync();
        await Sync();

        Assert.Equal(2, server.Tried.Count);
        Assert.Equal([id], phone.Uploads);
    }

    [Fact]
    public async Task A_photo_deleted_elsewhere_comes_off_the_list()
    {
        var id = Take();
        server.Deleted.Add(id);

        await Sync();

        Assert.Empty(server.Sent);
        Assert.Empty(phone.Uploads);
    }

    [Fact]
    public async Task A_photo_whose_images_left_this_device_comes_off_the_list()
    {
        var id = Take();
        phone.Images.Clear();

        await Sync();

        Assert.Empty(server.Sent);
        Assert.Empty(phone.Uploads);
    }

    [Fact]
    public async Task Only_the_thumbnail_is_sent_when_the_full_size_isnt_here()
    {
        var id = Take();
        phone.Images.Remove((id, PhotoSize.Full));

        await Sync();

        Assert.Equal([(id, PhotoSize.Thumbnail)], server.Sent);
        Assert.Empty(phone.Uploads);
    }

    [Fact]
    public async Task A_full_collection_stops_sending_and_keeps_the_rest_for_later()
    {
        var ids = Enumerable.Range(0, 3).Select(_ => Take()).ToList();
        server.Limit = 3 * FakePhotoServer.ImageBytes;

        var result = await Sync();

        Assert.True(result.CollectionFull);
        Assert.Equal(1, result.Uploaded);
        Assert.Equal(2, phone.Uploads.Count);
    }

    [Fact]
    public async Task Someone_who_can_only_view_sends_nothing_but_still_fetches()
    {
        Take();
        var theirs = server.Add();
        phone.Downloads.Add(theirs);

        var result = await Sync(canEdit: false);

        Assert.Empty(server.Sent);
        Assert.Single(phone.Uploads);
        Assert.Equal(1, result.Downloaded);
    }

    [Fact]
    public async Task Thumbnails_from_other_devices_are_fetched_but_full_sizes_wait_until_opened()
    {
        var theirs = server.Add();
        phone.Downloads.Add(theirs);

        var result = await Sync();

        Assert.Equal([(theirs, PhotoSize.Thumbnail)], server.Fetched);
        Assert.Equal(1, result.Downloaded);
        Assert.Empty(phone.Downloads);
    }

    [Fact]
    public async Task A_thumbnail_not_on_the_server_yet_is_fetched_once_it_is()
    {
        var theirs = server.Add(full: false, thumbnail: false);
        phone.Downloads.Add(theirs);

        await Sync();
        Assert.Contains(theirs, phone.Downloads);

        server.Images.Add((theirs, PhotoSize.Thumbnail));
        await Sync();

        Assert.Empty(phone.Downloads);
        Assert.Contains((theirs, PhotoSize.Thumbnail), phone.Images);
    }

    [Fact]
    public async Task Every_thumbnail_is_fetched_on_a_device_that_just_signed_in()
    {
        // More than a batch, fetched a few at a time, with some not on the server yet
        var there = Enumerable.Range(0, PhotoRules.BatchSize + 7).Select(_ => server.Add()).ToList();
        var notYet = Enumerable.Range(0, 3).Select(_ => server.Add(full: false, thumbnail: false)).ToList();
        phone.Downloads.UnionWith(there.Concat(notYet));

        var result = await Sync();

        Assert.Equal(there.Count, result.Downloaded);
        Assert.Equal(there.Select(id => (id, PhotoSize.Thumbnail)).ToHashSet(), server.Fetched.ToHashSet());
        Assert.Equal(notYet.ToHashSet(), phone.Downloads.ToHashSet());
    }

    [Fact]
    public async Task Photos_the_server_cant_take_yet_dont_hold_up_the_rest()
    {
        // Two batches of photos the server can't take yet, mixed in with some it can
        var waiting = Enumerable.Range(0, 2 * PhotoRules.BatchSize).Select(_ => phone.Take()).ToList();
        var ready = Enumerable.Range(0, 50).Select(_ => Take()).ToList();

        var result = await Sync();

        Assert.Equal(ready.Count, result.Uploaded);
        Assert.Equal(waiting.Count, phone.Uploads.Count);
    }

    [Fact]
    public async Task A_helper_only_sends_the_images_of_photos_they_added_and_the_others_stay_pending()
    {
        var helper = new MemberAccess(Guid.NewGuid(), CollectionRole.Helper, false, false);
        var mine = phone.Take(by: helper.PersonId);
        var theirs = phone.Take(by: Guid.NewGuid());
        var unknown = phone.Take();
        server.Records.UnionWith([mine, theirs, unknown]);

        var result = await Sync(helper);

        Assert.Equal([(mine, PhotoSize.Thumbnail), (mine, PhotoSize.Full)], server.Sent);
        Assert.Equal(1, result.Uploaded);
        Assert.Equal(2, phone.Uploads.Count);
        Assert.Contains(theirs, phone.Uploads);
        Assert.Contains(unknown, phone.Uploads);
    }

    [Fact]
    public async Task A_helper_still_fetches_thumbnails()
    {
        var helper = new MemberAccess(Guid.NewGuid(), CollectionRole.Helper, false, false);
        var theirs = server.Add();
        phone.Downloads.Add(theirs);

        var result = await Sync(helper);

        Assert.Equal(1, result.Downloaded);
    }

    [Fact]
    public async Task An_editor_sends_photos_whoever_added_them()
    {
        var other = phone.Take(by: Guid.NewGuid());
        server.Records.Add(other);

        var result = await Sync(Editor);

        Assert.Equal(1, result.Uploaded);
    }
}
