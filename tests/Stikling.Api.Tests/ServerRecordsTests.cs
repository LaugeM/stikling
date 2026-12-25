using System.Net;
using System.Net.Http.Json;
using System.Text.Json;
using Microsoft.EntityFrameworkCore;
using Stikling.Api.Collections;
using Stikling.Api.Data;
using Stikling.Api.Sync;
using Stikling.Core.Care;
using Stikling.Core.Models;
using Stikling.Core.Sync;
using static Stikling.Api.People.MeEndpoints;

namespace Stikling.Api.Tests;

[Collection(ApiCollection.Notifications)]
public class ServerRecordsTests(ApiFactory api)
{
    private static readonly DateTimeOffset Monday = new(2026, 9, 28, 12, 0, 0, TimeSpan.Zero);
    private static readonly JsonSerializerOptions Web = new(JsonSerializerDefaults.Web);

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

    private static SyncRecord Plant(Guid id, DateTimeOffset updatedAt, string nickname = "Monstera") =>
        new("plants", JsonSerializer.SerializeToElement(new { id, createdAt = Monday, updatedAt, nickname }, ApiFactory.Json));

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

    private static string Label(Enum value) => value.ToString();

    [Fact]
    public async Task A_care_log_written_by_the_server_is_fetched_by_a_device_like_a_push()
    {
        var me = await SignIn();
        var plantId = Guid.NewGuid();
        var before = await Pull(me.Client, me.CollectionId);

        WriteResult<int>? result = null;
        await api.WithDbAsync(async db =>
        {
            var writer = new CollectionWriter(db);
            result = await writer.WriteAsync(me.CollectionId, me.PersonId, CollectionRight.Edit, TimeProvider.System,
                async records =>
                {
                    var care = new CareService(records.CareLogs, records.Timeline, records.Plants,
                        records.Feeds, records.Products, records.OwnCareKinds, records.Time);
                    return await care.LogWateringsAsync([new PassWatering(plantId, CareKind.Watered, null, "From the server")], Label);
                });
        });

        Assert.True(result!.Allowed);
        Assert.Equal(1, result.Value);
        var written = Assert.Single(result.Written);
        Assert.Equal("careLogs", written.Kind);
        Assert.Equal(written.Version, (await Pull(me.Client, me.CollectionId)).Next);

        var pulled = await Pull(me.Client, me.CollectionId, before.Next);
        var record = Assert.Single(pulled.Records);
        Assert.Equal("careLogs", record.Kind);
        Assert.Equal(me.PersonId, record.CreatedBy);

        var log = record.Data.Deserialize<CareLog>(Web)!;
        Assert.Equal(plantId, log.PlantId);
        Assert.Equal(CareKind.Watered, log.Kind);
        Assert.Equal("From the server", log.Notes);
        Assert.Equal(TimeProvider.System.Today(), log.OccurredOn);
        Assert.Equal(me.PersonId, log.CreatedBy);
    }

    [Fact]
    public async Task A_viewer_gets_not_allowed_and_nothing_is_written()
    {
        var me = await SignIn();
        var viewer = await SignIn();
        await AddMember(me.CollectionId, viewer.PersonId, MemberRole.Viewer);

        var ran = false;
        WriteResult<int>? result = null;
        await api.WithDbAsync(async db =>
        {
            var writer = new CollectionWriter(db);
            result = await writer.WriteAsync(me.CollectionId, viewer.PersonId, CollectionRight.Edit, TimeProvider.System,
                records =>
                {
                    ran = true;
                    return Task.FromResult(0);
                });
        });

        Assert.False(result!.Allowed);
        Assert.False(ran);
        Assert.Empty(result.Written);
        await api.WithDbAsync(async db =>
            Assert.Empty(await db.Records.Where(r => r.CollectionId == me.CollectionId).ToListAsync()));
    }

    [Fact]
    public async Task A_row_that_cant_be_read_as_its_kind_is_left_out()
    {
        var me = await SignIn();
        var goodId = Guid.NewGuid();
        var badId = Guid.NewGuid();
        var bad = new SyncRecord("plants", JsonSerializer.SerializeToElement(
            new { id = badId, createdAt = "not a date", updatedAt = Monday }, ApiFactory.Json));
        await PushOk(me.Client, me.CollectionId, bad, Plant(goodId, Monday));

        await api.WithDbAsync(async db =>
        {
            var collection = await db.Collections.SingleAsync(c => c.Id == me.CollectionId);
            var records = new ServerRecords(db, collection, me.PersonId, TimeProvider.System, canWrite: false);

            var all = await records.AllAsync(RecordKinds.Plants);
            Assert.Equal(goodId, Assert.Single(all).Id);
            Assert.Equal(goodId, (await records.FindAsync(RecordKinds.Plants, goodId))!.Id);
            Assert.Null(await records.FindAsync(RecordKinds.Plants, badId));
            await Assert.ThrowsAsync<InvalidOperationException>(
                () => records.PutAsync(RecordKinds.Plants, new Plant { Nickname = "Read only" }));
        });
    }

    [Fact]
    public async Task An_exception_in_the_work_writes_nothing_and_keeps_the_change_numbers()
    {
        var me = await SignIn();
        long before = 0;
        await api.WithDbAsync(async db =>
            before = (await db.Collections.SingleAsync(c => c.Id == me.CollectionId)).LastVersion);

        await api.WithDbAsync(async db =>
        {
            var writer = new CollectionWriter(db);
            await Assert.ThrowsAsync<InvalidOperationException>(() => writer.WriteAsync<int>(
                me.CollectionId, me.PersonId, CollectionRight.Edit, TimeProvider.System,
                async records =>
                {
                    await records.Plants.SaveAsync(new Plant { Nickname = "Half written" });
                    throw new InvalidOperationException("boom");
                }));

            // Nothing half written is left for a later save in the same request
            Assert.Empty(db.ChangeTracker.Entries());
        });

        await api.WithDbAsync(async db =>
        {
            Assert.Equal(before, (await db.Collections.SingleAsync(c => c.Id == me.CollectionId)).LastVersion);
            Assert.Empty(await db.Records.Where(r => r.CollectionId == me.CollectionId).ToListAsync());
        });
    }

    [Fact]
    public async Task A_server_write_and_a_push_get_change_numbers_in_order()
    {
        var me = await SignIn();
        var before = await Pull(me.Client, me.CollectionId);

        await api.WithDbAsync(async db =>
        {
            var writer = new CollectionWriter(db);
            var result = await writer.WriteAsync(me.CollectionId, me.PersonId, CollectionRight.Edit, TimeProvider.System,
                async records =>
                {
                    await records.Plants.SaveAsync(new Plant { Nickname = "From the server" });
                    return 0;
                });
            Assert.True(result.Allowed);
        });

        var afterServer = await Pull(me.Client, me.CollectionId, before.Next);
        var serverRecord = Assert.Single(afterServer.Records);
        Assert.Equal("plants", serverRecord.Kind);
        Assert.Equal("From the server", serverRecord.Data.GetProperty("nickname").GetString());

        await PushOk(me.Client, me.CollectionId, Plant(Guid.NewGuid(), Monday.AddHours(3), "From a device"));
        var afterPush = await Pull(me.Client, me.CollectionId, afterServer.Next);

        var pushed = Assert.Single(afterPush.Records);
        Assert.Equal("From a device", pushed.Data.GetProperty("nickname").GetString());
        Assert.True(afterPush.Next > afterServer.Next);
    }

    [Fact]
    public async Task A_work_still_reads_the_kinds_other_rows_after_it_writes_one_and_can_save_a_new_record_twice()
    {
        var me = await SignIn();
        var deviceId = Guid.NewGuid();
        await PushOk(me.Client, me.CollectionId, Plant(deviceId, Monday, "From a device"));

        await api.WithDbAsync(async db =>
        {
            var writer = new CollectionWriter(db);
            var result = await writer.WriteAsync(me.CollectionId, me.PersonId, CollectionRight.Edit, TimeProvider.System,
                async records =>
                {
                    // Written before the kind has been read
                    var plant = new Plant { Nickname = "From the server" };
                    await records.Plants.SaveAsync(plant);
                    plant.Nickname = "Renamed";
                    await records.Plants.SaveAsync(plant);
                    return await records.Plants.GetAllAsync();
                });

            Assert.True(result.Allowed);
            Assert.Equal(["From a device", "Renamed"], result.Value!.Select(p => p.Nickname).Order());
            Assert.Single(result.Written);
        });

        var pulled = await Pull(me.Client, me.CollectionId);
        Assert.Contains(pulled.Records, r => r.Data.GetProperty("nickname").GetString() == "Renamed");
        Assert.DoesNotContain(pulled.Records, r => r.Data.GetProperty("nickname").GetString() == "From the server");
    }
}
