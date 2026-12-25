using Stikling.Core.People;
using Stikling.Core.Sync;

namespace Stikling.Core.Tests;

public class FileSyncServiceTests
{
    private readonly Guid collectionId = Guid.NewGuid();
    private readonly FakeFileSyncStore phone = new();
    private readonly FakeFileServer server;
    private readonly RefusedUploads refusals = new();

    public FileSyncServiceTests() => server = new FakeFileServer(phone);

    private static readonly MemberAccess Editor = MemberAccess.Full(Guid.NewGuid());
    private static readonly MemberAccess Helper = new(Guid.NewGuid(), CollectionRole.Helper, false, false);
    private static readonly MemberAccess Viewer = new(Guid.NewGuid(), CollectionRole.Viewer, false, false);

    private Task<FileSyncResult> Sync(MemberAccess? me = null) =>
        new FileSyncService(phone, server, refusals).SyncAsync(collectionId, me ?? Editor);

    /// <summary>A file added on the phone whose record has already reached the server.</summary>
    private Guid Add()
    {
        var id = phone.Add();
        server.Records.Add(id);
        return id;
    }

    [Fact]
    public async Task Restricted_roles_clear_only_the_bytes_the_server_has()
    {
        var id = Add();
        var missing = Add();
        server.Files.Add(id);
        await Sync(Viewer);
        Assert.Equal([missing], phone.Uploads);
        server.Files.Add(missing);
        await Sync(Helper);
        Assert.Empty(phone.Uploads);
        Assert.Empty(server.Tried);
    }

    [Fact]
    public async Task A_role_change_during_upload_keeps_the_only_copy_pending()
    {
        var id = Add();
        server.Forbidden = true;
        await Sync();

        Assert.Contains(id, phone.Uploads);
        server.Forbidden = false;
        Assert.Equal(1, (await Sync()).Uploaded);
        Assert.Empty(phone.Uploads);
    }

    [Fact]
    public async Task A_new_file_is_sent_and_comes_off_the_list()
    {
        var id = Add();

        var result = await Sync();

        Assert.Equal([id], server.Sent);
        Assert.Equal(1, result.Uploaded);
        Assert.Empty(phone.Uploads);
    }

    [Fact]
    public async Task A_file_already_on_the_server_is_not_sent_again()
    {
        var id = Add();
        server.Files.Add(id);

        var result = await Sync();

        Assert.Empty(server.Sent);
        Assert.Equal(0, result.Uploaded);
        Assert.Empty(phone.Uploads);
    }

    [Fact]
    public async Task A_file_whose_record_the_server_doesnt_have_yet_is_tried_again_later()
    {
        var id = phone.Add();

        await Sync();
        Assert.Contains(id, phone.Uploads);

        server.Records.Add(id);
        await Sync();

        Assert.Equal([id], server.Sent);
        Assert.Empty(phone.Uploads);
    }

    [Fact]
    public async Task A_file_put_back_here_waits_while_its_record_is_refused()
    {
        var id = Add();
        server.Deleted.Add(id);
        phone.Pending.Add(id);

        await Sync();

        Assert.Empty(server.Sent);
        Assert.Equal([id], phone.Uploads);

        // The details are put right, so the record reaches the server and the file follows it
        phone.Pending.Clear();
        server.Deleted.Clear();
        await Sync();

        Assert.Contains(id, server.Sent);
        Assert.Empty(phone.Uploads);
    }

    [Theory]
    [InlineData(true)]
    [InlineData(false)]
    public async Task A_file_isnt_sent_again_while_its_record_is_refused(bool deletedThere)
    {
        var id = phone.Add();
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
        Assert.Contains(id, server.Sent);
        Assert.Empty(phone.Uploads);
    }

    [Fact]
    public async Task A_file_goes_up_when_only_the_last_change_to_its_record_is_refused()
    {
        var id = Add();
        phone.Pending.Add(id);
        refusals.RecordsSent(collectionId, [id]);

        await Sync();

        Assert.Contains(id, server.Sent);
        Assert.Empty(phone.Uploads);
    }

    [Fact]
    public async Task A_file_whose_record_is_only_new_is_tried_in_every_sync()
    {
        var id = phone.Add();
        phone.Pending.Add(id);
        refusals.RecordsSent(collectionId, []);

        await Sync();
        await Sync();

        Assert.Equal(2, server.Tried.Count);
        Assert.Equal([id], phone.Uploads);
    }

    [Fact]
    public async Task A_file_deleted_elsewhere_comes_off_the_list()
    {
        var id = Add();
        server.Deleted.Add(id);

        await Sync();

        Assert.Empty(server.Sent);
        Assert.Empty(phone.Uploads);
    }

    [Fact]
    public async Task A_file_whose_bytes_left_this_device_comes_off_the_list()
    {
        var id = Add();
        phone.Bytes.Remove(id);

        await Sync();

        Assert.Empty(server.Sent);
        Assert.Empty(phone.Uploads);
    }

    [Fact]
    public async Task A_file_the_server_will_never_take_stays_on_the_list_and_is_counted_but_only_tried_once()
    {
        var id = Add();
        server.Refuses.Add(id);

        Assert.Equal(1, (await Sync()).Refused);
        Assert.Equal(1, (await Sync()).Refused);

        Assert.Equal([id], server.Tried);
        Assert.Contains(id, phone.Uploads);
    }

    [Fact]
    public async Task A_refused_file_doesnt_hold_up_the_others()
    {
        server.Refuses.Add(Add());
        var ok = Add();

        var result = await Sync();

        Assert.Equal([ok], server.Sent);
        Assert.Equal(new FileSyncResult(1, false, 1), result);
    }

    [Fact]
    public async Task A_refused_file_is_tried_again_once_the_app_has_been_opened_again()
    {
        var id = Add();
        server.Refuses.Add(id);
        await Sync();
        server.Refuses.Clear();

        refusals.Clear();
        var result = await Sync();

        Assert.Equal(0, result.Refused);
        Assert.Equal([id], server.Sent);
        Assert.Empty(phone.Uploads);
    }

    [Fact]
    public async Task A_refused_file_that_was_deleted_is_tried_again_when_it_is_put_back()
    {
        var id = Add();
        server.Refuses.Add(id);
        await Sync();
        phone.Deleted.Add(id);
        await Sync();
        server.Refuses.Clear();

        phone.Deleted.Clear();
        phone.Uploads.Add(id);
        await Sync();

        Assert.Equal([id], server.Sent);
    }

    [Fact]
    public async Task A_refused_file_comes_off_the_list_once_it_is_deleted()
    {
        var id = Add();
        server.Refuses.Add(id);
        await Sync();
        phone.Deleted.Add(id);

        Assert.Equal(0, (await Sync()).Refused);
        Assert.Empty(phone.Uploads);
    }

    [Fact]
    public async Task A_full_collection_stops_sending_and_keeps_the_rest_for_later()
    {
        for (var i = 0; i < 3; i++)
            Add();
        server.Limit = 2 * FakeFileServer.FileBytes;

        var result = await Sync();

        Assert.True(result.CollectionFull);
        Assert.Equal(2, result.Uploaded);
        Assert.Single(phone.Uploads);
    }

    [Fact]
    public async Task Someone_who_cant_edit_sends_nothing()
    {
        Add();

        Assert.Equal(new FileSyncResult(0, false), await Sync(Helper));
        Assert.Equal(new FileSyncResult(0, false), await Sync(Viewer));

        Assert.Empty(server.Sent);
        Assert.Single(phone.Uploads);
    }

    [Fact]
    public async Task Files_the_server_cant_take_yet_dont_hold_up_the_rest()
    {
        // Two batches of files the server can't take yet, mixed in with some it can
        var waiting = Enumerable.Range(0, 2 * FileRules.BatchSize).Select(_ => phone.Add()).ToList();
        var ready = Enumerable.Range(0, 50).Select(_ => Add()).ToList();

        var result = await Sync();

        Assert.Equal(ready.Count, result.Uploaded);
        Assert.Equal(waiting.Count, phone.Uploads.Count);
    }
}
