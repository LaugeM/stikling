using System.Text.Json;

using Stikling.Core.Models;
using Stikling.Core.People;
using Stikling.Core.Sync;

namespace Stikling.Core.Tests;

/// <summary>
/// The client-side sync and storage rules: the change-list cursor walking past refused records,
/// timestamps that never go backwards on a local write, canonical JSON for ties, and unknown
/// fields on nested models surviving a round trip.
/// </summary>
public class ClientSyncStorageTests
{
    private const string Plants = "plants";
    private static readonly DateTimeOffset Monday = new(2026, 9, 28, 12, 0, 0, TimeSpan.Zero);

    private readonly Guid collectionId = Guid.NewGuid();
    private readonly FakeSyncServer server = new();
    private readonly FakeSyncStore phone = new();

    private static readonly MemberAccess Editor = MemberAccess.Full(Guid.NewGuid());
    private static readonly MemberAccess Viewer = new(Guid.NewGuid(), CollectionRole.Viewer, false, false);

    private Task<SyncResult> Sync(FakeSyncStore device, MemberAccess me) =>
        new SyncService(device, server).SyncAsync(collectionId, me);

    private static Plant Plant(string nickname, DateTimeOffset updatedAt, Guid? id = null) =>
        new() { Id = id ?? Guid.NewGuid(), Nickname = nickname, CreatedAt = Monday, UpdatedAt = updatedAt };

    [Fact]
    public async Task Permanently_refused_records_do_not_starve_the_changes_after_them()
    {
        // A full batch the server keeps refusing (the device clock is ahead), and one valid change
        // whose key sorts after all of them
        for (var i = 0; i < SyncRules.BatchSize; i++)
            phone.Save(Plants, Plant($"Future {i}", server.Now.AddDays(2)));
        var fine = Plant("Monstera", Monday, new Guid("ffffffff-ffff-ffff-ffff-ffffffffffff"));
        phone.Save(Plants, fine);

        var result = await Sync(phone, Editor);

        Assert.Equal(1, result.Sent);
        Assert.Equal(SyncRules.BatchSize, result.Refused);
        Assert.NotNull(server.Find(collectionId, Plants, fine.Id));
        Assert.Null(server.Find(collectionId, Plants, phone.Pending.Keys.First().Id));
        Assert.Equal(SyncRules.BatchSize, phone.Pending.Count);
    }

    [Fact]
    public async Task Changes_a_viewer_can_no_longer_send_are_blocked_and_counted_so_the_ui_can_warn()
    {
        var plant = Plant("Monstera", Monday);
        phone.Save(Plants, plant);

        var result = await Sync(phone, Viewer);

        Assert.Equal(0, result.Sent);
        Assert.Equal(0, result.Refused);
        Assert.Equal(1, result.Blocked);
        Assert.Single(phone.Pending);
        Assert.NotNull(phone.Get<Plant>(Plants, plant.Id));
        Assert.Null(server.Find(collectionId, Plants, plant.Id));
    }

    [Fact]
    public async Task A_helper_reason_from_the_server_counts_as_blocked_not_refused()
    {
        var helper = new MemberAccess(Guid.NewGuid(), CollectionRole.Helper, false, false);
        var log = new CareLog
        {
            Id = Guid.NewGuid(),
            PlantId = Guid.NewGuid(),
            OccurredOn = new DateOnly(2026, 9, 28),
            Kind = CareKind.Watered,
            CreatedBy = helper.PersonId,
            CreatedAt = Monday,
            UpdatedAt = Monday
        };
        phone.Save("careLogs", log);
        server.Refuse = _ => HelperSync.HelperOwnershipProblem;

        var result = await Sync(phone, helper);

        Assert.Equal(0, result.Sent);
        Assert.Equal(0, result.Refused);
        Assert.Equal(1, result.Blocked);
        Assert.Single(phone.Pending);
        Assert.NotNull(phone.Get<CareLog>("careLogs", log.Id));
    }

    [Fact]
    public void A_local_write_never_gets_an_earlier_timestamp_than_the_one_before()
    {
        var plant = Plant("Monstera", Monday);

        // The clock is slightly behind: the new edit still gets a strictly later timestamp
        plant.TouchUpdatedAt(Monday.AddMinutes(-5));
        Assert.Equal(Monday.AddTicks(1), plant.UpdatedAt);

        plant.TouchUpdatedAt(Monday.AddHours(1));
        Assert.Equal(Monday.AddHours(1), plant.UpdatedAt);
    }

    [Theory]
    [InlineData(6)]
    [InlineData(24 * 60)]
    public void An_edit_wins_over_the_version_it_was_made_from_when_the_clock_is_behind(int minutes)
    {
        // Another device wrote it with the right time, and the server took it
        var before = Plant("Monstera", Monday);
        var after = before.Copy();
        after.Nickname = "Fig";

        after.TouchUpdatedAt(Monday.AddMinutes(-minutes));

        Assert.True(SyncRules.Replaces(
            new RecordStamp(after.Id, after.UpdatedAt, null), JsonSerializer.Serialize(after, JsonSerializerOptions.Web),
            new RecordStamp(before.Id, before.UpdatedAt, null), JsonSerializer.Serialize(before, JsonSerializerOptions.Web)));
    }

    [Fact]
    public void A_timestamp_far_in_the_future_is_replaced_by_now()
    {
        // Written while the clock was a year ahead, which the server turns down
        var plant = Plant("Monstera", Monday.AddYears(1));

        plant.TouchUpdatedAt(Monday);

        Assert.Equal(Monday, plant.UpdatedAt);
    }

    [Fact]
    public void A_key_written_twice_counts_once_with_its_last_value()
    {
        var stamp = new RecordStamp(Guid.NewGuid(), Monday, null);
        var twice = """{"nickname":"Hoya","nickname":"Monstera","notes":{"a":1,"a":2}}""";
        var once = """{"notes":{"a":2},"nickname":"Monstera"}""";

        Assert.False(SyncRules.Replaces(stamp, twice, stamp, once));
        Assert.False(SyncRules.Replaces(stamp, once, stamp, twice));
    }

    [Fact]
    public void Same_content_with_different_key_order_is_not_a_new_version()
    {
        var stamp = new RecordStamp(Guid.NewGuid(), Monday, null);
        var a = $$"""{"id":"{{stamp.Id}}","nickname":"Monstera","notes":{"first":1,"second":[2,{"x":1,"y":2}]},"updatedAt":"{{Monday:O}}"}""";
        var b = $$"""{"updatedAt":"{{Monday:O}}","notes":{"second":[2,{"y":2,"x":1}],"first":1},"nickname":"Monstera","id":"{{stamp.Id}}"}""";

        Assert.False(SyncRules.Replaces(stamp, a, stamp, b));
        Assert.False(SyncRules.Replaces(stamp, b, stamp, a));
    }

    [Fact]
    public void Different_content_at_the_same_moment_still_picks_the_same_winner_everywhere()
    {
        var stamp = new RecordStamp(Guid.NewGuid(), Monday, null);
        var aloe = $$"""{"id":"{{stamp.Id}}","nickname":"Aloe","updatedAt":"{{Monday:O}}"}""";
        var zamioculcas = $$"""{"id":"{{stamp.Id}}","nickname":"Zamioculcas","updatedAt":"{{Monday:O}}"}""";

        Assert.True(SyncRules.Replaces(stamp, zamioculcas, stamp, aloe));
        Assert.False(SyncRules.Replaces(stamp, aloe, stamp, zamioculcas));
    }

    [Fact]
    public void Unknown_fields_on_a_plan_step_survive_a_round_trip()
    {
        var id = Guid.NewGuid();
        var stepId = Guid.NewGuid();
        var json = $$"""
            {
                "id": "{{id}}",
                "createdAt": "{{Monday:O}}",
                "updatedAt": "{{Monday:O}}",
                "fromANewerVersion": "kept",
                "steps": [ { "id": "{{stepId}}", "daysAfter": 0, "what": "Spray", "fromANewerVersion": 42 } ]
            }
            """;

        var plan = JsonSerializer.Deserialize<TreatmentPlan>(json, FakeSyncStore.Json)!;

        Assert.Equal("kept", plan.ExtensionData!["fromANewerVersion"].GetString());
        Assert.Equal(42, plan.Steps[0].ExtensionData!["fromANewerVersion"].GetInt32());

        using var written = JsonDocument.Parse(JsonSerializer.Serialize(plan, FakeSyncStore.Json));
        Assert.Equal(42, written.RootElement.GetProperty("steps")[0].GetProperty("fromANewerVersion").GetInt32());
        Assert.Equal("kept", written.RootElement.GetProperty("fromANewerVersion").GetString());
    }

    [Fact]
    public void Unknown_fields_on_a_mix_ingredient_survive_a_round_trip()
    {
        var id = Guid.NewGuid();
        var json = $$"""
            {
                "id": "{{id}}",
                "createdAt": "{{Monday:O}}",
                "updatedAt": "{{Monday:O}}",
                "name": "House mix",
                "ingredients": [ { "name": "Perlite", "fromANewerVersion": true } ]
            }
            """;

        var mix = JsonSerializer.Deserialize<SoilMix>(json, FakeSyncStore.Json)!;

        Assert.True(mix.Ingredients[0].ExtensionData!["fromANewerVersion"].GetBoolean());

        using var written = JsonDocument.Parse(JsonSerializer.Serialize(mix, FakeSyncStore.Json));
        Assert.True(written.RootElement.GetProperty("ingredients")[0].GetProperty("fromANewerVersion").GetBoolean());
    }
}
