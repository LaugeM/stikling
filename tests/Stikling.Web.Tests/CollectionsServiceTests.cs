using Bunit;
using Microsoft.AspNetCore.Components;
using Microsoft.Extensions.DependencyInjection;
using Stikling.Core.People;
using Stikling.Web.Services;

namespace Stikling.Web.Tests;

public class CollectionsServiceTests : BunitContext
{
    [Fact]
    public async Task An_unclaimed_main_collection_can_be_kept_apart_while_opening_the_proposed_collection()
    {
        var personId = Guid.NewGuid();
        var collectionId = Guid.NewGuid();
        var registry = new CollectionRegistry(personId, "A Person", collectionId,
            [new RegisteredCollection(collectionId, "Their plants", CollectionRole.Editor, false, true)]);

        var filesModule = JSInterop.SetupModule("./js/files.js");
        filesModule.Setup<string?>("get", "current-person").SetResult(personId.ToString("D"));
        filesModule.Setup<string?>("get", OpenCollection.Key).SetResult(null);
        filesModule.Mode = JSRuntimeMode.Loose;

        var dbModule = JSInterop.SetupModule("./js/db.js");
        dbModule.Setup<Guid?>("mainCollectionId", _ => true).SetResult(null);
        dbModule.Mode = JSRuntimeMode.Loose;

        var files = new DeviceFiles(JSInterop.JSRuntime);
        var account = new AccountService(JSInterop.JSRuntime, Services.GetRequiredService<NavigationManager>(),
            files, new AccountSettings(null, null, null));
        var collections = new CollectionsService(files, account, Services, new IndexedDbSyncStore(JSInterop.JSRuntime),
            Services.GetRequiredService<NavigationManager>(), JSInterop.JSRuntime);

        filesModule.Setup<string?>("get", CollectionRegistry.KeyFor(personId)).SetResult(registry.ToJson());

        await collections.OpenSeparatelyAsync(collectionId);

        Assert.Contains(JSInterop.Invocations, invocation =>
            invocation.Identifier == "set"
            && Equals(invocation.Arguments[0], OpenCollection.Key)
            && Equals(invocation.Arguments[1], collectionId.ToString("D")));
        Assert.DoesNotContain(dbModule.Invocations, invocation => invocation.Identifier == "releaseMainForSubject");
    }

    [Theory]
    [InlineData(0, "http://localhost/")]
    [InlineData(1, "http://localhost/account")]
    public async Task Opening_the_proposed_collection_goes_to_Account_only_when_the_main_database_has_something_to_ask_about(int records, string page)
    {
        var personId = Guid.NewGuid();
        var own = Guid.NewGuid();
        var registry = new CollectionRegistry(personId, "A Person", own,
            [new RegisteredCollection(own, "My plants", CollectionRole.Editor, true, true)]);
        var filesModule = JSInterop.SetupModule("./js/files.js");
        filesModule.Setup<string?>("get", "current-person").SetResult(personId.ToString("D"));
        filesModule.Setup<string?>("get", CollectionRegistry.KeyFor(personId)).SetResult(registry.ToJson());
        filesModule.Mode = JSRuntimeMode.Loose;
        var dbModule = JSInterop.SetupModule("./js/db.js");
        // An emptied database that couldn't be deleted is no copy of its own
        dbModule.Setup<List<DeviceCopy>?>("listCopies").SetResult([new DeviceCopy(null, Records: records), new DeviceCopy(own, own)]);
        dbModule.Mode = JSRuntimeMode.Loose;
        var files = new DeviceFiles(JSInterop.JSRuntime);
        var nav = Services.GetRequiredService<NavigationManager>();
        var account = new AccountService(JSInterop.JSRuntime, nav, files, new AccountSettings(null, null, null));
        var collections = new CollectionsService(files, account, Services, new IndexedDbSyncStore(JSInterop.JSRuntime), nav, JSInterop.JSRuntime);

        await collections.SwitchToAsync(own);

        Assert.Equal(page, nav.Uri);
    }
}
