using System.Net;
using System.Net.Http.Headers;
using System.Net.Http.Json;
using System.Text.Json;
using Azure.Storage.Blobs;
using Azure.Storage.Blobs.Models;
using Microsoft.EntityFrameworkCore;
using Microsoft.Extensions.DependencyInjection;
using Stikling.Api.Data;
using Stikling.Core.Sync;
using static Stikling.Api.People.MeEndpoints;

namespace Stikling.Api.Tests;

[Collection(ApiCollection.Access)]
public class PhotoTests(ApiFactory api)
{
    private static readonly DateTimeOffset Monday = new(2026, 9, 28, 12, 0, 0, TimeSpan.Zero);

    private record SignedIn(HttpClient Client, Guid PersonId, Guid CollectionId);

    private async Task<SignedIn> SignIn()
    {
        var client = api.ClientFor(ApiFactory.NewClerkUserId());
        var me = await client.GetFromJsonAsync<MeResponse>("/me", ApiFactory.Json);
        return new SignedIn(client, me!.PersonId, me.Collections.Single().Id);
    }

    private Task AddMember(Guid collectionId, Guid personId, MemberRole role) =>
        api.WithDbAsync(async db =>
        {
            db.Memberships.Add(new Membership { CollectionId = collectionId, PersonId = personId, Role = role });
            await db.SaveChangesAsync();
        });

    private static SyncRecord PhotoRecord(Guid id, DateTimeOffset updatedAt, DateTimeOffset? deletedAt = null) =>
        new(SyncKinds.Photos, JsonSerializer.SerializeToElement(
            new { id, createdAt = Monday, updatedAt, deletedAt, subjectType = "Plant", subjectId = Guid.NewGuid(), width = 1600, height = 1200 },
            ApiFactory.Json));

    private static async Task SendRecord(SignedIn me, SyncRecord record)
    {
        var response = await me.Client.PostAsJsonAsync($"/collections/{me.CollectionId}/records", new PushRequest([record]), ApiFactory.Json);
        Assert.Equal(HttpStatusCode.OK, response.StatusCode);
    }

    private static async Task<Guid> AddPhoto(SignedIn me)
    {
        var id = Guid.NewGuid();
        await SendRecord(me, PhotoRecord(id, Monday));
        return id;
    }

    /// <summary>Bytes that start like a JPEG, which is what the server checks.</summary>
    private static byte[] Jpeg(int length, byte fill = 0x42)
    {
        var bytes = Enumerable.Repeat(fill, length).ToArray();
        bytes[0] = 0xFF;
        bytes[1] = 0xD8;
        bytes[2] = 0xFF;
        return bytes;
    }

    /// <summary>Bytes that start like a WebP file.</summary>
    private static byte[] WebP(int length)
    {
        var bytes = Enumerable.Repeat((byte)0x42, length).ToArray();
        "RIFF"u8.CopyTo(bytes);
        "WEBP"u8.CopyTo(bytes.AsSpan(8));
        return bytes;
    }

    private static Task<HttpResponseMessage> Upload(SignedIn me, Guid photoId, string size, byte[] image)
    {
        var content = new ByteArrayContent(image);
        content.Headers.ContentType = new MediaTypeHeaderValue("image/jpeg");
        return me.Client.PutAsync($"/collections/{me.CollectionId}/photos/{photoId}/{size}", content);
    }

    private static async Task<List<StoredPhoto>> Stored(SignedIn me, params Guid[] ids)
    {
        var response = await me.Client.PostAsJsonAsync($"/collections/{me.CollectionId}/photos/stored", new StoredPhotosRequest([.. ids]), ApiFactory.Json);
        Assert.Equal(HttpStatusCode.OK, response.StatusCode);
        return (await response.Content.ReadFromJsonAsync<StoredPhotosResponse>(ApiFactory.Json))!.Photos;
    }

    [Fact]
    public async Task An_image_sent_from_one_device_can_be_fetched_by_another()
    {
        var me = await SignIn();
        var id = await AddPhoto(me);
        var image = Jpeg(1000);

        Assert.Equal(HttpStatusCode.NoContent, (await Upload(me, id, "full", image)).StatusCode);
        var fetched = await me.Client.GetAsync($"/collections/{me.CollectionId}/photos/{id}/full");

        Assert.Equal(HttpStatusCode.OK, fetched.StatusCode);
        Assert.Equal("image/jpeg", fetched.Content.Headers.ContentType?.MediaType);
        Assert.Equal(image, await fetched.Content.ReadAsByteArrayAsync());
        Assert.Equal("attachment", fetched.Content.Headers.ContentDisposition?.DispositionType);
        Assert.Equal("nosniff", Assert.Single(fetched.Headers.GetValues("X-Content-Type-Options")));
    }

    [Fact]
    public async Task Stored_says_which_sizes_are_there()
    {
        var me = await SignIn();
        var both = await AddPhoto(me);
        var thumbOnly = await AddPhoto(me);
        var none = await AddPhoto(me);
        await Upload(me, both, "full", Jpeg(100));
        await Upload(me, both, "thumb", Jpeg(10));
        await Upload(me, thumbOnly, "thumb", Jpeg(10));

        var stored = await Stored(me, both, thumbOnly, none);

        Assert.Equal(2, stored.Count);
        Assert.Contains(new StoredPhoto(both, Full: true, Thumbnail: true), stored);
        Assert.Contains(new StoredPhoto(thumbOnly, Full: false, Thumbnail: true), stored);
    }

    [Fact]
    public async Task An_image_waits_for_its_photo_record()
    {
        var me = await SignIn();

        var response = await Upload(me, Guid.NewGuid(), "full", Jpeg(100));

        Assert.Equal(HttpStatusCode.NotFound, response.StatusCode);
    }

    [Fact]
    public async Task A_deleted_photo_takes_no_images()
    {
        var me = await SignIn();
        var id = Guid.NewGuid();
        await SendRecord(me, PhotoRecord(id, Monday, deletedAt: Monday));

        var response = await Upload(me, id, "full", Jpeg(100));

        Assert.Equal(HttpStatusCode.Gone, response.StatusCode);
    }

    [Fact]
    public async Task Deleting_a_photo_removes_its_images()
    {
        var me = await SignIn();
        var id = await AddPhoto(me);
        await Upload(me, id, "full", Jpeg(100));
        await Upload(me, id, "thumb", Jpeg(10));

        await SendRecord(me, PhotoRecord(id, Monday.AddHours(1), deletedAt: Monday.AddHours(1)));

        Assert.Empty(await Stored(me, id));
        Assert.Equal(HttpStatusCode.NotFound, (await me.Client.GetAsync($"/collections/{me.CollectionId}/photos/{id}/full")).StatusCode);
        var usage = await me.Client.GetFromJsonAsync<PhotoUsage>($"/collections/{me.CollectionId}/photos/usage", ApiFactory.Json);
        Assert.Equal(0, usage!.UsedBytes);
    }

    [Fact]
    public async Task An_older_delete_that_loses_keeps_the_images()
    {
        var me = await SignIn();
        var id = Guid.NewGuid();
        await SendRecord(me, PhotoRecord(id, Monday.AddHours(2)));
        await Upload(me, id, "full", Jpeg(100));

        await SendRecord(me, PhotoRecord(id, Monday.AddHours(1), deletedAt: Monday.AddHours(1)));

        Assert.Single(await Stored(me, id));
    }

    [Fact]
    public async Task A_full_collection_turns_images_away()
    {
        var me = await SignIn();
        var first = await AddPhoto(me);
        var second = await AddPhoto(me);
        Assert.Equal(HttpStatusCode.NoContent, (await Upload(me, first, "full", Jpeg((int)ApiFactory.PhotoLimit - 100))).StatusCode);

        var response = await Upload(me, second, "full", Jpeg(200));

        Assert.Equal(HttpStatusCode.InsufficientStorage, response.StatusCode);
        Assert.Empty(await Stored(me, second));
    }

    [Fact]
    public async Task Sending_an_image_again_counts_it_once()
    {
        var me = await SignIn();
        var id = await AddPhoto(me);
        var image = Jpeg((int)ApiFactory.PhotoLimit - 100);

        await Upload(me, id, "full", image);
        var again = await Upload(me, id, "full", image);

        Assert.Equal(HttpStatusCode.NoContent, again.StatusCode);
        var usage = await me.Client.GetFromJsonAsync<PhotoUsage>($"/collections/{me.CollectionId}/photos/usage", ApiFactory.Json);
        Assert.Equal(image.Length, usage!.UsedBytes);
        Assert.Equal(ApiFactory.PhotoLimit, usage.LimitBytes);
    }

    [Fact]
    public async Task A_webp_is_taken_and_comes_back_as_a_webp()
    {
        var me = await SignIn();
        var id = await AddPhoto(me);
        var image = WebP(1000);

        var response = await Upload(me, id, "full", image);

        Assert.Equal(HttpStatusCode.NoContent, response.StatusCode);
        var fetched = await me.Client.GetAsync($"/collections/{me.CollectionId}/photos/{id}/full");
        Assert.Equal("image/webp", fetched.Content.Headers.ContentType?.MediaType);
        Assert.Equal(image, await fetched.Content.ReadAsByteArrayAsync());
    }

    [Fact]
    public async Task A_jpeg_comes_back_as_a_jpeg()
    {
        var me = await SignIn();
        var id = await AddPhoto(me);
        await Upload(me, id, "thumb", Jpeg(500));

        var fetched = await me.Client.GetAsync($"/collections/{me.CollectionId}/photos/{id}/thumb");

        Assert.Equal("image/jpeg", fetched.Content.Headers.ContentType?.MediaType);
    }

    [Fact]
    public async Task A_png_is_turned_away()
    {
        var me = await SignIn();
        var id = await AddPhoto(me);
        byte[] png = [0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 0, 0, 0, 0];

        var response = await Upload(me, id, "full", png);

        Assert.Equal(HttpStatusCode.UnsupportedMediaType, response.StatusCode);
    }

    [Fact]
    public async Task Only_webps_and_jpegs_are_taken()
    {
        var me = await SignIn();
        var id = await AddPhoto(me);

        var response = await Upload(me, id, "full", "<html>not a photo</html>"u8.ToArray());

        Assert.Equal(HttpStatusCode.UnsupportedMediaType, response.StatusCode);
    }

    [Fact]
    public async Task An_image_larger_than_the_limit_is_turned_away()
    {
        var me = await SignIn();
        var id = await AddPhoto(me);

        var response = await Upload(me, id, "full", Jpeg(PhotoRules.MaxImageBytes + 1));

        Assert.Equal(HttpStatusCode.RequestEntityTooLarge, response.StatusCode);
    }

    [Fact]
    public async Task A_viewer_can_fetch_images_but_not_send_them()
    {
        var owner = await SignIn();
        var id = await AddPhoto(owner);
        await Upload(owner, id, "full", Jpeg(100));
        var viewer = await SignIn();
        await AddMember(owner.CollectionId, viewer.PersonId, MemberRole.Viewer);
        var asViewer = viewer with { CollectionId = owner.CollectionId };

        var fetched = await asViewer.Client.GetAsync($"/collections/{owner.CollectionId}/photos/{id}/full");
        var sent = await Upload(asViewer, id, "thumb", Jpeg(10));

        Assert.Equal(HttpStatusCode.OK, fetched.StatusCode);
        Assert.Equal(HttpStatusCode.Forbidden, sent.StatusCode);
    }

    [Fact]
    public async Task Someone_outside_the_collection_gets_nothing()
    {
        var owner = await SignIn();
        var id = await AddPhoto(owner);
        await Upload(owner, id, "full", Jpeg(100));
        var stranger = await SignIn();

        var fetched = await stranger.Client.GetAsync($"/collections/{owner.CollectionId}/photos/{id}/full");
        var stored = await stranger.Client.PostAsJsonAsync($"/collections/{owner.CollectionId}/photos/stored", new StoredPhotosRequest([id]), ApiFactory.Json);

        Assert.Equal(HttpStatusCode.Forbidden, fetched.StatusCode);
        Assert.Equal(HttpStatusCode.Forbidden, stored.StatusCode);
    }

    [Fact]
    public async Task The_same_photo_id_in_another_collection_is_a_different_photo()
    {
        var me = await SignIn();
        var other = await SignIn();
        var id = Guid.NewGuid();
        await SendRecord(me, PhotoRecord(id, Monday));
        await SendRecord(other, PhotoRecord(id, Monday));
        await Upload(me, id, "full", Jpeg(100, fill: 1));

        Assert.Empty(await Stored(other, id));
        Assert.Equal(HttpStatusCode.NotFound, (await other.Client.GetAsync($"/collections/{other.CollectionId}/photos/{id}/full")).StatusCode);
    }

    private async Task<(SignedIn Owner, SignedIn Helper)> OwnerAndHelper()
    {
        var people = new PeopleSupport(api);
        var owner = await people.SignIn();
        var helper = await people.Join(owner, MemberRole.Helper);
        return (new SignedIn(owner.Client, owner.PersonId, owner.CollectionId), new SignedIn(helper.Client, helper.PersonId, helper.CollectionId));
    }

    [Fact]
    public async Task A_helper_can_send_images_for_a_photo_they_added()
    {
        var (owner, helper) = await OwnerAndHelper();
        var id = await AddPhoto(helper);

        var full = await Upload(helper, id, "full", Jpeg(100));
        var thumb = await Upload(helper, id, "thumb", Jpeg(10));

        Assert.Equal(HttpStatusCode.NoContent, full.StatusCode);
        Assert.Equal(HttpStatusCode.NoContent, thumb.StatusCode);
        Assert.Equal(HttpStatusCode.OK, (await owner.Client.GetAsync($"/collections/{owner.CollectionId}/photos/{id}/full")).StatusCode);
    }

    [Fact]
    public async Task A_helper_cannot_send_images_for_someone_elses_photo()
    {
        var (owner, helper) = await OwnerAndHelper();
        var id = await AddPhoto(owner);

        var response = await Upload(helper, id, "full", Jpeg(100));

        Assert.Equal(HttpStatusCode.Forbidden, response.StatusCode);
        Assert.Empty(await Stored(owner, id));
    }

    [Fact]
    public async Task A_helper_cannot_delete_someone_elses_photo_so_its_images_stay()
    {
        var (owner, helper) = await OwnerAndHelper();
        var id = await AddPhoto(owner);
        await Upload(owner, id, "full", Jpeg(100));

        var response = await helper.Client.PostAsJsonAsync(
            $"/collections/{owner.CollectionId}/records",
            new PushRequest([PhotoRecord(id, Monday.AddHours(1), deletedAt: Monday.AddHours(1))]), ApiFactory.Json);

        Assert.Equal(HttpStatusCode.OK, response.StatusCode);
        Assert.Single((await response.Content.ReadFromJsonAsync<PushResponse>(ApiFactory.Json))!.Refused);
        Assert.Single(await Stored(owner, id));
    }

    [Fact]
    public async Task A_viewer_cannot_send_images()
    {
        var people = new PeopleSupport(api);
        var owner = await people.SignIn();
        var viewer = await people.Join(owner, MemberRole.Viewer);
        var id = await AddPhoto(new SignedIn(owner.Client, owner.PersonId, owner.CollectionId));

        var response = await Upload(new SignedIn(viewer.Client, viewer.PersonId, viewer.CollectionId), id, "full", Jpeg(100));

        Assert.Equal(HttpStatusCode.Forbidden, response.StatusCode);
    }

    // Blobs of their own, and nothing changed before the checks under the lock

    private async Task<List<string>> BlobsOf(Guid collectionId, Guid photoId, PhotoSize size)
    {
        var container = api.Services.GetRequiredService<BlobServiceClient>().GetBlobContainerClient(Photos.PhotoStorage.ContainerName);
        var names = new List<string>();
        await foreach (var blob in container.GetBlobsAsync(new GetBlobsOptions { Prefix = Photos.PhotoStorage.LegacyBlobName(collectionId, photoId, size) }))
            names.Add(blob.Name);
        return names;
    }

    [Fact]
    public async Task A_refused_overwrite_leaves_the_stored_image_as_it_was()
    {
        var me = await SignIn();
        var id = await AddPhoto(me);
        var other = await AddPhoto(me);
        var kept = Jpeg((int)(ApiFactory.PhotoLimit / 2), fill: 0x11);
        Assert.Equal(HttpStatusCode.NoContent, (await Upload(me, id, "full", kept)).StatusCode);
        Assert.Equal(HttpStatusCode.NoContent, (await Upload(me, other, "full", Jpeg((int)(ApiFactory.PhotoLimit / 3)))).StatusCode);

        // Replacing it with a larger one would go past the collection's space
        var refused = await Upload(me, id, "full", Jpeg((int)(ApiFactory.PhotoLimit * 3 / 4), fill: 0x22));

        Assert.Equal(HttpStatusCode.InsufficientStorage, refused.StatusCode);
        Assert.Equal(kept, await (await me.Client.GetAsync($"/collections/{me.CollectionId}/photos/{id}/full")).Content.ReadAsByteArrayAsync());
        Assert.Single(await BlobsOf(me.CollectionId, id, PhotoSize.Full));
    }

    [Fact]
    public async Task Each_upload_goes_to_a_blob_of_its_own_and_the_one_it_replaced_is_deleted()
    {
        var me = await SignIn();
        var id = await AddPhoto(me);

        await Upload(me, id, "full", Jpeg(100, fill: 0x01));
        var first = Assert.Single(await BlobsOf(me.CollectionId, id, PhotoSize.Full));
        await Upload(me, id, "full", Jpeg(200, fill: 0x02));
        var second = Assert.Single(await BlobsOf(me.CollectionId, id, PhotoSize.Full));

        Assert.NotEqual(first, second);
        Assert.NotEqual(Photos.PhotoStorage.LegacyBlobName(me.CollectionId, id, PhotoSize.Full), second);
        Assert.Equal(Jpeg(200, fill: 0x02), await (await me.Client.GetAsync($"/collections/{me.CollectionId}/photos/{id}/full")).Content.ReadAsByteArrayAsync());
    }

    [Fact]
    public async Task An_image_sent_before_blobs_had_names_of_their_own_is_still_served_and_replaced_cleanly()
    {
        var me = await SignIn();
        var id = await AddPhoto(me);
        var old = Jpeg(300, fill: 0x33);
        var legacy = Photos.PhotoStorage.LegacyBlobName(me.CollectionId, id, PhotoSize.Full);

        // As an older version of the API kept it: the blob under the legacy name and a row with no name
        await using (var scope = api.Services.CreateAsyncScope())
            await scope.ServiceProvider.GetRequiredService<Photos.PhotoStorage>().SaveAsync(legacy, BinaryData.FromBytes(old));
        await api.WithDbAsync(async db =>
        {
            db.PhotoImages.Add(new PhotoImage { CollectionId = me.CollectionId, PhotoId = id, Size = PhotoSize.Full, Bytes = old.Length, UploadedAt = Monday });
            await db.SaveChangesAsync();
        });

        Assert.Equal(old, await (await me.Client.GetAsync($"/collections/{me.CollectionId}/photos/{id}/full")).Content.ReadAsByteArrayAsync());

        Assert.Equal(HttpStatusCode.NoContent, (await Upload(me, id, "full", Jpeg(100, fill: 0x44))).StatusCode);

        Assert.Equal(Jpeg(100, fill: 0x44), await (await me.Client.GetAsync($"/collections/{me.CollectionId}/photos/{id}/full")).Content.ReadAsByteArrayAsync());
        Assert.DoesNotContain(legacy, await BlobsOf(me.CollectionId, id, PhotoSize.Full));
    }

    [Fact]
    public async Task A_helper_removed_while_their_image_is_on_its_way_gets_403_and_nothing_is_kept()
    {
        var (owner, helper) = await OwnerAndHelper();
        var id = await AddPhoto(helper);
        var body = new PausedContent(Jpeg(1000), "image/jpeg");

        var sending = helper.Client.PutAsync($"/collections/{helper.CollectionId}/photos/{id}/full", body);
        await body.StartedAsync();
        await api.WithDbAsync(db => db.Memberships
            .Where(m => m.CollectionId == owner.CollectionId && m.PersonId == helper.PersonId)
            .ExecuteDeleteAsync());
        body.Release();

        Assert.Equal(HttpStatusCode.Forbidden, (await sending).StatusCode);
        Assert.Empty(await Stored(owner, id));
        Assert.Empty(await BlobsOf(owner.CollectionId, id, PhotoSize.Full));
    }

    [Fact]
    public async Task A_photo_given_to_someone_else_while_a_helper_sends_its_image_is_refused()
    {
        var (owner, helper) = await OwnerAndHelper();
        var id = await AddPhoto(helper);
        var body = new PausedContent(Jpeg(1000), "image/jpeg");

        var sending = helper.Client.PutAsync($"/collections/{helper.CollectionId}/photos/{id}/full", body);
        await body.StartedAsync();
        await api.WithDbAsync(db => db.Records
            .Where(r => r.CollectionId == owner.CollectionId && r.Kind == SyncKinds.Photos && r.Id == id)
            .ExecuteUpdateAsync(set => set.SetProperty(r => r.CreatedBy, owner.PersonId)));
        body.Release();

        Assert.Equal(HttpStatusCode.Forbidden, (await sending).StatusCode);
        Assert.Empty(await Stored(owner, id));
    }

    [Fact]
    public async Task The_stored_list_takes_a_small_body_only()
    {
        var me = await SignIn();
        var huge = new StringContent("{\"ids\":[\"" + new string('a', 200_000) + "\"]}", System.Text.Encoding.UTF8, "application/json");

        var response = await me.Client.PostAsync($"/collections/{me.CollectionId}/photos/stored", huge);

        Assert.Equal(HttpStatusCode.RequestEntityTooLarge, response.StatusCode);
    }
}
