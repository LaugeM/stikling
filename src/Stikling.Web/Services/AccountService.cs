using Strings = Stikling.Web.Resources;
using System.Text.Json;
using Microsoft.AspNetCore.Components;
using Microsoft.JSInterop;

namespace Stikling.Web.Services;

/// <summary>
/// Where signing in goes: the Clerk instance and the sync API. Both come from
/// wwwroot/appsettings.{Environment}.json, and signing in is only offered when all of it is set.
/// In Development there is also the key for signing in as a test person, which the local API
/// accepts in place of Clerk.
/// </summary>
public sealed record AccountSettings(string? ClerkPublishableKey, string? ClerkFrontendApi, Uri? ApiAddress, string? TestSignInKey = null)
{
    public bool IsComplete => ClerkPublishableKey is not null && ClerkFrontendApi is not null && ApiAddress is not null;

    public static AccountSettings From(IConfiguration config, bool isDevelopment)
    {
        var api = config["Api:Address"];
        var testKey = config["TestSignIn:SigningKey"];
        return new(
            config["Clerk:PublishableKey"],
            config["Clerk:FrontendApi"],
            // A trailing slash, so paths like "me" are added to it rather than replacing its last part
            string.IsNullOrEmpty(api) ? null : new Uri(api.TrimEnd('/') + "/"),
            isDevelopment && !string.IsNullOrEmpty(testKey) ? testKey : null);
    }
}

/// <summary>
/// The Google client ID for picking photos from Google Photos, from the same appsettings files.
/// It is public, not a secret. Without it the feature is hidden.
/// </summary>
public sealed record GoogleSettings(string? ClientId)
{
    public bool IsConfigured => !string.IsNullOrEmpty(ClientId);

    public static GoogleSettings From(IConfiguration config) => new(config["Google:ClientId"]);
}

/// <summary>Who is signed in on this device, as Clerk reports it.</summary>
/// <param name="SignedInAt">When the session began. Signing out and in again makes a new one.</param>
public sealed record AccountState(bool SignedIn, string? Email, string? Subject = null, DateTimeOffset? SignedInAt = null);

/// <summary>A passkey the signed-in person has added, as Clerk reports it.</summary>
public sealed record PasskeyInfo(string Id, string? Name, DateTimeOffset? CreatedAt, DateTimeOffset? LastUsedAt);

/// <summary>Why adding or removing a passkey didn't happen. JavaScript sends it as lower case text.</summary>
public enum PasskeyProblem
{
    /// <summary>The person closed the browser's passkey prompt or Clerk's confirmation.</summary>
    Cancelled,
    /// <summary>This device already has a passkey for Stikling.</summary>
    Exists,
    /// <summary>The person confirmed it's them, and has to tap Add once more for the browser's prompt.</summary>
    Again,
    /// <summary>Clerk wanted the person to confirm it's them and couldn't ask.</summary>
    Reverify,
    Failed,
}

/// <summary>The passkeys after a change, and why the change didn't happen (null when it did).</summary>
public sealed record PasskeyResult(IReadOnlyList<PasskeyInfo> Passkeys, string? Problem)
{
    public PasskeyProblem? ProblemKind => Problem switch
    {
        null => null,
        "cancelled" => PasskeyProblem.Cancelled,
        "exists" => PasskeyProblem.Exists,
        "again" => PasskeyProblem.Again,
        "reverify" => PasskeyProblem.Reverify,
        _ => PasskeyProblem.Failed,
    };
}

/// <summary>Clerk's scripts couldn't be loaded, usually because there is no connection.</summary>
public sealed class AccountUnavailableException(Exception inner, bool storageFailed = false)
    : Exception(storageFailed ? Strings.Account.AccountStorageFailed : Strings.Account.SignInServiceUnreachable, inner)
{
    public bool StorageFailed { get; } = storageFailed;
}

/// <summary>
/// Signing in and out. Clerk has no Blazor library, so it is behind wwwroot/js/account.js, and this
/// is the only class that calls that file. Clerk's scripts are loaded on the first call that needs
/// them, never when the app starts.
/// <para>
/// In Development someone can sign in as a test person instead. Then wwwroot/js/test-account.js
/// takes the place of account.js until they sign out, and signs the API's tokens itself with the
/// key from the Development settings. The hosted API never accepts those tokens.
/// </para>
/// </summary>
public sealed class AccountService(IJSRuntime js, NavigationManager nav, DeviceFiles files, AccountSettings settings)
    : IAsyncDisposable
{
    internal const string ModulePath = "./js/account.js";
    internal const string TestModulePath = "./js/test-account.js";
    internal const string SignedInKey = "signed-in";
    internal const string TestPersonKey = "test-person";

    private Task<IJSObjectReference>? module;
    private DotNetObjectReference<AccountService>? self;
    private string? testPerson; // the name of the test person signed in, when the module is test-account.js

    private Task<IJSObjectReference> Module => module ??= ImportAsync();

    private async Task<IJSObjectReference> ImportAsync()
    {
        testPerson = settings.TestSignInKey is null ? null : await files.GetAsync(TestPersonKey);
        return await js.InvokeAsync<IJSObjectReference>("import", testPerson is null ? ModulePath : TestModulePath);
    }

    /// <summary>False when this build of the app has nowhere to sign in to.</summary>
    public bool IsAvailable => settings.IsComplete;

    /// <summary>True in Development, where the local API also accepts a test person.</summary>
    public bool IsTestSignInAvailable => IsAvailable && settings.TestSignInKey is not null;

    /// <summary>Raised when someone signs in or out, on this page or in another tab.</summary>
    public event Action<AccountState>? Changed;

    /// <summary>
    /// Whether someone was signed in the last time this device checked. It is only a hint for
    /// whether to load Clerk at all, so a device that never signed in doesn't load it.
    /// </summary>
    public async Task<bool> WasSignedInAsync() => await files.GetAsync(SignedInKey) is not null;

    /// <summary>Loads Clerk if it isn't loaded yet, and says who is signed in.</summary>
    /// <exception cref="AccountUnavailableException">Clerk couldn't be loaded.</exception>
    public async Task<AccountState> LoadAsync()
    {
        if (!IsAvailable)
            throw new InvalidOperationException(Strings.Account.SignInNotSetUp);

        self ??= DotNetObjectReference.Create(this);
        AccountState state;
        try
        {
            var account = await Module;
            state = testPerson is null
                ? await account.InvokeAsync<AccountState>("load", settings.ClerkFrontendApi, settings.ClerkPublishableKey, self)
                : await account.InvokeAsync<AccountState>("load", testPerson, settings.TestSignInKey, self);
        }
        catch (JSException e)
        {
            throw new AccountUnavailableException(e);
        }

        var known = await WasSignedInAsync();
        await RememberAsync(state);
        // Coming back from Google and the like reloads the page, and Clerk finishes the sign-in while
        // it loads, before it reports changes. So a sign-in found here is told to the pages and sync
        // the way Clerk's own report would be.
        if (state.SignedIn && !known)
            Changed?.Invoke(state);
        return state;
    }

    /// <summary>
    /// Development only: signs in as the test person called <paramref name="name"/>, without
    /// Clerk. The same name is the same person on every device, and a new name a new person.
    /// </summary>
    public async Task<AccountState> SignInAsTestPersonAsync(string name)
    {
        if (!IsTestSignInAvailable)
            throw new InvalidOperationException("Signing in as a test person is only possible in Development.");

        await ForgetModuleAsync();
        await files.SetAsync(TestPersonKey, name);
        AccountState state;
        try
        {
            state = await LoadAsync();
        }
        catch (AccountUnavailableException)
        {
            // So the next sign-in goes through Clerk again, rather than failing the same way
            await files.SetAsync(TestPersonKey, null);
            await ForgetModuleAsync();
            throw;
        }

        Changed?.Invoke(state);
        return state;
    }

    /// <summary>Shows Clerk's sign-in in the element. It goes to <paramref name="redirectUrl"/> once done.</summary>
    public async Task MountSignInAsync(ElementReference element, string redirectUrl) =>
        await (await Module).InvokeVoidAsync("mountSignIn", element, redirectUrl);

    public async Task UnmountSignInAsync(ElementReference element) =>
        await (await Module).InvokeVoidAsync("unmountSignIn", element);

    /// <summary>Signs out and stays on <paramref name="redirectUrl"/>. The data on the device is left as it is.</summary>
    public async Task SignOutAsync(string redirectUrl)
    {
        var state = await (await Module).InvokeAsync<AccountState>("signOut", redirectUrl);
        await RememberAsync(state);
        await EndTestSignInAsync();
    }

    /// <summary>
    /// Deletes the account at Clerk, which signs out too. The API's side of the account has to be
    /// deleted first, since the API can't be reached once the sign-in is gone.
    /// </summary>
    public async Task DeleteUserAsync()
    {
        var state = await (await Module).InvokeAsync<AccountState>("deleteUser");
        await RememberAsync(state);
        await EndTestSignInAsync();
    }

    /// <summary>What Clerk has about the signed-in person, for the download of their data. Null when nobody is signed in.</summary>
    public async Task<JsonElement?> GetProfileAsync() =>
        await (await Module).InvokeAsync<JsonElement?>("profile");

    /// <summary>Whether this browser can make passkeys at all.</summary>
    public async Task<bool> PasskeysSupportedAsync() =>
        await (await Module).InvokeAsync<bool>("passkeysSupported");

    /// <summary>The passkeys the signed-in person has added. Empty when nobody is signed in.</summary>
    public async Task<IReadOnlyList<PasskeyInfo>> GetPasskeysAsync() =>
        await (await Module).InvokeAsync<PasskeyInfo[]>("passkeys");

    /// <summary>
    /// Makes a passkey on this device through the browser's own prompt. Clerk may first ask the
    /// person to confirm it's them.
    /// </summary>
    public async Task<PasskeyResult> CreatePasskeyAsync() =>
        await (await Module).InvokeAsync<PasskeyResult>("createPasskey");

    /// <summary>Removes a passkey from the account. The copy in the device's password manager stays until the person removes it there.</summary>
    public async Task<PasskeyResult> DeletePasskeyAsync(string id) =>
        await (await Module).InvokeAsync<PasskeyResult>("deletePasskey", id);

    /// <summary>A short-lived token that proves to the API who is signed in, or null when nobody is.</summary>
    public async Task<string?> GetTokenAsync(string? expectedSubject = null) =>
        await (await Module).InvokeAsync<string?>("getToken", expectedSubject);

    [JSInvokable]
    public async Task OnChanged(AccountState state)
    {
        try
        {
            await RememberAsync(state);
            Changed?.Invoke(state);
        }
        catch (AccountUnavailableException e) when (e.StorageFailed)
        {
            // Clerk calls this independently of the page that started the sign in.
            nav.NavigateTo("account", replace: true);
        }
    }

    /// <summary>Clerk moves between pages through Blazor's router, so the app isn't reloaded.</summary>
    [JSInvokable]
    public void Navigate(string url, bool replace) => nav.NavigateTo(url, replace: replace);

    // A notification or calendar entry can contain plant names too. Wait for sync to
    // check the collection before sending anything made from the records on this device.
    internal bool SyncVerified { get; set; }
    internal bool StorageFailed { get; private set; }
    private string? subject;

    /// <summary>The sign-in that is going on, which the databases on the device know their person by. Null until it has been checked, and when nobody is signed in.</summary>
    internal string? Subject => subject;

    private async Task RememberAsync(AccountState state)
    {
        if (!state.SignedIn || state.Subject != subject)
            SyncVerified = false;
        if (state.SignedIn && (subject is null || state.Subject != subject))
        {
            try
            {
                await (await Module).InvokeVoidAsync("noteSignIn", state.Subject, await LastSyncedAsync(state),
                    await files.GetAsync(CollectionsService.PersonKey));
            }
            catch (JSException e)
            {
                subject = null;
                StorageFailed = true;
                throw new AccountUnavailableException(e, storageFailed: true);
            }
        }
        StorageFailed = false;
        subject = state.Subject;
        await files.SetAsync(SignedInKey, state.SignedIn ? "yes" : null);
        if (state.SignedIn)
            await files.SetAsync(CollectionsService.SignInEndedKey, null);
    }

    /// <summary>
    /// The owner and collection the main database last synced with, when that was in the session that is still
    /// going, so nobody has signed out or in since. Null when it was a shared collection or anything is unknown.
    /// It is read before the first request to the API, whose answer replaces the list of collections.
    /// </summary>
    private async Task<object?> LastSyncedAsync(AccountState state)
    {
        if (state.SignedInAt is not { } signedInAt || !await WasSignedInAsync()
            || !DateTimeOffset.TryParse(await files.GetAsync(SyncRunner.LastSyncKey), out var lastSync)
            || lastSync <= signedInAt)
            return null;

        var registry = await CollectionsService.ReadRegistryAsync(files, await files.GetAsync(CollectionsService.PersonKey));
        return registry?.MainCollectionId is { } main && registry.Find(main) is { IsOwner: true, Gone: false }
            ? new { registry.PersonId, CollectionId = main }
            : null;
    }

    /// <summary>Once a test person has signed out, the next sign-in goes through Clerk again.</summary>
    private async Task EndTestSignInAsync()
    {
        if (testPerson is null)
            return;

        await files.SetAsync(TestPersonKey, null);
        await ForgetModuleAsync();
    }

    private async Task ForgetModuleAsync()
    {
        if (module is { IsCompletedSuccessfully: true })
        {
            await module.Result.InvokeVoidAsync("forget");
            await module.Result.DisposeAsync();
        }

        module = null;
        testPerson = null;
    }

    public async ValueTask DisposeAsync()
    {
        await ForgetModuleAsync();
        self?.Dispose();
    }
}
