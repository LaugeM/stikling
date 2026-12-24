using Bunit;
using Microsoft.AspNetCore.Components;
using Microsoft.Extensions.DependencyInjection;
using Stikling.Core.People;
using Stikling.Core.Sync;
using Stikling.Web.Components;
using Stikling.Web.Services;

using AccountPage = Stikling.Web.Pages.Account;

namespace Stikling.Web.Tests;

/// <summary>What the question at sign-out says about keeping the data, on the Account page.</summary>
public class SignOutQuestionTests : BunitContext, IAsyncLifetime
{
    private const string GoesInto = "what you add or change while signed out goes into it";

    private static readonly Guid Me = Guid.NewGuid();
    private static readonly Guid Held = Guid.NewGuid();

    public SignOutQuestionTests()
    {
        JSInterop.Mode = JSRuntimeMode.Loose;
        var settings = new AccountSettings("pk_test_example", "https://clerk.example.com", new Uri("https://api.example.com"));
        Services.AddSingleton(TimeProvider.System);
        Services.AddSingleton(_ => new DeviceFiles(JSInterop.JSRuntime));
        Services.AddSingleton(sp => new AccountService(JSInterop.JSRuntime,
            sp.GetRequiredService<NavigationManager>(), sp.GetRequiredService<DeviceFiles>(), settings));
        Services.AddSingleton(sp => new CollectionsService(sp.GetRequiredService<DeviceFiles>(),
            sp.GetRequiredService<AccountService>(), sp, null!, sp.GetRequiredService<NavigationManager>(), JSInterop.JSRuntime));
        Services.AddSingleton(sp => new SyncRunner(sp.GetRequiredService<AccountService>(), null!, null!,
            new IndexedDbSyncStore(JSInterop.JSRuntime), new IndexedDb(JSInterop.JSRuntime), null!, null!, null!, null!, null!, null!, null!, null!, null!, null!, null!, null!, null!, TimeProvider.System));

        // Who is in the collection has tests of its own and asks the server
        ComponentFactories.AddStub<PeopleSection>();

        var account = JSInterop.SetupModule(AccountService.ModulePath);
        account.Setup<AccountState>("load", _ => true).SetResult(new AccountState(true, "anna@example.com"));
    }

    public Task InitializeAsync() => Task.CompletedTask;

    // The services can only be disposed asynchronously
    Task IAsyncLifetime.DisposeAsync() => DisposeAsync().AsTask();

    [Theory]
    [InlineData("Editor", false, true)]
    [InlineData("Editor", true, false)]
    [InlineData("Helper", false, false)]
    [InlineData("Viewer", false, false)]
    public void It_says_where_changes_go_only_for_someone_elses_collection_that_they_can_edit(
        string role, bool isOwner, bool shown)
    {
        var held = new RegisteredCollection(Held, "Home", CollectionRoles.Parse(role), ManagesPeople: false, isOwner);
        var registry = new CollectionRegistry(Me, "Anna", Held, [held]);
        var files = JSInterop.SetupModule(DeviceFiles.ModulePath);
        files.Setup<string?>("get", AccountService.SignedInKey).SetResult("1");
        files.Setup<string?>("get", CollectionsService.PersonKey).SetResult(Me.ToString("D"));
        files.Setup<string?>("get", CollectionRegistry.KeyFor(Me)).SetResult(registry.ToJson());

        var page = Render<AccountPage>();
        page.WaitForElement(".account-email");
        page.FindAll("button").Single(b => b.TextContent.Trim() == "Sign out").Click();
        page.WaitForElement(".confirm-card .btn-primary:not([disabled])");

        Assert.Equal(shown, page.Find(".confirm-card").TextContent.Contains(GoesInto));
    }
}
