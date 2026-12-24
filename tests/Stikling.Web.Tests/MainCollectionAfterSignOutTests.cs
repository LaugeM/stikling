using Microsoft.JSInterop;
using Stikling.Core.Care;
using Stikling.Core.Models;
using Stikling.Core.People;
using Stikling.Core.Sync;
using Stikling.Core.Tests;
using Stikling.Web.Services;

namespace Stikling.Web.Tests;

/// <summary>Which collection the main database holds at the sign-in after a sign-out that kept the data.</summary>
public class MainCollectionAfterSignOutTests
{
    private static readonly Guid Me = Guid.NewGuid();
    private static readonly Guid Other = Guid.NewGuid();
    private static readonly Guid Mine = Guid.NewGuid();
    private static readonly Guid Theirs = Guid.NewGuid();
    private static readonly Guid OthersOwn = Guid.NewGuid();

    private static readonly DateTimeOffset Monday = new(2026, 9, 28, 12, 0, 0, TimeSpan.Zero);

    private readonly Device device = new();
    private readonly FakeSyncServer server = new();

    private static Me SignedIn(params MeCollection[] collections) => new(Me, [.. collections], "Anna");

    private static MeCollection Own(Guid? id = null) => new(id ?? Mine, "Mine", "Editor", true, true);

    private static MeCollection HandedOver(string role = "Editor") => new(Theirs, "Theirs", role, role == "Editor", false);

    // A new one for each, as when the app is opened again
    private Task<CollectionRegistry> SyncAs(Me me) =>
        new CollectionsService(new DeviceFiles(device), null!, null!, new IndexedDbSyncStore(device), null!, device)
            .ApplyMeAsync(me);

    /// <summary>The person owned the collection the main database holds, synced it, and then handed it over.</summary>
    private async Task SyncedThenHandedOver(string role = "Editor")
    {
        await SyncAs(SignedIn(new MeCollection(Theirs, "Theirs", "Editor", true, true), Own()));
        device.State = new SyncState(Theirs, 10, "plants");
        await SyncAs(SignedIn(HandedOver(role), Own()));
    }

    private void SignOut() => device.State = null;

    /// <summary>Brings the list up to date and syncs the main database's collection as far as the role there allows, as a sync run does.</summary>
    private async Task<SyncResult> SignedInSync(Me me)
    {
        var registry = await SyncAs(me);
        var main = registry.Find(registry.MainCollectionId!.Value)!;
        return await new SyncService(device.Records, server).SyncAsync(main.Id, main.AccessFor(me.PersonId));
    }

    private Plant AddPlant()
    {
        var plant = new Plant { Id = Guid.NewGuid(), Nickname = "Monstera", CreatedAt = Monday, UpdatedAt = Monday };
        device.Records.Save("plants", plant);
        return plant;
    }

    /// <summary>A care entry as the signed out app writes it, with nobody as who added it.</summary>
    private CareLog AddCareLog(Plant plant)
    {
        var log = new CareLog
        {
            Id = Guid.NewGuid(),
            PlantId = plant.Id,
            OccurredOn = new DateOnly(2026, 9, 28),
            Kind = CareKind.Watered,
            CreatedAt = Monday,
            UpdatedAt = Monday,
        };
        device.Records.Save("careLogs", log);
        return log;
    }

    [Fact]
    public async Task What_an_editor_adds_signed_out_goes_into_the_handed_over_collection()
    {
        await SyncedThenHandedOver();
        SignOut();
        var plant = AddPlant();

        var result = await SignedInSync(SignedIn(Own(), HandedOver()));

        Assert.Equal(0, result.Dropped);
        Assert.NotNull(server.Find(Theirs, "plants", plant.Id));
        Assert.Null(server.Find(Mine, "plants", plant.Id));
    }

    [Theory]
    [InlineData("Helper")]
    [InlineData("Viewer")]
    public async Task What_a_helper_or_viewer_adds_signed_out_goes_into_their_own(string role)
    {
        await SyncedThenHandedOver(role);
        SignOut();
        var plant = AddPlant();
        var log = AddCareLog(plant);

        var result = await SignedInSync(SignedIn(Own(), HandedOver(role)));

        Assert.Equal(0, result.Dropped);
        Assert.NotNull(server.Find(Mine, "plants", plant.Id));
        Assert.NotNull(server.Find(Mine, "careLogs", log.Id));
        Assert.Null(server.Find(Theirs, "plants", plant.Id));
        Assert.Null(server.Find(Theirs, "careLogs", log.Id));
        Assert.Empty(device.Records.Pending);
    }

    [Fact]
    public async Task It_is_their_own_once_they_are_no_longer_in_it()
    {
        await SyncedThenHandedOver();
        SignOut();

        var registry = await SyncAs(SignedIn(Own()));

        Assert.Equal(Mine, registry.MainCollectionId);
    }

    [Fact]
    public async Task It_is_their_own_for_another_person_and_for_the_first_one_after_them()
    {
        await SyncedThenHandedOver();
        SignOut();

        var other = await SyncAs(new Me(Other, [new MeCollection(Theirs, "Theirs", "Editor"), Own(OthersOwn)], "Bo"));
        device.State = new SyncState(other.MainCollectionId!.Value, 3, "plants");
        SignOut();
        var first = await SyncAs(SignedIn(HandedOver(), Own()));

        Assert.Equal(OthersOwn, other.MainCollectionId);
        Assert.Equal(Mine, first.MainCollectionId);
    }

    [Fact]
    public async Task An_owner_keeps_the_one_the_database_holds()
    {
        await SyncAs(SignedIn(Own()));
        device.State = new SyncState(Mine, 10, "plants");
        SignOut();

        var registry = await SyncAs(SignedIn(new MeCollection(Theirs, "Theirs", "Editor", true, true), Own()));

        Assert.Equal(Mine, registry.MainCollectionId);
    }

    [Fact]
    public async Task A_sync_that_stopped_before_saving_its_state_goes_on_with_the_same_collection()
    {
        await SyncedThenHandedOver();
        SignOut();
        await SyncAs(SignedIn(Own(), HandedOver()));

        var registry = await SyncAs(SignedIn(Own(), HandedOver()));

        Assert.Equal(Theirs, registry.MainCollectionId);
    }

    [Fact]
    public async Task A_list_from_an_earlier_visit_isnt_trusted_after_someone_elses_sync_failed()
    {
        // Bo used this device before, with the main database holding the collection they were invited to
        await SyncAs(new Me(Other, [new MeCollection(Theirs, "Theirs", "Editor")], "Bo"));
        await SyncedThenHandedOver();
        SignOut();
        var bo = new Me(Other, [new MeCollection(Theirs, "Theirs", "Editor"), Own(OthersOwn)], "Bo");

        device.FailNextStateRead = true;
        await Assert.ThrowsAsync<JSException>(() => SyncAs(bo));
        var registry = await SyncAs(bo);

        Assert.Equal(OthersOwn, registry.MainCollectionId);
    }

    /// <summary>What outlives a sign-out: the sync state in db.js and the small values in files.js.</summary>
    private sealed class Device : IJSRuntime, IJSObjectReference
    {
        private readonly Dictionary<string, string> values = [];

        /// <summary>The records and their change list, which also hold the sync state.</summary>
        public FakeSyncStore Records { get; } = new();

        public SyncState? State
        {
            get => Records.State;
            set => Records.State = value;
        }

        public bool FailNextStateRead { get; set; }

        public ValueTask<TValue> InvokeAsync<TValue>(string identifier, object?[]? args)
        {
            switch (identifier)
            {
                case "import":
                    return ValueTask.FromResult((TValue)(object)this);
                case "get":
                    return ValueTask.FromResult((TValue)(object)values.GetValueOrDefault((string)args![0]!)!);
                case "set":
                    if (args![1] is string value)
                        values[(string)args[0]!] = value;
                    else
                        values.Remove((string)args[0]!);
                    break;
                case "getSyncState":
                    if (FailNextStateRead)
                    {
                        FailNextStateRead = false;
                        return ValueTask.FromException<TValue>(new JSException("The database didn't answer"));
                    }

                    return ValueTask.FromResult((TValue)(object)State!);
                case "saveSyncState":
                    State = (SyncState)args![0]!;
                    break;
                case "forgetSyncState":
                    State = null;
                    break;
            }

            return ValueTask.FromResult(default(TValue)!);
        }

        public ValueTask<TValue> InvokeAsync<TValue>(string identifier, CancellationToken cancellationToken, object?[]? args) =>
            InvokeAsync<TValue>(identifier, args);

        public ValueTask DisposeAsync() => ValueTask.CompletedTask;
    }
}
