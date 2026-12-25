using System.IO.Compression;
using System.Net;
using System.Net.Http.Headers;
using System.Net.Http.Json;
using System.Text;
using System.Text.Json;
using Stikling.Core.Sync;
using static Stikling.Api.People.MeEndpoints;

namespace Stikling.Api.Tests;

[Collection(ApiCollection.Name)]
public class ExportTests(ApiFactory api)
{
    private static readonly DateTimeOffset Monday = new(2026, 9, 28, 12, 0, 0, TimeSpan.Zero);

    private record SignedIn(HttpClient Client, Guid PersonId, Guid CollectionId);

    private async Task<SignedIn> SignIn()
    {
        var client = api.ClientFor(ApiFactory.NewClerkUserId());
        var me = await client.GetFromJsonAsync<MeResponse>("/me", ApiFactory.Json);
        return new SignedIn(client, me!.PersonId, me.Collections.Single().Id);
    }

    private static SyncRecord Record(string kind, Guid id, string nickname, DateTimeOffset? deletedAt = null) =>
        new(kind, JsonSerializer.SerializeToElement(
            new { id, createdAt = Monday, updatedAt = Monday, deletedAt, nickname }, ApiFactory.Json));

    private static async Task Push(SignedIn me, params SyncRecord[] records)
    {
        var response = await me.Client.PostAsJsonAsync($"/collections/{me.CollectionId}/records", new PushRequest([.. records]), ApiFactory.Json);
        Assert.Equal(HttpStatusCode.OK, response.StatusCode);
    }

    private static byte[] Jpeg(int length)
    {
        var bytes = Enumerable.Repeat((byte)0x42, length).ToArray();
        bytes[0] = 0xFF;
        bytes[1] = 0xD8;
        bytes[2] = 0xFF;
        return bytes;
    }

    private static async Task Upload(SignedIn me, Guid photoId, string size, byte[] image)
    {
        var content = new ByteArrayContent(image);
        content.Headers.ContentType = new MediaTypeHeaderValue("image/jpeg");
        var response = await me.Client.PutAsync($"/collections/{me.CollectionId}/photos/{photoId}/{size}", content);
        Assert.Equal(HttpStatusCode.NoContent, response.StatusCode);
    }

    private static async Task<ZipArchive> Export(SignedIn me, string? body = null)
    {
        var response = await me.Client.PostAsync("/me/export",
            body is null ? null : new StringContent(body, Encoding.UTF8, "application/json"));
        Assert.Equal(HttpStatusCode.OK, response.StatusCode);
        Assert.Equal("application/zip", response.Content.Headers.ContentType?.MediaType);
        Assert.StartsWith("stikling-data-", response.Content.Headers.ContentDisposition?.FileName?.Trim('"'));
        return new ZipArchive(new MemoryStream(await response.Content.ReadAsByteArrayAsync()), ZipArchiveMode.Read);
    }

    private static byte[] Bytes(ZipArchive zip, string name)
    {
        var entry = zip.GetEntry(name);
        Assert.True(entry is not null, $"{name} is not in the ZIP. It has: {string.Join(", ", zip.Entries.Select(e => e.FullName))}");
        using var stream = entry.Open();
        using var copy = new MemoryStream();
        stream.CopyTo(copy);
        return copy.ToArray();
    }

    private static JsonElement Read(ZipArchive zip, string name) => JsonSerializer.Deserialize<JsonElement>(Bytes(zip, name));

    [Fact]
    public async Task It_needs_a_token()
    {
        var response = await api.CreateClient().PostAsync("/me/export", null);

        Assert.Equal(HttpStatusCode.Unauthorized, response.StatusCode);
    }

    [Fact]
    public async Task Someone_who_never_called_me_is_not_found_and_is_not_created()
    {
        var client = api.ClientFor(ApiFactory.NewClerkUserId());

        var response = await client.PostAsync("/me/export", null);
        var me = await client.GetFromJsonAsync<MeResponse>("/me", ApiFactory.Json);

        Assert.Equal(HttpStatusCode.NotFound, response.StatusCode);
        Assert.NotEqual(Guid.Empty, me!.PersonId);
    }

    [Fact]
    public async Task The_zip_has_the_person_their_collection_settings_records_and_photos()
    {
        var me = await SignIn();
        var live = Guid.NewGuid();
        var gone = Guid.NewGuid();
        var photoId = Guid.NewGuid();
        await Push(me, Record("plants", live, "Monstera"), Record("plants", gone, "Ficus", deletedAt: Monday),
            new SyncRecord(SyncKinds.Photos, JsonSerializer.SerializeToElement(
                new { id = photoId, createdAt = Monday, updatedAt = Monday, deletedAt = (DateTimeOffset?)null, subjectType = "Plant", subjectId = live }, ApiFactory.Json)));
        var full = Jpeg(500);
        var thumb = Jpeg(50);
        await Upload(me, photoId, "full", full);
        await Upload(me, photoId, "thumb", thumb);
        var put = await me.Client.PutAsJsonAsync("/me/settings",
            new { id = Guid.NewGuid(), updatedAt = Monday, theme = "Dark" }, ApiFactory.Json);
        Assert.Equal(HttpStatusCode.OK, put.StatusCode);

        using var zip = await Export(me);

        Assert.Contains("Stikling", Encoding.UTF8.GetString(Bytes(zip, "README.txt")));
        Assert.Equal(me.PersonId, Read(zip, "person.json").GetProperty("id").GetGuid());
        var collection = Assert.Single(Read(zip, "collections.json").EnumerateArray());
        Assert.Equal(me.CollectionId, collection.GetProperty("id").GetGuid());
        Assert.Equal("Editor", collection.GetProperty("role").GetString());
        Assert.Equal("Dark", Read(zip, "settings.json").GetProperty("theme").GetString());

        var plants = Read(zip, $"collections/{me.CollectionId}/plants.json").EnumerateArray().ToList();
        Assert.Equal(2, plants.Count);
        Assert.Equal("Monstera", plants.Single(p => p.GetProperty("id").GetGuid() == live).GetProperty("nickname").GetString());
        Assert.NotEqual(JsonValueKind.Null, plants.Single(p => p.GetProperty("id").GetGuid() == gone).GetProperty("deletedAt").ValueKind);
        Assert.Single(Read(zip, $"collections/{me.CollectionId}/photos.json").EnumerateArray());

        Assert.Equal(full, Bytes(zip, $"collections/{me.CollectionId}/photos/{photoId}.jpg"));
        Assert.Equal(thumb, Bytes(zip, $"collections/{me.CollectionId}/photos/{photoId}-small.jpg"));
    }

    [Fact]
    public async Task The_zip_has_the_pages_shared_with_a_link()
    {
        var me = await SignIn();
        var plant = Guid.NewGuid();
        await Push(me, Record("plants", plant, "Monstera"));
        var made = await me.Client.PostAsJsonAsync($"/collections/{me.CollectionId}/shares",
            new Stikling.Core.Sharing.CreateShareLinkRequest(Stikling.Core.Models.SubjectType.Plant, plant, null), ApiFactory.Json);
        Assert.Equal(HttpStatusCode.Created, made.StatusCode);

        using var zip = await Export(me);

        var link = Assert.Single(Read(zip, $"collections/{me.CollectionId}/shareLinks.json").EnumerateArray());
        Assert.Equal(plant, link.GetProperty("subjectId").GetGuid());
        Assert.Equal("Plant", link.GetProperty("subjectType").GetString());
    }

    [Fact]
    public async Task The_zip_has_the_public_page_without_the_name_claims()
    {
        var me = await SignIn();
        var made = await me.Client.PostAsJsonAsync($"/collections/{me.CollectionId}/public-page",
            new Stikling.Core.Sharing.TurnOnPublicPageRequest(null, "da"), ApiFactory.Json);
        Assert.Equal(HttpStatusCode.Created, made.StatusCode);
        var named = await me.Client.PutAsJsonAsync($"/collections/{me.CollectionId}/public-page/name",
            new Stikling.Core.Sharing.SetPublicPageNameRequest("export" + Guid.NewGuid().ToString("N")[..10]), ApiFactory.Json);
        Assert.Equal(HttpStatusCode.OK, named.StatusCode);
        var changed = await me.Client.PutAsJsonAsync($"/collections/{me.CollectionId}/public-page",
            new Stikling.Core.Sharing.UpdatePublicPageRequest(null, null, Stikling.Core.Sharing.PublicPageLayout.Shelves, Stikling.Core.Sharing.PublicPageOrder.Newest,
                true, false, false, false, false, null, null, true, "fern@example.com"), ApiFactory.Json);
        Assert.Equal(HttpStatusCode.OK, changed.StatusCode);

        using var zip = await Export(me);

        var page = Assert.Single(Read(zip, $"collections/{me.CollectionId}/publicPages.json").EnumerateArray());
        Assert.True(page.GetProperty("swapRequests").GetBoolean());
        Assert.Equal("fern@example.com", page.GetProperty("swapContact").GetString());
        Assert.Equal("da", page.GetProperty("language").GetString());
        Assert.Equal("Shelves", page.GetProperty("layout").GetString());
        Assert.StartsWith("export", page.GetProperty("name").GetString());
        Assert.False(page.TryGetProperty("nameClaims", out _));
    }

    [Fact]
    public async Task Settings_are_left_out_when_there_are_none()
    {
        var me = await SignIn();

        using var zip = await Export(me);

        Assert.Null(zip.GetEntry("settings.json"));
    }

    [Fact]
    public async Task Account_details_with_half_a_character_dont_break_the_zip()
    {
        var me = await SignIn();

        using var zip = await Export(me, """{ "account": { "firstName": "Ada\ud800" } }""");

        Assert.Equal("Ada\ufffd", Read(zip, "account.json").GetProperty("firstName").GetString());
        Assert.NotNull(zip.GetEntry("person.json"));
    }

    [Fact]
    public async Task The_account_details_from_the_body_are_in_the_zip()
    {
        var me = await SignIn();

        using var zip = await Export(me, """{ "account": { "email": "a@example.com", "firstName": "Ada" } }""");

        var account = Read(zip, "account.json");
        Assert.Equal("a@example.com", account.GetProperty("email").GetString());
        Assert.Equal("Ada", account.GetProperty("firstName").GetString());
    }

    [Theory]
    [InlineData(null)]
    [InlineData("{}")]
    [InlineData("""{ "account": "text" }""")]
    public async Task Without_account_details_there_is_no_account_file(string? body)
    {
        var me = await SignIn();

        using var zip = await Export(me, body);

        Assert.Null(zip.GetEntry("account.json"));
    }

    [Fact]
    public async Task Another_persons_collection_records_and_photos_are_not_in_it()
    {
        var mine = await SignIn();
        var theirs = await SignIn();
        var theirPhoto = Guid.NewGuid();
        await Push(theirs, Record("plants", Guid.NewGuid(), "Theirs"),
            new SyncRecord(SyncKinds.Photos, JsonSerializer.SerializeToElement(
                new { id = theirPhoto, createdAt = Monday, updatedAt = Monday, deletedAt = (DateTimeOffset?)null }, ApiFactory.Json)));
        await Upload(theirs, theirPhoto, "full", Jpeg(100));
        await Push(mine, Record("plants", Guid.NewGuid(), "Mine"));

        using var zip = await Export(mine);

        var names = zip.Entries.Select(e => e.FullName).ToList();
        Assert.DoesNotContain(names, n => n.Contains(theirs.CollectionId.ToString()));
        Assert.DoesNotContain(names, n => n.Contains(theirPhoto.ToString()));
        Assert.Contains($"collections/{mine.CollectionId}/plants.json", names);
        Assert.Equal(mine.CollectionId, Assert.Single(Read(zip, "collections.json").EnumerateArray()).GetProperty("id").GetGuid());
        Assert.DoesNotContain("Theirs", Encoding.UTF8.GetString(Bytes(zip, $"collections/{mine.CollectionId}/plants.json")));
    }

    [Fact]
    public async Task The_zip_has_the_name_the_rights_and_the_invites_the_person_made_without_tokens_or_other_members()
    {
        var people = new PeopleSupport(api);
        var owner = await people.SignIn("Anna");
        var used = await people.InviteOk(owner, Stikling.Api.Data.MemberRole.Viewer);
        var open = await people.InviteOk(owner, Stikling.Api.Data.MemberRole.Editor, managesPeople: true);
        var guest = await people.SignIn("Bo-Secret");
        await people.Accept(guest, used.Token!);
        var ownerSignedIn = new SignedIn(owner.Client, owner.PersonId, owner.CollectionId);

        using var zip = await Export(ownerSignedIn);

        Assert.Equal("Anna", Read(zip, "person.json").GetProperty("name").GetString());
        var collection = Assert.Single(Read(zip, "collections.json").EnumerateArray());
        Assert.True(collection.GetProperty("managesPeople").GetBoolean());
        Assert.True(collection.GetProperty("isOwner").GetBoolean());
        var invites = Read(zip, $"collections/{owner.CollectionId}/invites.json").EnumerateArray().ToList();
        Assert.Equal(2, invites.Count);
        Assert.Equal("Viewer", invites.Single(i => i.GetProperty("id").GetGuid() == used.Id).GetProperty("role").GetString());
        Assert.NotEqual(JsonValueKind.Null, invites.Single(i => i.GetProperty("id").GetGuid() == used.Id).GetProperty("usedAt").ValueKind);
        Assert.True(invites.Single(i => i.GetProperty("id").GetGuid() == open.Id).GetProperty("managesPeople").GetBoolean());
        Assert.All(invites, i =>
        {
            Assert.False(i.TryGetProperty("token", out _));
            Assert.False(i.TryGetProperty("usedBy", out _));
        });

        var everything = string.Join("\n", zip.Entries.Where(e => e.FullName.EndsWith(".json") || e.FullName.EndsWith(".txt"))
            .Select(e => Encoding.UTF8.GetString(Bytes(zip, e.FullName))));
        Assert.DoesNotContain(used.Token!, everything);
        Assert.DoesNotContain(open.Token!, everything);
        Assert.DoesNotContain("Bo-Secret", everything);
        Assert.DoesNotContain(guest.PersonId.ToString(), everything);
    }

    [Fact]
    public async Task There_is_no_invites_file_when_the_person_made_no_invites()
    {
        var people = new PeopleSupport(api);
        var owner = await people.SignIn();
        var guest = await people.Join(owner, Stikling.Api.Data.MemberRole.Editor);

        using var zip = await Export(new SignedIn(guest.Client, guest.PersonId, guest.CollectionId));

        Assert.Null(zip.GetEntry($"collections/{owner.CollectionId}/invites.json"));
    }

    [Fact]
    public async Task A_body_over_64_KB_is_refused()
    {
        var me = await SignIn();
        var body = JsonSerializer.Serialize(new { account = new { notes = new string('x', 65 * 1024) } });

        var response = await me.Client.PostAsync("/me/export", new StringContent(body, Encoding.UTF8, "application/json"));

        Assert.Equal(HttpStatusCode.BadRequest, response.StatusCode);
    }

    [Fact]
    public async Task Someone_who_joins_later_doesnt_get_a_page_someone_else_turned_off_before()
    {
        var people = new PeopleSupport(api);
        var owner = await people.SignIn();
        var path = $"/collections/{owner.CollectionId}/public-page";
        Assert.Equal(HttpStatusCode.Created, (await owner.Client.PostAsJsonAsync(path, new { language = "en" }, ApiFactory.Json)).StatusCode);
        var settings = new
        {
            layout = "Shelves", order = "Newest", showPropagations = true, showSwap = false, showWishlist = false, showStories = false,
            searchable = false, swapRequests = true, swapContact = "old-address@example.com",
        };
        Assert.Equal(HttpStatusCode.OK, (await owner.Client.PutAsJsonAsync(path, settings, ApiFactory.Json)).StatusCode);
        Assert.Equal(HttpStatusCode.NoContent, (await owner.Client.DeleteAsync(path)).StatusCode);

        var viewer = await people.Join(owner, Stikling.Api.Data.MemberRole.Viewer);
        var theirs = await Export(new SignedIn(viewer.Client, viewer.PersonId, viewer.OwnCollectionId));
        var ownersOwn = await Export(new SignedIn(owner.Client, owner.PersonId, owner.CollectionId));

        Assert.Null(theirs.GetEntry($"collections/{owner.CollectionId}/publicPages.json"));
        var kept = ownersOwn.GetEntry($"collections/{owner.CollectionId}/publicPages.json");
        Assert.NotNull(kept);
        using var reader = new StreamReader(kept.Open());
        Assert.Contains("old-address@example.com", await reader.ReadToEndAsync());
    }
}
