using System.Text.Json;
using Stikling.Core.Backup;
using Stikling.Core.Care;
using Stikling.Core.Measurements;
using Stikling.Core.Models;
using Stikling.Core.People;
using Stikling.Core.Pots;
using Stikling.Core.Sellers;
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

    private Task<SyncResult> Sync(FakeSyncStore device, bool canEdit = true, Func<Task>? settingsReplaced = null) =>
        new SyncService(device, server, new FixedTime(server.Now), settingsReplaced: settingsReplaced).SyncAsync(collectionId, canEdit ? Editor : Viewer);

    private static Plant Plant(string nickname, DateTimeOffset updatedAt, Guid? id = null) =>
        new() { Id = id ?? Guid.NewGuid(), Nickname = nickname, CreatedAt = Monday, UpdatedAt = updatedAt };

    private static JsonElement Json(object record) =>
        JsonSerializer.SerializeToElement(record, record.GetType(), FakeSyncStore.Json);

    [Theory]
    [InlineData(CollectionRole.Viewer)]
    [InlineData(CollectionRole.Helper)]
    public async Task Starting_over_only_counts_changes_missing_on_the_server(CollectionRole role)
    {
        var same = Plant("Hoya", Monday);
        var local = Plant("Fern", Monday);
        computer.Keep(Plants, same);
        await Sync(computer);
        phone.Keep(Plants, same);
        phone.Keep(Plants, local);

        var result = await new SyncService(phone, server).SyncAsync(collectionId, new MemberAccess(Guid.NewGuid(), role, false, false));

        Assert.Equal(1, result.Blocked);
        Assert.Equal(0, result.Received);
        Assert.Single(phone.Pending);
        Assert.NotNull(phone.Get<Plant>(Plants, local.Id));
    }

    [Fact]
    public async Task Starting_over_recognises_stripped_deletions_and_the_author_added_by_the_server()
    {
        var deleted = Plant("Hoya", Monday);
        deleted.DeletedAt = Monday;
        phone.Keep(Plants, deleted);
        server.Add(collectionId, Plants, JsonElement.Parse(SyncRules.AsStored(Plants, Json(deleted))));
        var id = Guid.NewGuid();
        var log = Json(new { id, updatedAt = Monday, createdBy = (Guid?)null });
        phone.Records[("careLogs", id)] = log;
        server.Add(collectionId, "careLogs", log, Editor.PersonId);

        var result = await Sync(phone, canEdit: false);

        Assert.Equal(0, result.Blocked);
        Assert.Empty(phone.Pending);
        Assert.Equal("Hoya", phone.Get<Plant>(Plants, deleted.Id)!.Nickname);
        Assert.Equal(Editor.PersonId, phone.Records[("careLogs", id)].GetProperty("createdBy").GetGuid());
    }

    [Fact]
    public async Task Records_inferred_during_an_interrupted_upload_give_way_when_it_finishes()
    {
        var plants = new FakePlantRepository();
        var batches = new FakePropagationRepository();
        var sellers = new FakeSellerRepository();
        var pots = new FakePotRepository();
        var subjects = new[] { "Oak", "Elm", "Ash" }.Select(name =>
        {
            var plant = Plant("Fern", Monday);
            plant.Source = name;
            return plant;
        }).ToArray();
        var batch = new Propagation { Container = "Jar", CreatedAt = Monday, UpdatedAt = Monday };
        var oak = SellerName.IdFor("Oak");
        var waiting = new Seller[]
        {
            new() { Id = oak, Name = "Renamed", UpdatedAt = Monday },
            new() { Id = SellerName.IdFor("Elm"), Name = "Elm", MergedIntoId = oak, DeletedAt = Monday, UpdatedAt = Monday },
            new() { Id = SellerName.IdFor("Ash"), Name = "Ash", DeletedAt = Monday, UpdatedAt = Monday }
        };
        var jar = new Pot { Id = ContainerName.IdFor("Jar"), Name = "Jar", ForPropagation = true, Owned = 7, UpdatedAt = Monday };
        foreach (var plant in subjects) phone.Keep(Plants, plant);
        phone.Keep("propagations", batch);
        foreach (var seller in waiting) phone.Keep("sellers", seller);
        phone.Keep("pots", jar);

        // Only the subjects have reached the server when the second device joins.
        await server.PushAsync(collectionId, [.. subjects.Select(p => new SyncRecord(Plants, Json(p))),
            new SyncRecord("propagations", Json(batch))]);
        await Sync(computer);
        foreach (var plant in subjects) plants.Plants.Add(plant.Id, computer.Get<Plant>(Plants, plant.Id)!);
        batches.Propagations.Add(batch.Id, computer.Get<Propagation>("propagations", batch.Id)!);
        Assert.Equal(3, await new SellerService(sellers, plants, batches).AdoptSourcesAsync());
        Assert.Equal(1, await new PotService(pots, plants, new FakePhotoRepository(), batches).AdoptContainersAsync());
        foreach (var seller in sellers.Sellers.Values) computer.Save("sellers", seller);
        computer.Save("pots", pots.Pots[jar.Id]);
        await Sync(computer);
        foreach (var item in waiting.Cast<Entity>().Append(jar))
        {
            var made = server.Find(collectionId, item is Pot ? "pots" : "sellers", item.Id)!.Value;
            Assert.Equal(DateTimeOffset.UnixEpoch, made.GetProperty("createdAt").GetDateTimeOffset());
            Assert.Equal(DateTimeOffset.UnixEpoch, made.GetProperty("updatedAt").GetDateTimeOffset());
        }

        await Sync(phone);
        await Sync(computer);
        foreach (var device in new[] { phone, computer })
        {
            Assert.Equal("Renamed", device.Get<Seller>("sellers", oak)?.Name);
            Assert.Equal(oak, device.Get<Seller>("sellers", waiting[1].Id)?.MergedIntoId);
            Assert.True(device.Get<Seller>("sellers", waiting[2].Id)?.IsDeleted);
            Assert.Equal(7, device.Get<Pot>("pots", jar.Id)?.Owned);
        }
        foreach (var seller in waiting)
            Assert.True(JsonElement.DeepEquals(JsonSerializer.Deserialize<JsonElement>(SyncRules.AsStored("sellers", Json(seller))),
                server.Find(collectionId, "sellers", seller.Id)!.Value));
        Assert.Equal(7, server.Find(collectionId, "pots", jar.Id)!.Value.GetProperty("owned").GetInt32());
    }

    [Fact]
    public async Task Different_inferred_counts_settle_the_same_way_in_sync_and_restore()
    {
        async Task<Pot> Infer(int count)
        {
            var batches = new FakePropagationRepository();
            for (var i = 0; i < count; i++)
            {
                var batch = new Propagation { Container = "Jar" };
                batches.Propagations.Add(batch.Id, batch);
            }
            var pots = new FakePotRepository();
            await new PotService(pots, new FakePlantRepository(), new FakePhotoRepository(), batches).AdoptContainersAsync();
            return Assert.Single(pots.Pots.Values);
        }

        var two = await Infer(2);
        var nine = await Infer(9);
        var ten = await Infer(10);
        Assert.Equal(2, two.Owned);
        Assert.Equal(9, nine.Owned);
        Assert.Equal(10, ten.Owned);
        Assert.Equal(DateTimeOffset.UnixEpoch, two.UpdatedAt);
        Assert.Equal(DateTimeOffset.UnixEpoch, nine.UpdatedAt);
        Assert.Equal(DateTimeOffset.UnixEpoch, ten.UpdatedAt);
        phone.Keep("pots", two);
        computer.Keep("pots", ten);
        await Sync(phone);
        await Sync(computer);
        await Sync(phone);
        Assert.Equal(10, phone.Get<Pot>("pots", two.Id)?.Owned);
        Assert.Equal(10, computer.Get<Pot>("pots", two.Id)?.Owned);
        Assert.Same(ten, Assert.Single(BackupMerge.Merge<Pot>([two], [ten], Monday).ToSave));
        Assert.Empty(BackupMerge.Merge<Pot>([ten], [nine], Monday).ToSave);
    }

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
    public async Task A_removed_own_care_kind_goes_by_its_last_name_on_the_other_devices()
    {
        var kind = new OwnCareKind { Name = "Misted", CountsAs = CareKind.Watered, OnHistory = true, CreatedAt = Monday, UpdatedAt = Monday };
        var entry = new CareLog
        {
            PlantId = Guid.NewGuid(), Kind = CareKind.Watered, OwnKindId = kind.Id, OwnKindName = "Misted",
            CreatedAt = Monday, UpdatedAt = Monday
        };
        phone.Save("ownCareKinds", kind);
        phone.Save("careLogs", entry);
        await Sync(phone);
        await Sync(computer);

        kind.Name = "Fogged";
        kind.UpdatedAt = Monday.AddHours(1);
        phone.Save("ownCareKinds", kind);
        await Sync(phone);
        kind.DeletedAt = kind.UpdatedAt = Monday.AddHours(2);
        phone.Save("ownCareKinds", kind);
        await Sync(phone);
        await Sync(computer);

        // A phone that signs in only after the kind was removed
        var newPhone = new FakeSyncStore();
        await Sync(newPhone);

        foreach (var device in new[] { phone, computer, newPhone })
        {
            var stored = device.Get<OwnCareKind>("ownCareKinds", kind.Id)!;
            Assert.True(stored.IsDeleted);
            Assert.Empty(CareLabels.Lookup([stored]));
            Assert.Equal("Fogged", CareLabels.For(device.Get<CareLog>("careLogs", entry.Id)!, CareLabels.Names([stored]), k => k.ToString()));
        }
        Assert.Equal(["id", "createdAt", "updatedAt", "deletedAt", "name"],
            computer.Records[("ownCareKinds", kind.Id)].EnumerateObject().Select(p => p.Name));
    }

    [Fact]
    public async Task A_removed_own_measurement_kind_goes_by_its_last_name_on_the_other_devices()
    {
        var kind = new OwnMeasureKind { Name = "Nodes", IsLength = true, CreatedAt = Monday, UpdatedAt = Monday };
        var note = new TimelineEntry { SubjectType = SubjectType.Plant, SubjectId = Guid.NewGuid(), OccurredAt = Monday };
        var measurement = new Measurement
        {
            SubjectType = SubjectType.Plant, SubjectId = note.SubjectId, EntryId = note.Id, MeasuredAt = Monday,
            OwnKindId = kind.Id, OwnKindName = "Nodes", OwnKindIsLength = true, Value = 4, CreatedAt = Monday, UpdatedAt = Monday
        };
        phone.Save("ownMeasureKinds", kind);
        phone.Save("measurements", measurement);
        await Sync(phone);
        await Sync(computer);

        kind.Name = "Aerial root";
        kind.DeletedAt = kind.UpdatedAt = Monday.AddHours(1);
        phone.Save("ownMeasureKinds", kind);
        await Sync(phone);
        await Sync(computer);

        var measurements = new FakeMeasurementRepository();
        measurements.Measurements[measurement.Id] = computer.Get<Measurement>("measurements", measurement.Id)!;
        var kinds = new FakeOwnMeasureKindRepository();
        kinds.Kinds[kind.Id] = computer.Get<OwnMeasureKind>("ownMeasureKinds", kind.Id)!;
        var service = new MeasurementService(measurements, kinds, new FakeTimelineRepository(), new FixedTime(server.Now));

        var shown = Assert.Single((await service.ForEntriesAsync([note.Id]))[note.Id]);
        Assert.Equal("Aerial root", shown.OwnKindName);
        Assert.True(shown.IsLength);
        Assert.Empty(await service.GetOwnKindsAsync());
        Assert.Equal(["id", "createdAt", "updatedAt", "deletedAt", "name"],
            computer.Records[("ownMeasureKinds", kind.Id)].EnumerateObject().Select(p => p.Name));
    }

    [Theory]
    [InlineData(true)]
    [InlineData(false)]
    public async Task A_kind_the_server_already_stripped_of_its_name_settles_without_being_sent_again(bool namelessFirst)
    {
        var kind = new OwnCareKind { Name = "Fogged", CreatedAt = Monday, UpdatedAt = Monday, DeletedAt = Monday };
        var nameless = Json(new { kind.Id, kind.CreatedAt, kind.UpdatedAt, kind.DeletedAt });
        phone.Save("ownCareKinds", kind);
        computer.Records[("ownCareKinds", kind.Id)] = nameless;
        computer.Pending[("ownCareKinds", kind.Id)] = kind.UpdatedAt.ToString("O");

        await Sync(namelessFirst ? computer : phone);
        await Sync(namelessFirst ? phone : computer);
        FakeSyncStore[] devices = [phone, computer];
        foreach (var device in devices)
            await Sync(device);

        // The same one wins whichever came first, and each device keeps the copy it had
        Assert.False(server.Find(collectionId, "ownCareKinds", kind.Id)!.Value.TryGetProperty("name", out _));
        Assert.Equal("Fogged", phone.Get<OwnCareKind>("ownCareKinds", kind.Id)?.Name);
        foreach (var device in devices)
        {
            var result = await Sync(device);
            Assert.Equal((0, 0), (result.Sent, result.Received));
            Assert.Empty(device.Pending);
        }
    }

    [Theory]
    [InlineData("\"name\":\"Fogged\"", "Fogged")]
    [InlineData("\"NAME\":\"Fogged\"", "Fogged")]
    [InlineData("\"name\":\"Misted\",\"Name\":\"Fogged\"", "Fogged")]
    [InlineData("\"name\":\"Misted\",\"name\":\"Fogged\"", "Fogged")]
    [InlineData("\"name\":\"Misted\",\"Name\":null", null)]
    [InlineData("\"name\":null", null)]
    [InlineData("\"name\":\"  \"", null)]
    [InlineData("\"name\":42", null)]
    [InlineData("\"name\":[\"Fogged\"]", null)]
    [InlineData("\"name\":\"\\ud800\"", null)]
    [InlineData("\"\\ud800\":1,\"name\":\"Fogged\"", "Fogged")]
    [InlineData("\"notes\":\"Fogged\"", null)]
    public void A_removed_own_kind_keeps_only_a_name_that_can_be_shown(string fields, string? expected)
    {
        var data = JsonElement.Parse($$"""{ {{fields}},"color":1,"id":"{{Guid.NewGuid()}}","createdAt":"{{Monday:O}}","updatedAt":"{{Monday:O}}","deletedAt":"{{Monday:O}}"}""");

        foreach (var kind in new[] { "ownCareKinds", "ownMeasureKinds" })
        {
            var stored = SyncRules.AsStored(kind, data);

            var read = JsonElement.Parse(stored);
            Assert.Equal(expected, read.TryGetProperty("name", out var name) ? name.GetString() : null);
            Assert.Equal(expected is null ? 4 : 5, read.EnumerateObject().Count());
            Assert.Equal(stored, SyncRules.AsStored(kind, read));
        }
    }

    [Fact]
    public void A_name_longer_than_the_field_takes_is_dropped_and_not_cut()
    {
        static bool Keeps(int length) =>
            JsonElement.Parse(SyncRules.AsStored("ownCareKinds", Json(new { Id = Guid.NewGuid(), UpdatedAt = Monday, DeletedAt = Monday, Name = new string('x', length) })))
                .TryGetProperty("name", out _);

        Assert.True(Keeps(SyncRules.MaxKeptNameLength));
        Assert.False(Keeps(SyncRules.MaxKeptNameLength + 1));
    }

    [Fact]
    public void A_removed_kind_is_stored_the_same_after_a_backup_round_trip()
    {
        foreach (var name in new[] { "Fogged", "" })
        {
            var kind = new OwnCareKind { Name = name, CreatedAt = Monday, UpdatedAt = Monday, DeletedAt = Monday };
            var stored = SyncRules.AsStored("ownCareKinds", Json(kind));

            // A backup writes the typed record, so a missing name comes back as an empty one
            var restored = JsonElement.Parse(stored).Deserialize<OwnCareKind>(FakeSyncStore.Json)!;
            Assert.Equal(stored, SyncRules.AsStored("ownCareKinds", Json(restored)));
        }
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
    public async Task Settings_left_by_a_deleted_account_never_replace_the_ones_the_person_has()
    {
        computer.Save(SyncKinds.Settings, new UserSettings { Theme = ThemeMode.Dark, UpdatedAt = Monday });
        await Sync(computer);
        phone.Save(SyncKinds.Settings, new UserSettings { Theme = ThemeMode.Light, UpdatedAt = Monday.AddDays(1) });
        phone.InheritedSettings = true;

        var replaced = 0;

        var result = await Sync(phone, settingsReplaced: Heard);

        Assert.True(result.Received > 0);
        Assert.Equal(1, replaced);
        await Sync(phone, settingsReplaced: Heard);
        Assert.Equal(1, replaced);
        Assert.Equal(ThemeMode.Dark, phone.Get<UserSettings>(SyncKinds.Settings, UserSettings.SettingsId)?.Theme);
        Assert.Equal("Dark", (await server.GetSettingsAsync())!.Value.GetProperty("theme").GetString());
        Assert.Empty(phone.Pending);

        Task Heard()
        {
            replaced++;
            return Task.CompletedTask;
        }
    }

    [Fact]
    public async Task Settings_left_by_a_deleted_account_follow_a_person_who_has_none()
    {
        phone.Save(SyncKinds.Settings, new UserSettings { Theme = ThemeMode.Dark, UpdatedAt = Monday });
        phone.InheritedSettings = true;

        await Sync(phone);

        Assert.Equal("Dark", (await server.GetSettingsAsync())!.Value.GetProperty("theme").GetString());
    }

    [Theory]
    [InlineData(true)]
    [InlineData(false)]
    public async Task An_edit_after_an_interrupted_first_inherited_upload_survives_the_next_pull(bool lostReply)
    {
        phone.Save(SyncKinds.Settings, new UserSettings { Theme = ThemeMode.Dark, UpdatedAt = Monday });
        phone.InheritedSettings = true;
        phone.Save(Plants, Plant("Fern", Monday));
        if (lostReply)
            server.AfterPutSettings = () => throw new HttpRequestException("Lost the reply");
        else
            server.BeforePush = () => throw new HttpRequestException("Failed to send plants");

        await Assert.ThrowsAsync<HttpRequestException>(() => Sync(phone));
        server.AfterPutSettings = null;
        server.BeforePush = null;
        phone.Save(SyncKinds.Settings, new UserSettings { Theme = ThemeMode.Light, UpdatedAt = Monday.AddHours(1) });
        await Sync(phone);

        Assert.Equal("Light", (await server.GetSettingsAsync())!.Value.GetProperty("theme").GetString());
        Assert.False(phone.InheritedSettings);
        Assert.Empty(phone.Pending);
    }

    [Fact]
    public async Task A_412_from_another_tabs_inherited_upload_does_not_acknowledge_the_edit_it_refused()
    {
        var original = new UserSettings { Theme = ThemeMode.Dark, UpdatedAt = Monday };
        phone.Save(SyncKinds.Settings, original);
        phone.InheritedSettings = true;
        await phone.GetPendingAsync([SyncKinds.Settings], 1);
        phone.Save(SyncKinds.Settings, new UserSettings { Theme = ThemeMode.Light, UpdatedAt = Monday.AddHours(1) });
        CreateSettingsBeforeTheFirstPut(original);

        await Sync(phone);
        await Sync(phone);

        Assert.Equal("Light", (await server.GetSettingsAsync())!.Value.GetProperty("theme").GetString());
        Assert.Empty(phone.Pending);
    }

    [Fact]
    public async Task Settings_left_by_a_deleted_account_give_way_to_first_settings_from_another_device_in_the_meantime()
    {
        CreateSettingsBeforeTheFirstPut(new UserSettings { UpdatedAt = Monday, HighContrast = true });
        phone.Save(SyncKinds.Settings, new UserSettings { UpdatedAt = Monday.AddDays(1), Theme = ThemeMode.Dark });
        phone.InheritedSettings = true;

        var replaced = false;
        await Sync(phone, settingsReplaced: () =>
        {
            replaced = true;
            return Task.CompletedTask;
        });
        Assert.True(replaced);

        var kept = (await server.GetSettingsAsync())!.Value;
        Assert.True(kept.GetProperty("highContrast").GetBoolean());
        Assert.NotEqual("Dark", kept.GetProperty("theme").GetString());
        Assert.True(JsonElement.DeepEquals(kept, phone.Records[(SyncKinds.Settings, UserSettings.SettingsId)]));
        Assert.Empty(phone.Pending);
    }

    /// <summary>Another device creates the settings after this one has seen there are none.</summary>
    private void CreateSettingsBeforeTheFirstPut(UserSettings theirs) =>
        server.BeforePutSettings = () =>
        {
            server.BeforePutSettings = null;
            server.PutSettingsAsync(Json(theirs)).GetAwaiter().GetResult();
            server.FirstSettingsPuts.Clear();
        };

    [Fact]
    public async Task First_settings_that_lose_the_race_only_add_what_was_changed_here()
    {
        CreateSettingsBeforeTheFirstPut(new UserSettings
        {
            CreatedAt = Monday, UpdatedAt = server.Now, Theme = ThemeMode.Dark, HighContrast = true,
            ExtensionData = new() { ["future"] = JsonSerializer.SerializeToElement(new { nested = new[] { 1, 2 } }) }
        });
        phone.Save(SyncKinds.Settings, new UserSettings
        {
            CreatedAt = Monday.AddHours(1), UpdatedAt = Monday.AddHours(1), Language = "da",
            ExtensionData = new() { ["future"] = JsonSerializer.SerializeToElement(false), ["here"] = JsonSerializer.SerializeToElement(1) }
        });

        var result = await Sync(phone);

        Assert.Equal(new SyncResult(1, 1, 0), result);
        Assert.Equal([true, false], server.FirstSettingsPuts);
        var kept = (await server.GetSettingsAsync())!.Value;
        Assert.Equal("da", kept.GetProperty("language").GetString());
        Assert.Equal("Dark", kept.GetProperty("theme").GetString());
        Assert.True(kept.GetProperty("highContrast").GetBoolean());
        Assert.Equal("""{"nested":[1,2]}""", kept.GetProperty("future").GetRawText());
        Assert.Equal(1, kept.GetProperty("here").GetInt32());
        Assert.Equal(Monday, kept.GetProperty("createdAt").GetDateTimeOffset());
        Assert.True(kept.GetProperty("updatedAt").GetDateTimeOffset() > server.Now);
        Assert.True(JsonElement.DeepEquals(kept, phone.Records[(SyncKinds.Settings, UserSettings.SettingsId)]));
        Assert.Empty(phone.Pending);
    }

    [Fact]
    public async Task Retrying_an_interrupted_merge_of_first_settings_keeps_both_devices_choices()
    {
        computer.Save(SyncKinds.Settings, new UserSettings { UpdatedAt = Monday, Theme = ThemeMode.Dark });
        CreateSettingsBeforeTheFirstPut(new UserSettings { UpdatedAt = Monday.AddMinutes(1), HighContrast = true });
        var otherDeviceWritesFirst = server.BeforePutSettings!;
        server.BeforePutSettings = () =>
        {
            otherDeviceWritesFirst(); // The conditional PUT gets 412.
            server.BeforePutSettings = () => throw new HttpRequestException("Connection lost during the merged PUT");
        };

        var interruption = await Assert.ThrowsAsync<HttpRequestException>(() => Sync(computer));
        Assert.Null(interruption.StatusCode);
        Assert.Single(computer.Pending);
        server.BeforePutSettings = null;

        await Sync(computer);

        var kept = (await server.GetSettingsAsync())!.Value;
        Assert.True(kept.GetProperty("highContrast").GetBoolean());
        Assert.Equal("Dark", kept.GetProperty("theme").GetString());
        Assert.True(JsonElement.DeepEquals(kept, computer.Records[(SyncKinds.Settings, UserSettings.SettingsId)]));
        Assert.Empty(computer.Pending);
    }

    [Theory]
    [InlineData(false)]
    [InlineData(true)]
    public async Task The_first_fetch_after_a_412_can_fail_even_with_inherited_settings(bool inherited)
    {
        phone.Save(SyncKinds.Settings, new UserSettings { UpdatedAt = Monday.AddHours(1), Theme = ThemeMode.Dark });
        phone.InheritedSettings = inherited;
        CreateSettingsBeforeTheFirstPut(new UserSettings { UpdatedAt = Monday, HighContrast = true });
        var otherDeviceWritesFirst = server.BeforePutSettings!;
        server.BeforePutSettings = () =>
        {
            otherDeviceWritesFirst();
            server.BeforeGetSettings = () => throw new HttpRequestException("Connection lost after the 412");
        };

        await Assert.ThrowsAsync<HttpRequestException>(() => Sync(phone));
        Assert.Single(phone.Pending);
        server.BeforeGetSettings = null;

        var replacements = 0;
        await Sync(phone, settingsReplaced: () =>
        {
            replacements++;
            return Task.CompletedTask;
        });

        Assert.Equal(1, replacements);
        var kept = (await server.GetSettingsAsync())!.Value;
        Assert.True(kept.GetProperty("highContrast").GetBoolean());
        Assert.Equal(inherited ? "System" : "Dark", kept.GetProperty("theme").GetString());
        Assert.True(JsonElement.DeepEquals(kept, phone.Records[(SyncKinds.Settings, UserSettings.SettingsId)]));
        Assert.Empty(phone.Pending);
    }

    [Fact]
    public async Task A_stale_empty_pull_cannot_reopen_a_merge_completed_before_reading_the_queue()
    {
        phone.Save(SyncKinds.Settings, new UserSettings { UpdatedAt = Monday, Theme = ThemeMode.Dark });
        server.AfterGetSettings = async () =>
        {
            server.AfterGetSettings = null;
            CreateSettingsBeforeTheFirstPut(new UserSettings { UpdatedAt = Monday, HighContrast = true });
            var first = server.BeforePutSettings!;
            server.BeforePutSettings = () =>
            {
                first();
                server.AfterPutSettings = () => throw new HttpRequestException("Lost the reply");
            };
            await Assert.ThrowsAsync<HttpRequestException>(() => Sync(phone));
            server.AfterPutSettings = null;
            await server.PutSettingsAsync(Json(new UserSettings { UpdatedAt = server.Now.AddMinutes(1), Theme = ThemeMode.Light }));
        };

        await Sync(phone);
        await Sync(phone);

        Assert.Equal("Light", (await server.GetSettingsAsync())!.Value.GetProperty("theme").GetString());
        Assert.Empty(phone.Pending);
    }

    [Fact]
    public async Task Losing_the_merged_reply_does_not_replay_choices_over_a_later_edit()
    {
        phone.Save(SyncKinds.Settings, new UserSettings { UpdatedAt = Monday, Theme = ThemeMode.Dark, Language = "da" });
        CreateSettingsBeforeTheFirstPut(new UserSettings { UpdatedAt = Monday, HighContrast = true });
        var otherDeviceWritesFirst = server.BeforePutSettings!;
        server.BeforePutSettings = () =>
        {
            otherDeviceWritesFirst();
            server.AfterPutSettings = () => throw new HttpRequestException("Lost the reply");
        };

        await Assert.ThrowsAsync<HttpRequestException>(() => Sync(phone));
        server.AfterPutSettings = null;
        var merged = (await server.GetSettingsAsync())!.Value;
        Assert.True(merged.GetProperty("highContrast").GetBoolean());
        Assert.Equal("Dark", merged.GetProperty("theme").GetString());
        var later = Json(new UserSettings { UpdatedAt = server.Now.AddMinutes(1), Theme = ThemeMode.Light, Language = "en" });
        await server.PutSettingsAsync(later);

        var result = await Sync(phone);

        Assert.Equal(0, result.Sent);
        Assert.True(JsonElement.DeepEquals(later, (await server.GetSettingsAsync())!.Value));
        Assert.True(JsonElement.DeepEquals(later, phone.Records[(SyncKinds.Settings, UserSettings.SettingsId)]));
        Assert.Empty(phone.Pending);
    }

    [Fact]
    public async Task Turning_off_a_setting_just_received_in_the_merge_stays_off()
    {
        phone.Save(SyncKinds.Settings, new UserSettings { UpdatedAt = Monday, Theme = ThemeMode.Dark });
        CreateSettingsBeforeTheFirstPut(new UserSettings { UpdatedAt = Monday, HighContrast = true });
        phone.AfterSavingFromServer = () =>
        {
            phone.AfterSavingFromServer = null;
            var edit = phone.Get<UserSettings>(SyncKinds.Settings, UserSettings.SettingsId)!;
            Assert.True(edit.HighContrast);
            edit.HighContrast = false;
            edit.UpdatedAt = server.Now.AddMinutes(1);
            phone.Save(SyncKinds.Settings, edit);
        };

        await Sync(phone);
        await Sync(phone);

        Assert.False((await server.GetSettingsAsync())!.Value.GetProperty("highContrast").GetBoolean());
        Assert.False(phone.Get<UserSettings>(SyncKinds.Settings, UserSettings.SettingsId)!.HighContrast);
        Assert.Empty(phone.Pending);
    }

    [Fact]
    public async Task A_newer_remote_edit_during_the_merged_upload_wins()
    {
        phone.Save(SyncKinds.Settings, new UserSettings { UpdatedAt = Monday, Theme = ThemeMode.Dark });
        CreateSettingsBeforeTheFirstPut(new UserSettings { UpdatedAt = Monday, HighContrast = true });
        var later = Json(new UserSettings { UpdatedAt = server.Now.AddMinutes(1), HighContrast = true, LargeButtons = true });
        var otherDeviceWritesFirst = server.BeforePutSettings!;
        server.BeforePutSettings = () =>
        {
            otherDeviceWritesFirst();
            server.BeforePutSettings = () =>
            {
                server.BeforePutSettings = null;
                server.PutSettingsAsync(later).GetAwaiter().GetResult();
            };
        };

        await Sync(phone);

        Assert.True(JsonElement.DeepEquals(later, (await server.GetSettingsAsync())!.Value));
        Assert.True(JsonElement.DeepEquals(later, phone.Records[(SyncKinds.Settings, UserSettings.SettingsId)]));
        Assert.Empty(phone.Pending);
    }

    [Fact]
    public async Task An_interrupted_conditional_upload_without_a_412_keeps_the_newest_copy()
    {
        phone.Save(SyncKinds.Settings, new UserSettings { UpdatedAt = Monday, Theme = ThemeMode.Dark });
        server.BeforePutSettings = () => throw new HttpRequestException("Lost the first request");
        await Assert.ThrowsAsync<HttpRequestException>(() => Sync(phone));
        server.BeforePutSettings = null;
        var later = Json(new UserSettings { UpdatedAt = Monday.AddMinutes(1), HighContrast = true });
        await server.PutSettingsAsync(later);

        await Sync(phone);

        Assert.True(JsonElement.DeepEquals(later, (await server.GetSettingsAsync())!.Value));
        Assert.True(JsonElement.DeepEquals(later, phone.Records[(SyncKinds.Settings, UserSettings.SettingsId)]));
        Assert.Empty(phone.Pending);
    }

    [Fact]
    public async Task Retrying_a_merge_keeps_an_edit_back_to_the_default_and_fetches_later_changes()
    {
        phone.Save(SyncKinds.Settings, new UserSettings { UpdatedAt = Monday, Theme = ThemeMode.Dark, Language = "da" });
        CreateSettingsBeforeTheFirstPut(new UserSettings { UpdatedAt = Monday, Theme = ThemeMode.Light });
        var otherDeviceWritesFirst = server.BeforePutSettings!;
        server.BeforePutSettings = () =>
        {
            otherDeviceWritesFirst();
            server.BeforeGetSettings = () =>
            {
                phone.Save(SyncKinds.Settings, new UserSettings { UpdatedAt = Monday.AddMinutes(1), Language = "da", LargeButtons = true });
                throw new HttpRequestException("Connection lost fetching the other settings");
            };
        };

        await Assert.ThrowsAsync<HttpRequestException>(() => Sync(phone));
        server.BeforeGetSettings = null;
        await server.PutSettingsAsync(Json(new UserSettings { UpdatedAt = Monday.AddHours(1), Theme = ThemeMode.Light, HighContrast = true }));

        await Sync(phone);

        var kept = (await server.GetSettingsAsync())!.Value;
        Assert.Equal("System", kept.GetProperty("theme").GetString());
        Assert.Equal("da", kept.GetProperty("language").GetString());
        Assert.True(kept.GetProperty("largeButtons").GetBoolean());
        Assert.True(kept.GetProperty("highContrast").GetBoolean());
        Assert.True(JsonElement.DeepEquals(kept, phone.Records[(SyncKinds.Settings, UserSettings.SettingsId)]));
        Assert.Empty(phone.Pending);

        // A later ordinary edit can turn the other device's choice off again.
        phone.Save(SyncKinds.Settings, new UserSettings { UpdatedAt = server.Now.AddMinutes(1), Language = "da" });
        await Sync(phone);
        Assert.False((await server.GetSettingsAsync())!.Value.GetProperty("highContrast").GetBoolean());
    }

    [Fact]
    public async Task A_same_timestamp_edit_is_merged_locally_before_the_upload()
    {
        CreateSettingsBeforeTheFirstPut(new UserSettings { UpdatedAt = Monday, HighContrast = true, Theme = ThemeMode.Light });
        phone.Save(SyncKinds.Settings, new UserSettings { UpdatedAt = Monday, Language = "da", Theme = ThemeMode.Dark });
        phone.BeforeSavingFromServer = () =>
        {
            phone.BeforeSavingFromServer = null;
            phone.Save(SyncKinds.Settings, new UserSettings { UpdatedAt = Monday, Language = "da" });
            server.BeforePutSettings = () => throw new HttpRequestException("Connection lost during the merged PUT");
        };

        await Assert.ThrowsAsync<HttpRequestException>(() => Sync(phone));
        var pending = Assert.Single(await phone.GetPendingAsync([SyncKinds.Settings], 1)).Data!.Value;
        Assert.Equal("System", pending.GetProperty("theme").GetString());
        Assert.Equal("da", pending.GetProperty("language").GetString());
        Assert.True(pending.GetProperty("highContrast").GetBoolean());
        Assert.Null(await phone.GetFirstSettingsMergeAsync());

        server.BeforePutSettings = null;
        await Sync(phone);

        Assert.True(JsonElement.DeepEquals(pending, (await server.GetSettingsAsync())!.Value));
        Assert.Empty(phone.Pending);
    }

    [Theory]
    [InlineData(System.Net.HttpStatusCode.Unauthorized)]
    [InlineData(System.Net.HttpStatusCode.Gone)]
    [InlineData(null)]
    public async Task An_account_change_during_cleanup_keeps_the_original_upload_error(System.Net.HttpStatusCode? status)
    {
        phone.Save(SyncKinds.Settings, new UserSettings { UpdatedAt = Monday, Theme = ThemeMode.Dark });
        Exception failure = status is null ? new OperationCanceledException() : new HttpRequestException(null, null, status);
        server.BeforePutSettings = () => throw failure;
        phone.BeforeEndingFirstSettings = () => throw new InvalidOperationException("The destination changed");

        Assert.Same(failure, await Record.ExceptionAsync(() => Sync(phone)));
        Assert.Single(phone.Pending);
    }

    [Fact]
    public async Task An_empty_pull_from_before_a_lost_reply_cannot_replay_the_upload()
    {
        phone.Save(SyncKinds.Settings, new UserSettings { UpdatedAt = Monday, Theme = ThemeMode.Dark });
        var later = Json(new UserSettings { UpdatedAt = Monday.AddMinutes(1), Theme = ThemeMode.Light });
        server.AfterGetSettings = async () =>
        {
            server.AfterGetSettings = null;
            server.AfterPutSettings = () => throw new HttpRequestException("Lost the reply");
            await Assert.ThrowsAsync<HttpRequestException>(() => Sync(phone));
            server.AfterPutSettings = null;
            await server.PutSettingsAsync(later);
        };

        await Sync(phone);
        await Sync(phone);

        Assert.Single(server.FirstSettingsPuts, first => first);
        Assert.True(JsonElement.DeepEquals(later, phone.Records[(SyncKinds.Settings, UserSettings.SettingsId)]));
        Assert.Empty(phone.Pending);
    }

    [Fact]
    public async Task A_tab_waiting_for_success_does_not_merge_over_a_later_remote_choice()
    {
        phone.Save(SyncKinds.Settings, new UserSettings { UpdatedAt = Monday, Theme = ThemeMode.Dark });
        var later = Json(new UserSettings { UpdatedAt = Monday.AddMinutes(1), Theme = ThemeMode.Light });
        server.AfterPutSettings = () =>
        {
            server.AfterPutSettings = null;
            server.PutSettingsAsync(later).GetAwaiter().GetResult();
            Sync(phone).GetAwaiter().GetResult();
        };

        await Sync(phone);
        await Sync(phone);

        Assert.True(JsonElement.DeepEquals(later, (await server.GetSettingsAsync())!.Value));
        Assert.True(JsonElement.DeepEquals(later, phone.Records[(SyncKinds.Settings, UserSettings.SettingsId)]));
        Assert.Empty(phone.Pending);
    }

    [Fact]
    public async Task A_second_tab_pulling_before_the_412_keeps_both_choices()
    {
        phone.Save(SyncKinds.Settings, new UserSettings { UpdatedAt = Monday, Theme = ThemeMode.Dark });
        server.BeforePutSettings = () =>
        {
            server.BeforePutSettings = null;
            server.PutSettingsAsync(Json(new UserSettings { UpdatedAt = Monday.AddMinutes(1), HighContrast = true }))
                .GetAwaiter().GetResult();
            Sync(phone).GetAwaiter().GetResult();
        };

        await Sync(phone);

        var kept = (await server.GetSettingsAsync())!.Value;
        Assert.Equal("Dark", kept.GetProperty("theme").GetString());
        Assert.True(kept.GetProperty("highContrast").GetBoolean());
        Assert.Empty(phone.Pending);
    }

    [Fact]
    public async Task A_second_conditional_upload_cannot_reapply_a_choice_reset_during_the_first()
    {
        phone.Save(SyncKinds.Settings, new UserSettings { UpdatedAt = Monday, Theme = ThemeMode.Dark });
        server.BeforePutSettings = () =>
        {
            server.BeforePutSettings = null;
            phone.Save(SyncKinds.Settings, new UserSettings { UpdatedAt = Monday.AddMinutes(1) });
            Sync(phone).GetAwaiter().GetResult();
        };

        await Sync(phone);
        await Sync(phone);

        Assert.Single(server.FirstSettingsPuts, first => first);
        Assert.Equal("System", (await server.GetSettingsAsync())!.Value.GetProperty("theme").GetString());
        Assert.Empty(phone.Pending);
    }

    [Fact]
    public async Task An_edit_while_the_conditional_upload_is_in_flight_still_belongs_to_the_merge()
    {
        phone.Save(SyncKinds.Settings, new UserSettings { UpdatedAt = Monday, Theme = ThemeMode.Dark });
        CreateSettingsBeforeTheFirstPut(new UserSettings { UpdatedAt = Monday, HighContrast = true, Theme = ThemeMode.Light });
        var otherDeviceWritesFirst = server.BeforePutSettings!;
        server.BeforePutSettings = () =>
        {
            otherDeviceWritesFirst();
            phone.Save(SyncKinds.Settings, new UserSettings { UpdatedAt = Monday.AddMinutes(1) });
        };

        await Sync(phone);

        var kept = (await server.GetSettingsAsync())!.Value;
        Assert.Equal("System", kept.GetProperty("theme").GetString());
        Assert.True(kept.GetProperty("highContrast").GetBoolean());
        Assert.Empty(phone.Pending);
    }

    [Fact]
    public async Task An_edit_during_the_merge_of_first_settings_is_merged_too()
    {
        CreateSettingsBeforeTheFirstPut(new UserSettings { UpdatedAt = Monday, HighContrast = true });
        phone.Save(SyncKinds.Settings, new UserSettings { UpdatedAt = Monday, Language = "da", Theme = ThemeMode.Dark });

        // The theme goes back to its default, which also has to count as a change
        phone.BeforeSavingFromServer = () =>
        {
            phone.BeforeSavingFromServer = null;
            phone.Save(SyncKinds.Settings, new UserSettings { UpdatedAt = server.Now.AddMinutes(1), Language = "da", LargeButtons = true });
        };

        await Sync(phone);

        var kept = (await server.GetSettingsAsync())!.Value;
        Assert.Equal("System", kept.GetProperty("theme").GetString());
        Assert.Equal("da", kept.GetProperty("language").GetString());
        Assert.True(kept.GetProperty("largeButtons").GetBoolean());
        Assert.True(kept.GetProperty("highContrast").GetBoolean());
        Assert.True(JsonElement.DeepEquals(kept, phone.Records[(SyncKinds.Settings, UserSettings.SettingsId)]));
        Assert.Empty(phone.Pending);
    }

    [Fact]
    public async Task Settings_already_on_the_server_are_never_sent_as_the_first()
    {
        computer.Save(SyncKinds.Settings, new UserSettings { Theme = ThemeMode.Dark, UpdatedAt = Monday });
        await Sync(computer);
        phone.Save(SyncKinds.Settings, new UserSettings { Theme = ThemeMode.Light, UpdatedAt = Monday.AddDays(1) });

        await Sync(phone);

        Assert.Equal([true, false], server.FirstSettingsPuts);
        Assert.Equal("Light", (await server.GetSettingsAsync())!.Value.GetProperty("theme").GetString());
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

        Assert.Equal(1, result.Blocked);
        Assert.Single(phone.Pending);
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

    private static JsonElement Raw(Guid id, string fields, DateTimeOffset? at = null) =>
        JsonElement.Parse($$"""{"id":"{{id}}","updatedAt":"{{at ?? Monday:O}}",{{fields}}}""");

    private void Change(string kind, Guid id, JsonElement data)
    {
        phone.Records[(kind, id)] = data;
        phone.Pending[(kind, id)] = "changed";
    }

    [Theory]
    [InlineData(""" "notes":"\ud800" """)]
    [InlineData(""" "\ud800abc":1 """)]
    [InlineData(""" "tags":[{"\udc00":1}] """)]
    public async Task A_change_that_cant_be_written_into_a_request_is_refused_without_holding_up_the_rest(string fields)
    {
        var bad = Guid.NewGuid();
        var fine = Plant("Monstera", Monday);
        Change(Plants, bad, Raw(bad, fields));
        Change(SyncKinds.Settings, bad, Raw(bad, fields));
        phone.Save(Plants, fine);

        for (var round = 0; round < 2; round++)
        {
            var result = await Sync(phone);

            Assert.Equal(2, result.Refused);
            Assert.Equal(fine.Id, Assert.Single(server.Pushed).Data.GetProperty("id").GetGuid());
            Assert.Null(await server.GetSettingsAsync());
            Assert.Equal([(Plants, bad), (SyncKinds.Settings, bad)], phone.Pending.Keys.Order());
        }
        Assert.Equal(Raw(bad, fields).GetRawText(), phone.Records[(Plants, bad)].GetRawText());
    }

    [Fact]
    public async Task A_photos_images_wait_for_its_refused_record_and_follow_it_in_the_sync_that_sends_it()
    {
        var refusals = new RefusedUploads();
        var images = new FakePhotoSyncStore();
        var imageServer = new FakePhotoServer(images);
        async Task SyncAll()
        {
            await new SyncService(phone, server, new FixedTime(server.Now), refusals).SyncAsync(collectionId, Editor);
            await new PhotoSyncService(images, imageServer, refusals).SyncAsync(collectionId, Editor);
        }

        // One the app can't write into a request, and one the server refuses
        foreach (var refused in new[] { """ "caption":"\ud800" """, """ "caption":"No" """ })
        {
            var id = images.Take();
            images.Pending.Add(id);
            Change(SyncKinds.Photos, id, Raw(id, refused));
            server.Refuse = r => r.Data.GetProperty("caption").GetString() == "No" ? "No." : null;
            imageServer.Tried.Clear();
            for (var i = 0; i < 3; i++)
                await SyncAll();
            Assert.Single(imageServer.Tried);

            Change(SyncKinds.Photos, id, Raw(id, """ "caption":"Fine" """, Monday.AddHours(1)));
            images.Pending.Clear();
            imageServer.Records.Add(id);
            await SyncAll();
            Assert.Empty(images.Uploads);
            Assert.Contains((id, PhotoSize.Full), imageServer.Sent);
        }
    }

    [Fact]
    public async Task Settings_with_text_that_cant_be_written_are_refused_whole_when_they_say_deleted()
    {
        var id = Guid.NewGuid();
        Change(SyncKinds.Settings, id, Raw(id, $$""" "deletedAt":"{{Monday:O}}","future":"\ud800" """));

        var result = await Sync(phone);

        Assert.Equal(1, result.Refused);
        Assert.Null(await server.GetSettingsAsync());
        Assert.Single(phone.Pending);
    }

    [Fact]
    public async Task A_deletion_is_sent_without_the_text_that_cant_be_written()
    {
        var id = Guid.NewGuid();
        Change(Plants, id, Raw(id, $$""" "deletedAt":"{{Monday:O}}","notes":"\ud800" """));

        var result = await Sync(phone);

        Assert.Equal(1, result.Sent);
        Assert.Equal(0, result.Refused);
        JsonSerializer.Serialize(Assert.Single(server.Pushed));
        Assert.Empty(phone.Pending);
    }

    [Fact]
    public async Task A_change_a_viewer_cant_send_stays_pending_also_when_it_cant_be_written()
    {
        var id = Guid.NewGuid();
        Change(Plants, id, Raw(id, """ "notes":"\ud800" """));

        var result = await Sync(phone, canEdit: false);

        Assert.Equal(1, result.Blocked);
        Assert.Single(phone.Pending);
    }

    [Fact]
    public async Task A_repaired_copy_from_the_server_leaves_the_same_version_here_alone()
    {
        var id = Guid.NewGuid();
        var here = Raw(id, """ "\ud800abc":1,"notes":"\ud800" """);
        phone.Records[(Plants, id)] = here;
        phone.State = new SyncState(collectionId, 0, string.Join(",", SyncKinds.All));
        server.Add(collectionId, Plants, JsonText.Repaired(here));

        Assert.Equal(0, (await Sync(phone)).Received);
        Assert.Equal(here.GetRawText(), phone.Records[(Plants, id)].GetRawText());

        server.Add(collectionId, Plants, Raw(id, "\"notes\":\"New\"", Monday.AddHours(1)));
        Assert.Equal(1, (await Sync(phone)).Received);
        Assert.Equal("New", phone.Records[(Plants, id)].GetProperty("notes").GetString());
    }

    [Fact]
    public async Task A_care_log_with_a_name_written_twice_can_be_fetched()
    {
        var id = Guid.NewGuid();
        server.Add(collectionId, "careLogs", Raw(id, """ "\ufffd":1,"\ufffd":2 """), Editor.PersonId);

        Assert.Equal(1, (await Sync(phone)).Received);

        var saved = phone.Records[("careLogs", id)];
        Assert.Equal(2, saved.GetProperty("\ufffd").GetInt32());
        Assert.Equal(Editor.PersonId, saved.GetProperty("createdBy").GetGuid());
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
    public async Task First_settings_merge_with_ones_that_name_a_field_twice()
    {
        var id = UserSettings.SettingsId;
        server.BeforePutSettings = () =>
        {
            server.BeforePutSettings = null;
            server.PutSettingsAsync(Raw(id, """ "future":1,"future":2 """)).GetAwaiter().GetResult();
        };
        phone.Save(SyncKinds.Settings, new UserSettings { Language = "da", UpdatedAt = Monday });

        await Sync(phone);

        var kept = (await server.GetSettingsAsync())!.Value;
        Assert.Equal(2, kept.GetProperty("future").GetInt32());
        Assert.Equal("da", kept.GetProperty("language").GetString());
        Assert.Empty(phone.Pending);
    }

    [Fact]
    public async Task First_settings_merge_with_ones_that_spell_a_field_differently()
    {
        var id = UserSettings.SettingsId;
        server.BeforePutSettings = () =>
        {
            server.BeforePutSettings = null;
            server.PutSettingsAsync(Raw(id, """ "Language":"en","Theme":"Dark","Future":1,"future":2 """)).GetAwaiter().GetResult();
        };
        phone.Save(SyncKinds.Settings, new UserSettings { Language = "da", UpdatedAt = Monday });

        await Sync(phone);

        // What was changed here replaces the other device's, whichever way that was spelled, and the rest is kept
        var kept = (await server.GetSettingsAsync())!.Value;
        Assert.Equal("da", Assert.Single(kept.EnumerateObject(), f => f.Name.Equals("language", StringComparison.OrdinalIgnoreCase)).Value.GetString());
        Assert.Equal(2, Assert.Single(kept.EnumerateObject(), f => f.Name.Equals("future", StringComparison.OrdinalIgnoreCase)).Value.GetInt32());
        Assert.Equal("Dark", Assert.Single(kept.EnumerateObject(), f => f.Name.Equals("theme", StringComparison.OrdinalIgnoreCase)).Value.GetString());
        Assert.Empty(phone.Pending);
    }

    [Fact]
    public async Task First_settings_count_a_field_spelled_twice_here_with_its_last_value()
    {
        var id = UserSettings.SettingsId;
        CreateSettingsBeforeTheFirstPut(new UserSettings { UpdatedAt = Monday, Theme = ThemeMode.Light });
        // The pages here show the theme of the device and Danish
        Change(SyncKinds.Settings, id, Raw(id, """ "theme":"Dark","Theme":"System","language":"en","Language":"da","future":1,"Future":2 """));

        await Sync(phone);

        var kept = (await server.GetSettingsAsync())!.Value;
        JsonElement Only(string name) => Assert.Single(kept.EnumerateObject(), f => f.Name.Equals(name, StringComparison.OrdinalIgnoreCase)).Value;
        Assert.Equal("Light", Only("theme").GetString());
        Assert.Equal("da", Only("language").GetString());
        Assert.Equal(2, Only("future").GetInt32());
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

    // More pages than any fixed number of rounds the sync might stop at
    private const int ManyPages = 105;

    [Fact]
    public async Task A_sync_fetches_everything_however_many_pages_it_takes()
    {
        server.PageSize = 1;
        for (var i = 0; i < ManyPages; i++)
            server.Add(collectionId, Plants, Json(Plant($"Plant {i}", Monday)));

        var result = await Sync(phone);

        Assert.Equal(ManyPages, result.Received);
        Assert.Equal(ManyPages, phone.Records.Count);
        Assert.False(result.More);
    }

    [Fact]
    public async Task Pages_with_nothing_new_dont_stop_the_sync_before_the_ones_that_have()
    {
        for (var i = 0; i < ManyPages; i++)
            phone.Save(Plants, Plant($"Plant {i}", Monday));
        await Sync(phone);
        server.Add(collectionId, Plants, Json(Plant("From another device", Monday)));

        // What an app update with a new kind of record does: everything is fetched from the start
        await phone.SaveStateAsync((await phone.GetStateAsync())! with { Cursor = 0 });
        server.PageSize = 1;
        var result = await Sync(phone);

        Assert.Equal(1, result.Received);
        Assert.Equal(ManyPages + 1, phone.Records.Count);
        Assert.False(result.More);
    }

    [Theory]
    [InlineData(false)]
    [InlineData(true)]
    public async Task A_server_whose_answers_get_nowhere_ends_the_sync_and_says_there_is_more(bool startOver)
    {
        server.AlwaysAnswers = new PullResponse([], 0, More: true, StartOver: startOver);
        phone.Save(Plants, Plant("Mine", Monday));

        var result = await Sync(phone);

        Assert.True(result.More);
        Assert.Equal(1, result.Sent);
    }

    [Fact]
    public async Task Records_the_server_refuses_dont_hold_up_the_ones_after_them()
    {
        // The change list is read in order, so the first ones on it are the ones refused
        var ids = Enumerable.Range(0, 2 * SyncRules.BatchSize + 5).Select(_ => Guid.NewGuid()).OrderBy(id => id.ToString(), StringComparer.Ordinal).ToList();
        var first = ids.Take(SyncRules.BatchSize + 5).ToHashSet();
        server.Refuse = r => first.Contains(r.Data.GetProperty("id").GetGuid()) ? "No." : null;
        foreach (var id in ids)
            phone.Save(Plants, new Plant { Id = id, Nickname = "Plant", UpdatedAt = Monday, CreatedAt = Monday });

        var result = await Sync(phone);

        Assert.Equal(first.Count, result.Refused);
        Assert.Equal(ids.Count - first.Count, result.Sent);
        Assert.Equal(first.Count, phone.Pending.Count);
        Assert.False(result.More);
    }
}
