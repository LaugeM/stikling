using Bunit;
using Microsoft.AspNetCore.Components;
using Microsoft.Extensions.DependencyInjection;
using Stikling.Core.People;
using Stikling.Web.Services;

namespace Stikling.Web.Tests;

public class AccountServiceTests : BunitContext
{
    [Fact]
    public async Task A_first_sign_in_never_treats_the_saved_device_clock_as_a_previous_sync()
    {
        var accountModule = JSInterop.SetupModule("./js/account.js");
        accountModule.Mode = JSRuntimeMode.Loose;
        var filesModule = JSInterop.SetupModule("./js/files.js");
        filesModule.Setup<string?>("get", "last-sync").SetResult("2026-12-25T12:00:00.0000000+00:00");
        filesModule.Setup<string?>("get", "signed-in").SetResult(null);
        filesModule.Mode = JSRuntimeMode.Loose;

        var account = CreateAccountService();
        await account.OnChanged(new AccountState(true, null, "person", DateTimeOffset.Parse("2026-12-25T06:00:00Z")));

        var signIn = Assert.Single(accountModule.Invocations, invocation => invocation.Identifier == "noteSignIn");
        Assert.Null(signIn.Arguments[1]);
    }

    [Fact]
    public async Task An_established_owner_uses_the_last_sync_even_when_the_device_clock_is_ahead()
    {
        var personId = Guid.NewGuid();
        var collectionId = Guid.NewGuid();
        var registry = new CollectionRegistry(personId, "A Person", collectionId,
            [new RegisteredCollection(collectionId, "Their plants", CollectionRole.Editor, false, true)]);

        var accountModule = JSInterop.SetupModule("./js/account.js");
        accountModule.Mode = JSRuntimeMode.Loose;
        var filesModule = JSInterop.SetupModule("./js/files.js");
        filesModule.Setup<string?>("get", "last-sync").SetResult("2026-12-25T12:00:00.0000000+00:00");
        filesModule.Setup<string?>("get", "signed-in").SetResult("yes");
        filesModule.Setup<string?>("get", "current-person").SetResult(personId.ToString("D"));
        filesModule.Setup<string?>("get", CollectionRegistry.KeyFor(personId)).SetResult(registry.ToJson());
        filesModule.Mode = JSRuntimeMode.Loose;

        var account = CreateAccountService();
        await account.OnChanged(new AccountState(true, null, "person", DateTimeOffset.Parse("2026-12-25T06:00:00Z")));

        var signIn = Assert.Single(accountModule.Invocations, invocation => invocation.Identifier == "noteSignIn");
        Assert.NotNull(signIn.Arguments[1]);
    }

    private AccountService CreateAccountService() =>
        new(JSInterop.JSRuntime, Services.GetRequiredService<NavigationManager>(), new DeviceFiles(JSInterop.JSRuntime),
            new AccountSettings("publishable", "https://clerk.example.com", new Uri("https://api.example.com")));
}
