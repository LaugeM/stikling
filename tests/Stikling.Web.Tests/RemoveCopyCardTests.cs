using Bunit;
using Microsoft.AspNetCore.Components;
using Microsoft.Extensions.DependencyInjection;
using Stikling.Core.People;
using Stikling.Web.Components;
using Stikling.Web.Services;

namespace Stikling.Web.Tests;

public class RemoveCopyCardTests : BunitContext, IAsyncLifetime
{
    private readonly BunitJSModuleInterop database;

    public RemoveCopyCardTests()
    {
        JSInterop.Mode = JSRuntimeMode.Loose;
        database = JSInterop.SetupModule("./js/db.js");
        database.Setup<bool>("removeCopy", _ => true).SetResult(true);
        database.Mode = JSRuntimeMode.Loose;

        var files = new DeviceFiles(JSInterop.JSRuntime);
        var store = new IndexedDbSyncStore(JSInterop.JSRuntime);
        Services.AddSingleton(p => new AccountService(JSInterop.JSRuntime, p.GetRequiredService<NavigationManager>(), files, new AccountSettings(null, null, null)));
        Services.AddSingleton(p => new CollectionsService(files, p.GetRequiredService<AccountService>(), p, store, p.GetRequiredService<NavigationManager>(), JSInterop.JSRuntime));
        Services.AddSingleton(p => new SyncRunner(p.GetRequiredService<AccountService>(), p.GetRequiredService<CollectionsService>(), null!, store, new IndexedDb(JSInterop.JSRuntime), null!, null!, null!, null!,
            null!, null!, null!, null!, files, null!, null!, null!, JSInterop.JSRuntime, TimeProvider.System));
    }

    // The sync runner can only be disposed of that way
    Task IAsyncLifetime.InitializeAsync() => Task.CompletedTask;

    Task IAsyncLifetime.DisposeAsync() => DisposeAsync().AsTask();

    private static DeviceCopy Garden(int pending = 0)
    {
        var id = new Guid("11111111-1111-1111-1111-111111111111");
        return new(id, id, Name: "Garden", Records: 1, Pending: pending);
    }

    [Fact]
    public void The_copy_that_was_asked_about_is_removed_as_it_was_last_shown()
    {
        var card = Render<RemoveCopyCard>(p => p.Add(c => c.Copy, Garden()));
        card.Render(p => p.Add(c => c.Copy, Garden(pending: 2)));

        card.Find(".btn-danger").Click();

        Assert.Single(database.Invocations, i => i.Identifier == "removeCopy");
    }

    [Theory]
    [InlineData(0, "To keep it, open Garden and save a backup first.")]
    [InlineData(2, "What hasn't been sent is lost. To keep it, open Garden and save a backup first.")]
    public void The_question_says_that_it_may_be_the_last_copy(int pending, string how)
    {
        var card = Render<RemoveCopyCard>(p => p.Add(c => c.Copy, Garden(pending)));

        Assert.Contains("This may be the last copy.", card.Markup);
        Assert.Contains(how, System.Net.WebUtility.HtmlDecode(card.Markup));
    }

    [Fact]
    public void A_yes_about_one_copy_never_removes_another()
    {
        var card = Render<RemoveCopyCard>(p => p.Add(c => c.Copy, Garden()));
        card.Render(p => p.Add(c => c.Copy, new DeviceCopy(null, Records: 5)));

        card.Find(".btn-danger").Click();

        Assert.DoesNotContain(database.Invocations, i => i.Identifier == "removeCopy");
        Assert.Contains("Couldn't remove the collection from this device", card.Markup);
    }
}
