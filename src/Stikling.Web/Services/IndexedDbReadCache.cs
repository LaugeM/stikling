using System.Reflection;
using Microsoft.JSInterop;
using Stikling.Core.Models;

namespace Stikling.Web.Services;

/// <summary>
/// The stores <see cref="IndexedDb"/> has read, held in memory so the pages don't read and decode the same
/// records over and over. Nobody is given what is held: every caller gets a new list of its own copies, since
/// the pages edit the records they are given. A store is dropped as soon as anything in it may have changed,
/// also when another tab changed it.
/// <para>
/// Nothing is held until <see cref="StartAsync"/> has found that other tabs can be heard, and nothing after
/// <see cref="Stop"/>. Every read goes to the database then.
/// </para>
/// </summary>
public sealed class IndexedDbReadCache(IJSRuntime js) : JsModule(js, ModulePath)
{
    internal const string ModulePath = "./js/readcache.js";

    private readonly Dictionary<(string Store, Type Type), Task> held = [];
    private DotNetObjectReference<IndexedDbReadCache>? self;
    private bool on;
    private bool listening;
    private Action? reload;

    /// <summary>
    /// Starts holding what is read. Called once the open collection is known, since tabs only listen to the
    /// ones open on the same collection.
    /// </summary>
    public async Task StartAsync()
    {
        self ??= DotNetObjectReference.Create(this);
        on = listening = await (await Module).InvokeAsync<bool>("watch", self);
    }

    /// <summary>Drops everything and holds nothing more, for when another collection is about to open.</summary>
    public void Stop()
    {
        on = false;
        held.Clear();
    }

    /// <summary>
    /// Drops what is held when records change without going through <see cref="IndexedDb"/>. Called before the
    /// pages are shown, so it hears of a change before they do and they never load the old records again.
    /// </summary>
    public void Listen(IndexedDbSyncStore store, SyncRunner sync, BackupService backup, CollectionsService collections)
    {
        store.Stored += Changed;
        store.Removed += RemovedCopy;
        sync.Received += Clear;
        reload = sync.NotifyChanged;
        backup.Restored += ClearEverywhere;
        collections.Switching += Stop;
    }

    /// <summary>Every record in the store, as copies that belong to the caller.</summary>
    /// <param name="read">Reads the store from the database.</param>
    public async Task<List<T>> GetAllAsync<T>(string store, Func<Task<List<T>>> read)
    {
        if (!on || Copier<T>.Copy is not { } copy)
            return await read();

        // Two pages asking at once share one read. A change drops the read too, so what was
        // asked for after the change is never answered by a read that began before it.
        var key = (store, typeof(T));
        if (!held.TryGetValue(key, out var reading))
            held[key] = reading = read();

        List<T> all;
        try
        {
            all = await (Task<List<T>>)reading;
        }
        catch
        {
            if (held.TryGetValue(key, out var current) && ReferenceEquals(current, reading))
                held.Remove(key);
            throw;
        }

        var copies = new List<T>(all.Count);
        foreach (var record in all)
            copies.Add(copy(record));
        return copies;
    }

    /// <summary>Drops one store here, without telling the other tabs.</summary>
    public void Drop(string store)
    {
        foreach (var key in held.Keys.Where(k => k.Store == store).ToList())
            held.Remove(key);
    }

    /// <summary>Drops every store here, without telling the other tabs.</summary>
    public void Clear() => held.Clear();

    /// <summary>Something in the store was written here, or in every store when it is null. The other tabs are told.</summary>
    public void Changed(string? store)
    {
        if (store is null)
            Clear();
        else
            Drop(store);
        // Also after Stop, since the other tabs may still hold theirs
        if (listening)
            _ = TellAsync("changed", store);
    }

    // The copy may be open in another tab without being the open one here
    private void RemovedCopy(Guid? id)
    {
        Clear();
        if (listening)
            _ = TellAsync("removed", id?.ToString("D"));
    }

    private void ClearEverywhere() => Changed(null);

    private async Task TellAsync(string function, string? about)
    {
        try
        {
            await (await Module).InvokeVoidAsync(function, about);
        }
        catch (Exception e) when (e is JSException or JSDisconnectedException or ObjectDisposedException)
        {
            // The page is going away, or the browser closed the channel. The write itself is done
        }
    }

    /// <summary>Another tab wrote to the store, or to all of them when it is null.</summary>
    [JSInvokable]
    public void OnChangedElsewhere(string? store)
    {
        if (store is null)
            Clear();
        else
            Drop(store);
    }

    /// <summary>Another tab removed the copy that is open here from the device, so what is on the screen is gone too.</summary>
    [JSInvokable]
    public void OnRemovedElsewhere()
    {
        Clear();
        reload?.Invoke();
    }

    public override async ValueTask DisposeAsync()
    {
        Stop();
        try
        {
            await IfLoadedAsync(m => m.InvokeVoidAsync("forget"));
        }
        catch (JSDisconnectedException)
        {
            // The page is going away
        }
        self?.Dispose();
        await base.DisposeAsync();
    }

    private static class Copier<T>
    {
        /// <summary>Null when T can't be copied, and then it isn't held.</summary>
        public static readonly Func<T, T>? Copy = Find();

        private static Func<T, T>? Find()
        {
            try
            {
                return typeof(Entity).IsAssignableFrom(typeof(T)) && RecordCopier.For(typeof(T)) is { } copy
                    ? record => (T)copy(record!)
                    : null;
            }
            catch (Exception e) when (e is ArgumentException or InvalidOperationException or NotSupportedException
                or MemberAccessException or TargetInvocationException or NullReferenceException)
            {
                // Without it every read goes to the database
                return null;
            }
        }
    }
}
