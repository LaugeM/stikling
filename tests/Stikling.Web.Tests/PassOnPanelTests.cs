using Bunit;
using Microsoft.AspNetCore.Components;
using Microsoft.Extensions.DependencyInjection;
using Stikling.Core.Models;
using Stikling.Core.Sharing;
using Stikling.Web.Components;
using Stikling.Web.Services;

namespace Stikling.Web.Tests;

public class PassOnPanelTests : BunitContext
{
    private static readonly Guid Collection = Guid.NewGuid();
    private static readonly Guid Plant = Guid.NewGuid();

    private readonly List<string> log = [];
    private readonly FakeSync sync;
    private readonly FakeServer server;
    private readonly ShareLinkService links;

    public PassOnPanelTests()
    {
        JSInterop.Mode = JSRuntimeMode.Loose;
        JSInterop.Setup<bool>("copyText", _ => true).SetResult(true);
        sync = new FakeSync(log);
        server = new FakeServer(log);
        links = new ShareLinkService(server);
        Services.AddSingleton<ISyncNow>(sync);
        Services.AddSingleton(links);
        Services.AddSingleton(new ShareCardService(JSInterop.JSRuntime, new DeviceFiles(JSInterop.JSRuntime)));
        links.RefreshAsync(Collection).GetAwaiter().GetResult();
    }

    private IRenderedComponent<PassOnPanel> Panel(string? carried = "W&H 170") =>
        Render<PassOnPanel>(p => p
            .Add(c => c.SubjectType, SubjectType.Plant)
            .Add(c => c.SubjectId, Plant)
            .Add(c => c.Name, "Cutting")
            .Add(c => c.CarriedNote, carried)
            .Add(c => c.OnAddNote, EventCallback.Factory.Create<string>(this, note =>
            {
                log.Add($"write {note}");
                if (sync.WriteFails)
                    throw new InvalidOperationException("Could not save");
            })));

    [Fact]
    public void The_switch_that_adds_the_carried_note_is_off_until_asked_for()
    {
        var panel = Panel();

        Assert.False(panel.Find("#pass-on-add-note").HasAttribute("checked"));
    }

    [Fact]
    public void The_switch_is_not_there_when_nothing_is_carried()
    {
        var panel = Panel(null);

        Assert.Empty(panel.FindAll("#pass-on-add-note"));
    }

    [Fact]
    public async Task With_the_switch_off_nothing_is_written()
    {
        var panel = Panel();

        await panel.Find("button.btn-primary").ClickAsync();

        Assert.Equal(["sync", "create"], log);
    }

    [Fact]
    public async Task With_the_switch_on_the_note_is_written_after_the_link_and_synced_again()
    {
        var panel = Panel();
        panel.Find("#pass-on-add-note").Change(true);

        await panel.Find("button.btn-primary").ClickAsync();

        Assert.Equal(["sync", "create", "write W&H 170", "sync"], log);
    }

    [Fact]
    public async Task A_link_that_fails_writes_nothing()
    {
        server.Problem = "Nope";
        var panel = Panel();
        panel.Find("#pass-on-add-note").Change(true);

        await panel.Find("button.btn-primary").ClickAsync();

        Assert.Equal(["sync", "create"], log);
        Assert.Contains("Nope", panel.Find(".pass-on-error").TextContent);
    }

    [Fact]
    public async Task An_offline_link_writes_nothing()
    {
        server.Offline = true;
        var panel = Panel();
        panel.Find("#pass-on-add-note").Change(true);

        await panel.Find("button.btn-primary").ClickAsync();

        Assert.DoesNotContain(log, l => l.StartsWith("write"));
        Assert.NotEmpty(panel.FindAll(".pass-on-error"));
    }

    [Fact]
    public async Task A_second_sync_that_fails_keeps_the_link_and_reports_no_error_about_it()
    {
        sync.SecondSyncThrows = true;
        var panel = Panel();
        panel.Find("#pass-on-add-note").Change(true);

        await panel.Find("button.btn-primary").ClickAsync();

        Assert.NotNull(links.For(Plant));
        Assert.Equal(["sync", "create", "write W&H 170", "sync"], log);
        Assert.Empty(panel.FindAll(".pass-on-error"));
    }

    [Fact]
    public async Task A_write_that_fails_keeps_the_link()
    {
        sync.WriteFails = true;
        var panel = Panel();
        panel.Find("#pass-on-add-note").Change(true);

        await panel.Find("button.btn-primary").ClickAsync();

        Assert.NotNull(links.For(Plant));
    }

    private sealed class FakeSync(List<string> log) : ISyncNow
    {
        private int syncs;

        public bool SecondSyncThrows { get; set; }
        public bool WriteFails { get; set; }
        public bool SignedIn => true;

        public Task SyncNowAsync()
        {
            log.Add("sync");
            return ++syncs == 2 && SecondSyncThrows ? throw new InvalidOperationException("Sync broke") : Task.CompletedTask;
        }
    }

    private sealed class FakeServer(List<string> log) : IShareLinkServer
    {
        public string? Problem { get; set; }
        public bool Offline { get; set; }

        public Task<ShareOutcome<IReadOnlyList<ShareLinkInfo>>> ListAsync(Guid collectionId) =>
            Task.FromResult(ShareOutcome<IReadOnlyList<ShareLinkInfo>>.Success([]));

        public Task<ShareOutcome<ShareLinkInfo>> CreateAsync(Guid collectionId, CreateShareLinkRequest request)
        {
            log.Add("create");
            if (Offline)
                return Task.FromResult(ShareOutcome<ShareLinkInfo>.Failure("Offline", offline: true));
            if (Problem is not null)
                return Task.FromResult(ShareOutcome<ShareLinkInfo>.Failure(Problem));
            return Task.FromResult(ShareOutcome<ShareLinkInfo>.Success(new ShareLinkInfo(
                Guid.NewGuid(), request.SubjectType, request.SubjectId, "https://example.test/s/1", request.ShowNotes,
                null, null, [], DateTimeOffset.UtcNow)));
        }

        public Task<ShareOutcome<ShareLinkInfo>> UpdateAsync(Guid collectionId, Guid id, UpdateShareLinkRequest request) =>
            throw new NotSupportedException();

        public Task<ShareOutcome<bool>> TurnOffAsync(Guid collectionId, Guid id) => throw new NotSupportedException();
    }
}
