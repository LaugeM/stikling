using Microsoft.JSInterop;

namespace Stikling.Web.Services;

/// <summary>
/// The folder on this device that backups are saved to, for browsers that can write into one (Chrome and Edge).
/// The folder belongs to this device only: its handle is kept in a database of its own, not in the app's
/// data, so it isn't synced and isn't part of a backup. Other browsers don't offer it and keep the download.
/// </summary>
public sealed class BackupFolder(IJSRuntime js) : JsModule(js, ModulePath)
{
    internal const string ModulePath = "./js/backupfolder.js";

    /// <summary>True when the browser can write into a folder the person picks.</summary>
    public async Task<bool> IsSupportedAsync() =>
        await (await Module).InvokeAsync<bool>("isSupported");

    /// <summary>The name of the chosen folder, or null when none is set.</summary>
    public async Task<string?> GetNameAsync() =>
        await (await Module).InvokeAsync<string?>("getName");

    /// <summary>Lets the person pick a folder. Returns its name, or null when they closed the picker.</summary>
    public async Task<string?> ChooseAsync() =>
        await (await Module).InvokeAsync<string?>("choose");

    /// <summary>Forgets the folder, so backups are downloaded again. Nothing in the folder is touched.</summary>
    public async Task ForgetAsync() =>
        await (await Module).InvokeVoidAsync("forget");

    /// <summary>Keep the same folder for permission, every part and any readback.</summary>
    internal async Task<Destination?> OpenAsync()
    {
        if (await (await Module).InvokeAsync<IJSObjectReference?>("destination") is not { } handle)
            return null;
        try
        {
            var name = await handle.InvokeAsync<string>("getName");
            var writable = await handle.InvokeAsync<bool>("requestPermission");
            return new Destination(handle, name, writable);
        }
        catch
        {
            await handle.DisposeAsync();
            throw;
        }
    }

    internal sealed class Destination(IJSObjectReference handle, string name, bool writable) : IAsyncDisposable
    {
        public string Name => name;
        public bool Writable => writable;

        public ValueTask<string?> WriteAsync(string fileName, byte[] bytes) =>
            handle.InvokeAsync<string?>("write", fileName, bytes);

        public ValueTask<bool> MatchesAsync(string fileName, byte[] bytes) =>
            handle.InvokeAsync<bool>("matches", fileName, bytes);

        public ValueTask DisposeAsync() => handle.DisposeAsync();
    }
}
