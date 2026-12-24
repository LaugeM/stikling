using Stikling.Core.Models;
using Stikling.Core.People;
using Stikling.Core.Sellers;
using Stikling.Core.Sync;

namespace Stikling.Core.Tests;

public class AdoptionTests
{
    private readonly Guid collectionId = Guid.NewGuid();
    private int runs;
    private readonly List<string> failures = [];

    private static MemberAccess As(CollectionRole role) => new(Guid.NewGuid(), role, false, false);

    private static SyncResult Brought(int received = 0, bool more = false) => new(received, 0, 0, More: more);

    private Adoption With(params AdoptionStep[] steps) => new(steps, (step, _) => failures.Add(step.What));

    private Adoption Counting() => With(new AdoptionStep("count", () =>
    {
        runs++;
        return Task.FromResult(1);
    }));

    private static Task<bool> Run(Adoption adoption, SyncResult result, CollectionRole role = CollectionRole.Editor)
    {
        adoption.RunStarting();
        return adoption.AfterRecordsAsync(result, As(role));
    }

    [Fact]
    public async Task With_no_account_it_happens_at_once()
    {
        Assert.True(await Counting().WithoutAccountAsync(state: null, wasSignedIn: false));
        Assert.Equal(1, runs);
    }

    [Fact]
    public async Task A_session_that_ended_or_a_sign_in_that_has_not_synced_is_not_no_account()
    {
        var adoption = Counting();

        Assert.False(await adoption.WithoutAccountAsync(new SyncState(collectionId, 3, "plants"), wasSignedIn: false));
        Assert.False(await adoption.WithoutAccountAsync(state: null, wasSignedIn: true));
        Assert.Equal(0, runs);
    }

    [Fact]
    public async Task The_first_whole_run_does_it_even_when_the_server_had_nothing_new()
    {
        Assert.True(await Run(Counting(), Brought()));
        Assert.Equal(1, runs);
    }

    [Fact]
    public async Task After_a_whole_run_only_one_that_brought_something_does_it_again()
    {
        var adoption = Counting();
        await Run(adoption, Brought());

        Assert.False(await Run(adoption, Brought()));
        Assert.False(await Run(adoption, Brought()));
        Assert.Equal(1, runs);

        await Run(adoption, Brought(received: 2));
        Assert.Equal(2, runs);
    }

    [Fact]
    public async Task A_run_that_did_not_get_to_the_end_leaves_it_to_the_next_whole_one()
    {
        var adoption = Counting();
        await Run(adoption, Brought());

        // Stopped with more to fetch, then one that failed or was cancelled before the records were in
        Assert.False(await Run(adoption, Brought(received: 5, more: true)));
        Assert.Equal(1, runs);
        await Run(adoption, Brought());
        Assert.Equal(2, runs);

        adoption.RunStarting();
        await Run(adoption, Brought());
        Assert.Equal(3, runs);
    }

    [Theory]
    [InlineData(CollectionRole.Viewer)]
    [InlineData(CollectionRole.Helper)]
    public async Task Someone_who_cannot_edit_never_does_it(CollectionRole role)
    {
        var adoption = Counting();

        Assert.False(await Run(adoption, Brought(received: 4), role));
        Assert.False(await Run(adoption, Brought(), role));
        Assert.Equal(0, runs);

        // Made an editor, with nothing else new
        await Run(adoption, Brought());
        Assert.Equal(1, runs);
    }

    [Fact]
    public async Task After_a_restore_or_a_sign_out_the_next_whole_run_does_it()
    {
        var adoption = Counting();
        await Run(adoption, Brought());

        adoption.Reset();
        Assert.False(await adoption.WithoutAccountAsync(new SyncState(collectionId, 3, "plants"), wasSignedIn: true));
        Assert.Equal(1, runs);

        await Run(adoption, Brought());
        Assert.Equal(2, runs);
    }

    [Fact]
    public async Task A_failure_stops_nothing_else_and_is_tried_after_the_next_whole_run()
    {
        var fails = true;
        var adoption = With(
            new AdoptionStep("sellers", () => fails ? throw new InvalidOperationException("no") : Task.FromResult(0)),
            new AdoptionStep("containers", () => Task.FromResult(++runs)));

        Assert.True(await Run(adoption, Brought()));
        Assert.Equal(["sellers"], failures);
        Assert.Equal(1, runs);

        fails = false;
        await Run(adoption, Brought());
        Assert.Equal(2, runs);

        await Run(adoption, Brought());
        Assert.Equal(2, runs);
    }

    [Fact]
    public async Task Cancelling_is_passed_on()
    {
        var adoption = With(new AdoptionStep("sellers", () => throw new OperationCanceledException()));

        await Assert.ThrowsAsync<OperationCanceledException>(() => Run(adoption, Brought()));
        Assert.Empty(failures);
    }

    [Fact]
    public async Task A_first_sync_that_stops_half_way_makes_no_seller_that_beats_the_servers()
    {
        var server = new FakeSyncServer { PageSize = 3 };
        var phone = new FakeSyncStore();
        var monday = new DateTimeOffset(2026, 9, 28, 12, 0, 0, TimeSpan.Zero);

        // The plants come on the first page and their sellers on the second
        foreach (var source in new[] { "Old name", "Closed shop", "Market" })
            Add(server, "plants", new Plant { Nickname = source, Source = source, CreatedAt = monday, UpdatedAt = monday });
        var renamed = new Seller { Id = SellerName.IdFor("Old name"), Name = "New name", CreatedAt = monday, UpdatedAt = monday };
        var deleted = new Seller { Id = SellerName.IdFor("Closed shop"), Name = "Closed shop", CreatedAt = monday, UpdatedAt = monday, DeletedAt = monday };
        Add(server, "sellers", renamed);
        Add(server, "sellers", deleted);

        var adoption = With(SellersOn(phone, monday.AddDays(1)));
        Task<SyncResult> Sync() => new SyncService(phone, server).SyncAsync(collectionId, As(CollectionRole.Editor));

        server.BeforePull = after =>
        {
            if (after > 0)
                throw new HttpRequestException("The connection was lost");
        };
        adoption.RunStarting();
        await Assert.ThrowsAsync<HttpRequestException>(Sync);

        // The plants are here and the sellers aren't, and nothing may be made of that
        Assert.Equal(3, phone.Records.Keys.Count(k => k.Kind == "plants"));
        Assert.False(await adoption.WithoutAccountAsync(phone.State, wasSignedIn: true));
        Assert.DoesNotContain(phone.Records.Keys, k => k.Kind == "sellers");

        server.BeforePull = null;
        adoption.RunStarting();
        Assert.True(await adoption.AfterRecordsAsync(await Sync(), As(CollectionRole.Editor)));
        await Sync();

        Assert.Equal("New name", phone.Get<Seller>("sellers", renamed.Id)!.Name);
        Assert.True(phone.Get<Seller>("sellers", deleted.Id)!.IsDeleted);
        var made = Assert.Single(server.Pushed, r => r.Kind == "sellers");
        Assert.Equal(SellerName.IdFor("Market"), made.Data.GetProperty("id").GetGuid());
        Assert.NotNull(server.Find(collectionId, "sellers", SellerName.IdFor("Market")));
    }

    private void Add(FakeSyncServer server, string kind, Entity entity) =>
        server.Add(collectionId, kind, System.Text.Json.JsonSerializer.SerializeToElement(entity, entity.GetType(), FakeSyncStore.Json));

    // The sellers step of the app, run over what the device holds
    private static AdoptionStep SellersOn(FakeSyncStore phone, DateTimeOffset now) => new("sellers", async () =>
    {
        var sellers = new FakeSellerRepository();
        var plants = new FakePlantRepository();
        foreach (var (kind, id) in phone.Records.Keys)
        {
            if (kind == "plants")
                plants.Plants[id] = phone.Get<Plant>(kind, id)!;
            else if (kind == "sellers")
                sellers.Sellers[id] = phone.Get<Seller>(kind, id)!;
        }

        var made = await new SellerService(sellers, plants, new FakePropagationRepository()).AdoptSourcesAsync();

        foreach (var seller in sellers.Sellers.Values.Where(s => !phone.Records.ContainsKey(("sellers", s.Id))))
        {
            seller.UpdatedAt = now;
            phone.Save("sellers", seller);
        }
        return made;
    });
}
