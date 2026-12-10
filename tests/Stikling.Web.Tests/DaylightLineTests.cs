using Bunit;
using Microsoft.Extensions.DependencyInjection;
using Stikling.Core.Models;
using Stikling.Core.Settings;
using Stikling.Web.Components;
using Stikling.Web.Services;

namespace Stikling.Web.Tests;

public class DaylightLineTests : BunitContext
{
    private sealed class MemorySettings : ISettingsRepository
    {
        public UserSettings? Saved { get; set; }

        public Task<UserSettings?> GetAsync(Guid id) => Task.FromResult(Saved);

        public Task SaveAsync(UserSettings settings)
        {
            Saved = settings;
            return Task.CompletedTask;
        }
    }

    private readonly MemorySettings repository = new();
    private readonly SyncRunner sync;

    public DaylightLineTests()
    {
        // The runner only has its Received event used here, so nothing it is built from is touched
        sync = new SyncRunner(null!, null!, null!, null!, null!, null!, null!, null!, null!, null!, null!, null!, null!, null!, null!, null!, null!, null!, TimeProvider.System);
        Services.AddSingleton(sync);
        Services.AddSingleton(new SettingsService(repository));
        Services.AddSingleton(TimeProvider.System);
    }

    [Fact]
    public void Nothing_shows_without_a_latitude()
    {
        var line = Render<DaylightLine>();

        Assert.Empty(line.FindAll("p"));
    }

    [Fact]
    public void The_line_follows_a_latitude_that_arrives_by_sync_and_goes_when_it_is_cleared()
    {
        var line = Render<DaylightLine>();
        Assert.Empty(line.FindAll("p"));

        repository.Saved = new UserSettings { Latitude = 55.68 };
        sync.NotifyChanged();
        line.WaitForAssertion(() => Assert.Contains("Daylight", line.Find("p").TextContent));

        repository.Saved = new UserSettings { Latitude = null };
        sync.NotifyChanged();
        line.WaitForAssertion(() => Assert.Empty(line.FindAll("p")));
    }
}
