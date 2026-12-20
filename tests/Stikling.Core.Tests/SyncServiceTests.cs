using System.Text.Json;
using Stikling.Core.Models;
using Stikling.Core.People;
using Stikling.Core.Settings;
using Stikling.Core.Sync;

namespace Stikling.Core.Tests;

public class SyncServiceTests
{
    private const string Plants = "plants";
    private static readonly DateTimeOffset Monday = new(2026, 9, 28, 12, 0, 0, TimeSpan.Zero);

    private readonly Guid collectionId = Guid.NewGuid();
    private readonly FakeSyncServer server = new();
    private readonly FakeSyncStore phone = new();
    private readonly FakeSyncStore computer = new();

    private static readonly MemberAccess Editor = MemberAccess.Full(Guid.NewGuid());
    private static readonly MemberAccess Viewer = new(Guid.NewGuid(), CollectionRole.Viewer, false, false);

    private Task<SyncResult> Sync(FakeSyncStore device, bool canEdit = true) =>
        new SyncService(device, server, new FixedTime(server.Now)).SyncAsync(collectionId, canEdit ? Editor : Viewer);

    private static Plant Plant(string nickname, DateTimeOffset updatedAt, Guid? id = null) =>
        new() { Id = id ?? Guid.NewGuid(), Nickname = nickname, CreatedAt = Monday, UpdatedAt = updatedAt };

    private static JsonElement Json(Entity entity) =>
        JsonSerializer.SerializeToElement(entity, entity.GetType(), FakeSyncStore.Json);

    [Fact]
    public async Task The_first_sync_sends_what_was_on_the_device_before_signing_in()
    {
        var plant = Plant("Monstera", Monday);
        phone.Keep(Plants, plant);

        var result = await Sync(phone);

        Assert.Equal(1, result.Sent);
        Assert.NotNull(server.Find(collectionId, Plants, plant.Id));
        Assert.Empty(phone.Pending);
    }

    [Fact]
    public async Task The_first_sync_merges_the_device_with_the_collection()
    {
        var fromComputer = Plant("Monstera", Monday);
        var fromPhone = Plant("Hoya", Monday);
        computer.Keep(Plants, fromComputer);
        phone.Keep(Plants, fromPhone);

        await Sync(computer);
        await Sync(phone);
        await Sync(computer);

        Assert.NotNull(phone.Get<Plant>(Plants, fromComputer.Id));
        Assert.NotNull(computer.Get<Plant>(Plants, fromPhone.Id));
    }

    [Fact]
    public async Task A_change_on_one_device_reaches_the_other()
    {
        await Sync(phone);
        await Sync(computer);
        var plant = Plant("Monstera", Monday);
        computer.Save(Plants, plant);

        await Sync(computer);
        var result = await Sync(phone);

        Assert.Equal("Monstera", phone.Get<Plant>(Plants, plant.Id)?.Nickname);
        Assert.Equal(1, result.Received);
        Assert.Empty(phone.Pending);
    }

    [Fact]
    public async Task A_plant_a_backup_brings_back_beats_the_deletion_on_the_server()
    {
        // Added and synced, then deleted, and the deletion synced too
        var plant = Plant("Monstera", Monday);
        phone.Save(Plants, plant);
        await Sync(phone);
        var deleted = Plant("Monstera", Monday.AddDays(1), plant.Id);
        deleted.DeletedAt = Monday.AddDays(1);
        phone.Save(Plants, deleted);
        await Sync(phone);

        // A backup from before the deletion is restored, and what it wrote is synced
        var fromBackup = Plant("Monstera", Monday, plant.Id);
        var merged = Backup.BackupMerge.Merge([phone.Get<Plant>(Plants, plant.Id)!], [fromBackup], Monday.AddDays(2));
        foreach (var item in merged.ToSave)
            phone.Save(Plants, item);
        var result = await Sync(phone);

        Assert.Equal(1, result.Sent);
        var onServer = server.Find(collectionId, Plants, plant.Id)!.Value;
        Assert.True(onServer.GetProperty("deletedAt").ValueKind == JsonValueKind.Null || !onServer.TryGetProperty("deletedAt", out _));
        Assert.Equal("Monstera", onServer.GetProperty("nickname").GetString());

        // And another device gets it back too
        await Sync(computer);
        Assert.False(computer.Get<Plant>(Plants, plant.Id)!.IsDeleted);
    }

    [Fact]
    public async Task After_the_first_sync_only_changes_are_sent()
    {
        phone.Keep(Plants, Plant("Monstera", Monday));
        await Sync(phone);
        server.Pushed.Clear();

        var nothingNew = await Sync(phone);
        phone.Save(Plants, Plant("Hoya", Monday));
        var oneNew = await Sync(phone);

        Assert.Equal(0, nothingNew.Sent);
        Assert.Equal(1, oneNew.Sent);
        Assert.Equal("Hoya", Assert.Single(server.Pushed).Data.GetProperty("nickname").GetString());
    }

    [Fact]
    public async Task A_newer_edit_from_another_device_replaces_the_one_here()
    {
        var plant = Plant("Old name", Monday);
        computer.Save(Plants, plant);
        await Sync(computer);
        await Sync(phone);

        computer.Save(Plants, Plant("New name", Monday.AddHours(1), plant.Id));
        await Sync(computer);
        await Sync(phone);

        Assert.Equal("New name", phone.Get<Plant>(Plants, plant.Id)?.Nickname);
    }

    [Fact]
    public async Task A_newer_edit_made_here_while_offline_wins()
    {
        var plant = Plant("First", Monday);
        computer.Save(Plants, plant);
        await Sync(computer);
        await Sync(phone);

        computer.Save(Plants, Plant("From the computer", Monday.AddHours(1), plant.Id));
        phone.Save(Plants, Plant("From the phone", Monday.AddHours(2), plant.Id));
        await Sync(computer);
        await Sync(phone);
        await Sync(computer);

        Assert.Equal("From the phone", phone.Get<Plant>(Plants, plant.Id)?.Nickname);
        Assert.Equal("From the phone", computer.Get<Plant>(Plants, plant.Id)?.Nickname);
        Assert.Empty(phone.Pending);
    }

    [Fact]
    public async Task An_older_edit_made_here_while_offline_gives_way()
    {
        var plant = Plant("First", Monday);
        computer.Save(Plants, plant);
        await Sync(computer);
        await Sync(phone);

        phone.Save(Plants, Plant("From the phone", Monday.AddHours(1), plant.Id));
        computer.Save(Plants, Plant("From the computer", Monday.AddHours(2), plant.Id));
        await Sync(computer);
        await Sync(phone);

        Assert.Equal("From the computer", phone.Get<Plant>(Plants, plant.Id)?.Nickname);
        Assert.Equal("From the computer", server.Find(collectionId, Plants, plant.Id)?.GetProperty("nickname").GetString());
        Assert.Empty(phone.Pending);
    }

    [Fact]
    public async Task An_older_edit_the_server_turns_down_is_replaced_by_the_one_it_sends_back()
    {
        var plant = Plant("First", Monday);
        phone.Save(Plants, plant);
        await Sync(phone);
        phone.Save(Plants, Plant("Older here", Monday.AddHours(1), plant.Id));

        // Another device's newer edit lands after this one has fetched, so only the send finds it
        server.BeforePush = () => server.Add(collectionId, Plants, Json(Plant("Newer elsewhere", Monday.AddHours(2), plant.Id)));
        var result = await Sync(phone);

        Assert.Equal("Newer elsewhere", phone.Get<Plant>(Plants, plant.Id)?.Nickname);
        Assert.Equal("Newer elsewhere", server.Find(collectionId, Plants, plant.Id)?.GetProperty("nickname").GetString());
        Assert.Equal(1, result.Received);
        Assert.Empty(phone.Pending);
    }

    [Fact]
    public async Task A_delete_spreads_to_the_other_devices()
    {
        var plant = Plant("Monstera", Monday);
        computer.Save(Plants, plant);
        await Sync(computer);
        await Sync(phone);

        var deleted = Plant("Monstera", Monday.AddDays(1), plant.Id);
        deleted.DeletedAt = deleted.UpdatedAt;
        computer.Save(Plants, deleted);
        await Sync(computer);
        await Sync(phone);

        Assert.True(phone.Get<Plant>(Plants, plant.Id)?.IsDeleted);
    }

    [Fact]
    public async Task A_deletion_reaches_the_other_devices_stripped()
    {
        var plant = Plant("Monstera", Monday);
        computer.Save(Plants, plant);
        await Sync(computer);
        await Sync(phone);

        var deleted = Plant("Monstera", Monday.AddDays(1), plant.Id);
        deleted.DeletedAt = deleted.UpdatedAt;
        computer.Save(Plants, deleted);
        await Sync(computer);
        await Sync(phone);
        var sentAgain = await Sync(computer);

        var onPhone = phone.Get<Plant>(Plants, plant.Id)!;
        Assert.True(onPhone.IsDeleted);
        Assert.Null(onPhone.Nickname);
        Assert.Equal(0, sentAgain.Sent);
        Assert.Empty(computer.Pending);
    }

    [Fact]
    public void A_deleted_record_keeps_only_its_id_and_dates()
    {
        var plant = Plant("Monstera", Monday);
        plant.DeletedAt = Monday;

        var stored = JsonSerializer.Deserialize<JsonElement>(SyncRules.AsStored(Plants, Json(plant)));

        Assert.Equal(["id", "createdAt", "updatedAt", "deletedAt"], stored.EnumerateObject().Select(p => p.Name));
        Assert.Equal(plant.Id, stored.GetProperty("id").GetGuid());
    }

    [Fact]
    public async Task The_stripped_copy_of_a_deletion_does_not_replace_the_full_copy_on_the_device_that_deleted_it()
    {
        var plant = Plant("Monstera", Monday);
        plant.DeletedAt = plant.UpdatedAt = Monday.AddDays(1);
        // The device writes its fields in its own order. Here the full copy's JSON sorts before the
        // stripped one, which is the case where the tie would otherwise go to the stripped copy.
        phone.Records[(Plants, plant.Id)] = JsonSerializer.Deserialize<JsonElement>(
            $$"""{"createdAt":"{{plant.CreatedAt:O}}","deletedAt":"{{plant.DeletedAt:O}}","id":"{{plant.Id}}","nickname":"Monstera","updatedAt":"{{plant.UpdatedAt:O}}"}""");
        var stripped = JsonSerializer.Deserialize<JsonElement>(SyncRules.AsStored(Plants, Json(plant)));
        server.Add(collectionId, Plants, stripped);

        await Sync(phone);

        var kept = phone.Get<Plant>(Plants, plant.Id);
        Assert.Equal("Monstera", kept?.Nickname);
        Assert.True(kept?.IsDeleted);
    }

    [Fact]
    public async Task A_deletion_from_another_device_still_replaces_a_copy_that_isnt_deleted()
    {
        var plant = Plant("Monstera", Monday);
        phone.Keep(Plants, plant);
        var deleted = Plant("Monstera", Monday.AddDays(1), plant.Id);
        deleted.DeletedAt = deleted.UpdatedAt;
        server.Add(collectionId, Plants, JsonSerializer.Deserialize<JsonElement>(SyncRules.AsStored(Plants, Json(deleted))));

        await Sync(phone);

        Assert.True(phone.Get<Plant>(Plants, plant.Id)?.IsDeleted);
        Assert.Null(phone.Get<Plant>(Plants, plant.Id)?.Nickname);
    }

    [Fact]
    public void A_record_that_isnt_deleted_is_kept_as_it_is()
    {
        var json = Json(Plant("Monstera", Monday));

        Assert.Equal(json.GetRawText(), SyncRules.AsStored(Plants, json));
    }

    [Fact]
    public void A_merged_place_is_kept_whole_so_devices_can_follow_it()
    {
        var place = new Place { Id = Guid.NewGuid(), Name = "Kitchen", MergedIntoId = Guid.NewGuid(), CreatedAt = Monday, UpdatedAt = Monday, DeletedAt = Monday };
        var json = Json(place);

        Assert.Equal(json.GetRawText(), SyncRules.AsStored("places", json));
    }

    [Fact]
    public void A_merged_seller_is_kept_whole_too()
    {
        var seller = new Seller { Id = Guid.NewGuid(), Name = "Old name", MergedIntoId = Guid.NewGuid(), CreatedAt = Monday, UpdatedAt = Monday, DeletedAt = Monday };
        var json = Json(seller);

        Assert.Equal(json.GetRawText(), SyncRules.AsStored("sellers", json));
    }

    [Fact]
    public void A_deleted_record_of_another_kind_is_stripped_even_with_a_merged_into_id()
    {
        var plant = Plant("Monstera", Monday);
        plant.DeletedAt = Monday;
        var json = JsonSerializer.Deserialize<JsonElement>(
            $$"""{"id":"{{plant.Id}}","createdAt":"{{Monday:O}}","updatedAt":"{{Monday:O}}","deletedAt":"{{Monday:O}}","nickname":"Monstera","mergedIntoId":"{{Guid.NewGuid()}}"}""");

        var stored = JsonSerializer.Deserialize<JsonElement>(SyncRules.AsStored(Plants, json));

        Assert.Equal(["id", "createdAt", "updatedAt", "deletedAt"], stored.EnumerateObject().Select(p => p.Name));
    }

    [Fact]
    public async Task An_edit_made_during_a_sync_is_not_overwritten()
    {
        var plant = Plant("First", Monday);
        computer.Save(Plants, plant);
        await Sync(computer);
        phone.Keep(Plants, plant);
        await Sync(phone);

        computer.Save(Plants, Plant("From the computer", Monday.AddHours(1), plant.Id));
        await Sync(computer);
        phone.BeforeSavingFromServer = () =>
        {
            phone.BeforeSavingFromServer = null;
            phone.Save(Plants, Plant("Typed during the sync", Monday.AddHours(2), plant.Id));
        };
        await Sync(phone);

        Assert.Equal("Typed during the sync", phone.Get<Plant>(Plants, plant.Id)?.Nickname);
        Assert.Equal("Typed during the sync", server.Find(collectionId, Plants, plant.Id)?.GetProperty("nickname").GetString());
    }

    [Fact]
    public async Task Settings_follow_the_person_to_every_device()
    {
        await Sync(phone);
        computer.Save(SyncKinds.Settings, new UserSettings { Theme = ThemeMode.Dark, UpdatedAt = Monday });

        await Sync(computer);
        await Sync(phone);

        Assert.Equal(ThemeMode.Dark, phone.Get<UserSettings>(SyncKinds.Settings, UserSettings.SettingsId)?.Theme);
        Assert.Empty(server.Pushed);
    }

    [Fact]
    public async Task Newer_settings_here_win_over_the_ones_on_the_server()
    {
        computer.Save(SyncKinds.Settings, new UserSettings { Theme = ThemeMode.Dark, UpdatedAt = Monday });
        await Sync(computer);
        phone.Save(SyncKinds.Settings, new UserSettings { Theme = ThemeMode.Light, UpdatedAt = Monday.AddHours(1) });

        await Sync(phone);
        await Sync(computer);

        Assert.Equal(ThemeMode.Light, computer.Get<UserSettings>(SyncKinds.Settings, UserSettings.SettingsId)?.Theme);
    }

    [Fact]
    public async Task A_reset_while_signed_out_survives_a_newer_theme_from_another_device()
    {
        computer.Save(SyncKinds.Settings, new UserSettings { Theme = ThemeMode.Dark, HighContrast = true, UpdatedAt = Monday });
        await Sync(computer);
        await Sync(phone);
        phone.State = null;

        var local = phone.Get<UserSettings>(SyncKinds.Settings, UserSettings.SettingsId)!;
        local.HighContrast = false;
        local.UpdatedAt = Monday.AddMinutes(1);
        phone.Save(SyncKinds.Settings, local);
        computer.Save(SyncKinds.Settings, new UserSettings { Theme = ThemeMode.Light, HighContrast = true, UpdatedAt = Monday.AddHours(1) });
        await Sync(computer);
        await Sync(phone);

        var kept = (await server.GetSettingsAsync())!.Value;
        Assert.False(kept.GetProperty("highContrast").GetBoolean());
        Assert.Equal("Light", kept.GetProperty("theme").GetString());
        Assert.True(JsonElement.DeepEquals(kept, phone.Records[(SyncKinds.Settings, UserSettings.SettingsId)]));
        var baseline = await phone.GetSettingsBaseAsync();
        Assert.Equal(Editor.PersonId, baseline!.PersonId);
        Assert.True(JsonElement.DeepEquals(kept, baseline.Data!.Value));
        Assert.Empty(phone.Pending);
        Assert.Equal([true, false, false], server.FirstSettingsPuts);
    }

    [Fact]
    public async Task Returning_to_an_account_restores_its_settings_before_the_next_edit()
    {
        var other = new FakeSyncServer();
        var original = new UserSettings { Theme = ThemeMode.Dark, NotifyAt = new TimeOnly(9, 0), UpdatedAt = Monday };
        await server.PutSettingsAsync(Json(original));
        await other.PutSettingsAsync(Json(new UserSettings { Theme = ThemeMode.Light, NotifyAt = new TimeOnly(14, 0), UpdatedAt = Monday.AddDays(-1) }));
        await Sync(phone);
        phone.State = null;
        await new SyncService(phone, other, new FixedTime(other.Now)).SyncAsync(collectionId, Viewer);
        Assert.True(JsonElement.DeepEquals((await other.GetSettingsAsync())!.Value, phone.Records[(SyncKinds.Settings, UserSettings.SettingsId)]));
        Assert.Single(other.FirstSettingsPuts);

        phone.State = null;
        await Sync(phone);
        Assert.True(JsonElement.DeepEquals(Json(original), phone.Records[(SyncKinds.Settings, UserSettings.SettingsId)]));
        var local = phone.Get<UserSettings>(SyncKinds.Settings, UserSettings.SettingsId)!;
        local.HighContrast = true;
        local.UpdatedAt = Monday.AddHours(1);
        phone.Save(SyncKinds.Settings, local);
        await Sync(phone);

        original.HighContrast = true;
        original.UpdatedAt = server.Now;
        Assert.True(JsonElement.DeepEquals(Json(original), (await server.GetSettingsAsync())!.Value));
    }

    [Theory]
    [InlineData(true)]
    [InlineData(false)]
    public async Task Only_signed_out_edits_follow_a_change_of_account(bool hasSettings)
    {
        var other = new FakeSyncServer();
        await server.PutSettingsAsync(Json(new UserSettings { Theme = ThemeMode.Dark, NotifyAt = new TimeOnly(9, 0), UpdatedAt = Monday }));
        if (hasSettings)
            await other.PutSettingsAsync(Json(new UserSettings { Theme = ThemeMode.Light, UpdatedAt = Monday }));
        await Sync(phone);
        phone.State = null;
        var local = phone.Get<UserSettings>(SyncKinds.Settings, UserSettings.SettingsId)!;
        local.Language = "da";
        local.UpdatedAt = Monday.AddMinutes(1);
        phone.Save(SyncKinds.Settings, local);
        await new SyncService(phone, other, new FixedTime(other.Now)).SyncAsync(collectionId, Viewer);

        var kept = (await other.GetSettingsAsync())!.Value;
        Assert.Equal(!hasSettings, other.FirstSettingsPuts.Last());
        Assert.Equal("da", kept.GetProperty("language").GetString());
        Assert.Equal(hasSettings ? "Light" : "System", kept.GetProperty("theme").GetString());
        Assert.Equal(JsonValueKind.Null, kept.GetProperty("notifyAt").ValueKind);
    }

    [Fact]
    public async Task An_empty_account_does_not_inherit_the_last_persons_settings()
    {
        await server.PutSettingsAsync(Json(new UserSettings { NotifyAt = new TimeOnly(9, 0), UpdatedAt = Monday }));
        await Sync(phone);
        phone.State = null;
        var other = new FakeSyncServer();
        var sync = new SyncService(phone, other, new FixedTime(other.Now));
        await sync.SyncAsync(collectionId, Viewer);
        await sync.SyncAsync(collectionId, Viewer);

        Assert.Null(phone.Get<UserSettings>(SyncKinds.Settings, UserSettings.SettingsId)!.NotifyAt);
        Assert.Empty(other.FirstSettingsPuts);
    }

    [Fact]
    public async Task Turning_notifications_on_does_not_replace_a_time_picked_on_another_device()
    {
        var local = new UserSettings { Language = "da", UpdatedAt = Monday };
        Assert.Equal(new TimeOnly(8, 0), SettingsService.NotificationTime(local));
        phone.Save(SyncKinds.Settings, local);
        server.SettingsCreatedBeforeFirstPut = Json(new UserSettings { NotifyAt = new TimeOnly(14, 0), UpdatedAt = Monday });

        await Sync(phone);

        Assert.Equal([true, false], server.FirstSettingsPuts);
        Assert.Equal("14:00:00", (await server.GetSettingsAsync())!.Value.GetProperty("notifyAt").GetString());
        Assert.Equal(new TimeOnly(14, 0), phone.Get<UserSettings>(SyncKinds.Settings, UserSettings.SettingsId)?.NotifyAt);
    }

    [Fact]
    public async Task A_first_put_that_loses_the_race_replays_only_non_default_settings()
    {
        var existing = Json(new UserSettings
        {
            CreatedAt = Monday, UpdatedAt = server.Now, Theme = ThemeMode.Dark, HighContrast = true,
            ExtensionData = new() { ["future"] = JsonSerializer.SerializeToElement(new { nested = new[] { 1, 2 } }) }
        });
        phone.Save(SyncKinds.Settings, new UserSettings
        {
            CreatedAt = Monday.AddHours(1), UpdatedAt = Monday.AddHours(1), Language = "da",
            ExtensionData = new() { ["future"] = JsonSerializer.SerializeToElement(false) }
        });
        server.SettingsCreatedBeforeFirstPut = existing;

        var result = await Sync(phone);

        Assert.Equal(new SyncResult(1, 1, 0), result);
        Assert.Equal([true, false], server.FirstSettingsPuts);
        var kept = (await server.GetSettingsAsync())!.Value;
        Assert.Equal("da", kept.GetProperty("language").GetString());
        Assert.Equal("Dark", kept.GetProperty("theme").GetString());
        Assert.True(kept.GetProperty("highContrast").GetBoolean());
        Assert.Equal(Monday, kept.GetProperty("createdAt").GetDateTimeOffset());
        Assert.True(kept.GetProperty("updatedAt").GetDateTimeOffset() > server.Now);
        Assert.True(JsonElement.DeepEquals(existing.GetProperty("future"), kept.GetProperty("future")));
        Assert.True(JsonElement.DeepEquals(kept, phone.Records[(SyncKinds.Settings, UserSettings.SettingsId)]));
        Assert.Empty(phone.Pending);
    }

    [Fact]
    public async Task Another_edit_during_the_first_retry_keeps_its_change_mark_and_the_server_fields()
    {
        var olderId = Guid.NewGuid();
        server.SettingsCreatedBeforeFirstPut = Json(new UserSettings { Id = olderId, Theme = ThemeMode.Dark, UpdatedAt = Monday });
        phone.Save(SyncKinds.Settings, new UserSettings { Language = "da", UpdatedAt = Monday });
        phone.BeforeSavingFromServer = () =>
        {
            phone.BeforeSavingFromServer = null;
            phone.Save(SyncKinds.Settings, new UserSettings { Language = "da", LargeButtons = true, UpdatedAt = Monday.AddMinutes(1) });
        };

        await Sync(phone);

        Assert.Single(phone.Pending);
        await Sync(phone);
        Assert.Empty(phone.Pending);
        var kept = (await server.GetSettingsAsync())!.Value;
        Assert.Equal("Dark", kept.GetProperty("theme").GetString());
        Assert.Equal("da", kept.GetProperty("language").GetString());
        Assert.True(kept.GetProperty("largeButtons").GetBoolean());
        Assert.Equal(olderId, kept.GetProperty("id").GetGuid());
        Assert.Equal(ThemeMode.Dark, phone.Get<UserSettings>(SyncKinds.Settings, UserSettings.SettingsId)?.Theme);
    }

    [Theory]
    [InlineData(-1)]
    [InlineData(1)]
    public async Task Unmarked_settings_without_a_base_do_not_overwrite_the_persons_settings(int days)
    {
        phone.Keep(SyncKinds.Settings, new UserSettings { Theme = ThemeMode.Dark, UpdatedAt = Monday });
        computer.Save(SyncKinds.Settings, new UserSettings { Theme = ThemeMode.Light, UpdatedAt = Monday.AddDays(days) });
        await Sync(computer);

        await Sync(phone);

        Assert.Equal(ThemeMode.Light, phone.Get<UserSettings>(SyncKinds.Settings, UserSettings.SettingsId)?.Theme);
        Assert.Equal([true], server.FirstSettingsPuts);
    }

    [Fact]
    public async Task A_first_offline_edit_survives_the_pull_and_later_edits_can_restore_defaults()
    {
        await Sync(phone);
        phone.Save(SyncKinds.Settings, new UserSettings { Language = "da", UpdatedAt = Monday });
        computer.Save(SyncKinds.Settings, new UserSettings { Theme = ThemeMode.Dark, UpdatedAt = Monday.AddDays(1) });
        await Sync(computer);

        await Sync(phone);

        var local = phone.Get<UserSettings>(SyncKinds.Settings, UserSettings.SettingsId)!;
        Assert.Equal(ThemeMode.Dark, local.Theme);
        Assert.Equal("da", local.Language);
        local.Theme = ThemeMode.System;
        local.UpdatedAt = server.Now.AddMinutes(1);
        phone.Save(SyncKinds.Settings, local);
        await Sync(phone);

        Assert.Equal("System", (await server.GetSettingsAsync())!.Value.GetProperty("theme").GetString());
        Assert.Equal([true, false, false], server.FirstSettingsPuts);
    }

    [Fact]
    public async Task A_device_from_before_bases_does_not_put_back_what_another_device_changed()
    {
        computer.Save(SyncKinds.Settings, new UserSettings { NotifyAt = new TimeOnly(9, 0), UpdatedAt = Monday });
        await Sync(computer);
        await Sync(phone);
        // The phone had synced before the app kept a base. It turns on high contrast and goes offline
        phone.ForgetSettingsBase();
        var local = phone.Get<UserSettings>(SyncKinds.Settings, UserSettings.SettingsId)!;
        local.HighContrast = true;
        local.UpdatedAt = Monday.AddHours(1);
        phone.Save(SyncKinds.Settings, local);
        var other = computer.Get<UserSettings>(SyncKinds.Settings, UserSettings.SettingsId)!;
        other.NotifyAt = new TimeOnly(10, 0);
        other.UpdatedAt = Monday.AddHours(2);
        computer.Save(SyncKinds.Settings, other);
        await Sync(computer);

        await Sync(phone);

        var kept = (await server.GetSettingsAsync())!.Value;
        Assert.Equal("10:00:00", kept.GetProperty("notifyAt").GetString());
        Assert.Equal(new TimeOnly(10, 0), phone.Get<UserSettings>(SyncKinds.Settings, UserSettings.SettingsId)?.NotifyAt);
        Assert.Empty(phone.Pending);
        Assert.False(server.FirstSettingsPuts.Last());
        var baseline = await phone.GetSettingsBaseAsync();
        Assert.True(JsonElement.DeepEquals(kept, baseline!.Data!.Value));
    }

    [Fact]
    public async Task A_sync_with_nothing_on_the_server_still_leaves_a_base()
    {
        await Sync(phone);

        var baseline = await phone.GetSettingsBaseAsync();
        Assert.Equal(Editor.PersonId, baseline!.PersonId);
        Assert.Null(baseline.Data);
    }

    [Fact]
    public async Task A_settings_edit_that_is_waiting_can_be_sent_on_its_own()
    {
        await Sync(phone);
        var local = new UserSettings { Language = "da", UpdatedAt = Monday };
        phone.Save(SyncKinds.Settings, local);
        phone.Save(Plants, Plant("Monstera", Monday));

        await new SyncService(phone, server, new FixedTime(server.Now)).SyncSettingsOnlyAsync(Editor.PersonId);

        Assert.Equal("da", (await server.GetSettingsAsync())!.Value.GetProperty("language").GetString());
        Assert.DoesNotContain(phone.Pending.Keys, key => key.Kind == SyncKinds.Settings);
        Assert.Single(phone.Pending);
        Assert.Empty(server.Pushed);
    }

    /// <summary>The person signed in on the phone turns on high contrast offline and signs out keeping the data.</summary>
    private async Task<FakeSyncServer> SignOutWithAnEditWaitingAsync(bool nextPersonHasSettings)
    {
        var other = new FakeSyncServer();
        await server.PutSettingsAsync(Json(new UserSettings { Theme = ThemeMode.Dark, NotifyAt = new TimeOnly(9, 0), UpdatedAt = Monday }));
        if (nextPersonHasSettings)
            await other.PutSettingsAsync(Json(new UserSettings { Theme = ThemeMode.Light, UpdatedAt = Monday }));
        await Sync(phone);
        var local = phone.Get<UserSettings>(SyncKinds.Settings, UserSettings.SettingsId)!;
        local.HighContrast = true;
        local.UpdatedAt = Monday.AddMinutes(1);
        phone.Save(SyncKinds.Settings, local);
        await new SyncService(phone, server, new FixedTime(server.Now)).NoteSettingsEditOwnerAsync(Editor.PersonId);
        phone.State = null;
        return other;
    }

    [Theory]
    [InlineData(true)]
    [InlineData(false)]
    public async Task A_settings_edit_left_at_sign_out_is_not_sent_to_the_next_person(bool nextPersonHasSettings)
    {
        var other = await SignOutWithAnEditWaitingAsync(nextPersonHasSettings);
        var puts = other.FirstSettingsPuts.Count;

        await new SyncService(phone, other, new FixedTime(other.Now)).SyncAsync(collectionId, Viewer);

        Assert.Equal(puts, other.FirstSettingsPuts.Count);
        var here = phone.Get<UserSettings>(SyncKinds.Settings, UserSettings.SettingsId)!;
        Assert.False(here.HighContrast);
        Assert.Null(here.NotifyAt);
        Assert.Equal(nextPersonHasSettings ? ThemeMode.Light : ThemeMode.System, here.Theme);
        Assert.Empty(phone.Pending);
        Assert.Null(phone.EditOwner);
        Assert.Equal(Viewer.PersonId, (await phone.GetSettingsBaseAsync())!.PersonId);
        if (nextPersonHasSettings)
            Assert.False((await other.GetSettingsAsync())!.Value.GetProperty("highContrast").GetBoolean());
    }

    [Fact]
    public async Task A_settings_edit_left_at_sign_out_is_sent_when_the_same_person_signs_in_again()
    {
        await SignOutWithAnEditWaitingAsync(nextPersonHasSettings: true);

        await Sync(phone);

        var kept = (await server.GetSettingsAsync())!.Value;
        Assert.True(kept.GetProperty("highContrast").GetBoolean());
        Assert.Equal("09:00:00", kept.GetProperty("notifyAt").GetString());
        Assert.Empty(phone.Pending);
        Assert.Null(phone.EditOwner);
    }

    [Fact]
    public async Task A_settings_edit_made_after_sign_out_belongs_to_whoever_signs_in()
    {
        var other = await SignOutWithAnEditWaitingAsync(nextPersonHasSettings: true);
        var local = phone.Get<UserSettings>(SyncKinds.Settings, UserSettings.SettingsId)!;
        local.Language = "da";
        local.UpdatedAt = Monday.AddMinutes(2);
        phone.Save(SyncKinds.Settings, local);

        await new SyncService(phone, other, new FixedTime(other.Now)).SyncAsync(collectionId, Viewer);

        var kept = (await other.GetSettingsAsync())!.Value;
        Assert.Equal("da", kept.GetProperty("language").GetString());
        Assert.Equal("Light", kept.GetProperty("theme").GetString());

        // The other person's edit was in the record too, and doesn't come along with this one
        Assert.False(kept.GetProperty("highContrast").GetBoolean());
        Assert.Empty(phone.Pending);
        Assert.Null(phone.EditOwner);
    }

    [Fact]
    public async Task A_failed_send_of_an_edit_made_after_sign_out_still_leaves_the_other_persons_edit_out()
    {
        var other = await SignOutWithAnEditWaitingAsync(nextPersonHasSettings: true);
        var local = phone.Get<UserSettings>(SyncKinds.Settings, UserSettings.SettingsId)!;
        local.Language = "da";
        local.UpdatedAt = Monday.AddMinutes(2);
        phone.Save(SyncKinds.Settings, local);
        other.FailSettingsPuts = true;
        var sync = new SyncService(phone, other, new FixedTime(other.Now));
        await Assert.ThrowsAsync<HttpRequestException>(() => sync.SyncAsync(collectionId, Viewer));
        Assert.False(phone.Get<UserSettings>(SyncKinds.Settings, UserSettings.SettingsId)!.HighContrast);
        Assert.Equal(Viewer.PersonId, phone.EditOwner!.PersonId);

        other.FailSettingsPuts = false;
        await sync.SyncAsync(collectionId, Viewer);

        var kept = (await other.GetSettingsAsync())!.Value;
        Assert.Equal("da", kept.GetProperty("language").GetString());
        Assert.False(kept.GetProperty("highContrast").GetBoolean());
        Assert.Empty(phone.Pending);
    }

    [Fact]
    public async Task The_note_of_whose_edit_is_waiting_holds_the_record_and_the_change_mark()
    {
        await SignOutWithAnEditWaitingAsync(nextPersonHasSettings: false);

        Assert.Equal(Editor.PersonId, phone.EditOwner!.PersonId);
        Assert.Equal(phone.Pending.Single().Value, phone.EditOwner.Mark);
        Assert.True(JsonElement.DeepEquals(phone.Records[(SyncKinds.Settings, UserSettings.SettingsId)], phone.EditOwner.Data!.Value));
    }

    [Fact]
    public async Task A_cancelled_settings_send_sends_nothing()
    {
        await Sync(phone);
        phone.Save(SyncKinds.Settings, new UserSettings { Language = "da", UpdatedAt = Monday });
        using var cancelled = new CancellationTokenSource();
        await cancelled.CancelAsync();

        await Assert.ThrowsAnyAsync<OperationCanceledException>(() =>
            new SyncService(phone, server, new FixedTime(server.Now)).SyncSettingsOnlyAsync(Editor.PersonId, cancelled.Token));

        Assert.Null(await server.GetSettingsAsync());
        Assert.Single(phone.Pending);
    }

    [Fact]
    public async Task A_first_sync_that_stops_early_does_not_put_defaults_over_the_persons_settings()
    {
        await server.PutSettingsAsync(Json(new UserSettings { Theme = ThemeMode.Dark, NotifyAt = new TimeOnly(7, 0), UpdatedAt = Monday }));
        // A new install that picked Danish before signing in
        phone.Save(SyncKinds.Settings, new UserSettings { Language = "da", UpdatedAt = Monday.AddHours(1) });
        server.FailPulls = true;
        await Assert.ThrowsAsync<HttpRequestException>(() => Sync(phone));
        server.FailPulls = false;

        await Sync(phone);

        var kept = (await server.GetSettingsAsync())!.Value;
        Assert.Equal("Dark", kept.GetProperty("theme").GetString());
        Assert.Equal("07:00:00", kept.GetProperty("notifyAt").GetString());
        Assert.Equal("da", kept.GetProperty("language").GetString());
        Assert.Empty(phone.Pending);
    }

    [Fact]
    public async Task Signing_out_does_not_note_an_owner_when_nothing_is_waiting()
    {
        await Sync(phone);

        await new SyncService(phone, server, new FixedTime(server.Now)).NoteSettingsEditOwnerAsync(Editor.PersonId);

        Assert.Null(phone.EditOwner);
    }

    [Theory]
    [InlineData(true, true)]
    [InlineData(true, false)]
    [InlineData(false, true)]
    [InlineData(false, false)]
    public async Task A_failed_send_after_an_account_change_still_shows_the_new_persons_settings(bool nextPersonHasSettings, bool throws)
    {
        var other = new FakeSyncServer();
        await server.PutSettingsAsync(Json(new UserSettings { Theme = ThemeMode.Dark, NotifyAt = new TimeOnly(9, 0), UpdatedAt = Monday }));
        if (nextPersonHasSettings)
            await other.PutSettingsAsync(Json(new UserSettings { Theme = ThemeMode.Light, HighContrast = true, UpdatedAt = Monday }));
        await Sync(phone);
        phone.State = null;
        var local = phone.Get<UserSettings>(SyncKinds.Settings, UserSettings.SettingsId)!;
        local.Language = "da";
        local.UpdatedAt = Monday.AddMinutes(1);
        phone.Save(SyncKinds.Settings, local);
        other.FailSettingsPuts = throws;
        other.RefuseSettingsPuts = !throws;
        var sync = new SyncService(phone, other, new FixedTime(other.Now));

        if (throws)
            await Assert.ThrowsAsync<HttpRequestException>(() => sync.SyncAsync(collectionId, Viewer));
        else
            Assert.Equal(1, (await sync.SyncAsync(collectionId, Viewer)).Refused);

        var here = phone.Get<UserSettings>(SyncKinds.Settings, UserSettings.SettingsId)!;
        Assert.Equal(nextPersonHasSettings ? ThemeMode.Light : ThemeMode.System, here.Theme);
        Assert.Equal(nextPersonHasSettings, here.HighContrast);
        Assert.Null(here.NotifyAt);
        Assert.Equal("da", here.Language);
        Assert.Single(phone.Pending);
        Assert.Equal(Viewer.PersonId, (await phone.GetSettingsBaseAsync())!.PersonId);

        other.FailSettingsPuts = false;
        other.RefuseSettingsPuts = false;
        await sync.SyncAsync(collectionId, Viewer);

        var kept = (await other.GetSettingsAsync())!.Value;
        Assert.Equal("da", kept.GetProperty("language").GetString());
        Assert.Equal(nextPersonHasSettings ? "Light" : "System", kept.GetProperty("theme").GetString());
        Assert.Equal(nextPersonHasSettings, kept.GetProperty("highContrast").GetBoolean());
        Assert.Equal(JsonValueKind.Null, kept.GetProperty("notifyAt").ValueKind);
        Assert.Empty(phone.Pending);
    }

    [Fact]
    public async Task A_viewer_gets_the_changes_but_only_sends_their_own_settings()
    {
        var plant = Plant("Monstera", Monday);
        computer.Save(Plants, plant);
        await Sync(computer);

        phone.Save(Plants, Plant("Edited by the sitter", Monday.AddHours(1), plant.Id));
        phone.Save(SyncKinds.Settings, new UserSettings { Theme = ThemeMode.Dark, UpdatedAt = Monday });
        server.Pushed.Clear();
        var result = await Sync(phone, canEdit: false);

        Assert.Empty(server.Pushed);
        Assert.Equal(1, result.Sent);
        Assert.NotNull(await server.GetSettingsAsync());
        Assert.Equal("Monstera", server.Find(collectionId, Plants, plant.Id)?.GetProperty("nickname").GetString());

        // What a viewer can't send comes off the list, and stays here as it is
        Assert.Empty(phone.Pending);
        Assert.Equal("Edited by the sitter", phone.Get<Plant>(Plants, plant.Id)?.Nickname);
    }

    [Fact]
    public async Task Fetching_carries_on_until_there_is_no_more()
    {
        server.PageSize = 2;
        for (var i = 0; i < 5; i++)
            server.Add(collectionId, Plants, Json(Plant($"Plant {i}", Monday)));

        var result = await Sync(phone);

        Assert.Equal(5, result.Received);
        Assert.Equal(5, phone.Records.Count);
        Assert.Equal(5, phone.State?.Cursor);
    }

    [Fact]
    public async Task Sending_carries_on_past_one_batch()
    {
        for (var i = 0; i < SyncRules.BatchSize + 5; i++)
            phone.Keep(Plants, Plant($"Plant {i}", Monday));

        var result = await Sync(phone);

        Assert.Equal(SyncRules.BatchSize + 5, result.Sent);
        Assert.Equal(SyncRules.BatchSize + 5, server.Pushed.Count);
        Assert.Empty(phone.Pending);
    }

    [Fact]
    public async Task A_kind_this_version_of_the_app_doesnt_know_is_skipped()
    {
        server.Add(collectionId, "compostBins", Json(Plant("Not a plant", Monday)));
        server.Add(collectionId, Plants, Json(Plant("Monstera", Monday)));

        var result = await Sync(phone);

        Assert.Equal(1, result.Received);
        Assert.DoesNotContain(phone.Records.Keys, k => k.Kind == "compostBins");
    }

    [Fact]
    public async Task Everything_is_fetched_again_once_the_app_knows_more_kinds()
    {
        var plant = Plant("Monstera", Monday);
        server.Add(collectionId, Plants, Json(plant));
        phone.State = new SyncState(collectionId, 1, "plants,settings");

        await Sync(phone);

        Assert.NotNull(phone.Get<Plant>(Plants, plant.Id));
        Assert.Equal(string.Join(",", SyncKinds.All), phone.State?.Kinds);
    }

    [Fact]
    public async Task Syncing_with_another_collection_sends_everything_here_to_it()
    {
        var plant = Plant("Monstera", Monday);
        phone.Keep(Plants, plant);
        await Sync(phone);

        var other = Guid.NewGuid();
        await new SyncService(phone, server).SyncAsync(other, Editor);

        Assert.NotNull(server.Find(other, Plants, plant.Id));
        Assert.Equal(other, phone.State?.CollectionId);
    }

    [Fact]
    public async Task A_broken_record_from_the_server_is_skipped()
    {
        server.Add(collectionId, Plants, JsonSerializer.SerializeToElement(new { id = Guid.NewGuid(), nickname = "No date" }));
        server.Add(collectionId, Plants, Json(Plant("Monstera", Monday)));

        var result = await Sync(phone);

        Assert.Equal(1, result.Received);
    }

    [Fact]
    public async Task A_refused_change_stays_on_the_list_without_holding_up_the_rest()
    {
        var future = Plant("From a clock that is ahead", server.Now.AddDays(2));
        var fine = Plant("Monstera", Monday);
        phone.Save(Plants, future);
        phone.Save(Plants, fine);

        var result = await Sync(phone);

        Assert.Equal(1, result.Refused);
        Assert.Equal(1, result.Sent);
        Assert.NotNull(server.Find(collectionId, Plants, fine.Id));
        Assert.Null(server.Find(collectionId, Plants, future.Id));
        Assert.Equal((Plants, future.Id), Assert.Single(phone.Pending).Key);
    }

    [Fact]
    public async Task A_refused_change_goes_through_once_the_server_takes_it()
    {
        var plant = Plant("From a clock that is ahead", server.Now.AddDays(2));
        phone.Save(Plants, plant);
        await Sync(phone);

        server.Now = server.Now.AddDays(2);
        var result = await Sync(phone);

        Assert.Equal(0, result.Refused);
        Assert.NotNull(server.Find(collectionId, Plants, plant.Id));
        Assert.Empty(phone.Pending);
    }

    [Fact]
    public async Task Refused_settings_stay_on_the_list()
    {
        phone.Save(SyncKinds.Settings, new UserSettings { Theme = ThemeMode.Dark, UpdatedAt = server.Now.AddDays(2) });

        var result = await Sync(phone);

        Assert.Equal(1, result.Refused);
        Assert.Null(await server.GetSettingsAsync());
        Assert.Single(phone.Pending);
    }

    [Fact]
    public async Task A_device_ahead_of_the_server_sends_everything_again()
    {
        var plant = Plant("Monstera", Monday);
        phone.Save(Plants, plant);
        await Sync(phone);
        await Sync(phone);

        server.Forget();
        await Sync(phone);

        Assert.NotNull(server.Find(collectionId, Plants, plant.Id));
        Assert.Empty(phone.Pending);
    }

    [Fact]
    public async Task Two_different_versions_from_the_same_moment_settle_on_the_same_one()
    {
        var id = Guid.NewGuid();
        await Sync(phone);
        await Sync(computer);
        phone.Save(Plants, Plant("Aloe", Monday, id));
        computer.Save(Plants, Plant("Zamioculcas", Monday, id));

        await Sync(phone);
        await Sync(computer);
        await Sync(phone);

        Assert.Equal("Zamioculcas", phone.Get<Plant>(Plants, id)?.Nickname);
        Assert.Equal("Zamioculcas", computer.Get<Plant>(Plants, id)?.Nickname);
        Assert.Empty(phone.Pending);
        Assert.Empty(computer.Pending);
    }

    [Fact]
    public async Task The_same_version_written_differently_is_left_alone()
    {
        var plant = Plant("Kalanchoë", Monday);
        server.Add(collectionId, Plants, JsonSerializer.Deserialize<JsonElement>(Json(plant).GetRawText().Replace("ë", "\\u00EB")));
        phone.Keep(Plants, plant);
        phone.State = new SyncState(collectionId, 0, string.Join(",", SyncKinds.All));

        var result = await Sync(phone);

        Assert.Equal(0, result.Received);
    }

    [Fact]
    public void Every_kind_of_record_in_a_backup_syncs()
    {
        // A new store goes in BackupData, so this catches one left out of SyncKinds
        var inBackups = typeof(Backup.BackupData).GetProperties()
            .Where(p => p.PropertyType.IsGenericType && p.PropertyType.GetGenericTypeDefinition() == typeof(List<>))
            .Select(p => JsonNamingPolicy.CamelCase.ConvertName(p.Name))
            .Order();

        Assert.Equal(inBackups, SyncKinds.All.Order());
    }
}
