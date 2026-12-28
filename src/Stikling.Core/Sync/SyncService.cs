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
public sealed record SyncState(Guid CollectionId, long Cursor, string Kinds);

/// <summary>A record changed on this device that the server hasn't had yet.</summary>
/// <param name="Data">The record as it is now, or null if it is no longer on the device.</param>
/// <param name="Mark">What the change list noted about it, so a record changed again during a sync stays on the list.</param>
/// <param name="FirstMark">The original settings change, kept through edits until the first merge finishes.</param>
public sealed record PendingRecord(string Kind, Guid Id, JsonElement? Data, string Mark, string? FirstMark = null);

/// <summary>A record from the server to save on the device.</summary>
/// <param name="Replaces">
/// The updatedAt of the copy on the device it was compared with, exactly as stored, or null when
/// there was none. It is only saved if that copy is still there unchanged.
/// </param>
/// <param name="Acknowledged">Only clear the pending change. Keep the local record and its media.</param>
/// <param name="Compared">When only the server author changed, check the entire original record before saving it.</param>
public sealed record ServerCopy(JsonElement Data, string? Replaces, bool Acknowledged = false, JsonElement? Compared = null);

/// <summary>The records on this device, and what sync needs to keep track of there.</summary>
public interface ISyncStore
{
    Task<SyncState?> GetStateAsync();

    Task SaveStateAsync(SyncState state);

    /// <summary>
    /// Changes made here that haven't reached the server, of the given kinds, at most <paramref name="max"/>.
    /// Entries up to and including <paramref name="after"/> (a "kind/id" key) are skipped, so a caller can
    /// walk past records it already dealt with, e.g. ones the server keeps refusing.
    /// Remember inherited settings in the batch so a lost reply can be recognised on the next pull.
    /// </summary>
    Task<IReadOnlyList<PendingRecord>> GetPendingAsync(IReadOnlyCollection<string> kinds, int max, string? after = null);

    /// <summary>Takes the records off the change list, unless they changed again after they were read.</summary>
    Task MarkSentAsync(IReadOnlyList<PendingRecord> sent, string? attempt = null);

    /// <summary>Puts every record on the device on the change list.</summary>
    Task QueueAllAsync();

    /// <summary>The records of a kind with these ids that are on the device, deleted ones too.</summary>
    Task<IReadOnlyList<JsonElement>> GetAsync(string kind, IReadOnlyCollection<Guid> ids);

    /// <summary>
    /// Saves records from the server without putting them on the change list. Each one is skipped
    /// if the copy here changed after it was read, so an edit made during a sync isn't lost.
    /// </summary>
    Task SaveFromServerAsync(string kind, IReadOnlyList<ServerCopy> records);

    /// <summary>
    /// Puts the person's settings from the server in place of those here, when those here are left from an account
    /// that is deleted. False for the person's own settings, including an inherited upload coming back.
    /// </summary>
    Task<bool> ReplaceInheritedSettingsAsync(JsonElement settings);

    /// <summary>The settings change that an empty pull can start a merge for.</summary>
    Task<string?> GetFirstSettingsMarkAsync();

    /// <summary>Another tab is waiting to learn whether the first upload succeeded.</summary>
    Task<bool> FirstSettingsInFlightAsync();

    /// <summary>The unfinished merge on the pending settings change, if any.</summary>
    Task<string[]?> GetFirstSettingsMergeAsync();

    /// <summary>Reserve this first upload and protect the fields picked here before another tab can pull.</summary>
    Task<bool> BeginFirstSettingsAsync(string[] changed, PendingRecord record, string attempt);

    /// <summary>Release the upload, keeping the fields for a merge only after a 412.</summary>
    Task EndFirstSettingsAsync(string attempt, bool merge);

    /// <summary>Replace the expected settings and queue the merged copy in one step. False if either changed meanwhile.</summary>
    Task<bool> ReplacePendingSettingsAsync(JsonElement expected, JsonElement merged);
}

/// <summary>The sync API, as the signed-in person.</summary>
public interface ISyncServer
{
    Task<PullResponse> PullAsync(Guid collectionId, long after);

    Task<PushResponse> PushAsync(Guid collectionId, IReadOnlyList<SyncRecord> records);

    /// <summary>The person's settings on the server, or null when none have been sent yet.</summary>
    Task<JsonElement?> GetSettingsAsync(string? subject = null);

    /// <summary>
    /// Sends the settings, and gets back whichever version the server kept, or null when the
    /// server refused them.
    /// </summary>
    /// <param name="first">
    /// Only keep them if the person has no settings on the server yet. Otherwise this throws an
    /// <see cref="HttpRequestException"/> with status 412.
    /// </param>
    Task<JsonElement?> PutSettingsAsync(JsonElement settings, bool first, string? subject = null);
}

/// <param name="Received">Records saved here from the server, so the screen can be refreshed when it's more than 0.</param>
/// <param name="Sent">Changes from here that reached the server.</param>
/// <param name="Refused">
/// Changes the server wouldn't keep, e.g. one dated in the future by a clock that is wrong. They
/// stay on the change list and are tried again next time.
/// </param>
/// <param name="Blocked">Changes that stay pending because this person's role can't send them.</param>
/// <param name="More">
/// True when it stopped with more left to fetch, because the server's answers got nowhere. The next sync
/// carries on from there, and until then the device and the server aren't the same.
/// </param>
public sealed record SyncResult(int Received, int Sent, int Refused, int Blocked = 0, bool More = false);

/// <summary>
/// Keeps the records on this device and on the server the same. Each record is compared on its
/// own and the newest version wins, like restoring a backup, except that a delete is a change like
/// any other and spreads to the other devices. What changed on the server is found by its change
/// numbers rather than by dates, so a device clock that is off can't make a change get skipped.
/// </summary>
/// <param name="refusals">Hears which records were refused, so the photos and files synced after them can wait for those.</param>
/// <param name="settingsReplaced">
/// Apply newly merged or inherited settings as soon as they are saved here. The rest of the sync may fail.
/// </param>
public sealed class SyncService(
    ISyncStore store, ISyncServer server, TimeProvider? time = null, RefusedUploads? refusals = null, Func<Task>? settingsReplaced = null, string? subject = null)
{
    /// <summary>How many times the first settings are merged again when they keep changing on this device meanwhile.</summary>
    private const int MaxRounds = 100;

    private static readonly string KnownKinds = string.Join(",", SyncKinds.All);

    /// <summary>
    /// Fetches what changed on the server, then sends what changed here. The first time this
    /// device syncs with the collection, everything already on it is sent, so it is merged with
    /// what the collection has.
    /// </summary>
    /// <param name="me">
    /// The person's place in the collection. An editor sends everything, a helper only what they added of the
    /// kinds helpers may send, and a viewer nothing. Everyone's own settings are sent. Changes that
    /// the role can't send stay on the list in case the role changes again.
    /// </param>
    /// <param name="cancellationToken">Stops the sync, e.g. when the app closes or signs out.</param>
    public async Task<SyncResult> SyncAsync(Guid collectionId, MemberAccess me, CancellationToken cancellationToken = default)
    {
        var state = await store.GetStateAsync();
        if (state is null || state.CollectionId != collectionId)
            state = await StartOverAsync(collectionId);
        else if (state.Kinds != KnownKinds)
        {
            state = state with { Cursor = 0, Kinds = KnownKinds };
            await store.SaveStateAsync(state);
        }

        var received = 0;
        var moreToFetch = true;
        var startedOver = false;

        // It ends because the cursor only moves forward. An answer that doesn't move it, or a second one
        // that starts over, would come back the same for ever
        while (moreToFetch)
        {
            cancellationToken.ThrowIfCancellationRequested();
            var page = await server.PullAsync(collectionId, state.Cursor);
            if (page.StartOver)
            {
                if (startedOver)
                    break;
                startedOver = true;
                state = await StartOverAsync(collectionId);
                continue;
            }

            var moved = page.Next > state.Cursor;
            received += await SaveAsync(page.Records);
            state = state with { Cursor = page.Next };
            await store.SaveStateAsync(state);
            moreToFetch = page.More;
            if (!moved)
                break;
        }

        // An empty reply only applies to the change we started with. Another tab may
        // finish a merge before we get as far as reading the pending batch.
        var firstMark = await store.GetFirstSettingsMarkAsync();
        var settings = await server.GetSettingsAsync(subject);
        JsonElement? retry = null;
        var waiting = await store.FirstSettingsInFlightAsync();
        if (!waiting && settings is { } pulled)
        {
            if (await ReplaceInheritedAsync(pulled))
                received++;
            else if (await store.GetFirstSettingsMergeAsync() is not null)
                retry = pulled;
            else
                received += await SaveAsync([new SyncRecord(SyncKinds.Settings, pulled)]);
        }

        var upload = waiting ? SettingsUpload.Wait : settings is null ? SettingsUpload.First : SettingsUpload.Update;
        var (sent, newer, refused, blocked) = await SendAsync(collectionId, me, upload, firstMark, retry, cancellationToken);
        return new SyncResult(received + newer, sent, refused, blocked, moreToFetch);
    }

    private async Task<bool> ReplaceInheritedAsync(JsonElement theirs)
    {
        if (!await store.ReplaceInheritedSettingsAsync(JsonText.Repaired(theirs)))
            return false;

        if (settingsReplaced is not null)
            await settingsReplaced();
        return true;
    }

    /// <summary>Everything here goes on the change list, and the collection is fetched from the start.</summary>
    private async Task<SyncState> StartOverAsync(Guid collectionId)
    {
        await store.QueueAllAsync();
        var state = new SyncState(collectionId, 0, KnownKinds);
        await store.SaveStateAsync(state);
        return state;
    }

    private enum SettingsUpload { Wait, First, Update }

    private async Task<(int Sent, int Newer, int Refused, int Blocked)> SendAsync(
        Guid collectionId, MemberAccess me, SettingsUpload upload, string? firstMark, JsonElement? retry, CancellationToken cancellationToken)
    {
        int sent = 0, newer = 0;

        // Refused ones stay on the list for next time, but aren't sent again in this sync
        var refused = new HashSet<(string Kind, Guid Id)>();

        // The cursor walks past both refused and blocked changes so later ones still get sent.
        var blocked = 0;
        string? after = null;
        var more = true;

        while (more)
        {
            cancellationToken.ThrowIfCancellationRequested();

            var batch = await store.GetPendingAsync(SyncKinds.All, SyncRules.BatchSize, after);
            more = batch.Count == SyncRules.BatchSize;
            if (batch.Count == 0)
                break;
            after = $"{batch[^1].Kind}/{batch[^1].Id}";

            var pending = batch.Where(p => !refused.Contains((p.Kind, p.Id))).ToList();
            if (pending.Count > 0)
            {
                var done = new List<PendingRecord>();
                var forCollection = new List<PendingRecord>();
                foreach (var record in pending)
                {
                    // It left the device after it was changed. There's nothing to send, only the entry to clear
                    if (record.Data is not { } data)
                        done.Add(record);
                    // The server would refuse it, and it can't even be written into the request with the others
                    else if (AsSendable(record.Kind, data) is not { } sendable)
                    {
                        if (record.Kind == SyncKinds.Settings || HelperSync.MaySend(record.Kind, data, me))
                            refused.Add((record.Kind, record.Id));
                        else
                            blocked++;
                    }
                    else if (record.Kind == SyncKinds.Settings)
                    {
                        if (upload == SettingsUpload.Wait ||
                            upload == SettingsUpload.First && firstMark != (record.FirstMark ?? record.Mark))
                            continue;
                        // Another tab can start the first upload after our pull. Leave this change queued.
                        if (upload == SettingsUpload.Update && retry is null && await SettingsBusyAsync())
                            continue;
                        var attempt = upload == SettingsUpload.First ? Guid.NewGuid().ToString() : null;
                        if (attempt != null && !await store.BeginFirstSettingsAsync(ChangedSettings(data), record, attempt))
                            continue;
                        if (await SendSettingsAsync(record, data, attempt, retry, cancellationToken) is { } savedHere)
                        {
                            newer += savedHere;
                            sent++;
                        }
                        else
                            refused.Add((record.Kind, record.Id));
                    }
                    else if (HelperSync.MaySend(record.Kind, data, me))
                        forCollection.Add(record with { Data = sendable });
                    else
                        blocked++;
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
                                blocked++;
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
            }
        }

        refusals?.RecordsSent(collectionId, [.. refused.Select(r => r.Id)]);
        return (sent, newer, refused.Count, blocked);
    }

    /// <summary>
    /// The record as it can be written into a request, or null when it can't be. A deletion with something
    /// unreadable in it is sent the way the server keeps it, which leaves that out.
    /// </summary>
    private static JsonElement? AsSendable(string kind, JsonElement data)
    {
        if (JsonText.IsWhole(data.GetRawText()))
            return data;
        // Settings are never stripped, since that would take the person's own away
        if (kind == SyncKinds.Settings)
            return null;
        var stored = SyncRules.AsStored(kind, data);
        return SyncRules.StoredProblem(stored) is null ? JsonElement.Parse(stored) : null;
    }

    /// <summary>Sends the settings and saves what the server kept. Says how many were saved here, or null when it refused them.</summary>
    private async Task<int?> SendSettingsAsync(
        PendingRecord record, JsonElement data, string? attempt, JsonElement? retry, CancellationToken cancellationToken)
    {
        if (retry is { } pulled)
            return await MergeFirstSettingsAsync(data, pulled, cancellationToken);

        if (attempt is null)
        {
            var saved = await UploadSettingsAsync(data);
            if (saved is not null)
                await store.MarkSentAsync([record]);
            return saved;
        }

        try
        {
            // A conditional PUT either creates exactly this copy or returns 412.
            if (await server.PutSettingsAsync(data, true, subject) is null)
            {
                await store.EndFirstSettingsAsync(attempt, merge: false);
                return null;
            }
            await store.MarkSentAsync([record], attempt);
            return 0;
        }
        catch (HttpRequestException e) when (e.StatusCode == HttpStatusCode.PreconditionFailed)
        {
            await store.EndFirstSettingsAsync(attempt, merge: true);
            cancellationToken.ThrowIfCancellationRequested();
            if (await server.GetSettingsAsync(subject) is not { } theirs)
                return null;
            if (await ReplaceInheritedAsync(theirs))
                return 1;
            return await MergeFirstSettingsAsync(data, theirs, cancellationToken);
        }
        catch
        {
            try
            {
                await store.EndFirstSettingsAsync(attempt, merge: false);
            }
            catch
            {
                // A change of account can prevent cleanup. The reservation expires on its own.
                // Keep the original error so sign-out, cancellation and account deletion still work.
            }
            throw;
        }
    }

    private async Task<bool> SettingsBusyAsync() =>
        await store.FirstSettingsInFlightAsync() || await store.GetFirstSettingsMergeAsync() is not null;

    private async Task<int?> UploadSettingsAsync(JsonElement data)
    {
        return await server.PutSettingsAsync(data, false, subject) is { } kept
            ? await SaveAsync([new SyncRecord(SyncKinds.Settings, kept)])
            : null;
    }

    /// <summary>
    /// Both devices started without settings. Put what was chosen here on top of the other device's copy.
    /// Once the result is pending here, a lost reply follows the usual rule that the newest copy wins.
    /// </summary>
    private async Task<int?> MergeFirstSettingsAsync(
        JsonElement local, JsonElement theirs, CancellationToken cancellationToken)
    {
        var changed = new HashSet<string>(StringComparer.OrdinalIgnoreCase);
        for (var round = 0; round < MaxRounds; round++)
        {
            cancellationToken.ThrowIfCancellationRequested();
            // Another tab may have finished, or the server returned our own inherited upload.
            if (await store.GetFirstSettingsMergeAsync() is not { } pending)
                return await SaveAsync([new SyncRecord(SyncKinds.Settings, theirs)]);
            changed.UnionWith(pending);
            changed.UnionWith(ChangedSettings(local));
            if (Merge(theirs, local, changed) is not { } merged)
                return null;

            if (await store.ReplacePendingSettingsAsync(local, merged))
            {
                if (settingsReplaced is not null)
                    await settingsReplaced();
                cancellationToken.ThrowIfCancellationRequested();
                if (await SettingsBusyAsync())
                    return 1; // The merge was saved here. The other tab has taken over the upload.
                return await UploadSettingsAsync(merged) is null ? null : 1;
            }

            // Someone edited the settings before we could save. Try again with their latest choices.
            var saved = await store.GetAsync(SyncKinds.Settings, [UserSettings.SettingsId]);
            if (saved.Count == 0 || AsSendable(SyncKinds.Settings, saved[0]) is not { } current)
                return null;
            if (JsonElement.DeepEquals(current, local) && await store.GetFirstSettingsMergeAsync() is not null)
                return null;
            local = current;
        }

        return null;
    }

    // The web saves every field. Only a value different from the default was chosen here.
    private static readonly Dictionary<string, JsonElement> Defaults =
        Fields(JsonSerializer.SerializeToElement(new UserSettings(), JsonSerializerOptions.Web));

    private static string[] ChangedSettings(JsonElement local) =>
        [.. Fields(local)
            .Where(f => Defaults.TryGetValue(f.Key, out var old) && !JsonElement.DeepEquals(old, f.Value))
            .Select(f => f.Key)];

    // The pages read the last value when a field is spelled twice, also with different capitals.
    private static Dictionary<string, JsonElement> Fields(JsonElement settings)
    {
        var fields = new Dictionary<string, JsonElement>(StringComparer.OrdinalIgnoreCase);
        foreach (var field in settings.EnumerateObject())
            if (field.Name.ToLowerInvariant() is not ("createdat" or "updatedat" or "deletedat"))
                fields[field.Name] = field.Value;
        return fields;
    }

    /// <summary>The server's settings with the fields changed here, dated after both copies.</summary>
    private JsonElement? Merge(JsonElement theirs, JsonElement local, HashSet<string> changed)
    {
        if (!RecordStamp.TryRead(theirs, out var there) || !RecordStamp.TryRead(local, out var here)
            || there.Id != UserSettings.SettingsId || here.Id != UserSettings.SettingsId)
            return null;

        // One field at a time, since a parsed object can't hold the same name twice. Another spelling in
        // capitals is the same field, as it is when the settings are read and in put in db.js. The last one counts,
        // and an earlier one can't stay beside it with the old value
        var merged = new JsonObject(new JsonNodeOptions { PropertyNameCaseInsensitive = true });
        void Set(string name, JsonNode? value)
        {
            // Only one spelled differently is taken out, so a field otherwise keeps its place
            if (merged.FirstOrDefault(f => name.Equals(f.Key, StringComparison.OrdinalIgnoreCase)).Key is { } spelled && spelled != name)
                merged.Remove(spelled);
            merged[name] = value;
        }

        foreach (var field in theirs.EnumerateObject())
            Set(field.Name, JsonNode.Parse(field.Value.GetRawText()));
        foreach (var (name, value) in Fields(local))
        {
            // A field this version doesn't know has no default to compare with, so the server's is kept
            if (changed.Contains(name) || (!Defaults.ContainsKey(name) && !merged.ContainsKey(name)))
                Set(name, JsonNode.Parse(value.GetRawText()));
        }

        // A clock that is behind must not make the merged settings lose
        var latest = there.UpdatedAt > here.UpdatedAt ? there.UpdatedAt : here.UpdatedAt;
        var now = (time ?? TimeProvider.System).GetUtcNow();
        Set("updatedAt", now > latest ? now : latest.ToUniversalTime().AddTicks(1));
        return JsonSerializer.SerializeToElement(merged);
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
                .Select(r => WithCreatedBy(r with { Data = JsonText.Repaired(r.Data) }))
                .Select(r => (Json: r.Data.GetRawText(), r.Data, Valid: RecordStamp.TryRead(r.Data, out var stamp), Stamp: stamp))
                .Where(r => r.Valid)
                .GroupBy(r => r.Stamp.Id)
                .Select(g => g.Aggregate((a, b) => SyncRules.Replaces(b.Stamp, b.Json, a.Stamp, a.Json) ? b : a))
                .ToList();

            var here = new Dictionary<Guid, (RecordStamp Stamp, string Json, string UpdatedAt, JsonElement Data)>();
            foreach (var stored in await store.GetAsync(kind.Key, incoming.Select(r => r.Stamp.Id).ToList()))
            {
                var record = JsonText.Repaired(stored);
                if (RecordStamp.TryRead(record, out var stamp))
                    here[stamp.Id] = (stamp, record.GetRawText(), record.GetProperty("updatedAt").GetString()!, record);
            }

            var copies = new List<ServerCopy>();
            foreach (var (json, data, _, stamp) in incoming)
            {
                if (!here.TryGetValue(stamp.Id, out var current))
                    copies.Add(new ServerCopy(data, null));
                else if (stamp == current.Stamp && SameStoredCopy(kind.Key, data, current.Data))
                {
                    // Keep the full local deletion. For a live record the server knows who made it,
                    // which also decides whose images a helper can send.
                    if (stamp.DeletedAt is null && !JsonElement.DeepEquals(data, current.Data))
                        copies.Add(new ServerCopy(data, current.UpdatedAt, Compared: current.Data));
                    else
                        copies.Add(new ServerCopy(current.Data, current.UpdatedAt, Acknowledged: true));
                }
                // A stripped deletion with matching dates can still differ, for example in the
                // last name of a removed kind. Keep the local copy and any pending change.
                else if (!IsOwnDeletionComingBack(stamp, current.Stamp) && SyncRules.Replaces(stamp, json, current.Stamp, current.Json))
                    copies.Add(new ServerCopy(data, current.UpdatedAt));
            }

            if (copies.Count > 0)
                await store.SaveFromServerAsync(kind.Key, copies);
            saved += copies.Count(c => !c.Acknowledged);
        }

        return saved;
    }

    // Compare what the server actually keeps. It supplies the author separately and
    // drops most fields of a deletion. Names and merge targets it keeps still matter.
    private static bool SameStoredCopy(string kind, JsonElement incoming, JsonElement local)
    {
        if (JsonElement.DeepEquals(incoming, local))
            return true;
        if (HelperSync.Kinds.Contains(kind, StringComparer.Ordinal))
        {
            var author = incoming.GetProperty("createdBy");
            local = WithCreatedBy(new SyncRecord(kind, local, author.ValueKind == JsonValueKind.Null ? null : author.GetGuid())).Data;
        }
        return JsonElement.DeepEquals(JsonElement.Parse(SyncRules.AsStored(kind, incoming)),
            JsonElement.Parse(SyncRules.AsStored(kind, local)));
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

        // A name written twice counts with its last value. JsonNode would throw on it
        var fields = record.Data.Deserialize<Dictionary<string, JsonElement>>()!;
        fields["createdBy"] = JsonSerializer.SerializeToElement(record.CreatedBy?.ToString());
        return record with { Data = JsonSerializer.SerializeToElement(fields) };
    }
}
