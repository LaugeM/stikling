using System.Collections.Concurrent;
using System.Data.Common;
using System.IO.Compression;
using System.Net;
using System.Net.Http.Headers;
using System.Net.Http.Json;
using System.Text.Json;
using Azure;
using Azure.Core;
using Azure.Core.Pipeline;
using Azure.Storage.Blobs;
using Azure.Storage.Blobs.Models;
using Microsoft.AspNetCore.Mvc.Testing;
using Microsoft.AspNetCore.TestHost;
using Microsoft.EntityFrameworkCore;
using Microsoft.EntityFrameworkCore.Diagnostics;
using Microsoft.Extensions.Configuration;
using Microsoft.Extensions.DependencyInjection;
using Microsoft.Extensions.DependencyInjection.Extensions;
using Microsoft.Extensions.Logging.Abstractions;
using Stikling.Api.Data;
using Stikling.Api.Files;
using Stikling.Api.Notifications;
using Stikling.Api.Sharing;
using Stikling.Api.People;
using Stikling.Api.Photos;
using Stikling.Core.Calendar;
using Stikling.Core.Models;
using Stikling.Core.Notifications;
using Stikling.Core.Sharing;
using Stikling.Core.Sync;

namespace Stikling.Api.Tests;

/// <summary>
/// The work the API does many of at once or answers without doing again: deleting and exporting blobs,
/// sending the daily notifications, and the calendar feed and share pages a caller already has. They count
/// requests and queries rather than time, so they say the same on a slow machine.
/// </summary>
[Collection(ApiCollection.Notifications)]
public class ApiNetworkAndBatchPerfTests(ApiFactory api)
{
    private static readonly DateTimeOffset Monday = new(2026, 9, 28, 12, 0, 0, TimeSpan.Zero);

    private readonly PeopleSupport people = new(api);

    // Blob Storage

    /// <summary>Watches the requests to Blob Storage: how many of one method are under way at once, and which to hold up or refuse.</summary>
    private sealed class WatchedStorage(RequestMethod method) : HttpPipelinePolicy
    {
        private int now;
        private int most;

        public int Most => most;
        public ConcurrentBag<string> Paths { get; } = [];

        /// <summary>Requests for an address with this in it are answered 403.</summary>
        public string? Refuse { get; init; }

        /// <summary>The first request for an address with this in it is never answered.</summary>
        public string? StallOnce { get; init; }

        private int stalled;

        public override void Process(HttpMessage message, ReadOnlyMemory<HttpPipelinePolicy> pipeline) => throw new NotSupportedException();

        public override async ValueTask ProcessAsync(HttpMessage message, ReadOnlyMemory<HttpPipelinePolicy> pipeline)
        {
            var path = message.Request.Uri.ToUri().AbsolutePath;
            if (message.Request.Method != method || message.Request.Uri.Query.Contains("restype=container"))
            {
                await ProcessNextAsync(message, pipeline);
                return;
            }

            Paths.Add(path);
            if (StallOnce is not null && path.Contains(StallOnce) && Interlocked.Exchange(ref stalled, 1) == 0)
                await Task.Delay(Timeout.Infinite, message.CancellationToken);

            var under = Interlocked.Increment(ref now);
            InterlockedMax(ref most, under);
            try
            {
                await Task.Delay(30, message.CancellationToken);
                if (Refuse is not null && path.Contains(Refuse))
                    throw new RequestFailedException(403, "Refused by the test.");
                await ProcessNextAsync(message, pipeline);
            }
            finally
            {
                Interlocked.Decrement(ref now);
            }
        }

        private static void InterlockedMax(ref int target, int value)
        {
            int seen;
            while (value > (seen = Volatile.Read(ref target)) && Interlocked.CompareExchange(ref target, value, seen) != seen)
            {
            }
        }
    }

    private BlobServiceClient Storage(HttpPipelinePolicy? watch = null)
    {
        var options = new BlobClientOptions();
        if (watch is not null)
            options.AddPolicy(watch, HttpPipelinePosition.PerCall);
        return new BlobServiceClient(api.Services.GetRequiredService<IConfiguration>().GetConnectionString("Photos"), options);
    }

    private async Task<List<string>> BlobsOf(Guid collectionId)
    {
        var names = new List<string>();
        await foreach (var blob in Storage().GetBlobContainerClient(PhotoStorage.ContainerName).GetBlobsAsync(new GetBlobsOptions { Prefix = $"{collectionId}/" }))
            names.Add(blob.Name);
        return names;
    }

    private async Task<List<string>> SaveBlobs(Guid collectionId, int count)
    {
        var storage = new PhotoStorage(Storage(), NullLogger<PhotoStorage>.Instance);
        var names = Enumerable.Range(0, count).Select(_ => PhotoStorage.NewBlobName(collectionId, Guid.NewGuid(), PhotoSize.Full)).ToList();
        foreach (var name in names)
            await storage.SaveAsync(name, BinaryData.FromBytes(Jpeg(1)));
        return names;
    }

    private static byte[] Jpeg(byte fill, int length = 200)
    {
        var bytes = Enumerable.Repeat(fill, length).ToArray();
        (bytes[0], bytes[1], bytes[2]) = (0xFF, 0xD8, 0xFF);
        return bytes;
    }

    [Fact]
    public async Task A_collections_blobs_are_deleted_several_at_a_time_and_never_too_many()
    {
        var mine = Guid.NewGuid();
        var other = Guid.NewGuid();
        await SaveBlobs(mine, 60);
        await SaveBlobs(other, 1);
        var watch = new WatchedStorage(RequestMethod.Delete);

        await new PhotoStorage(Storage(watch), NullLogger<PhotoStorage>.Instance).DeleteCollectionAsync(mine);

        Assert.Empty(await BlobsOf(mine));
        Assert.Single(await BlobsOf(other));
        Assert.InRange(watch.Most, 2, 16);
    }

    [Fact]
    public async Task Deleting_a_collections_blobs_fails_when_one_is_left_so_it_can_be_asked_for_again()
    {
        var collection = Guid.NewGuid();
        var names = await SaveBlobs(collection, 5);
        var watch = new WatchedStorage(RequestMethod.Delete) { Refuse = names[2] };

        await Assert.ThrowsAsync<RequestFailedException>(() =>
            new PhotoStorage(Storage(watch), NullLogger<PhotoStorage>.Instance).DeleteCollectionAsync(collection));

        Assert.Contains(names[2], await BlobsOf(collection));
    }

    [Theory]
    [InlineData(true)]
    [InlineData(false)]
    public async Task A_blob_that_cant_be_deleted_is_left_behind_and_the_rest_are_deleted(bool asFiles)
    {
        var collection = Guid.NewGuid();
        var names = await SaveBlobs(collection, 30);
        var watch = new WatchedStorage(RequestMethod.Delete) { Refuse = names[3] };

        if (asFiles)
            await new FileStorage(Storage(watch), NullLogger<FileStorage>.Instance).DeleteAsync(names);
        else
            await new PhotoStorage(Storage(watch), NullLogger<PhotoStorage>.Instance).DeleteAsync(names);

        Assert.Equal([names[3]], await BlobsOf(collection));
        Assert.InRange(watch.Most, 2, 16);
    }

    [Fact]
    public async Task A_delete_that_stalls_is_tried_again()
    {
        var collection = Guid.NewGuid();
        var names = await SaveBlobs(collection, 3);
        var watch = new WatchedStorage(RequestMethod.Delete) { StallOnce = names[1] };

        await new PhotoStorage(Storage(watch), NullLogger<PhotoStorage>.Instance).DeleteCollectionAsync(collection);

        Assert.Empty(await BlobsOf(collection));
        Assert.Equal(2, watch.Paths.Count(p => p.Contains(names[1])));
    }

    // The export

    [Fact]
    public async Task The_export_opens_a_few_images_ahead_and_each_ends_up_under_its_own_name()
    {
        var me = await people.SignIn();
        var photos = Enumerable.Range(0, 25).Select(i => (Id: Guid.NewGuid(), Bytes: Jpeg((byte)(i + 1), 200 + i))).ToList();
        await Push(me, [.. photos.Select(p => Record("photos", new { id = p.Id, createdAt = Monday, updatedAt = Monday }))]);
        await Push(me, [.. Enumerable.Range(0, 30).Select(i => Record("plants", new { id = Guid.NewGuid(), createdAt = Monday, updatedAt = Monday, nickname = $"Plant {i}" }))]);
        foreach (var (id, bytes) in photos)
            await Upload(me, id, "full", bytes);

        // One that has a row and no blob is left out, and the ones after it still get their own bytes
        await api.WithDbAsync(async db =>
        {
            var row = await db.PhotoImages.SingleAsync(i => i.CollectionId == me.CollectionId && i.PhotoId == photos[10].Id);
            await new PhotoStorage(Storage(), NullLogger<PhotoStorage>.Instance).DeleteAsync([row]);
        });

        var watch = new WatchedStorage(RequestMethod.Get);
        using var factory = api.WithWebHostBuilder(builder => builder.ConfigureTestServices(services =>
        {
            services.RemoveAll<BlobServiceClient>();
            services.AddSingleton(Storage(watch));
        }));
        var client = factory.CreateClient();
        client.DefaultRequestHeaders.Authorization = me.Client.DefaultRequestHeaders.Authorization;

        var response = await client.PostAsync("/me/export", null);
        using var zip = new ZipArchive(new MemoryStream(await response.Content.ReadAsByteArrayAsync()), ZipArchiveMode.Read);

        foreach (var (id, bytes) in photos.Where(p => p.Id != photos[10].Id))
            Assert.Equal(bytes, await BytesOf(zip, $"collections/{me.CollectionId}/photos/{id}.jpg"));
        Assert.DoesNotContain(zip.Entries, e => e.FullName.Contains(photos[10].Id.ToString()));
        Assert.InRange(watch.Most, 2, ExportEndpoints.OpenAhead + 1);
        var plants = JsonSerializer.Deserialize<JsonElement>(await BytesOf(zip, $"collections/{me.CollectionId}/plants.json"));
        Assert.Equal(Enumerable.Range(0, 30).Select(i => $"Plant {i}").Order(), plants.EnumerateArray().Select(p => p.GetProperty("nickname").GetString()).Order());
    }

    private static async Task<byte[]> BytesOf(ZipArchive zip, string name)
    {
        await using var stream = zip.GetEntry(name)!.Open();
        using var copy = new MemoryStream();
        await stream.CopyToAsync(copy);
        return copy.ToArray();
    }

    [Fact]
    public void Share_cache_counts_utf8_bytes_and_both_photo_collections()
    {
        var subject = new string('ø', 480);
        var omitted = Guid.Empty.ToString();
        Assert.Equal(1, SharePageEndpoints.CacheSize(12, subject, omitted, 1, 0));
        Assert.Equal(2, SharePageEndpoints.CacheSize(13, subject, omitted, 1, 0));
        Assert.Equal(2, SharePageEndpoints.CacheSize(12, subject, omitted, 1, 1));
    }

    // Notifications

    /// <summary>Counts the commands sent to the database.</summary>
    private sealed class CommandCounter : DbCommandInterceptor
    {
        private int count;

        public int Count => count;

        public void Reset() => count = 0;

        public override ValueTask<InterceptionResult<DbDataReader>> ReaderExecutingAsync(
            DbCommand command, CommandEventData eventData, InterceptionResult<DbDataReader> result, CancellationToken cancellationToken = default)
        {
            Interlocked.Increment(ref count);
            return new(result);
        }

        public override ValueTask<InterceptionResult<int>> NonQueryExecutingAsync(
            DbCommand command, CommandEventData eventData, InterceptionResult<int> result, CancellationToken cancellationToken = default)
        {
            Interlocked.Increment(ref count);
            return new(result);
        }
    }

    private WebApplicationFactory<Program> Counting(CommandCounter counter) =>
        api.WithWebHostBuilder(builder => builder.ConfigureTestServices(services =>
            services.ConfigureDbContext<StiklingDbContext>(options => options.AddInterceptors(counter))));

    // 08:00 in Copenhagen on the 11th
    private static readonly DateOnly SendDay = new(2026, 11, 11);
    private static readonly DateTimeOffset SendTime = new(2026, 11, 11, 7, 0, 0, TimeSpan.Zero);

    private static string EndpointOf(Guid personId, int device) => $"https://push.example.test/{personId:N}/{device}";

    private async Task<List<Guid>> SeedDue(int count, int devices)
    {
        var ids = new List<Guid>();
        await api.WithDbAsync(async db =>
        {
            await db.NotificationSchedules.ExecuteDeleteAsync();
            for (var i = 0; i < count; i++)
            {
                var person = new Person { ClerkUserId = ApiFactory.NewClerkUserId(), CreatedAt = SendTime };
                ids.Add(person.Id);
                db.People.Add(person);
                // Every other person has no day after this one, so their next send becomes null
                var days = new List<NotificationDay> { new(SendDay, $"Text for {person.Id}") };
                if (i % 2 == 0)
                    days.Add(new(SendDay.AddDays(1), "Tomorrow"));
                db.NotificationSchedules.Add(new NotificationSchedule
                {
                    PersonId = person.Id, TimeZone = "Europe/Copenhagen", NotifyAt = new TimeOnly(8, 0), DaysJson = NotificationRules.WriteDays(days),
                    UpdatedAt = SendTime, LastSentOn = SendDay.AddDays(-1), NextSendAt = SendTime,
                });
                for (var device = 0; device < devices; device++)
                {
                    var endpoint = EndpointOf(person.Id, device);
                    db.PushSubscriptions.Add(new StoredPushSubscription
                    {
                        PersonId = person.Id, Endpoint = endpoint, EndpointHash = NotificationRules.HashEndpoint(endpoint), P256dh = "BKey", Auth = "authKey", CreatedAt = SendTime,
                    });
                }
            }
            await db.SaveChangesAsync();
        });
        return ids;
    }

    private static Task Send(IServiceProvider services, IPushSender push, DateTimeOffset at) =>
        new NotificationSender(services.GetRequiredService<IServiceScopeFactory>(), push, new MovableClock(at), NullLogger<NotificationSender>.Instance)
            .RunAsync(CancellationToken.None);

    private async Task<Dictionary<Guid, NotificationSchedule>> Schedules()
    {
        var schedules = new Dictionary<Guid, NotificationSchedule>();
        await api.WithDbAsync(async db => schedules = await db.NotificationSchedules.AsNoTracking().ToDictionaryAsync(s => s.PersonId));
        return schedules;
    }

    [Fact]
    public async Task A_spike_leaves_the_rest_due_for_the_next_run()
    {
        var due = await SeedDue(NotificationSender.MaxPeoplePerRun + 1, devices: 1);
        var push = new FakePushSender();
        await Send(api.Services, push, SendTime);
        Assert.Equal(NotificationSender.MaxPeoplePerRun, push.Messages.Count);
        Assert.Single((await Schedules()).Values, s => s.NextSendAt == SendTime);
        await Send(api.Services, push, SendTime.AddMinutes(15));
        Assert.All(due, id => Assert.Single(push.To(EndpointOf(id, 0))));
    }

    private sealed class StopAfterFirst(FakePushSender inner, CancellationTokenSource stop) : IPushSender
    {
        public Task<PushResult> SendAsync(PushTarget target, string payloadJson, TimeSpan ttl, CancellationToken cancellationToken)
        {
            stop.Cancel();
            cancellationToken.ThrowIfCancellationRequested();
            return inner.SendAsync(target, payloadJson, ttl, cancellationToken);
        }
    }

    [Fact]
    public async Task Stopping_during_a_push_leaves_unsent_people_due_without_repeating_a_delivery()
    {
        var due = await SeedDue(NotificationSender.BatchSize * NotificationSender.Batches + 1, devices: 1);
        using var stop = new CancellationTokenSource();
        var push = new FakePushSender();
        await new NotificationSender(api.Services.GetRequiredService<IServiceScopeFactory>(), new StopAfterFirst(push, stop),
            new MovableClock(SendTime), NullLogger<NotificationSender>.Instance).RunAsync(stop.Token);

        Assert.InRange(push.Messages.Count, 1, NotificationSender.Parallelism);
        Assert.Equal(due.Count - push.Messages.Count, (await Schedules()).Values.Count(s => s.NextSendAt == SendTime));
        await Send(api.Services, push, SendTime.AddMinutes(15));
        Assert.All(due, id => Assert.Single(push.To(EndpointOf(id, 0))));
    }

    /// <summary>Fails the first try at giving days back, the way a deadlock between two batches does.</summary>
    private sealed class FailFirstGiveBack : DbCommandInterceptor
    {
        private int tries;

        public int Tries => tries;

        public override ValueTask<InterceptionResult<int>> NonQueryExecutingAsync(
            DbCommand command, CommandEventData eventData, InterceptionResult<int> result, CancellationToken cancellationToken = default)
        {
            // EF Core tries a timeout again as it does a deadlock, and a SqlException can't be made here
            if (command.CommandText.Contains("t.[Previous]") && Interlocked.Increment(ref tries) == 1)
                throw new TimeoutException();
            return new(result);
        }
    }

    [Fact]
    public async Task Giving_a_day_back_is_tried_again_when_the_database_fails_for_a_moment()
    {
        var due = await SeedDue(3, devices: 1);
        var fail = new FailFirstGiveBack();
        using var factory = api.WithWebHostBuilder(builder => builder.ConfigureTestServices(services =>
            services.ConfigureDbContext<StiklingDbContext>(options => options.AddInterceptors(fail))));
        var push = new FakePushSender();
        foreach (var id in due)
            push.Answers[EndpointOf(id, 0)] = PushResult.Failed;

        await Send(factory.Services, push, SendTime);

        Assert.Equal(2, fail.Tries);
        Assert.All((await Schedules()).Values, s => Assert.Equal(SendTime, s.NextSendAt));
    }

    /// <summary>Lets the claim go through and then loses the answer, the way a dropped connection does.</summary>
    private sealed class LoseClaimAnswers(int times) : DbCommandInterceptor
    {
        private int claims;

        public int Claims => claims;

        public override ValueTask<DbDataReader> ReaderExecutedAsync(
            DbCommand command, CommandExecutedEventData eventData, DbDataReader result, CancellationToken cancellationToken = default)
        {
            if (command.CommandText.Contains("SET s.[LastSentOn] = t.[Day]") && Interlocked.Increment(ref claims) <= times)
            {
                result.Dispose();
                throw new TimeoutException();
            }
            return new(result);
        }
    }

    private WebApplicationFactory<Program> Losing(LoseClaimAnswers lose) =>
        api.WithWebHostBuilder(builder => builder.ConfigureTestServices(services =>
            services.ConfigureDbContext<StiklingDbContext>(options => options.AddInterceptors(lose))));

    [Fact]
    public async Task A_claim_whose_answer_is_lost_is_still_sent_and_only_once()
    {
        var due = await SeedDue(3, devices: 1);
        var lose = new LoseClaimAnswers(times: 1);
        using var factory = Losing(lose);
        var push = new FakePushSender();

        await Send(factory.Services, push, SendTime);
        await Send(api.Services, push, SendTime.AddMinutes(15));

        Assert.Equal(2, lose.Claims);
        Assert.All(due, id => Assert.Single(push.To(EndpointOf(id, 0))));
    }

    [Fact]
    public async Task A_claim_that_never_gets_an_answer_is_given_back_for_the_next_run()
    {
        var due = await SeedDue(3, devices: 1);
        using var factory = Losing(new LoseClaimAnswers(times: int.MaxValue));
        var push = new FakePushSender();

        await Send(factory.Services, push, SendTime);

        Assert.Empty(push.Messages);
        Assert.All((await Schedules()).Values, s => Assert.Equal(SendTime, s.NextSendAt));

        await Send(api.Services, push, SendTime.AddMinutes(15));
        Assert.All(due, id => Assert.Single(push.To(EndpointOf(id, 0))));
    }

    [Fact]
    public async Task Stopping_during_a_push_finishes_all_devices_for_started_people()
    {
        var due = await SeedDue(NotificationSender.BatchSize * 2, devices: 2);
        using var stop = new CancellationTokenSource();
        var push = new FakePushSender();
        await new NotificationSender(api.Services.GetRequiredService<IServiceScopeFactory>(), new StopAfterFirst(push, stop),
            new MovableClock(SendTime), NullLogger<NotificationSender>.Instance).RunAsync(stop.Token);

        await Send(api.Services, push, SendTime.AddMinutes(15));
        Assert.All(due, id =>
        {
            Assert.Single(push.To(EndpointOf(id, 0)));
            Assert.Single(push.To(EndpointOf(id, 1)));
        });
    }

    [Fact]
    public async Task Many_people_due_at_once_each_get_their_own_text_with_few_queries()
    {
        var due = await SeedDue(120, devices: 2);
        var push = new FakePushSender();
        var counter = new CommandCounter();
        using var factory = Counting(counter);
        _ = factory.Services;
        counter.Reset();

        await Send(factory.Services, push, SendTime);

        // One to find who is due, then four for each of the three batches
        Assert.Equal(13, counter.Count);
        Assert.Equal(240, push.Messages.Count);
        Assert.All(due, id =>
        {
            for (var device = 0; device < 2; device++)
                Assert.Contains($"Text for {id}", Assert.Single(push.To(EndpointOf(id, device))).Payload);
        });
        var schedules = await Schedules();
        for (var i = 0; i < due.Count; i++)
        {
            Assert.Equal(SendDay, schedules[due[i]].LastSentOn);
            Assert.Equal(i % 2 == 0 ? SendTime.AddDays(1) : null, schedules[due[i]].NextSendAt);
        }
        await api.WithDbAsync(async db => Assert.Equal(240, await db.PushSubscriptions.CountAsync(s => due.Contains(s.PersonId) && s.LastSentAt == SendTime)));
    }

    [Fact]
    public async Task Two_runs_at_the_same_moment_send_each_person_the_day_once()
    {
        var due = await SeedDue(120, devices: 1);
        var push = new FakePushSender();

        await Task.WhenAll(Send(api.Services, push, SendTime), Send(api.Services, push, SendTime));

        Assert.Equal(120, push.Messages.Count);
        Assert.All(due, id => Assert.Single(push.To(EndpointOf(id, 0))));
    }

    /// <summary>Throws for one endpoint, and counts how many messages are on their way at once.</summary>
    private sealed class TroubledPushSender(FakePushSender inner, string throwsFor) : IPushSender
    {
        private int now;
        private readonly ConcurrentBag<int> seen = [];

        public int Most => seen.Max();

        public async Task<PushResult> SendAsync(PushTarget target, string payloadJson, TimeSpan ttl, CancellationToken cancellationToken)
        {
            seen.Add(Interlocked.Increment(ref now));
            try
            {
                await Task.Delay(20, cancellationToken);
                if (target.Endpoint == throwsFor)
                    throw new InvalidDataException("From the test.");
                return await inner.SendAsync(target, payloadJson, ttl, cancellationToken);
            }
            finally
            {
                Interlocked.Decrement(ref now);
            }
        }
    }

    [Fact]
    public async Task One_persons_trouble_stays_theirs_in_a_batch()
    {
        var due = await SeedDue(100, devices: 2);
        var (failed, failedLast, gone, goneAndFailed, threw, unreadable) = (due[0], due[1], due[2], due[3], due[4], due[5]);
        var push = new FakePushSender();
        foreach (var id in new[] { failed, failedLast })
            push.Answers[EndpointOf(id, 0)] = push.Answers[EndpointOf(id, 1)] = PushResult.Failed;
        push.Answers[EndpointOf(gone, 0)] = push.Answers[EndpointOf(gone, 1)] = PushResult.Gone;
        push.Answers[EndpointOf(goneAndFailed, 0)] = PushResult.Gone;
        push.Answers[EndpointOf(goneAndFailed, 1)] = PushResult.Failed;
        push.Answers[EndpointOf(threw, 1)] = PushResult.Failed;
        await api.WithDbAsync(db => db.NotificationSchedules.Where(s => s.PersonId == unreadable).ExecuteUpdateAsync(set => set.SetProperty(s => s.DaysJson, "not json")));
        var troubled = new TroubledPushSender(push, EndpointOf(threw, 0));

        await Send(api.Services, troubled, SendTime);

        var schedules = await Schedules();
        // Every send failed, so the day is given back, also for the one with no day after it
        Assert.All([failed, failedLast, goneAndFailed], id =>
        {
            Assert.Equal(SendDay.AddDays(-1), schedules[id].LastSentOn);
            Assert.Equal(SendTime, schedules[id].NextSendAt);
        });
        // Nobody knows whether the one that threw got through, so it isn't sent again
        Assert.All(due.Except([failed, failedLast, goneAndFailed, unreadable]), id => Assert.Equal(SendDay, schedules[id].LastSentOn));
        Assert.Equal(SendTime, schedules[unreadable].NextSendAt);
        Assert.Empty(push.To(EndpointOf(unreadable, 0)));
        Assert.All(due.Skip(6), id => Assert.Single(push.To(EndpointOf(id, 1))));
        Assert.InRange(troubled.Most, 2, NotificationSender.Parallelism);
        await api.WithDbAsync(async db =>
        {
            Assert.False(await db.PushSubscriptions.AnyAsync(s => s.PersonId == gone));
            var left = await db.PushSubscriptions.AsNoTracking().SingleAsync(s => s.PersonId == goneAndFailed);
            Assert.Equal(EndpointOf(goneAndFailed, 1), left.Endpoint);
            Assert.Null(left.LastSentAt);
        });
    }

    // The calendar feed

    private async Task<HttpResponseMessage> Ask(string path, EntityTagHeaderValue? held = null, HttpMethod? method = null, HttpClient? client = null)
    {
        var request = new HttpRequestMessage(method ?? HttpMethod.Get, path);
        if (held is not null)
            request.Headers.IfNoneMatch.Add(held);
        return await (client ?? api.CreateClient()).SendAsync(request);
    }

    private static async Task<string> CalendarPath(Who who) =>
        $"/calendar/{(await (await who.Client.PostAsync("/me/calendar", null)).Content.ReadFromJsonAsync<CalendarLinkResponse>(ApiFactory.Json))!.Token}.ics";

    private static async Task UploadDay(Who who, string title)
    {
        var day = DateOnly.FromDateTime(DateTime.UtcNow).AddDays(1);
        var response = await who.Client.PutAsJsonAsync($"/collections/{who.CollectionId}/calendar", new CalendarDaysRequest([new CalendarDay(day, title, null)]), ApiFactory.Json);
        Assert.Equal(HttpStatusCode.NoContent, response.StatusCode);
    }

    [Fact]
    public async Task A_calendar_that_hasnt_changed_is_a_304_and_a_new_upload_is_not()
    {
        var me = await people.SignIn();
        var path = await CalendarPath(me);
        await UploadDay(me, "Stikling: Fern");

        var first = await Ask(path);
        var head = await Ask(path, method: HttpMethod.Head);
        var again = await Ask(path, first.Headers.ETag);

        Assert.True(first.Headers.ETag!.IsWeak);
        Assert.Equal(first.Headers.ETag, head.Headers.ETag);
        Assert.Equal("text/calendar; charset=utf-8", head.Content.Headers.ContentType!.ToString());
        Assert.Empty(await head.Content.ReadAsByteArrayAsync());
        Assert.Equal(HttpStatusCode.NotModified, again.StatusCode);
        Assert.Equal(first.Headers.ETag, again.Headers.ETag);
        Assert.Equal("no-cache", again.Headers.CacheControl!.ToString());
        Assert.Empty(await again.Content.ReadAsByteArrayAsync());

        await UploadDay(me, "Stikling: Ficus");
        var changed = await Ask(path, first.Headers.ETag);
        Assert.Equal(HttpStatusCode.OK, changed.StatusCode);
        Assert.Contains("Ficus", await changed.Content.ReadAsStringAsync());
    }

    [Fact]
    public async Task A_calendar_link_that_is_replaced_or_off_is_not_found_with_the_right_tag_too()
    {
        var me = await people.SignIn();
        var old = await CalendarPath(me);
        var tag = (await Ask(old)).Headers.ETag;

        var now = await CalendarPath(me);
        Assert.Equal(HttpStatusCode.NotFound, (await Ask(old, tag)).StatusCode);
        Assert.Equal(HttpStatusCode.OK, (await Ask(now, tag)).StatusCode);

        var newTag = (await Ask(now)).Headers.ETag;
        await me.Client.DeleteAsync("/me/calendar");
        Assert.Equal(HttpStatusCode.NotFound, (await Ask(now, newTag)).StatusCode);
        Assert.Equal(HttpStatusCode.NotFound, (await Ask(now, EntityTagHeaderValue.Any)).StatusCode);
    }

    [Fact]
    public async Task Leaving_a_collection_takes_its_days_out_of_a_calendar_that_has_the_old_tag()
    {
        var owner = await people.SignIn();
        var guest = await people.Join(owner, MemberRole.Editor);
        var path = await CalendarPath(guest);
        await UploadDay(guest, "Stikling: Fern");
        var tag = (await Ask(path)).Headers.ETag;

        await people.Leave(guest);

        var after = await Ask(path, tag);
        Assert.Equal(HttpStatusCode.OK, after.StatusCode);
        Assert.DoesNotContain("Fern", await after.Content.ReadAsStringAsync());
    }

    // Share pages

    private static SyncRecord Record(string kind, object record) => new(kind, JsonSerializer.SerializeToElement(record, ApiFactory.Json));

    private static async Task Push(Who who, params SyncRecord[] records)
    {
        var response = await who.Client.PostAsJsonAsync($"/collections/{who.CollectionId}/records", new PushRequest([.. records]), ApiFactory.Json);
        Assert.Equal(HttpStatusCode.OK, response.StatusCode);
        Assert.Empty((await response.Content.ReadFromJsonAsync<PushResponse>(ApiFactory.Json))!.Refused);
    }

    private static async Task Upload(Who who, Guid photoId, string size, byte[] image)
    {
        var content = new ByteArrayContent(image);
        content.Headers.ContentType = new MediaTypeHeaderValue("image/jpeg");
        Assert.Equal(HttpStatusCode.NoContent, (await who.Client.PutAsync($"/collections/{who.CollectionId}/photos/{photoId}/{size}", content)).StatusCode);
    }

    private static SyncRecord PhotoOf(Guid id, Guid plant, DateTimeOffset? changed = null, DateTimeOffset? deleted = null) =>
        Record("photos", new { id, createdAt = Monday, updatedAt = changed ?? Monday, deletedAt = deleted, subjectType = SubjectType.Plant, subjectId = plant, takenAt = Monday.AddDays(-2), width = 1600, height = 1200 });

    private sealed record Shared(Who Me, Guid Plant, Guid Photo, ShareLinkInfo Link, string Path);

    private async Task<Shared> SharePlant()
    {
        var me = await people.SignIn();
        var (plant, photo) = (Guid.NewGuid(), Guid.NewGuid());
        await Push(me,
            Record("plants", new { id = plant, createdAt = Monday, updatedAt = Monday, nickname = "Mona" }),
            PhotoOf(photo, plant),
            Record("timeline", new { id = Guid.NewGuid(), createdAt = Monday, updatedAt = Monday, subjectType = SubjectType.Plant, subjectId = plant, occurredAt = Monday.AddDays(-3), kind = TimelineKind.Note, text = "A private thought" }));
        await Upload(me, photo, "full", Jpeg(1));
        await Upload(me, photo, "thumb", Jpeg(2));
        var made = await me.Client.PostAsJsonAsync($"/collections/{me.CollectionId}/shares", new CreateShareLinkRequest(SubjectType.Plant, plant, "Europe/Copenhagen"), ApiFactory.Json);
        var link = (await made.Content.ReadFromJsonAsync<ShareLinkInfo>(ApiFactory.Json))!;
        return new Shared(me, plant, photo, link, $"/s/{link.Url[(link.Url.LastIndexOf('/') + 1)..]}");
    }

    private static async Task Change(Shared shared, bool showNotes = true, params Guid[] leftOut) =>
        Assert.Equal(HttpStatusCode.OK, (await shared.Me.Client.PutAsJsonAsync($"/collections/{shared.Me.CollectionId}/shares/{shared.Link.Id}",
            new UpdateShareLinkRequest(showNotes, null, null, leftOut, "Europe/Copenhagen"), ApiFactory.Json)).StatusCode);

    [Fact]
    public async Task A_share_page_that_hasnt_changed_takes_one_query_and_is_a_304_for_who_has_it()
    {
        var shared = await SharePlant();
        var counter = new CommandCounter();
        using var factory = Counting(counter);
        var client = factory.CreateClient();
        var first = await Ask(shared.Path, client: client);

        counter.Reset();
        var second = await Ask(shared.Path, client: client);
        Assert.Equal(1, counter.Count);
        var held = await Ask(shared.Path, first.Headers.ETag, client: client);
        Assert.Equal(2, counter.Count);

        Assert.Equal(await first.Content.ReadAsStringAsync(), await second.Content.ReadAsStringAsync());
        Assert.Equal(HttpStatusCode.NotModified, held.StatusCode);
        Assert.Empty(await held.Content.ReadAsByteArrayAsync());
        Assert.Equal("noindex, nofollow", string.Join(", ", held.Headers.GetValues("X-Robots-Tag")));

        // A change that isn't on the page leaves the tag alone, so it says nothing about the rest of the collection
        await Push(shared.Me, Record("plants", new { id = Guid.NewGuid(), createdAt = Monday, updatedAt = Monday, nickname = "Not shared" }));
        Assert.Equal(HttpStatusCode.NotModified, (await Ask(shared.Path, first.Headers.ETag, client: client)).StatusCode);
    }

    [Fact]
    public async Task A_page_that_is_turned_off_is_gone_at_once_for_everyone()
    {
        var shared = await SharePlant();
        var tag = (await Ask(shared.Path)).Headers.ETag;
        Assert.Equal(HttpStatusCode.OK, (await Ask($"{shared.Path}/photos/{shared.Photo}/full")).StatusCode);

        await shared.Me.Client.DeleteAsync($"/collections/{shared.Me.CollectionId}/shares/{shared.Link.Id}");

        Assert.Equal(HttpStatusCode.Gone, (await Ask(shared.Path)).StatusCode);
        Assert.Equal(HttpStatusCode.Gone, (await Ask(shared.Path, tag)).StatusCode);
        Assert.Equal(HttpStatusCode.Gone, (await Ask(shared.Path, EntityTagHeaderValue.Any)).StatusCode);
        Assert.Equal(HttpStatusCode.Gone, (await Ask($"{shared.Path}/copy")).StatusCode);
        Assert.Equal(HttpStatusCode.Gone, (await Ask($"{shared.Path}/photos/{shared.Photo}/full")).StatusCode);
    }

    [Fact]
    public async Task What_is_hidden_or_deleted_is_off_the_page_at_once()
    {
        var shared = await SharePlant();
        var first = await Ask(shared.Path);
        var html = await first.Content.ReadAsStringAsync();
        Assert.Contains("A private thought", html);
        Assert.Contains(shared.Photo.ToString(), html);

        await Change(shared, showNotes: false);
        var withoutNotes = await Ask(shared.Path, first.Headers.ETag);
        Assert.Equal(HttpStatusCode.OK, withoutNotes.StatusCode);
        Assert.DoesNotContain("A private thought", await withoutNotes.Content.ReadAsStringAsync());

        await Change(shared, showNotes: false, leftOut: shared.Photo);
        var withoutPhoto = await Ask(shared.Path, withoutNotes.Headers.ETag);
        Assert.DoesNotContain(shared.Photo.ToString(), await withoutPhoto.Content.ReadAsStringAsync());
        Assert.Equal(HttpStatusCode.NotFound, (await Ask($"{shared.Path}/photos/{shared.Photo}/full")).StatusCode);

        await Change(shared);
        Assert.Contains(shared.Photo.ToString(), await (await Ask(shared.Path)).Content.ReadAsStringAsync());
        await Push(shared.Me, PhotoOf(shared.Photo, shared.Plant, Monday.AddHours(1), Monday.AddHours(1)));
        Assert.DoesNotContain(shared.Photo.ToString(), await (await Ask(shared.Path)).Content.ReadAsStringAsync());
        Assert.Equal(HttpStatusCode.NotFound, (await Ask($"{shared.Path}/photos/{shared.Photo}/full")).StatusCode);
    }

    [Fact]
    public async Task An_image_that_arrives_after_its_record_shows_on_a_page_already_read()
    {
        var shared = await SharePlant();
        var late = Guid.NewGuid();
        await Push(shared.Me, PhotoOf(late, shared.Plant));
        var before = await Ask(shared.Path);
        Assert.DoesNotContain(late.ToString(), await before.Content.ReadAsStringAsync());

        // An image changes no record, so the collection's change number stays the same
        await Upload(shared.Me, late, "full", Jpeg(3));

        var after = await Ask(shared.Path, before.Headers.ETag);
        Assert.Equal(HttpStatusCode.OK, after.StatusCode);
        Assert.Contains(late.ToString(), await after.Content.ReadAsStringAsync());
    }
}
