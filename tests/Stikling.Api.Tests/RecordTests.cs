using System.Net;
using System.Net.Http.Json;
using System.Text.Json;
using Microsoft.EntityFrameworkCore;
using Stikling.Api.Data;
using Stikling.Core.Sync;
using static Stikling.Api.People.MeEndpoints;

namespace Stikling.Api.Tests;

[Collection(ApiCollection.Name)]
public class RecordTests(ApiFactory api)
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

    private static SyncRecord Plant(Guid id, DateTimeOffset updatedAt, string nickname = "Monstera", DateTimeOffset? deletedAt = null) =>
        new("plants", JsonSerializer.SerializeToElement(new { id, createdAt = Monday, updatedAt, deletedAt, nickname }, ApiFactory.Json));

    private static Task<HttpResponseMessage> Push(HttpClient client, Guid collectionId, params SyncRecord[] records) =>
        client.PostAsJsonAsync($"/collections/{collectionId}/records", new PushRequest([.. records]), ApiFactory.Json);

    private static async Task<PushResponse> PushOk(HttpClient client, Guid collectionId, params SyncRecord[] records)
    {
        var response = await Push(client, collectionId, records);
        Assert.Equal(HttpStatusCode.OK, response.StatusCode);
        return (await response.Content.ReadFromJsonAsync<PushResponse>(ApiFactory.Json))!;
    }

    private static async Task<PullResponse> Pull(HttpClient client, Guid collectionId, long after = 0) =>
        (await client.GetFromJsonAsync<PullResponse>($"/collections/{collectionId}/records?after={after}", ApiFactory.Json))!;

    private static string? Nickname(SyncRecord record) => record.Data.GetProperty("nickname").GetString();

    [Fact]
    public async Task What_one_device_sends_another_can_fetch()
    {
        var me = await SignIn();
        var id = Guid.NewGuid();

        await PushOk(me.Client, me.CollectionId, Plant(id, Monday));
        var pulled = await Pull(me.Client, me.CollectionId);

        var record = Assert.Single(pulled.Records);
        Assert.Equal("plants", record.Kind);
        Assert.Equal(id, record.Data.GetProperty("id").GetGuid());
        Assert.Equal("Monstera", Nickname(record));
        Assert.False(pulled.More);
    }

    [Fact]
    public async Task Fields_the_server_doesnt_know_are_kept_as_they_are()
    {
        var me = await SignIn();
        var data = JsonSerializer.SerializeToElement(
            new { id = Guid.NewGuid(), updatedAt = Monday, tags = new[] { "rare" }, attention = new { note = "Yellow leaf" } },
            ApiFactory.Json);

        await PushOk(me.Client, me.CollectionId, new SyncRecord("plants", data));
        var record = Assert.Single((await Pull(me.Client, me.CollectionId)).Records);

        Assert.Equal("rare", record.Data.GetProperty("tags")[0].GetString());
        Assert.Equal("Yellow leaf", record.Data.GetProperty("attention").GetProperty("note").GetString());
    }

    [Fact]
    public async Task Fetching_after_a_change_number_gives_only_what_came_later()
    {
        var me = await SignIn();
        await PushOk(me.Client, me.CollectionId, Plant(Guid.NewGuid(), Monday, "First"));
        var first = await Pull(me.Client, me.CollectionId);

        await PushOk(me.Client, me.CollectionId, Plant(Guid.NewGuid(), Monday, "Second"));
        var second = await Pull(me.Client, me.CollectionId, first.Next);
        var nothing = await Pull(me.Client, me.CollectionId, second.Next);

        Assert.Equal("Second", Nickname(Assert.Single(second.Records)));
        Assert.Empty(nothing.Records);
        Assert.Equal(second.Next, nothing.Next);
    }

    [Fact]
    public async Task A_newer_version_replaces_the_one_on_the_server()
    {
        var me = await SignIn();
        var id = Guid.NewGuid();
        await PushOk(me.Client, me.CollectionId, Plant(id, Monday, "Old name"));
        var before = await Pull(me.Client, me.CollectionId);

        var response = await PushOk(me.Client, me.CollectionId, Plant(id, Monday.AddHours(1), "New name"));
        var after = await Pull(me.Client, me.CollectionId, before.Next);

        Assert.Empty(response.Newer);
        Assert.Equal("New name", Nickname(Assert.Single(after.Records)));
        Assert.Equal("New name", Nickname(Assert.Single((await Pull(me.Client, me.CollectionId)).Records)));
    }

    [Fact]
    public async Task An_older_version_is_turned_down_and_the_newer_one_sent_back()
    {
        var me = await SignIn();
        var id = Guid.NewGuid();
        await PushOk(me.Client, me.CollectionId, Plant(id, Monday.AddHours(1), "Newer"));

        var response = await PushOk(me.Client, me.CollectionId, Plant(id, Monday, "Older"));

        Assert.Equal("Newer", Nickname(Assert.Single(response.Newer)));
        Assert.Equal("Newer", Nickname(Assert.Single((await Pull(me.Client, me.CollectionId)).Records)));
    }

    [Fact]
    public async Task The_same_version_sent_twice_is_kept_once()
    {
        var me = await SignIn();
        var plant = Plant(Guid.NewGuid(), Monday);
        await PushOk(me.Client, me.CollectionId, plant);
        var first = await Pull(me.Client, me.CollectionId);

        var again = await PushOk(me.Client, me.CollectionId, plant);

        Assert.Empty(again.Newer);
        Assert.Empty((await Pull(me.Client, me.CollectionId, first.Next)).Records);
    }

    [Fact]
    public async Task Inferred_container_counts_win_after_repairing_half_surrogate_text()
    {
        var me = await SignIn();
        var id = Guid.NewGuid();
        var half = "\"Jar \\ud800\"";
        var replacement = "\"Jar \\ufffd\"";

        async Task<PushResponse> PushContainer(int owned, string name)
        {
            var body = "{\"records\":[{\"kind\":\"pots\",\"data\":{\"id\":\"" + id
                + "\",\"createdAt\":\"1970-01-01T00:00:00Z\",\"updatedAt\":\"1970-01-01T00:00:00Z\","
                + "\"forPropagation\":true,\"owned\":" + owned + ",\"name\":" + name + "}}]}";
            using var response = await me.Client.PostAsync($"/collections/{me.CollectionId}/records",
                new StringContent(body, System.Text.Encoding.UTF8, "application/json"));
            Assert.Equal(HttpStatusCode.OK, response.StatusCode);
            return (await response.Content.ReadFromJsonAsync<PushResponse>(ApiFactory.Json))!;
        }

        await PushContainer(2, half);
        var before = await Pull(me.Client, me.CollectionId);

        var larger = await PushContainer(10, replacement);
        var after = await Pull(me.Client, me.CollectionId, before.Next);
        Assert.Empty(larger.Newer);
        Assert.Equal(10, Assert.Single(after.Records).Data.GetProperty("owned").GetInt32());

        var same = await PushContainer(10, half);
        Assert.Empty(same.Newer);
        Assert.Empty((await Pull(me.Client, me.CollectionId, after.Next)).Records);
    }

    [Fact]
    public async Task A_delete_is_a_change_like_any_other()
    {
        var me = await SignIn();
        var id = Guid.NewGuid();
        await PushOk(me.Client, me.CollectionId, Plant(id, Monday));

        var deletedAt = Monday.AddDays(1);
        await PushOk(me.Client, me.CollectionId, Plant(id, deletedAt, deletedAt: deletedAt));
        var record = Assert.Single((await Pull(me.Client, me.CollectionId)).Records);

        Assert.Equal(deletedAt, record.Data.GetProperty("deletedAt").GetDateTimeOffset());
        await api.WithDbAsync(db =>
        {
            Assert.Equal(deletedAt, db.Records.Single(r => r.Id == id).DeletedAt);
            return Task.CompletedTask;
        });
    }

    [Fact]
    public async Task A_deleted_record_keeps_only_its_id_and_dates()
    {
        var me = await SignIn();
        var id = Guid.NewGuid();
        await PushOk(me.Client, me.CollectionId, Plant(id, Monday));

        var deletedAt = Monday.AddDays(1);
        await PushOk(me.Client, me.CollectionId, Plant(id, deletedAt, deletedAt: deletedAt));
        var record = Assert.Single((await Pull(me.Client, me.CollectionId)).Records);

        Assert.Equal(["id", "createdAt", "updatedAt", "deletedAt"], record.Data.EnumerateObject().Select(p => p.Name));
        Assert.Equal(id, record.Data.GetProperty("id").GetGuid());
    }

    [Theory]
    [InlineData("ownCareKinds")]
    [InlineData("ownMeasureKinds")]
    public async Task A_removed_own_kind_keeps_its_name_too_and_is_not_a_new_change_when_sent_again(string kind)
    {
        var me = await SignIn();
        var removed = new SyncRecord(kind, JsonSerializer.SerializeToElement(
            new { id = Guid.NewGuid(), createdAt = Monday, updatedAt = Monday, deletedAt = Monday, name = "Tåget 🌱", isLength = true, onHistory = true },
            ApiFactory.Json));
        await PushOk(me.Client, me.CollectionId, removed);
        var pulled = await Pull(me.Client, me.CollectionId);

        var record = Assert.Single(pulled.Records);
        Assert.Equal(["id", "createdAt", "updatedAt", "deletedAt", "name"], record.Data.EnumerateObject().Select(p => p.Name));
        Assert.Equal("Tåget 🌱", record.Data.GetProperty("name").GetString());

        // The full copy and the one another device was given are both the version already here
        var again = await PushOk(me.Client, me.CollectionId, removed, record);
        Assert.Empty(again.Newer);
        Assert.Empty((await Pull(me.Client, me.CollectionId, pulled.Next)).Records);
    }

    [Fact]
    public async Task A_removed_own_kind_with_a_name_that_cannot_be_read_is_kept_without_it()
    {
        var me = await SignIn();
        // Half a surrogate pair, sent as text since the client here can't write it either
        var body = $$"""{"records":[{"kind":"ownCareKinds","data":{"id":"{{Guid.NewGuid()}}","updatedAt":"{{Monday:O}}","deletedAt":"{{Monday:O}}","name":"\ud800"} }]}""";

        var response = await me.Client.PostAsync($"/collections/{me.CollectionId}/records",
            new StringContent(body, System.Text.Encoding.UTF8, "application/json"));

        Assert.Equal(HttpStatusCode.OK, response.StatusCode);
        var record = Assert.Single((await Pull(me.Client, me.CollectionId)).Records);
        Assert.False(record.Data.TryGetProperty("name", out _));
    }

    [Fact]
    public async Task The_same_deletion_sent_again_in_full_is_not_a_new_change()
    {
        var me = await SignIn();
        var id = Guid.NewGuid();
        var deletedAt = Monday.AddDays(1);
        await PushOk(me.Client, me.CollectionId, Plant(id, deletedAt, deletedAt: deletedAt));
        var next = (await Pull(me.Client, me.CollectionId)).Next;

        var again = await PushOk(me.Client, me.CollectionId, Plant(id, deletedAt, deletedAt: deletedAt));

        Assert.Empty(again.Newer);
        Assert.Empty((await Pull(me.Client, me.CollectionId, next)).Records);
    }

    [Fact]
    public async Task A_merged_room_is_kept_whole()
    {
        var me = await SignIn();
        var room = JsonSerializer.SerializeToElement(
            new { id = Guid.NewGuid(), createdAt = Monday, updatedAt = Monday, deletedAt = Monday, name = "Kitchen", mergedIntoId = Guid.NewGuid() },
            ApiFactory.Json);

        await PushOk(me.Client, me.CollectionId, new SyncRecord("places", room));
        var record = Assert.Single((await Pull(me.Client, me.CollectionId)).Records);

        Assert.Equal("Kitchen", record.Data.GetProperty("name").GetString());
    }

    [Fact]
    public async Task The_migration_strips_what_was_deleted_before()
    {
        var me = await SignIn();
        var deleted = Guid.NewGuid();
        var merged = Guid.NewGuid();
        var live = Guid.NewGuid();
        await api.WithDbAsync(async db =>
        {
            var version = 0;
            SyncedRecord Row(Guid id, string kind, bool isDeleted, object data) => new()
            {
                CollectionId = me.CollectionId, Kind = kind, Id = id, Version = ++version, UpdatedAt = Monday,
                DeletedAt = isDeleted ? Monday : null, Data = JsonSerializer.Serialize(data, ApiFactory.Json),
            };
            db.Records.AddRange(
                Row(deleted, "plants", true, new { id = deleted, createdAt = Monday, updatedAt = Monday, deletedAt = Monday, nickname = "Monstera", tags = new[] { "rare" } }),
                Row(merged, "places", true, new { id = merged, createdAt = Monday, updatedAt = Monday, deletedAt = Monday, name = "Kitchen", mergedIntoId = Guid.NewGuid() }),
                Row(live, "plants", false, new { id = live, createdAt = Monday, updatedAt = Monday, nickname = "Hoya" }));
            (await db.Collections.SingleAsync(c => c.Id == me.CollectionId)).LastVersion = version;
            await db.SaveChangesAsync();

            await using var command = db.Database.GetDbConnection().CreateCommand();
            command.CommandText = Data.Migrations.StripDeletedRecords.Strip;
            await db.Database.OpenConnectionAsync();
            await command.ExecuteNonQueryAsync();
        });

        var records = (await Pull(me.Client, me.CollectionId)).Records.ToDictionary(r => r.Data.GetProperty("id").GetGuid(), r => r.Data);
        Assert.Equal(["id", "createdAt", "updatedAt", "deletedAt"], records[deleted].EnumerateObject().Select(p => p.Name));
        Assert.Equal(Monday, records[deleted].GetProperty("updatedAt").GetDateTimeOffset());
        Assert.Equal("Kitchen", records[merged].GetProperty("name").GetString());
        Assert.Equal("Hoya", records[live].GetProperty("nickname").GetString());
    }

    [Fact]
    public async Task The_same_record_twice_in_one_upload_keeps_the_newest()
    {
        var me = await SignIn();
        var id = Guid.NewGuid();

        await PushOk(me.Client, me.CollectionId, Plant(id, Monday.AddHours(2), "Newest"), Plant(id, Monday, "Oldest"));

        Assert.Equal("Newest", Nickname(Assert.Single((await Pull(me.Client, me.CollectionId)).Records)));
    }

    [Fact]
    public async Task Fetching_comes_in_pages()
    {
        var me = await SignIn();
        var plants = Enumerable.Range(0, SyncRules.BatchSize + 3).Select(i => Plant(Guid.NewGuid(), Monday, $"Plant {i}")).ToArray();
        await PushOk(me.Client, me.CollectionId, plants[..SyncRules.BatchSize]);
        await PushOk(me.Client, me.CollectionId, plants[SyncRules.BatchSize..]);

        var first = await Pull(me.Client, me.CollectionId);
        var second = await Pull(me.Client, me.CollectionId, first.Next);

        Assert.Equal(SyncRules.BatchSize, first.Records.Count);
        Assert.True(first.More);
        Assert.Equal(3, second.Records.Count);
        Assert.False(second.More);
        Assert.Equal(plants.Length, first.Records.Concat(second.Records).Select(r => r.Data.GetProperty("id").GetGuid()).Distinct().Count());
    }

    [Fact]
    public async Task Uploads_to_one_collection_at_the_same_time_all_get_their_own_change_numbers()
    {
        var me = await SignIn();

        var uploads = Enumerable.Range(0, 10).Select(i => PushOk(me.Client, me.CollectionId, Plant(Guid.NewGuid(), Monday, $"Plant {i}")));
        await Task.WhenAll(uploads);

        await api.WithDbAsync(db =>
        {
            var versions = db.Records.Where(r => r.CollectionId == me.CollectionId).Select(r => r.Version).OrderBy(v => v).ToList();
            Assert.Equal(Enumerable.Range(1, 10).Select(v => (long)v), versions);
            Assert.Equal(10, db.Collections.Single(c => c.Id == me.CollectionId).LastVersion);
            return Task.CompletedTask;
        });
    }

    [Fact]
    public async Task Collections_keep_their_records_apart_even_with_the_same_id()
    {
        var me = await SignIn();
        var other = await SignIn();
        var sharedId = Guid.NewGuid();

        await PushOk(me.Client, me.CollectionId, Plant(sharedId, Monday, "Mine"));
        await PushOk(other.Client, other.CollectionId, Plant(sharedId, Monday.AddHours(1), "Theirs"));

        Assert.Equal("Mine", Nickname(Assert.Single((await Pull(me.Client, me.CollectionId)).Records)));
        Assert.Equal("Theirs", Nickname(Assert.Single((await Pull(other.Client, other.CollectionId)).Records)));
    }

    [Fact]
    public async Task Someone_else_can_neither_fetch_nor_send()
    {
        var me = await SignIn();
        var stranger = await SignIn();

        var pull = await stranger.Client.GetAsync($"/collections/{me.CollectionId}/records");
        var push = await Push(stranger.Client, me.CollectionId, Plant(Guid.NewGuid(), Monday));

        Assert.Equal(HttpStatusCode.Forbidden, pull.StatusCode);
        Assert.Equal(HttpStatusCode.Forbidden, push.StatusCode);
    }

    [Fact]
    public async Task Records_need_a_token()
    {
        var me = await SignIn();
        var anonymous = api.CreateClient();

        var pull = await anonymous.GetAsync($"/collections/{me.CollectionId}/records");
        var push = await Push(anonymous, me.CollectionId, Plant(Guid.NewGuid(), Monday));

        Assert.Equal(HttpStatusCode.Unauthorized, pull.StatusCode);
        Assert.Equal(HttpStatusCode.Unauthorized, push.StatusCode);
    }

    [Fact]
    public async Task A_viewer_can_fetch_but_not_send()
    {
        var me = await SignIn();
        var sitter = await SignIn();
        await AddMember(me.CollectionId, sitter.PersonId, MemberRole.Viewer);
        await PushOk(me.Client, me.CollectionId, Plant(Guid.NewGuid(), Monday));

        var pulled = await Pull(sitter.Client, me.CollectionId);
        var push = await Push(sitter.Client, me.CollectionId, Plant(Guid.NewGuid(), Monday));

        Assert.Single(pulled.Records);
        Assert.Equal(HttpStatusCode.Forbidden, push.StatusCode);
    }

    [Fact]
    public async Task An_added_editor_can_send()
    {
        var me = await SignIn();
        var partner = await SignIn();
        await AddMember(me.CollectionId, partner.PersonId, MemberRole.Editor);

        await PushOk(partner.Client, me.CollectionId, Plant(Guid.NewGuid(), Monday, "From my partner"));

        Assert.Equal("From my partner", Nickname(Assert.Single((await Pull(me.Client, me.CollectionId)).Records)));
    }

    [Fact]
    public async Task Settings_are_not_a_collection_record()
    {
        var me = await SignIn();
        var settings = JsonSerializer.SerializeToElement(new { id = Guid.NewGuid(), updatedAt = Monday }, ApiFactory.Json);

        var response = await PushOk(me.Client, me.CollectionId, new SyncRecord(SyncKinds.Settings, settings));

        Assert.Equal(0, Assert.Single(response.Refused).Index);
        Assert.Empty((await Pull(me.Client, me.CollectionId)).Records);
    }

    [Theory]
    [InlineData("Plants")]
    [InlineData("people")]
    [InlineData("")]
    public async Task Only_known_kinds_are_kept(string kind)
    {
        var me = await SignIn();

        var response = await PushOk(me.Client, me.CollectionId, Plant(Guid.NewGuid(), Monday) with { Kind = kind });

        Assert.Single(response.Refused);
        Assert.Empty((await Pull(me.Client, me.CollectionId)).Records);
    }

    public static TheoryData<string> BrokenRecords => new()
    {
        """{ "updatedAt": "2026-09-28T12:00:00+00:00" }""",
        """{ "id": "00000000-0000-0000-0000-000000000000", "updatedAt": "2026-09-28T12:00:00+00:00" }""",
        """{ "id": "b3a1f7a2-5d0e-4c4f-9d52-2f8f7e0c1a11" }""",
        """{ "id": "not a guid", "updatedAt": "2026-09-28T12:00:00+00:00" }""",
        """{ "id": "b3a1f7a2-5d0e-4c4f-9d52-2f8f7e0c1a11", "updatedAt": "yesterday" }""",
        """{ "id": "b3a1f7a2-5d0e-4c4f-9d52-2f8f7e0c1a11", "updatedAt": "2026-09-28T12:00:00+00:00", "deletedAt": 5 }""",
        """[1, 2, 3]""",
        """ "a plant" """,
    };

    [Theory]
    [MemberData(nameof(BrokenRecords))]
    public async Task A_record_needs_an_id_and_an_updatedAt(string json)
    {
        var me = await SignIn();

        var response = await PushOk(me.Client, me.CollectionId, new SyncRecord("plants", JsonSerializer.Deserialize<JsonElement>(json)));

        Assert.Single(response.Refused);
    }

    [Fact]
    public async Task A_bad_record_is_refused_and_the_rest_are_kept()
    {
        var me = await SignIn();
        var good = Guid.NewGuid();

        var response = await PushOk(me.Client, me.CollectionId,
            Plant(Guid.NewGuid(), Monday) with { Kind = "people" },
            Plant(good, Monday),
            Plant(Guid.NewGuid(), Monday, new string('a', SyncRules.MaxRecordLength)));

        Assert.Equal([0, 2], response.Refused.Select(r => r.Index));
        var kept = Assert.Single((await Pull(me.Client, me.CollectionId)).Records);
        Assert.Equal(good, kept.Data.GetProperty("id").GetGuid());
    }

    [Fact]
    public async Task An_empty_entry_is_refused()
    {
        var me = await SignIn();
        using var body = new StringContent("""{ "records": [null] }""", System.Text.Encoding.UTF8, "application/json");

        var response = await me.Client.PostAsync($"/collections/{me.CollectionId}/records", body);

        Assert.Equal(HttpStatusCode.OK, response.StatusCode);
        Assert.Single((await response.Content.ReadFromJsonAsync<PushResponse>(ApiFactory.Json))!.Refused);
    }

    [Fact]
    public async Task A_record_can_be_at_most_the_size_limit()
    {
        var me = await SignIn();

        var response = await PushOk(me.Client, me.CollectionId, Plant(Guid.NewGuid(), Monday, new string('a', SyncRules.MaxRecordLength)));

        Assert.Single(response.Refused);
    }

    [Fact]
    public async Task A_record_changed_in_the_future_is_refused()
    {
        var me = await SignIn();
        var now = DateTimeOffset.UtcNow;

        var response = await PushOk(me.Client, me.CollectionId,
            Plant(Guid.NewGuid(), now.AddDays(2), "From a clock two days ahead"),
            Plant(Guid.NewGuid(), now.AddHours(1), "From a clock an hour ahead"));

        Assert.Equal(0, Assert.Single(response.Refused).Index);
        Assert.Equal("From a clock an hour ahead", Nickname(Assert.Single((await Pull(me.Client, me.CollectionId)).Records)));
    }

    [Fact]
    public async Task An_upload_can_hold_at_most_one_batch()
    {
        var me = await SignIn();
        var plants = Enumerable.Range(0, SyncRules.BatchSize + 1).Select(_ => Plant(Guid.NewGuid(), Monday)).ToArray();

        var push = await Push(me.Client, me.CollectionId, plants);

        Assert.Equal(HttpStatusCode.BadRequest, push.StatusCode);
    }

    [Fact]
    public async Task Two_different_versions_from_the_same_moment_settle_on_the_same_one()
    {
        var first = await SignIn();
        var second = await SignIn();
        var id = Guid.NewGuid();

        await PushOk(first.Client, first.CollectionId, Plant(id, Monday, "Aloe"));
        var firstAnswer = await PushOk(first.Client, first.CollectionId, Plant(id, Monday, "Zamioculcas"));
        await PushOk(second.Client, second.CollectionId, Plant(id, Monday, "Zamioculcas"));
        var secondAnswer = await PushOk(second.Client, second.CollectionId, Plant(id, Monday, "Aloe"));

        Assert.Empty(firstAnswer.Newer);
        Assert.Equal("Zamioculcas", Nickname(Assert.Single(secondAnswer.Newer)));
        Assert.Equal("Zamioculcas", Nickname(Assert.Single((await Pull(first.Client, first.CollectionId)).Records)));
        Assert.Equal("Zamioculcas", Nickname(Assert.Single((await Pull(second.Client, second.CollectionId)).Records)));
    }

    [Fact]
    public async Task A_device_ahead_of_the_server_is_told_to_start_over()
    {
        var me = await SignIn();
        await PushOk(me.Client, me.CollectionId, Plant(Guid.NewGuid(), Monday));

        var ahead = await Pull(me.Client, me.CollectionId, after: 1000);
        var caughtUp = await Pull(me.Client, me.CollectionId, after: 1);

        Assert.True(ahead.StartOver);
        Assert.Empty(ahead.Records);
        Assert.False(caughtUp.StartOver);
    }

    private readonly PeopleSupport _people = new(api);

    private async Task<Guid?> CreatedBy(Guid collectionId, Guid id)
    {
        Guid? by = null;
        await api.WithDbAsync(async db => by = (await db.Records.SingleAsync(r => r.CollectionId == collectionId && r.Id == id)).CreatedBy);
        return by;
    }

    private async Task<SyncedRecord> Stored(Guid collectionId, Guid id)
    {
        SyncedRecord? record = null;
        await api.WithDbAsync(async db => record = await db.Records.AsNoTracking().SingleAsync(r => r.CollectionId == collectionId && r.Id == id));
        return record!;
    }

    [Fact]
    public async Task A_record_is_stamped_with_who_first_sent_it_and_it_never_changes()
    {
        var owner = await _people.SignIn();
        var editor = await _people.Join(owner, MemberRole.Editor);
        var id = Guid.NewGuid();

        await _people.PushOk(owner, PeopleSupport.Plant(id, Monday));
        await _people.PushOk(editor, PeopleSupport.Plant(id, Monday.AddHours(1)));

        Assert.Equal(owner.PersonId, await CreatedBy(owner.CollectionId, id));
        Assert.Equal(Monday.AddHours(1), (await Stored(owner.CollectionId, id)).UpdatedAt);
    }

    [Fact]
    public async Task A_helper_can_send_care_logs_and_they_are_stamped()
    {
        var owner = await _people.SignIn();
        var helper = await _people.Join(owner, MemberRole.Helper);
        var id = Guid.NewGuid();

        var response = await _people.PushOk(helper, PeopleSupport.CareLog(id, Monday));

        Assert.Empty(response.Refused);
        Assert.Equal(helper.PersonId, await CreatedBy(owner.CollectionId, id));
        Assert.Single((await Pull(owner.Client, owner.CollectionId)).Records);
    }

    [Fact]
    public async Task What_is_fetched_says_who_added_each_record()
    {
        var owner = await _people.SignIn();
        var helper = await _people.Join(owner, MemberRole.Helper);
        var plant = Guid.NewGuid();
        var careLog = Guid.NewGuid();
        await _people.PushOk(owner, PeopleSupport.Plant(plant, Monday));
        await _people.PushOk(helper, PeopleSupport.CareLog(careLog, Monday));

        var pulled = (await Pull(helper.Client, helper.CollectionId)).Records;

        Assert.Equal(owner.PersonId, pulled.Single(r => r.Kind == "plants").CreatedBy);
        Assert.Equal(helper.PersonId, pulled.Single(r => r.Kind == "careLogs").CreatedBy);
    }

    [Fact]
    public async Task A_newer_copy_sent_back_says_who_added_it()
    {
        var owner = await _people.SignIn();
        var helper = await _people.Join(owner, MemberRole.Helper);
        var careLog = Guid.NewGuid();
        await _people.PushOk(helper, PeopleSupport.CareLog(careLog, Monday.AddHours(2)));

        var response = await _people.PushOk(owner, PeopleSupport.CareLog(careLog, Monday));

        var newer = Assert.Single(response.Newer);
        Assert.Equal(helper.PersonId, newer.CreatedBy);
    }

    [Fact]
    public async Task A_helper_can_send_propagation_care_logs_photos_and_notes()
    {
        var owner = await _people.SignIn();
        var helper = await _people.Join(owner, MemberRole.Helper);
        var propagationLog = new SyncRecord("propagationCareLogs", JsonSerializer.SerializeToElement(
            new { id = Guid.NewGuid(), createdAt = Monday, updatedAt = Monday }, ApiFactory.Json));

        var response = await _people.PushOk(helper,
            propagationLog,
            PeopleSupport.PhotoRecord(Guid.NewGuid(), Monday),
            PeopleSupport.Timeline(Guid.NewGuid(), "Note", Monday));

        Assert.Empty(response.Refused);
        Assert.Equal(3, (await Pull(owner.Client, owner.CollectionId)).Records.Count);
    }

    [Fact]
    public async Task A_helper_cannot_send_a_plant_but_the_rest_of_the_upload_is_kept()
    {
        var owner = await _people.SignIn();
        var helper = await _people.Join(owner, MemberRole.Helper);
        var plant = Guid.NewGuid();
        var careLog = Guid.NewGuid();
        var note = Guid.NewGuid();

        var response = await _people.PushOk(helper,
            PeopleSupport.Plant(plant, Monday),
            PeopleSupport.CareLog(careLog, Monday),
            PeopleSupport.Timeline(note, "Note", Monday));

        var refused = Assert.Single(response.Refused);
        Assert.Equal(0, refused.Index);
        Assert.Equal("A helper can't change this kind of record.", refused.Reason);
        var kept = (await Pull(owner.Client, owner.CollectionId)).Records.Select(r => r.Data.GetProperty("id").GetGuid()).ToList();
        Assert.Equal(2, kept.Count);
        Assert.Contains(careLog, kept);
        Assert.Contains(note, kept);
        Assert.DoesNotContain(plant, kept);
    }

    [Fact]
    public async Task A_helper_can_send_a_timeline_note_but_not_another_kind_of_entry()
    {
        var owner = await _people.SignIn();
        var helper = await _people.Join(owner, MemberRole.Helper);
        var note = Guid.NewGuid();

        var response = await _people.PushOk(helper,
            PeopleSupport.Timeline(note, "Note", Monday),
            PeopleSupport.Timeline(Guid.NewGuid(), "Change", Monday),
            PeopleSupport.Timeline(Guid.NewGuid(), "Created", Monday),
            PeopleSupport.Timeline(Guid.NewGuid(), "Photo", Monday));

        Assert.Equal([1, 2, 3], response.Refused.Select(r => r.Index));
        Assert.All(response.Refused, r => Assert.Equal("A helper can't change this kind of record.", r.Reason));
        Assert.Equal(note, Assert.Single((await Pull(owner.Client, owner.CollectionId)).Records).Data.GetProperty("id").GetGuid());
    }

    [Fact]
    public async Task A_helper_cannot_change_or_delete_what_someone_else_added()
    {
        var owner = await _people.SignIn();
        var helper = await _people.Join(owner, MemberRole.Helper);
        var careLog = Guid.NewGuid();
        var note = Guid.NewGuid();
        await _people.PushOk(owner, PeopleSupport.CareLog(careLog, Monday), PeopleSupport.Timeline(note, "Note", Monday));

        var response = await _people.PushOk(helper,
            PeopleSupport.CareLog(careLog, Monday.AddHours(1)),
            PeopleSupport.Timeline(note, "Note", Monday.AddHours(1), deletedAt: Monday.AddHours(1)));

        Assert.Equal([0, 1], response.Refused.Select(r => r.Index));
        Assert.All(response.Refused, r => Assert.Equal("Only the person who added it can change it.", r.Reason));
        Assert.Equal(Monday, (await Stored(owner.CollectionId, careLog)).UpdatedAt);
        Assert.Null((await Stored(owner.CollectionId, note)).DeletedAt);
    }

    [Fact]
    public async Task A_helper_cannot_change_a_record_from_before_records_were_stamped()
    {
        var owner = await _people.SignIn();
        var helper = await _people.Join(owner, MemberRole.Helper);
        var careLog = Guid.NewGuid();
        await _people.PushOk(owner, PeopleSupport.CareLog(careLog, Monday));
        await api.WithDbAsync(async db => await db.Records.Where(r => r.Id == careLog)
            .ExecuteUpdateAsync(set => set.SetProperty(r => r.CreatedBy, (Guid?)null)));

        var response = await _people.PushOk(helper, PeopleSupport.CareLog(careLog, Monday.AddHours(1)));

        Assert.Single(response.Refused);
    }

    [Fact]
    public async Task A_helper_changes_and_deletes_their_own_entries()
    {
        var owner = await _people.SignIn();
        var helper = await _people.Join(owner, MemberRole.Helper);
        var careLog = Guid.NewGuid();
        var note = Guid.NewGuid();
        await _people.PushOk(helper, PeopleSupport.CareLog(careLog, Monday), PeopleSupport.Timeline(note, "Note", Monday));

        var changed = await _people.PushOk(helper, PeopleSupport.CareLog(careLog, Monday.AddHours(1)));
        var deleted = await _people.PushOk(helper,
            PeopleSupport.CareLog(careLog, Monday.AddHours(2), deletedAt: Monday.AddHours(2)),
            PeopleSupport.Timeline(note, "Note", Monday.AddHours(2), deletedAt: Monday.AddHours(2)));

        Assert.Empty(changed.Refused);
        Assert.Empty(deleted.Refused);
        Assert.NotNull((await Stored(owner.CollectionId, careLog)).DeletedAt);
        Assert.NotNull((await Stored(owner.CollectionId, note)).DeletedAt);
        Assert.Equal(helper.PersonId, await CreatedBy(owner.CollectionId, careLog));
    }

    [Fact]
    public async Task A_helper_can_fetch_what_the_collection_holds()
    {
        var owner = await _people.SignIn();
        var helper = await _people.Join(owner, MemberRole.Helper);
        await _people.PushOk(owner, PeopleSupport.Plant(Guid.NewGuid(), Monday));

        Assert.Single((await Pull(helper.Client, owner.CollectionId)).Records);
    }

    [Fact]
    public async Task A_viewer_who_joined_with_an_invite_cannot_send()
    {
        var owner = await _people.SignIn();
        var viewer = await _people.Join(owner, MemberRole.Viewer);

        var push = await _people.Push(viewer, PeopleSupport.CareLog(Guid.NewGuid(), Monday));

        Assert.Equal(HttpStatusCode.Forbidden, push.StatusCode);
        Assert.Empty((await Pull(owner.Client, owner.CollectionId)).Records);
    }

    [Fact]
    public async Task A_deleted_record_of_a_kind_that_isnt_merged_is_stripped_even_with_a_merged_into_id()
    {
        var me = await SignIn();
        var plant = JsonSerializer.SerializeToElement(
            new { id = Guid.NewGuid(), createdAt = Monday, updatedAt = Monday, deletedAt = Monday, nickname = "Monstera", mergedIntoId = Guid.NewGuid() },
            ApiFactory.Json);

        await PushOk(me.Client, me.CollectionId, new SyncRecord("plants", plant));
        var record = Assert.Single((await Pull(me.Client, me.CollectionId)).Records);

        Assert.Equal(["id", "createdAt", "updatedAt", "deletedAt"], record.Data.EnumerateObject().Select(p => p.Name));
    }

    [Fact]
    public async Task A_merged_seller_is_kept_whole()
    {
        var me = await SignIn();
        var seller = JsonSerializer.SerializeToElement(
            new { id = Guid.NewGuid(), createdAt = Monday, updatedAt = Monday, deletedAt = Monday, name = "Old name", mergedIntoId = Guid.NewGuid() },
            ApiFactory.Json);

        await PushOk(me.Client, me.CollectionId, new SyncRecord("sellers", seller));
        var record = Assert.Single((await Pull(me.Client, me.CollectionId)).Records);

        Assert.Equal("Old name", record.Data.GetProperty("name").GetString());
    }

    [Fact]
    public async Task A_plant_that_loses_doesnt_save_a_deleted_photo_with_the_same_id_from_losing_its_images()
    {
        var me = await SignIn();
        var id = Guid.NewGuid();
        await PushOk(me.Client, me.CollectionId,
            Plant(id, Monday.AddDays(2)),
            new SyncRecord(SyncKinds.Photos, JsonSerializer.SerializeToElement(
                new { id, createdAt = Monday, updatedAt = Monday, subjectType = "Plant", subjectId = Guid.NewGuid() }, ApiFactory.Json)));
        await api.WithDbAsync(async db =>
        {
            db.PhotoImages.Add(new PhotoImage { CollectionId = me.CollectionId, PhotoId = id, Size = PhotoSize.Full, Bytes = 10, UploadedAt = Monday });
            await db.SaveChangesAsync();
        });

        // The photo is deleted, and an older version of the plant with the same id is sent alongside and loses
        var response = await PushOk(me.Client, me.CollectionId,
            new SyncRecord(SyncKinds.Photos, JsonSerializer.SerializeToElement(
                new { id, createdAt = Monday, updatedAt = Monday.AddDays(1), deletedAt = Monday.AddDays(1) }, ApiFactory.Json)),
            Plant(id, Monday.AddDays(1)));

        Assert.Single(response.Newer);
        await api.WithDbAsync(async db =>
            Assert.False(await db.PhotoImages.AnyAsync(i => i.CollectionId == me.CollectionId && i.PhotoId == id)));
    }

    [Fact]
    public async Task Someone_removed_while_their_push_is_on_its_way_gets_403_and_nothing_is_kept()
    {
        var owner = await SignIn();
        var editor = await SignIn();
        await AddMember(owner.CollectionId, editor.PersonId, MemberRole.Editor);
        var id = Guid.NewGuid();
        var json = JsonSerializer.SerializeToUtf8Bytes(new PushRequest([Plant(id, Monday)]), ApiFactory.Json);
        var body = new PausedContent(json, "application/json");

        var sending = editor.Client.PostAsync($"/collections/{owner.CollectionId}/records", body);
        await body.StartedAsync();
        await api.WithDbAsync(db => db.Memberships
            .Where(m => m.CollectionId == owner.CollectionId && m.PersonId == editor.PersonId)
            .ExecuteDeleteAsync());
        body.Release();

        Assert.Equal(HttpStatusCode.Forbidden, (await sending).StatusCode);
        Assert.Empty((await Pull(owner.Client, owner.CollectionId)).Records);
    }

    [Fact]
    public async Task An_editor_made_a_helper_while_their_push_is_on_its_way_is_held_to_the_helpers_rules()
    {
        var owner = await SignIn();
        var editor = await SignIn();
        await AddMember(owner.CollectionId, editor.PersonId, MemberRole.Editor);
        var json = JsonSerializer.SerializeToUtf8Bytes(new PushRequest([Plant(Guid.NewGuid(), Monday)]), ApiFactory.Json);
        var body = new PausedContent(json, "application/json");

        var sending = editor.Client.PostAsync($"/collections/{owner.CollectionId}/records", body);
        await body.StartedAsync();
        await api.WithDbAsync(db => db.Memberships
            .Where(m => m.CollectionId == owner.CollectionId && m.PersonId == editor.PersonId)
            .ExecuteUpdateAsync(set => set.SetProperty(m => m.Role, MemberRole.Helper)));
        body.Release();

        var response = await sending;
        Assert.Equal(HttpStatusCode.OK, response.StatusCode);
        // A helper can't add plants
        Assert.Single((await response.Content.ReadFromJsonAsync<PushResponse>(ApiFactory.Json))!.Refused);
        Assert.Empty((await Pull(owner.Client, owner.CollectionId)).Records);
    }

    [Fact]
    public async Task The_server_keeps_a_records_subject_in_a_column_of_its_own()
    {
        var me = await SignIn();
        var subject = Guid.NewGuid();
        var photo = Guid.NewGuid();
        var entry = Guid.NewGuid();
        var odd = Guid.NewGuid();
        var plain = Guid.NewGuid();

        await PushOk(me.Client, me.CollectionId,
            new SyncRecord(SyncKinds.Photos, JsonSerializer.SerializeToElement(new { id = photo, updatedAt = Monday, subjectType = "Plant", subjectId = subject }, ApiFactory.Json)),
            // Written in capitals by some other client: still the same id
            new SyncRecord("timeline", JsonSerializer.SerializeToElement(new { id = entry, updatedAt = Monday, subjectId = subject.ToString().ToUpperInvariant() }, ApiFactory.Json)),
            // Not an id at all: kept, with no subject
            new SyncRecord("timeline", JsonSerializer.SerializeToElement(new { id = odd, updatedAt = Monday, subjectId = "not-an-id" }, ApiFactory.Json)),
            Plant(plain, Monday));

        await api.WithDbAsync(async db =>
        {
            var subjects = await db.Records.AsNoTracking()
                .Where(r => r.CollectionId == me.CollectionId)
                .ToDictionaryAsync(r => r.Id, r => r.SubjectId);
            Assert.Equal(subject, subjects[photo]);
            Assert.Equal(subject, subjects[entry]);
            Assert.Null(subjects[odd]);
            Assert.Null(subjects[plain]);
        });
    }

    [Fact]
    public async Task A_change_to_a_records_subject_moves_it_in_the_column_too()
    {
        var me = await SignIn();
        var photo = Guid.NewGuid();
        var before = Guid.NewGuid();
        var after = Guid.NewGuid();

        await PushOk(me.Client, me.CollectionId,
            new SyncRecord(SyncKinds.Photos, JsonSerializer.SerializeToElement(new { id = photo, updatedAt = Monday, subjectType = "Plant", subjectId = before }, ApiFactory.Json)));
        await PushOk(me.Client, me.CollectionId,
            new SyncRecord(SyncKinds.Photos, JsonSerializer.SerializeToElement(new { id = photo, updatedAt = Monday.AddDays(1), subjectType = "Plant", subjectId = after }, ApiFactory.Json)));

        await api.WithDbAsync(async db =>
            Assert.Equal(after, await db.Records.Where(r => r.CollectionId == me.CollectionId && r.Id == photo).Select(r => r.SubjectId).SingleAsync()));
    }
}
