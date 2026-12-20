using System.Net;
using System.Runtime.ExceptionServices;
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
public sealed record SyncState(Guid CollectionId, long Cursor, string Kinds);

/// <summary>The server copy behind this database's settings. Data is null for an account with no settings.</summary>
public sealed record SettingsBase(Guid PersonId, JsonElement? Data);

/// <summary>
/// Whose settings edit was waiting when they signed out. It only applies to the edit with this change
/// mark: an edit made after that has a new mark and belongs to whoever is signed in then.
/// </summary>
/// <param name="Data">
/// The record as it was then, with that edit in it. A later edit by someone else is worked out against
/// it, so it carries only what changed since and not the edit that belonged to the person before.
/// </param>
public sealed record SettingsEditOwner(Guid PersonId, string Mark, JsonElement? Data);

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

    /// <summary>The base follows the one local record, even when a different person signs in. Survives forgetting a collection cursor.</summary>
    Task<SettingsBase?> GetSettingsBaseAsync();

    /// <summary>
    /// Saves the base alone and leaves the record as it is. Null data says the server had no settings for
    /// the person. A device with no base at all has never synced settings with this version of the app.
    /// </summary>
    Task SaveSettingsBaseAsync(Guid personId, JsonElement? serverCopy);

    /// <summary>Whose edit was waiting at sign-out, or null. Like the base it stays on the device only.</summary>
    Task<SettingsEditOwner?> GetSettingsEditOwnerAsync();

    Task SaveSettingsEditOwnerAsync(Guid personId, string mark, JsonElement? data);

    /// <summary>
    /// Save the record and its base together only if the local copy is unchanged. The edit comes off the
    /// change list, and its owner is forgotten, unless <paramref name="keepEdit"/> says it still has to be sent.
    /// </summary>
    Task SaveSettingsAsync(Guid personId, JsonElement? serverCopy, ServerCopy localCopy, bool keepEdit = false);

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

    /// <summary>Puts every collection record on the change list. Personal settings keep their own change mark.</summary>
    Task QueueCollectionAsync();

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
    Task<JsonElement?> GetSettingsAsync(CancellationToken cancellationToken = default);

    /// <summary>
    /// Sends the settings, and gets back whichever version the server kept, or null when the
    /// server refused them. A first write fails with HTTP 412 if settings already exist.
    /// </summary>
    Task<JsonElement?> PutSettingsAsync(JsonElement settings, bool first, CancellationToken cancellationToken = default);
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

        // A first sync that stops early leaves a state behind. The base says this device has begun, so the
        // next sync isn't taken for one from before bases existed.
        if (state is null && await store.GetSettingsBaseAsync() is null)
            await store.SaveSettingsBaseAsync(me.PersonId, null);

        // Before the base existed, a device that had synced kept no record of what the server had
        var hadSynced = state is not null;
        if (state is null || state.CollectionId != collectionId)
            state = await StartOverAsync(collectionId);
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
                state = await StartOverAsync(collectionId);
                continue;
            }

            received += await SaveAsync(page.Records);
            state = state with { Cursor = page.Next };
            await store.SaveStateAsync(state);
            if (!page.More)
                break;
        }

        var settings = await SyncSettingsAsync(me.PersonId, hadSynced, cancellationToken);
        var (sent, newer, refused, dropped) = await SendAsync(collectionId, me, cancellationToken);
        return new SyncResult(received + newer + settings.Received, sent + settings.Sent, refused + settings.Refused, dropped);
    }

    /// <summary>Queue all collection records and fetch the collection from the start.</summary>
    private async Task<SyncState> StartOverAsync(Guid collectionId)
    {
        await store.QueueCollectionAsync();
        var state = new SyncState(collectionId, 0, KnownKinds);
        await store.SaveStateAsync(state);
        return state;
    }

    private async Task<(int Sent, int Newer, int Refused, int Dropped)> SendAsync(
        Guid collectionId, MemberAccess me, CancellationToken cancellationToken)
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
            var batch = await store.GetPendingAsync(SyncKinds.Collection, SyncRules.BatchSize, after);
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
                    else if (HelperSync.MaySend(record.Kind, data, me))
                        forCollection.Add(record);
                    else
                        cantSend.Add(record);
                }

                if (forCollection.Count > 0)
                {
                    var response = await server.PushAsync(collectionId, forCollection.Select(p => new SyncRecord(p.Kind, p.Data!.Value)).ToList());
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

    /// <summary>
    /// Syncs only the settings, e.g. just before signing out so an edit that is waiting reaches the
    /// person's own account. Throws when the server can't be reached.
    /// </summary>
    public async Task SyncSettingsOnlyAsync(Guid personId, CancellationToken cancellationToken = default) =>
        await SyncSettingsAsync(personId, await store.GetStateAsync() is not null, cancellationToken);

    /// <summary>
    /// At sign-out: if a settings edit is still waiting, notes whose it is, so it isn't sent to a different
    /// person who signs in on this device. Only that edit is covered: one made after sign-out belongs to
    /// whoever is signed in when it is sent, as it always has.
    /// </summary>
    public async Task NoteSettingsEditOwnerAsync(Guid personId)
    {
        var pending = (await store.GetPendingAsync([SyncKinds.Settings], 1)).FirstOrDefault();
        if (pending is { Data: { } data })
            await store.SaveSettingsEditOwnerAsync(personId, pending.Mark, data);
    }

    private async Task<SyncResult> SyncSettingsAsync(Guid personId, bool hadSynced, CancellationToken cancellationToken)
    {
        var remote = await server.GetSettingsAsync(cancellationToken);
        var baseline = await store.GetSettingsBaseAsync();
        var switching = baseline is not null && baseline.PersonId != personId;
        var records = await store.GetAsync(SyncKinds.Settings, [UserSettings.SettingsId]);
        JsonElement? current = records.Count == 0 ? null : records[0];
        var pending = (await store.GetPendingAsync([SyncKinds.Settings], 1)).FirstOrDefault();
        if (pending is { Data: null })
        {
            await store.MarkSentAsync([pending]);
            pending = null;
        }

        // An edit that was waiting when someone else signed out isn't sent to this account. This account's
        // own record, or the defaults, replace it below. An edit made after that, while nobody was signed
        // in, is this account's, but only what changed since the other person's edit counts: it is worked
        // out against their record and not against this account's base.
        var foreign = false;
        JsonElement? editedFrom = baseline?.Data;
        var adopted = false;
        if (pending is not null && await store.GetSettingsEditOwnerAsync() is { } owner && owner.PersonId != personId)
        {
            if (owner.Mark == pending.Mark)
            {
                foreign = true;
                pending = null;
            }
            else if (owner.Data is { } theirs)
            {
                editedFrom = theirs;
                adopted = true;
            }
        }

        // A cached record without a change mark could belong to the previous person.
        if (pending?.Data is { } local)
        {
            JsonElement? kept = null;
            Exception? failure = null;
            try
            {
                // Without a base this device synced before bases existed, so what it holds is a whole record
                // and the server's copy isn't known. The newest record wins, as it did then.
                kept = baseline is null && hadSynced && remote is not null && !adopted
                    ? await server.PutSettingsAsync(local, first: false, cancellationToken)
                    : await SendSettingsAsync(local, editedFrom, switching || baseline?.Data is null, remote, switching, cancellationToken);
            }
            catch (Exception e) when (switching)
            {
                failure = e;
            }

            if (kept is null)
            {
                // The screen shouldn't keep showing the previous person's settings because the send failed
                var rebased = switching && await RebaseSettingsAsync(personId, local, editedFrom, remote, adopted ? pending.Mark : null);
                if (failure is not null)
                    ExceptionDispatchInfo.Capture(failure).Throw();
                return new SyncResult(rebased ? 1 : 0, 0, 1);
            }

            return await KeepSettingsAsync(personId, kept.Value, local, 1);
        }

        if ((switching || foreign) && remote is null && current is { } previous)
        {
            // An empty account must not inherit the previous person's reminders.
            var defaults = JsonSerializer.SerializeToElement(new UserSettings(), JsonSerializerOptions.Web);
            await store.SaveSettingsAsync(personId, null, new ServerCopy(defaults, previous.GetProperty("updatedAt").GetString()));
            return new SyncResult(1, 0, 0);
        }
        if (remote is null && baseline is null)
        {
            // Nothing to send and nothing there: a base with no data says this version has synced
            await store.SaveSettingsBaseAsync(personId, null);
            return new SyncResult(0, 0, 0);
        }
        if (remote is not { } pulled || !RecordStamp.TryRead(pulled, out _))
            return new SyncResult(0, 0, 0);
        if (!foreign && current is not null && baseline?.PersonId == personId && baseline.Data is { } known && JsonElement.DeepEquals(known, pulled))
            return new SyncResult(0, 0, 0);
        return await KeepSettingsAsync(personId, pulled, current, 0);
    }

    /// <summary>
    /// The send for a different person than the record came from didn't go through. The record here becomes
    /// this person's server record, or the defaults when there is none, with the edits on top, and stays on
    /// the change list so the edits are sent next time.
    /// </summary>
    private async Task<bool> RebaseSettingsAsync(Guid personId, JsonElement local, JsonElement? editedFrom, JsonElement? remote, string? adoptedMark)
    {
        var rebased = ApplySettingsEdits(local, editedFrom, remote);
        var updated = local.GetProperty("updatedAt");
        rebased["id"] = JsonNode.Parse(local.GetProperty("id").GetRawText());
        rebased["updatedAt"] = JsonNode.Parse(updated.GetRawText());
        if (remote is null)
            rebased["createdAt"] = JsonNode.Parse(updated.GetRawText());

        var data = JsonSerializer.SerializeToElement(rebased);
        await store.SaveSettingsAsync(personId, remote, new ServerCopy(data, updated.GetString()), keepEdit: true);

        // The edit stays waiting, now as this person's, so it isn't worked out against another person's record again
        if (adoptedMark is not null)
            await store.SaveSettingsEditOwnerAsync(personId, adoptedMark, data);
        return !JsonElement.DeepEquals(local, data);
    }

    private async Task<SyncResult> KeepSettingsAsync(Guid personId, JsonElement kept, JsonElement? local, int sent)
    {
        var id = local?.GetProperty("id").GetGuid() ?? UserSettings.SettingsId;
        var data = kept;
        // A server record can have an older id. Keep the web copy under the id it reads.
        if (kept.GetProperty("id").GetGuid() != id)
        {
            var copy = JsonNode.Parse(kept.GetRawText())!.AsObject();
            copy["id"] = id;
            data = JsonSerializer.SerializeToElement(copy);
        }
        await store.SaveSettingsAsync(personId, kept, new ServerCopy(data, local?.GetProperty("updatedAt").GetString()));

        // The record isn't saved when it was edited meanwhile. Edits are then still worked out against
        // the defaults, and the device must not look like one that hasn't synced on this version.
        if (await store.GetSettingsBaseAsync() is null)
            await store.SaveSettingsBaseAsync(personId, null);
        return new SyncResult(local is { } old && JsonElement.DeepEquals(old, data) ? 0 : 1, sent, 0);
    }

    private async Task<JsonElement?> SendSettingsAsync(
        JsonElement local, JsonElement? baseline, bool first, JsonElement? remote, bool switching, CancellationToken cancellationToken)
    {
        if (remote is null)
        {
            try
            {
                var record = local;
                if (switching)
                {
                    var edits = ApplySettingsEdits(local, baseline, null);
                    var updated = local.GetProperty("updatedAt").GetDateTimeOffset();
                    edits["createdAt"] = updated;
                    edits["updatedAt"] = updated;
                    record = JsonSerializer.SerializeToElement(edits);
                }
                return await server.PutSettingsAsync(record, first, cancellationToken);
            }
            catch (HttpRequestException e) when (first && e.StatusCode == HttpStatusCode.PreconditionFailed)
            {
                remote = await server.GetSettingsAsync(cancellationToken);
            }
        }

        if (remote is not { } current || !RecordStamp.TryRead(current, out var stamp) || !RecordStamp.TryRead(local, out var here))
            return null;

        var merged = ApplySettingsEdits(local, baseline, current);
        // A retry is an edit of both records, even if a device clock is ahead.
        var latest = stamp.UpdatedAt > here.UpdatedAt ? stamp.UpdatedAt : here.UpdatedAt;
        var now = (time ?? TimeProvider.System).GetUtcNow();
        if (latest == DateTimeOffset.MaxValue)
            return null;
        merged["updatedAt"] = now > latest ? now : latest.ToUniversalTime().AddTicks(1);
        return await server.PutSettingsAsync(JsonSerializer.SerializeToElement(merged), first: false, cancellationToken);
    }

    private static JsonObject ApplySettingsEdits(JsonElement local, JsonElement? baseline, JsonElement? current)
    {
        // A sparse base lacks some web fields. Those read as their UserSettings defaults.
        var defaults = JsonSerializer.SerializeToElement(new UserSettings(), JsonSerializerOptions.Web);
        var merged = JsonNode.Parse((current ?? defaults).GetRawText())!.AsObject();
        foreach (var field in local.EnumerateObject())
        {
            if (field.Name is "id" or "createdAt" or "updatedAt" or "deletedAt")
                continue;
            var known = defaults.TryGetProperty(field.Name, out var value);
            if (!known && merged.ContainsKey(field.Name))
                continue;
            if (baseline is { } original && original.TryGetProperty(field.Name, out var previous))
                value = previous;
            if (value.ValueKind != JsonValueKind.Undefined && JsonElement.DeepEquals(value, field.Value))
                continue;
            merged[field.Name] = JsonValue.Create(field.Value);
        }

        return merged;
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
