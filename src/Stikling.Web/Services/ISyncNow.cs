namespace Stikling.Web.Services;

/// <summary>What a component needs from <see cref="SyncRunner"/>: whether anyone is signed in, and a sync now.</summary>
public interface ISyncNow
{
    bool SignedIn { get; }

    /// <summary>Syncs now, or once more after the sync that is running. Never throws.</summary>
    Task SyncNowAsync();
}
