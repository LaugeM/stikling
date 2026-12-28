using System.Data.Common;
using System.Net;
using System.Net.Http.Json;
using System.Text;
using System.Text.Json;
using System.Text.Json.Nodes;
using Microsoft.AspNetCore.Mvc.Testing;
using Microsoft.AspNetCore.TestHost;
using Microsoft.EntityFrameworkCore;
using Microsoft.EntityFrameworkCore.Diagnostics;
using Microsoft.Extensions.DependencyInjection;
using Stikling.Api.Collections;
using Stikling.Api.Data;
using Stikling.Api.Sync;
using Stikling.Core.Care;
using Stikling.Core.Models;
using Stikling.Core.Sync;
using static Stikling.Api.People.MeEndpoints;

namespace Stikling.Api.Tests;

/// <summary>
/// Sync and the server's own writer read only the rows they need, and still answer the same. The writer
/// doesn't save until its work is done, so what it has written must show in everything it reads after.
/// </summary>
[Collection(ApiCollection.Sync)]
public sealed class SyncAndMcpPerfTests : IAsyncDisposable
{
    private static readonly DateTimeOffset Monday = new(2026, 9, 28, 12, 0, 0, TimeSpan.Zero);

    private readonly ApiFactory api;
    private readonly RecordQueries queries = new();
    private readonly WebApplicationFactory<Program> watched;

    public SyncAndMcpPerfTests(ApiFactory api)
    {
        this.api = api;
        watched = api.WithWebHostBuilder(builder => builder.ConfigureTestServices(services =>
            services.ConfigureDbContext<StiklingDbContext>(options => options.AddInterceptors(queries))));
    }

    public ValueTask DisposeAsync() => watched.DisposeAsync();

    /// <summary>The queries that read the Records table, as SQL.</summary>
    private sealed class RecordQueries : DbCommandInterceptor
    {
        public List<string> Sql { get; } = [];

        public override ValueTask<InterceptionResult<DbDataReader>> ReaderExecutingAsync(
            DbCommand command, CommandEventData eventData, InterceptionResult<DbDataReader> result, CancellationToken cancellationToken = default)
        {
            if (command.CommandText.Contains("FROM [Records]"))
                Sql.Add(command.CommandText);
            return base.ReaderExecutingAsync(command, eventData, result, cancellationToken);
        }
    }

    private sealed record SignedIn(HttpClient Client, Guid PersonId, Guid CollectionId)
    {
        public string Records => $"/collections/{CollectionId}/records";
    }

    private async Task<SignedIn> SignIn()
    {
        var client = watched.CreateClient();
        client.DefaultRequestHeaders.Authorization = new("Bearer", api.TokenFor(ApiFactory.NewClerkUserId()));
        var me = await client.GetFromJsonAsync<MeResponse>("/me", ApiFactory.Json);
        return new SignedIn(client, me!.PersonId, me.Collections.Single().Id);
    }

    private static SyncRecord Record(string kind, object data) =>
        new(kind, JsonSerializer.SerializeToElement(data, ApiFactory.Json));

    private static SyncRecord Plant(Guid id, string nickname, DateTimeOffset? updatedAt = null, DateTimeOffset? deletedAt = null) =>
        Record("plants", new { id, createdAt = Monday, updatedAt = updatedAt ?? Monday, deletedAt, nickname });

    private async Task<PushResponse> Push(SignedIn me, params SyncRecord[] records)
    {
        var response = await me.Client.PostAsJsonAsync(me.Records, new PushRequest([.. records]), ApiFactory.Json);
        Assert.Equal(HttpStatusCode.OK, response.StatusCode);
        return (await response.Content.ReadFromJsonAsync<PushResponse>(ApiFactory.Json))!;
    }

    private static async Task<PullResponse> Pull(SignedIn me, long after = 0) =>
        (await me.Client.GetFromJsonAsync<PullResponse>($"{me.Records}?after={after}", ApiFactory.Json))!;

    private async Task<IReadOnlyList<WrittenRecord>> Write(SignedIn me, Func<ServerRecords, Task> work)
    {
        await using var scope = watched.Services.CreateAsyncScope();
        var writer = new CollectionWriter(scope.ServiceProvider.GetRequiredService<StiklingDbContext>());
        queries.Sql.Clear();
        var result = await writer.WriteAsync(me.CollectionId, me.PersonId, CollectionRight.Edit, TimeProvider.System, async records =>
        {
            await work(records);
            return true;
        });
        Assert.True(result.Allowed);
        return result.Written;
    }

    private static IEnumerable<string?> Names(IEnumerable<Plant> plants) => plants.Select(p => p.Nickname).Order();

    [Fact]
    public async Task What_is_written_before_a_kind_is_read_shows_in_every_read_after()
    {
        var me = await SignIn();
        Guid edited = Guid.NewGuid(), removed = Guid.NewGuid(), broughtBack = Guid.NewGuid(), untouched = Guid.NewGuid(), gone = Guid.NewGuid();
        await Push(me, Plant(edited, "Old name"), Plant(removed, "Removed"), Plant(untouched, "Untouched"),
            Plant(broughtBack, "", deletedAt: Monday), Plant(gone, "", deletedAt: Monday));

        // Every read is tried as the first one after the writes, since the first decides what is kept
        foreach (var first in Enumerable.Range(0, 4))
        {
            await using var scope = watched.Services.CreateAsyncScope();
            var db = scope.ServiceProvider.GetRequiredService<StiklingDbContext>();
            var collection = await db.Collections.SingleAsync(c => c.Id == me.CollectionId);
            var records = new ServerRecords(db, collection, me.PersonId, TimeProvider.System, canWrite: true);

            var added = new Plant { Nickname = "Added" };
            await records.PutAsync(RecordKinds.Plants, At(added));
            await records.PutAsync(RecordKinds.Plants, At(new Plant { Id = edited, Nickname = "New name" }));
            await records.PutAsync(RecordKinds.Plants, At(new Plant { Id = broughtBack, Nickname = "Back" }));
            await records.Plants.DeleteAsync(removed);

            Guid[] all = [added.Id, edited, broughtBack, untouched, removed, gone, Guid.NewGuid()];
            Func<Task>[] reads =
            [
                async () => Assert.Equal(["Added", "Back", "New name", "Untouched"], Names(await records.AllAsync(RecordKinds.Plants))),
                async () => Assert.Equal(all.Take(4), (await records.FindManyAsync(RecordKinds.Plants, [.. all, edited])).Select(p => p.Id)),
                async () => Assert.Equal(all.Take(6).Order(), (await records.StoredAsync(RecordKinds.Plants)).Select(p => p.Id).Order()),
                async () =>
                {
                    Assert.Same(added, await records.FindAsync(RecordKinds.Plants, added.Id));
                    Assert.Equal("New name", (await records.FindAsync(RecordKinds.Plants, edited))!.Nickname);
                    Assert.Equal("Back", (await records.FindAsync(RecordKinds.Plants, broughtBack))!.Nickname);
                    Assert.Null(await records.FindAsync(RecordKinds.Plants, removed));
                    Assert.True((await records.FindStoredAsync(RecordKinds.Plants, removed))!.IsDeleted);
                    Assert.True((await records.FindStoredAsync(RecordKinds.Plants, gone))!.IsDeleted);
                    Assert.Null(await records.FindStoredAsync(RecordKinds.Plants, all[^1]));
                },
            ];
            foreach (var n in Enumerable.Range(0, reads.Length))
                await reads[(first + n) % reads.Length]();
        }

        static Plant At(Plant plant)
        {
            plant.CreatedAt = Monday;
            plant.UpdatedAt = Monday.AddHours(1);
            return plant;
        }
    }

    [Fact]
    public async Task Reads_and_writes_in_any_order_agree_with_a_plain_list()
    {
        var me = await SignIn();
        // What every id should hold: null is deleted, and an id that isn't here was never stored
        var expected = new Dictionary<Guid, string?>();
        var ids = Enumerable.Range(0, 8).Select(_ => Guid.NewGuid()).ToArray();

        for (var seed = 0; seed < 40; seed++)
        {
            var random = new Random(seed);
            var steps = new List<string>();
            await Write(me, async records =>
            {
                for (var step = 0; step < 12; step++)
                {
                    var id = ids[random.Next(ids.Length)];
                    var action = random.Next(8);
                    steps.Add($"{action}:{Array.IndexOf(ids, id)}");
                    var said = $"seed {seed}, steps {string.Join(' ', steps)}";
                    switch (action)
                    {
                        case 0 or 1:
                            var plant = await records.Plants.GetAsync(id) ?? new Plant { Id = id };
                            plant.Nickname = $"{seed}-{step}";
                            // As when a deleted one is saved again: its version has to win over the deletion
                            plant.UpdatedAt = (await records.FindStoredAsync(RecordKinds.Plants, id))?.UpdatedAt ?? default;
                            await records.Plants.SaveAsync(plant);
                            expected[id] = plant.Nickname;
                            break;
                        case 2:
                            await records.Plants.DeleteAsync(id);
                            if (expected.ContainsKey(id))
                                expected[id] = null;
                            break;
                        case 3:
                            Assert.True(expected.GetValueOrDefault(id) == (await records.Plants.GetAsync(id))?.Nickname, said);
                            break;
                        case 4:
                            var some = ids.Where(_ => random.Next(2) == 0).ToArray();
                            Assert.True(some.Where(i => expected.GetValueOrDefault(i) is not null)
                                .SequenceEqual((await records.FindManyAsync(RecordKinds.Plants, some)).Select(p => p.Id)), said);
                            break;
                        case 5:
                            Assert.True(Names(await records.Plants.GetAllAsync()).SequenceEqual(expected.Values.OfType<string>().Order()), said);
                            break;
                        case 6:
                            Assert.True((await records.StoredAsync(RecordKinds.Plants)).Select(p => p.Id).Order()
                                .SequenceEqual(expected.Keys.Order()), said);
                            break;
                        default:
                            Assert.True(await records.Plants.IsDeletedAsync(id) == (expected.TryGetValue(id, out var name) && name is null), said);
                            break;
                    }
                }
            });

            // And what was saved is what a device fetches
            var saved = (await Pull(me)).Records.Where(r => r.Kind == "plants").ToList();
            Assert.Equal(expected.Count, saved.Count);
            Assert.Equal(expected.Values.OfType<string>().Order(), saved
                .Where(r => r.Data.TryGetProperty("nickname", out _)).Select(r => r.Data.GetProperty("nickname").GetString()!).Order());
        }
    }

    [Fact]
    public async Task A_plants_entries_are_read_by_their_subject_with_the_ones_not_saved_yet()
    {
        var me = await SignIn();
        Guid plant = Guid.NewGuid(), other = Guid.NewGuid(), removed = Guid.NewGuid();
        object Entry(Guid id, Guid subjectId, string text) =>
            new { id, createdAt = Monday, updatedAt = Monday, occurredAt = Monday, subjectType = "Plant", subjectId, kind = "Note", text };
        await Push(me, Record("timeline", Entry(Guid.NewGuid(), plant, "Stored")), Record("timeline", Entry(removed, plant, "Removed")),
            Record("timeline", Entry(Guid.NewGuid(), other, "Another plant's")));

        await Write(me, async records =>
        {
            await records.Timeline.AddAsync(new TimelineEntry { SubjectId = plant, Text = "Just added" });
            await records.Timeline.AddAsync(new TimelineEntry { SubjectId = other, Text = "Just added elsewhere" });
            await records.Timeline.DeleteAsync(removed);
            queries.Sql.Clear();

            Assert.Equal(["Just added", "Stored"], (await records.Timeline.GetForAsync(plant)).Select(e => e.Text));

            Assert.Contains("[SubjectId] =", Assert.Single(queries.Sql));
            Assert.Equal(4, (await records.AllAsync(RecordKinds.Timeline)).Count);
            Assert.Equal(["Just added", "Stored"], (await records.Timeline.GetForAsync(plant)).Select(e => e.Text));
        });
    }

    [Fact]
    public async Task Reading_care_and_checking_the_feed_use_the_plants_logs_including_pending_changes()
    {
        var me = await SignIn();
        Guid plant = Guid.NewGuid(), other = Guid.NewGuid(), feed = Guid.NewGuid(), removed = Guid.NewGuid();
        await Push(me,
            Record("plants", new { id = plant, updatedAt = Monday, wateringFeedId = feed, wateringFeedEvery = 2 }),
            Record("feeds", new { id = feed, updatedAt = Monday, products = new[] { new { name = "Silica", amount = 1, per = 1 } } }),
            Record("careLogs", new { id = removed, updatedAt = Monday, plantId = plant, notes = "Removed" }),
            Record("careLogs", new { id = Guid.NewGuid(), updatedAt = Monday, plantId = other, notes = "Other" }),
            Record("careLogs", new { id = Guid.NewGuid(), updatedAt = Monday, plantId = plant.ToString().ToUpperInvariant(),
                kind = "Fertilised", occurredOn = "2026-09-28", notes = "Feed" }),
            new SyncRecord("careLogs", JsonElement.Parse($$"""
                {"id":"{{Guid.NewGuid()}}","updatedAt":"{{Monday:O}}","PLANTID":"{{plant}}","notes":"Capitals"}
                """)),
            new SyncRecord("careLogs", JsonElement.Parse($$"""
                {"id":"{{Guid.NewGuid()}}","updatedAt":"{{Monday:O}}","plantId":"{{other}}","PLANTID":"{{plant}}","notes":"Last"}
                """)),
            Record("careLogs", new { id = Guid.NewGuid(), updatedAt = Monday, plantId = (Guid?)null }));

        await Write(me, async records =>
        {
            var care = new CareService(records.CareLogs, records.Timeline, records.Plants, records.Feeds, records.Products,
                records.OwnCareKinds, records.Time);
            Assert.Null(await care.FeedDueWithWateringAsync(plant));
            Assert.Contains(queries.Sql, sql => sql.Contains("[PlantId] =") && sql.Contains("N'careLogs'"));

            await records.CareLogs.DeleteAsync(removed);
            await records.CareLogs.SaveAsync(new CareLog { PlantId = plant, OccurredOn = records.Time.Today(), Notes = "Added" });
            queries.Sql.Clear();
            var logs = await records.CareLogs.GetForPlantAsync(plant);
            Assert.Equal(["Added", "Capitals", "Feed", "Last"], logs.Select(l => l.Notes).Order());
            Assert.Contains("[PlantId] =", Assert.Single(queries.Sql));
            Assert.NotNull(await care.FeedDueWithWateringAsync(plant));
            Assert.Equal(5, (await records.CareLogs.GetAllAsync()).Count);
            Assert.Equal("Other", Assert.Single(await records.CareLogs.GetForPlantAsync(other)).Notes);
        });
    }

    [Fact]
    public async Task Logging_care_reads_rows_by_id_and_never_a_whole_kind()
    {
        var me = await SignIn();
        var ids = Enumerable.Range(0, 3).Select(_ => Guid.NewGuid()).ToArray();
        await Push(me, [.. ids.Select(id => Plant(id, "Mona"))]);

        var written = await Write(me, async records =>
        {
            Assert.NotNull(await records.Plants.GetAsync(ids[0]));
            Assert.Equal(ids, (await records.FindManyAsync(RecordKinds.Plants, ids)).Select(p => p.Id));
            var care = new CareService(records.CareLogs, records.Timeline, records.Plants, records.Feeds, records.Products,
                records.OwnCareKinds, records.Time);
            Assert.Null(await care.FeedDueWithWateringAsync(ids[0]));
            await care.LogWateringsAsync([new PassWatering(ids[0], CareKind.Watered, null)], k => k.ToString());
        });

        Assert.Equal("careLogs", Assert.Single(written).Kind);
        // The plant, the two others, and whether the new entry's id is taken
        Assert.Equal(3, queries.Sql.Count);
        Assert.All(queries.Sql, sql => Assert.Matches(@"\[r\d?\]\.\[Id\] (=|IN)", sql));
    }

    [Fact]
    public async Task A_device_that_has_everything_is_answered_without_reading_the_records()
    {
        var me = await SignIn();
        Assert.Equal("""{"records":[],"next":0,"more":false,"startOver":false}""", await me.Client.GetStringAsync(me.Records));

        await Push(me, Plant(Guid.NewGuid(), "Mona"));
        var next = (await Pull(me)).Next;
        queries.Sql.Clear();

        Assert.Equal($$"""{"records":[],"next":{{next}},"more":false,"startOver":false}""", await me.Client.GetStringAsync($"{me.Records}?after={next}"));
        Assert.Equal("""{"records":[],"next":0,"more":false,"startOver":true}""", await me.Client.GetStringAsync($"{me.Records}?after={next + 1}"));
        Assert.Empty(queries.Sql);

        await Push(me, Plant(Guid.NewGuid(), "Lisa"));
        Assert.Single((await Pull(me, next)).Records);
    }

    [Fact]
    public async Task A_fetched_record_says_what_was_sent_however_it_was_written()
    {
        var me = await SignIn();
        const string start = """ "createdAt":"2026-09-28T12:00:00+00:00","updatedAt":"2026-09-28T12:00:00+00:00" """;
        string[] sent =
        [
            $$"""{"id":"{{Guid.NewGuid()}}",{{start}},"nickname":"Rødgrøn 🌱 <b>&amp;</b> \"quoted\" \\ \/ \u00e6\ud83c\udf31\n\u0000"}""",
            $$"""{ "id" : "{{Guid.NewGuid()}}" , {{start}},{{"\n\t"}} "notes" : null , "fromANewerApp" : { "a" : [ 1.50, 1e3, -0, true, { } , [ ] ] } }""",
        ];
        var deleted = Guid.NewGuid();
        var body = "{\"records\":[" + string.Join(',', sent.Append(
                $$"""{"id":"{{deleted}}",{{start}},"deletedAt":"2026-09-28T12:00:00+00:00","notes":"Private"}""")
            .Select(data => $$"""{"kind":"plants","data":{{data}}}""")) + "]}";
        var pushed = await me.Client.PostAsync(me.Records, new StringContent(body, Encoding.UTF8, "application/json"));
        Assert.Equal(HttpStatusCode.OK, pushed.StatusCode);

        var response = await me.Client.GetAsync(me.Records);

        Assert.Equal("application/json", response.Content.Headers.ContentType?.MediaType);
        var records = JsonNode.Parse(await response.Content.ReadAsStringAsync())!["records"]!.AsArray();
        Assert.Equal(3, records.Count);
        for (var i = 0; i < sent.Length; i++)
            Assert.Equal(SyncRules.Canonical(sent[i]), SyncRules.Canonical(records[i]!["data"]!.ToJsonString()));
        Assert.Equal(["id", "createdAt", "updatedAt", "deletedAt"], records[2]!["data"]!.AsObject().Select(p => p.Key));
        Assert.All(records, r => Assert.Equal(["kind", "data", "createdBy"], r!.AsObject().Select(p => p.Key)));
    }

    [Fact]
    public void The_page_is_written_as_the_answer_devices_read()
    {
        const string data = """{"id":"11111111-1111-1111-1111-111111111111","nickname":"Mona"}""";
        var person = Guid.NewGuid();

        var page = JsonSerializer.Serialize(
            new PulledPage([new("plants", data, person), new("feeds", data, null)], 7, More: true, StartOver: true), ApiFactory.Json);

        Assert.Equal(JsonSerializer.Serialize(new PullResponse(
            [new("plants", JsonElement.Parse(data), person), new("feeds", JsonElement.Parse(data))], 7, More: true, StartOver: true), ApiFactory.Json), page);
        // A record that isn't whole JSON stops the answer instead of breaking it
        Assert.ThrowsAny<JsonException>(() => JsonSerializer.Serialize(new PulledPage([new("plants", "{", null)], 1, false), ApiFactory.Json));
    }

    [Fact]
    public async Task A_push_of_several_kinds_compares_each_record_with_its_own_kind_only()
    {
        var me = await SignIn();
        // The same id under two kinds, as records the app makes on its own can have
        Guid shared = Guid.NewGuid(), place = Guid.NewGuid();
        await Push(me, Plant(shared, "Newest", Monday.AddHours(5)), Record("feeds", new { id = shared, updatedAt = Monday, name = "Old feed" }),
            Record("places", new { id = place, updatedAt = Monday, name = "Kitchen" }));
        queries.Sql.Clear();

        var answer = await Push(me, Plant(shared, "Older", Monday.AddHours(1)),
            Record("feeds", new { id = shared, updatedAt = Monday.AddHours(1), name = "New feed" }),
            Record("places", new { id = Guid.NewGuid(), updatedAt = Monday, name = "Hall" }),
            // Only stored as a place, so it is new as a feed
            Record("feeds", new { id = place, updatedAt = Monday, name = "Another feed" }));

        Assert.Single(queries.Sql);
        Assert.Empty(answer.Refused);
        Assert.Equal("Newest", Assert.Single(answer.Newer).Data.GetProperty("nickname").GetString());
        Assert.Equal(["Another feed", "Hall", "Kitchen", "New feed", "Newest"], (await Pull(me)).Records
            .Select(r => r.Data.GetProperty(r.Kind == "plants" ? "nickname" : "name").GetString()).Order());
    }

    [Fact]
    public async Task A_full_push_of_every_kind_and_an_empty_one_are_kept()
    {
        var me = await SignIn();
        Assert.Empty((await Push(me)).Refused);

        var kinds = SyncKinds.Collection.ToList();
        var records = Enumerable.Range(0, SyncRules.BatchSize)
            .Select(n => Record(kinds[n % kinds.Count], new { id = Guid.NewGuid(), updatedAt = Monday })).ToArray();
        Assert.Empty((await Push(me, records)).Refused);
        var first = await Pull(me);

        // Sent again, every one is found as the same version
        Assert.Empty((await Push(me, records)).Newer);
        Assert.Equal(SyncRules.BatchSize, first.Records.Count);
        Assert.Empty((await Pull(me, first.Next)).Records);
    }
}
