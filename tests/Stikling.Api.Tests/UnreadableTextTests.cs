using System.IO.Compression;
using System.Net;
using System.Net.Http.Headers;
using System.Net.Http.Json;
using System.Text;
using System.Text.Json;
using Microsoft.EntityFrameworkCore;
using Stikling.Api.Collections;
using Stikling.Api.Data;
using Stikling.Api.Sync;
using Stikling.Core.Models;
using Stikling.Core.Sync;
using static Stikling.Api.People.MeEndpoints;

namespace Stikling.Api.Tests;

/// <summary>
/// Records with half a surrogate pair in them, which is allowed in JSON when it's escaped but can't be
/// read as text or written again. They are sent as text here, since no serializer writes them.
/// </summary>
[Collection(ApiCollection.Name)]
public class UnreadableTextTests(ApiFactory api)
{
    private const string Time = "2026-09-28T12:00:00+00:00";
    private const string Later = "2026-09-28T13:00:00+00:00";

    private record SignedIn(HttpClient Client, Guid PersonId, Guid CollectionId);

    private async Task<SignedIn> SignIn()
    {
        var client = api.ClientFor(ApiFactory.NewClerkUserId());
        var me = await client.GetFromJsonAsync<MeResponse>("/me", ApiFactory.Json);
        return new SignedIn(client, me!.PersonId, me.Collections.Single().Id);
    }

    private static string Record(Guid id, string fields, string updatedAt = Time) =>
        $$"""{"id":"{{id}}","updatedAt":"{{updatedAt}}",{{fields}}}""";

    private static async Task<PushResponse> Push(SignedIn me, params (string Kind, string Data)[] records)
    {
        var body = string.Join(",", records.Select(r => $$"""{"kind":"{{r.Kind}}","data":{{r.Data}}}"""));
        return await Push(me, Encoding.UTF8.GetBytes($$"""{"records":[{{body}}]}"""));
    }

    private static async Task<PushResponse> Push(SignedIn me, byte[] body)
    {
        var content = new ByteArrayContent(body);
        content.Headers.ContentType = new MediaTypeHeaderValue("application/json");
        var response = await me.Client.PostAsync($"/collections/{me.CollectionId}/records", content);
        Assert.Equal(HttpStatusCode.OK, response.StatusCode);
        return (await response.Content.ReadFromJsonAsync<PushResponse>(ApiFactory.Json))!;
    }

    private static async Task<PullResponse> Pull(SignedIn me, long after = 0) =>
        (await me.Client.GetFromJsonAsync<PullResponse>($"/collections/{me.CollectionId}/records?after={after}", ApiFactory.Json))!;

    /// <summary>Puts a record straight into the database, as it was stored before such records were refused.</summary>
    private Task Store(SignedIn me, string kind, Guid id, string data) =>
        api.WithDbAsync(async db =>
        {
            var collection = await db.Collections.SingleAsync(c => c.Id == me.CollectionId);
            db.Records.Add(new SyncedRecord
            {
                CollectionId = me.CollectionId, Kind = kind, Id = id, Version = ++collection.LastVersion,
                UpdatedAt = DateTimeOffset.Parse(Time), CreatedBy = me.PersonId, Data = data,
            });
            await db.SaveChangesAsync();
        });

    private async Task<string> Stored(SignedIn me, Guid id)
    {
        var data = "";
        await api.WithDbAsync(async db =>
            data = await db.Records.Where(r => r.CollectionId == me.CollectionId && r.Id == id).Select(r => r.Data).SingleAsync());
        return data;
    }

    [Theory]
    [InlineData("""  "\ud800":1  """)]
    [InlineData("""  "\ud800":1,"nickname":"Fern"  """)]
    [InlineData("""  "notes":"\ud800"  """)]
    [InlineData("""  "notes":"\uDC00 and more"  """)]
    [InlineData("""  "attention":{"\ud800":1}  """)]
    [InlineData("""  "tags":[{"a":["\ud800"]}]  """)]
    [InlineData("""  "deletedAt":"\ud800"  """)]
    public async Task A_record_that_cant_be_written_again_is_refused_alone(string fields)
    {
        var me = await SignIn();
        Guid before = Guid.NewGuid(), bad = Guid.NewGuid(), after = Guid.NewGuid();

        var response = await Push(me,
            ("plants", Record(before, "\"nickname\":\"Before\"")),
            ("plants", Record(bad, fields)),
            ("plants", Record(after, "\"nickname\":\"After\"")));

        Assert.Equal(1, Assert.Single(response.Refused).Index);
        Assert.Equal([before, after], (await Pull(me)).Records.Select(r => r.Data.GetProperty("id").GetGuid()));
    }

    [Fact]
    public async Task Bytes_that_arent_text_are_refused_alone()
    {
        var me = await SignIn();
        Guid bad = Guid.NewGuid(), good = Guid.NewGuid();
        var body = Encoding.UTF8.GetBytes(
            $$"""{"records":[{"kind":"plants","data":{{Record(bad, "\"notes\":\"?\"")}}},{"kind":"plants","data":{{Record(good, "\"notes\":\"Fine\"")}}}]}""");
        body[Array.IndexOf(body, (byte)'?')] = 0xFF;

        var response = await Push(me, body);

        Assert.Equal(0, Assert.Single(response.Refused).Index);
        Assert.Equal(good, Assert.Single((await Pull(me)).Records).Data.GetProperty("id").GetGuid());
    }

    [Fact]
    public async Task Whole_pairs_and_an_escaped_backslash_are_kept_as_they_were_sent()
    {
        var me = await SignIn();
        var id = Guid.NewGuid();
        var data = Record(id, """ "nickname":"\ud83c\udf31","notes":"\\ud800" """);

        Assert.Empty((await Push(me, ("plants", data))).Refused);

        Assert.Equal(data, await Stored(me, id));
        var pulled = Assert.Single((await Pull(me)).Records).Data;
        Assert.Equal("🌱", pulled.GetProperty("nickname").GetString());
        Assert.Equal("\\ud800", pulled.GetProperty("notes").GetString());
    }

    [Theory]
    [InlineData("""  "notes":"\ud800"  """)]
    [InlineData("""  "\ud800":1  """)]
    [InlineData("""  "createdAt":"\ud800"  """)]
    public async Task A_deletion_goes_through_when_what_cant_be_read_is_dropped(string fields)
    {
        var me = await SignIn();
        var id = Guid.NewGuid();
        await Push(me, ("plants", Record(id, "\"nickname\":\"Fern\"")));

        var first = await Push(me, ("plants", Record(id, $"\"deletedAt\":\"{Later}\",{fields}", Later)));

        Assert.Empty(first.Refused);
        var pulled = Assert.Single((await Pull(me)).Records).Data;
        Assert.Equal(Later, pulled.GetProperty("deletedAt").GetString());
        Assert.False(pulled.TryGetProperty("notes", out _));
    }

    [Fact]
    public async Task A_merged_place_that_cant_be_written_again_is_refused()
    {
        var me = await SignIn();

        var response = await Push(me, ("places", Record(Guid.NewGuid(),
            $"\"deletedAt\":\"{Time}\",\"mergedIntoId\":\"{Guid.NewGuid()}\",\"name\":\"\\ud800\"")));

        Assert.Single(response.Refused);
        Assert.Empty((await Pull(me)).Records);
    }

    [Fact]
    public async Task A_helpers_deletion_with_an_unreadable_name_in_it_goes_through()
    {
        var owner = await SignIn();
        var helper = await SignIn();
        await api.WithDbAsync(async db =>
        {
            db.Memberships.Add(new Membership { CollectionId = owner.CollectionId, PersonId = helper.PersonId, Role = MemberRole.Helper });
            await db.SaveChangesAsync();
        });
        var id = Guid.NewGuid();
        var there = helper with { CollectionId = owner.CollectionId };
        await Push(there, ("timeline", Record(id, "\"kind\":\"Note\"")));

        var response = await Push(there, ("timeline", Record(id, $"\"kind\":\"Note\",\"deletedAt\":\"{Later}\",\"\\ud800\":1", Later)));

        Assert.Empty(response.Refused);
    }

    [Theory]
    [InlineData("""  "notes":"Half \ud800 a pair"  """, "Half \ufffd a pair")]
    [InlineData("""  "\ud800":1,"notes":"Fine"  """, "Fine")]
    [InlineData("""  "attention":{"\ud800":["\udc00"]},"notes":"Fine"  """, "Fine")]
    public async Task A_record_stored_before_is_sent_with_a_replacement_character_and_stays_as_it_is(string fields, string notes)
    {
        var me = await SignIn();
        Guid bad = Guid.NewGuid(), after = Guid.NewGuid();
        var data = Record(bad, fields);
        await Store(me, "plants", bad, data);
        await Push(me, ("plants", Record(after, "\"nickname\":\"After\"")));

        var page = await Pull(me);

        Assert.Equal([bad, after], page.Records.Select(r => r.Data.GetProperty("id").GetGuid()));
        Assert.Equal(notes, page.Records[0].Data.GetProperty("notes").GetString());
        Assert.False(page.More);
        Assert.Empty((await Pull(me, page.Next)).Records);
        Assert.Equal(data, await Stored(me, bad));
    }

    [Fact]
    public async Task A_record_stored_before_settles_with_what_devices_send()
    {
        var me = await SignIn();
        var id = Guid.NewGuid();
        await Store(me, "plants", id, Record(id, """ "notes":"\ud800" """));
        var received = Assert.Single((await Pull(me)).Records).Data.GetRawText();

        // The copy a device got back is the same version, so neither replaces the other in turn
        var same = await Push(me, ("plants", received));
        Assert.Empty(same.Refused);
        Assert.Empty(same.Newer);

        // A device that is behind gets a copy it can read
        var older = await Push(me, ("plants", Record(id, "\"notes\":\"Old\"", "2026-09-27T12:00:00+00:00")));
        Assert.Equal("\ufffd", Assert.Single(older.Newer).Data.GetProperty("notes").GetString());

        // And the next edit replaces it
        var edited = Record(id, "\"notes\":\"New\"", Later);
        Assert.Empty((await Push(me, ("plants", edited))).Refused);
        Assert.Equal(edited, await Stored(me, id));
    }

    [Fact]
    public async Task Settings_that_cant_be_written_again_are_refused()
    {
        var me = await SignIn();

        foreach (var fields in new[] { """ "future":"\ud800" """, """ "\ud800":1 """ })
        {
            var put = await me.Client.PutAsync("/me/settings",
                new StringContent(Record(Guid.NewGuid(), fields), Encoding.UTF8, "application/json"));
            Assert.Equal(HttpStatusCode.BadRequest, put.StatusCode);
        }

        Assert.Equal(HttpStatusCode.NoContent, (await me.Client.GetAsync("/me/settings")).StatusCode);
    }

    [Fact]
    public async Task Settings_stored_before_can_be_read_and_replaced()
    {
        var me = await SignIn();
        var id = Guid.NewGuid();
        await api.WithDbAsync(async db =>
        {
            db.PersonSettings.Add(new PersonSettings
            {
                PersonId = me.PersonId, UpdatedAt = DateTimeOffset.Parse(Time), Data = Record(id, """ "future":"\ud800" """),
            });
            await db.SaveChangesAsync();
        });

        var read = await me.Client.GetFromJsonAsync<JsonElement>("/me/settings");
        Assert.Equal("\ufffd", read.GetProperty("future").GetString());

        // Older settings get the ones here back
        var older = await me.Client.PutAsync("/me/settings", new StringContent(
            Record(id, "\"future\":1", "2026-09-27T12:00:00+00:00"), Encoding.UTF8, "application/json"));
        Assert.Equal("\ufffd", (await older.Content.ReadFromJsonAsync<JsonElement>()).GetProperty("future").GetString());

        var newer = await me.Client.PutAsync("/me/settings", new StringContent(
            Record(id, "\"future\":2", Later), Encoding.UTF8, "application/json"));
        Assert.Equal(2, (await newer.Content.ReadFromJsonAsync<JsonElement>()).GetProperty("future").GetInt32());
    }

    [Fact]
    public async Task The_servers_own_writer_reads_a_record_stored_before_and_can_save_it()
    {
        var me = await SignIn();
        var id = Guid.NewGuid();
        await Store(me, "plants", id, Record(id, """ "nickname":"Fern","notes":"\ud800","future":"\ud800" """));

        await api.WithDbAsync(async db =>
            await new CollectionWriter(db).WriteAsync(me.CollectionId, me.PersonId, CollectionRight.Edit, TimeProvider.System, async records =>
            {
                var plant = (await records.FindAsync(RecordKinds.Plants, id))!;
                plant.Nickname = "Renamed";
                plant.UpdatedAt = DateTimeOffset.Parse(Later);
                await records.PutAsync(RecordKinds.Plants, plant);
                return 0;
            }));

        var pulled = Assert.Single((await Pull(me)).Records).Data;
        Assert.Equal("Renamed", pulled.GetProperty("nickname").GetString());
        Assert.Equal("\ufffd", pulled.GetProperty("future").GetString());
    }

    [Fact]
    public async Task The_export_has_a_record_stored_before_as_it_is()
    {
        var me = await SignIn();
        Guid bad = Guid.NewGuid(), good = Guid.NewGuid();
        await Store(me, "plants", bad, Record(bad, """ "notes":"\ud800","\udc00":1 """));
        await Push(me, ("plants", Record(good, "\"notes\":\"Fine\"")));

        var response = await me.Client.PostAsync("/me/export", null);

        Assert.Equal(HttpStatusCode.OK, response.StatusCode);
        using var zip = new ZipArchive(new MemoryStream(await response.Content.ReadAsByteArrayAsync()));
        using var reader = new StreamReader(zip.GetEntry($"collections/{me.CollectionId}/plants.json")!.Open());
        var text = await reader.ReadToEndAsync();
        Assert.Contains("\"notes\":\"\\ud800\"", text);
        Assert.Equal(2, JsonElement.Parse(text).GetArrayLength());
        Assert.Contains(good.ToString(), text);
    }
}
