using System.Net;
using System.Text.Json;
using System.Text.Json.Nodes;
using Stikling.Core.Models;
using Stikling.Core.People;

namespace Stikling.Core.Sync;

/// <summary>How far this device has got with a collection.</summary>
/// <param name="Cursor">The last change number fetched from the server.</param>
/// <param name="Kinds">
/// The kinds of record the app knew when it last fetched. Records of a kind the app doesn't know
/// are skipped, so when a new kind is added, everything is fetched again to pick them up.
/// </param>
/// <param name="SettingsMissing">A first settings edit still needs to be combined with any record that arrives.</param>
public sealed record SyncState(Guid CollectionId, long Cursor, string Kinds, bool SettingsMissing = false);

/// <summary>A record changed on this device that the server hasn't had yet.</summary>
/// <param name="Data">The record as it is now, or null if it is no longer on the device.</param>
/// <param name="Mark">What the change list noted about it, so a record changed again during a sync stays on the list.</param>
public sealed record PendingRecord(string Kind, Guid Id, JsonElement? Data, string Mark);

/// <summary>A record from the server to save on the device.</summary>
/// <param name="Replaces">
/// The updatedAt of the copy on the device it was compared with, exactly as stored, or null when
/// there was none. It is only saved if that copy is still there unchanged.
/// </param>
public sealed record ServerCopy(JsonElement Data, string? Replaces);

/// <summary>The records on this device, and what sync needs to keep track of there.</summary>
public interface ISyncStore
{
    Task<SyncState?> GetStateAsync();

    Task SaveStateAsync(SyncState state);

    /// <summary>
    /// Changes made here that haven't reached the server, of the given kinds, at most <paramref name="max"/>.
    /// Entries up to and including <paramref name="after"/> (a "kind/id" key) are skipped, so a caller can
    /// walk past records it already dealt with, e.g. ones the server keeps refusing.
    /// </summary>
    Task<IReadOnlyList<PendingRecord>> GetPendingAsync(IReadOnlyCollection<string> kinds, int max, string? after = null);

    /// <summary>Takes the records off the change list, unless they changed again after they were read.</summary>
    Task MarkSentAsync(IReadOnlyList<PendingRecord> sent);

    /// <summary>
    /// Takes changes off the list without sending them, because this person's role can't send them. The
    /// records here stay as they are. A change that was made again after it was read stays on the list.
    /// </summary>
    Task DropPendingAsync(IReadOnlyList<PendingRecord> dropped);

    /// <summary>Puts every record on the device on the change list.</summary>
    Task QueueAllAsync();

    /// <summary>The records of a kind with these ids that are on the device, deleted ones too.</summary>
    Task<IReadOnlyList<JsonElement>> GetAsync(string kind, IReadOnlyCollection<Guid> ids);

    /// <summary>
    /// Saves records from the server without putting them on the change list. Each one is skipped
    /// if the copy here changed after it was read, so an edit made during a sync isn't lost.
    /// </summary>
    Task SaveFromServerAsync(string kind, IReadOnlyList<ServerCopy> records);
}

/// <summary>The sync API, as the signed-in person.</summary>
public interface ISyncServer
{
    Task<PullResponse> PullAsync(Guid collectionId, long after);

    Task<PushResponse> PushAsync(Guid collectionId, IReadOnlyList<SyncRecord> records);

    /// <summary>The person's settings on the server, or null when none have been sent yet.</summary>
    Task<JsonElement?> GetSettingsAsync();

    /// <summary>
    /// Sends the settings, and gets back whichever version the server kept, or null when the
    /// server refused them. A first write fails with HTTP 412 if settings already exist.
    /// </summary>
    Task<JsonElement?> PutSettingsAsync(JsonElement settings, bool first);
}

/// <param name="Received">Records saved here from the server, so the screen can be refreshed when it's more than 0.</param>
/// <param name="Sent">Changes from here that reached the server.</param>
/// <param name="Refused">
/// Changes the server wouldn't keep, e.g. one dated in the future by a clock that is wrong. They
/// stay on the change list and are tried again next time.
/// </param>
/// <param name="Dropped">
/// Changes this person's role can't send, which are taken off the change list instead of being sent,
/// so the person can be warned that they never reached the server.
/// </param>
public sealed record SyncResult(int Received, int Sent, int Refused, int Dropped = 0);

/// <summary>
/// Keeps the records on this device and on the server the same. Each record is compared on its
/// own and the newest version wins, like restoring a backup, except that a delete is a change like
/// any other and spreads to the other devices. What changed on the server is found by its change
/// numbers rather than by dates, so a device clock that is off can't make a change get skipped.
/// </summary>
public sealed class SyncService(ISyncStore store, ISyncServer server, TimeProvider? time = null)
{
    /// <summary>Stops a sync that keeps finding new changes from running forever. The next sync carries on.</summary>
    internal const int MaxRounds = 100;

    private static readonly string KnownKinds = string.Join(",", SyncKinds.All);

    /// <summary>
    /// Fetches what changed on the server, then sends what changed here. The first time this
    /// device syncs with the collection, everything already on it is sent, so it is merged with
    /// what the collection has.
    /// </summary>
    /// <param name="me">
    /// The person's place in the collection. An editor sends everything, a helper only what they added of the
    /// kinds helpers may send, and a viewer nothing. Everyone's own settings are sent. A change the role can't
    /// send is taken off the change list, since the server would only turn it away, and counted in the result's
    /// Dropped, so the person can be warned.
    /// </param>
    /// <param name="cancellationToken">Stops the sync, e.g. when the app closes or signs out.</param>
    public async Task<SyncResult> SyncAsync(Guid collectionId, MemberAccess me, CancellationToken cancellationToken = default)
    {
        var state = await store.GetStateAsync();
        if (state is null || state.CollectionId != collectionId)
            state = await StartOverAsync(collectionId, state?.SettingsMissing ?? await HasPendingSettingsAsync());
        else if (state.Kinds != KnownKinds)
        {
            state = state with { Cursor = 0, Kinds = KnownKinds };
            await store.SaveStateAsync(state);
        }

        var received = 0;
        for (var round = 0; round < MaxRounds; round++)
        {
            cancellationToken.ThrowIfCancellationRequested();
            var page = await server.PullAsync(collectionId, state.Cursor);
            if (page.StartOver)
            {
                state = await StartOverAsync(collectionId, state.SettingsMissing);
                continue;
            }

            received += await SaveAsync(page.Records);
            state = state with { Cursor = page.Next };
            await store.SaveStateAsync(state);
            if (!page.More)
                break;
        }

        var settings = await server.GetSettingsAsync();
        // Keep a first offline edit pending even if another device's settings arrive on this pull.
        var first = settings is null || (state.SettingsMissing && await HasPendingSettingsAsync());
        if (!first && settings is { } pulled)
            received += await SaveAsync([new SyncRecord(SyncKinds.Settings, pulled)]);

        if (first != state.SettingsMissing)
        {
            state = state with { SettingsMissing = first };
            await store.SaveStateAsync(state);
        }
        var (sent, newer, refused, dropped) = await SendAsync(state, me, settings, cancellationToken);
        return new SyncResult(received + newer, sent, refused, dropped);
    }

    /// <summary>Everything here goes on the change list, and the collection is fetched from the start.</summary>
    private async Task<SyncState> StartOverAsync(Guid collectionId, bool settingsMissing)
    {
        await store.QueueAllAsync();
        var state = new SyncState(collectionId, 0, KnownKinds, settingsMissing);
        await store.SaveStateAsync(state);
        return state;
    }

    private async Task<(int Sent, int Newer, int Refused, int Dropped)> SendAsync(
        SyncState state, MemberAccess me, JsonElement? settings, CancellationToken cancellationToken)
    {
        int sent = 0, newer = 0;

        // Refused ones stay on the list for next time, but aren't sent again in this sync
        var refused = new HashSet<(string Kind, Guid Id)>();

        // Dropped ones come off the list. One that was changed again meanwhile stays on it, and isn't looked at again in this sync
        var dropped = new HashSet<(string Kind, Guid Id)>();

        // The cursor walks past what was read, so records that are refused or dropped can't hold up the ones after them
        string? after = null;

        for (var round = 0; round < MaxRounds; round++)
        {
            cancellationToken.ThrowIfCancellationRequested();

            // Everything on the list is read, also what this role can't send, or it would stay on it for good
            var batch = await store.GetPendingAsync(SyncKinds.All, SyncRules.BatchSize, after);
            if (batch.Count == 0)
                break;
            after = $"{batch[^1].Kind}/{batch[^1].Id}";

            var pending = batch.Where(p => !refused.Contains((p.Kind, p.Id)) && !dropped.Contains((p.Kind, p.Id))).ToList();
            if (pending.Count > 0)
            {
                var done = new List<PendingRecord>();
                var forCollection = new List<PendingRecord>();
                var cantSend = new List<PendingRecord>();
                foreach (var record in pending)
                {
                    // It left the device after it was changed. There's nothing to send, only the entry to clear
                    if (record.Data is not { } data)
                        done.Add(record);
                    else if (record.Kind == SyncKinds.Settings)
                    {
                        if (await SendSettingsAsync(data, state.SettingsMissing, settings) is { } kept)
                        {
                            if (state.SettingsMissing && !JsonElement.DeepEquals(data, kept))
                            {
                                // Only replace the edit we sent. A later one still needs the server's fields.
                                var copy = new ServerCopy(SettingsForDevice(kept, record.Id), data.GetProperty("updatedAt").GetString());
                                await store.SaveFromServerAsync(record.Kind, [copy]);
                                newer++;
                            }
                            else
                                newer += await SaveAsync([new SyncRecord(SyncKinds.Settings, kept)]);
                            done.Add(record);
                            sent++;
                        }
                        else
                            refused.Add((record.Kind, record.Id));
                    }
                    else if (HelperSync.MaySend(record.Kind, data, me))
                        forCollection.Add(record);
                    else
                        cantSend.Add(record);
                }

                if (forCollection.Count > 0)
                {
                    var response = await server.PushAsync(state.CollectionId, forCollection.Select(p => new SyncRecord(p.Kind, p.Data!.Value)).ToList());
                    var turnedAway = response.Refused.GroupBy(r => r.Index).ToDictionary(g => g.Key, g => g.First().Reason);
                    for (var i = 0; i < forCollection.Count; i++)
                    {
                        if (turnedAway.TryGetValue(i, out var reason))
                        {
                            // The server says this role can't send it, and sending it again wouldn't change that
                            if (HelperSync.IsHelperReason(reason))
                                cantSend.Add(forCollection[i]);
                            else
                                refused.Add((forCollection[i].Kind, forCollection[i].Id));
                        }
                        else
                        {
                            done.Add(forCollection[i]);
                            sent++;
                        }
                    }

                    newer += await SaveAsync(response.Newer);
                }

                await store.MarkSentAsync(done);
                if (state.SettingsMissing && done.Any(r => r.Kind == SyncKinds.Settings && r.Data is not null)
                    && !await HasPendingSettingsAsync())
                    await store.SaveStateAsync(state with { SettingsMissing = false });

                if (cantSend.Count > 0)
                {
                    foreach (var record in cantSend)
                        dropped.Add((record.Kind, record.Id));
                    await store.DropPendingAsync(cantSend);
                }
            }

            if (batch.Count < SyncRules.BatchSize)
                break;
        }

        return (sent, newer, refused.Count, dropped.Count);
    }

    // A server record can have an older id. Replace the local first record under the id the web reads.
    private static JsonElement SettingsForDevice(JsonElement kept, Guid id)
    {
        if (kept.GetProperty("id").GetGuid() == id)
            return kept;
        var copy = JsonNode.Parse(kept.GetRawText())!.AsObject();
        copy["id"] = id;
        return JsonSerializer.SerializeToElement(copy);
    }

    private async Task<bool> HasPendingSettingsAsync() =>
        (await store.GetPendingAsync([SyncKinds.Settings], 1)).Count > 0;

    private async Task<JsonElement?> SendSettingsAsync(JsonElement local, bool first, JsonElement? remote)
    {
        if (!first)
            return await server.PutSettingsAsync(local, first: false);

        if (remote is null)
        {
            try
            {
                return await server.PutSettingsAsync(local, first: true);
            }
            catch (HttpRequestException e) when (e.StatusCode == HttpStatusCode.PreconditionFailed)
            {
                remote = await server.GetSettingsAsync();
            }
        }

        if (remote is not { } current || !RecordStamp.TryRead(current, out var stamp) || !RecordStamp.TryRead(local, out var here))
            return null;

        // The web saves every default. Only non-default settings are evidence of an edit.
        var defaults = JsonSerializer.SerializeToElement(new UserSettings(), JsonSerializerOptions.Web);
        var merged = JsonNode.Parse(current.GetRawText())!.AsObject();
        foreach (var field in local.EnumerateObject())
        {
            if (field.Name is "id" or "createdAt" or "updatedAt" or "deletedAt")
                continue;
            if (defaults.TryGetProperty(field.Name, out var value))
            {
                if (JsonElement.DeepEquals(value, field.Value))
                    continue;
            }
            else if (current.TryGetProperty(field.Name, out _))
                continue;
            merged[field.Name] = JsonValue.Create(field.Value);
        }

        // A retry is an edit of both records, even if a device clock is ahead.
        var latest = stamp.UpdatedAt > here.UpdatedAt ? stamp.UpdatedAt : here.UpdatedAt;
        var now = (time ?? TimeProvider.System).GetUtcNow();
        if (latest == DateTimeOffset.MaxValue)
            return null;
        merged["updatedAt"] = now > latest ? now : latest.ToUniversalTime().AddTicks(1);
        return await server.PutSettingsAsync(JsonSerializer.SerializeToElement(merged), first: false);
    }

    /// <summary>Saves the records that win over the copies here, and says how many there were.</summary>
    private async Task<int> SaveAsync(IReadOnlyList<SyncRecord> records)
    {
        var saved = 0;

        // A record of a kind this version of the app doesn't know is skipped. SyncState.Kinds makes
        // sure it is fetched again once the app knows it.
        foreach (var kind in records.Where(r => SyncKinds.IsKnown(r.Kind)).GroupBy(r => r.Kind))
        {
            var incoming = kind
                .Select(WithCreatedBy)
                .Select(r => (Json: r.Data.GetRawText(), r.Data, Valid: RecordStamp.TryRead(r.Data, out var stamp), Stamp: stamp))
                .Where(r => r.Valid)
                .GroupBy(r => r.Stamp.Id)
                .Select(g => g.Aggregate((a, b) => SyncRules.Replaces(b.Stamp, b.Json, a.Stamp, a.Json) ? b : a))
                .ToList();

            var here = new Dictionary<Guid, (RecordStamp Stamp, string Json, string UpdatedAt)>();
            foreach (var record in await store.GetAsync(kind.Key, incoming.Select(r => r.Stamp.Id).ToList()))
            {
                if (RecordStamp.TryRead(record, out var stamp))
                    here[stamp.Id] = (stamp, record.GetRawText(), record.GetProperty("updatedAt").GetString()!);
            }

            var copies = new List<ServerCopy>();
            foreach (var (json, data, _, stamp) in incoming)
            {
                if (!here.TryGetValue(stamp.Id, out var current))
                    copies.Add(new ServerCopy(data, null));
                else if (IsOwnDeletionComingBack(stamp, current.Stamp))
                {
                    // The server hands back the stripped copy of what this device deleted, with the same
                    // dates. The copy here still has everything, which Put back in Recently removed needs.
                }
                else if (SyncRules.Replaces(stamp, json, current.Stamp, current.Json))
                    copies.Add(new ServerCopy(data, current.UpdatedAt));
            }

            if (copies.Count > 0)
                await store.SaveFromServerAsync(kind.Key, copies);
            saved += copies.Count;
        }

        return saved;
    }

    /// <summary>
    /// True when both copies are the same deletion: deleted at the same moment, with the same updatedAt.
    /// The copy here is kept, since the server's copy of it is stripped and tying on the JSON could
    /// let the stripped one win.
    /// </summary>
    private static bool IsOwnDeletionComingBack(RecordStamp incoming, RecordStamp current) =>
        incoming.DeletedAt is not null
        && incoming.DeletedAt == current.DeletedAt
        && incoming.UpdatedAt == current.UpdatedAt;

    /// <summary>
    /// The kinds a helper may add also remember who added them, and the server is where that is known.
    /// So what comes from it gets the person's id in the record, or null when the server doesn't know.
    /// </summary>
    private static SyncRecord WithCreatedBy(SyncRecord record)
    {
        if (!HelperSync.Kinds.Contains(record.Kind, StringComparer.Ordinal) || record.Data.ValueKind != JsonValueKind.Object)
            return record;

        var node = JsonNode.Parse(record.Data.GetRawText())!.AsObject();
        node["createdBy"] = record.CreatedBy?.ToString();
        return record with { Data = JsonSerializer.SerializeToElement(node) };
    }
}
